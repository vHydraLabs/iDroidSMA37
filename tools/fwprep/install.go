// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"

	apfs "github.com/blacktop/go-apfs"
	"github.com/blacktop/go-apfs/types"
	"github.com/blacktop/go-plist"
)

const (
	phoneDevice   = phoneModel
	phoneVersion  = "16.5"
	phoneBuild    = "20F66"
	macDevice     = "MacBookAir10,1"
	deviceTreeDir = "Firmware/all_flash/" // in the IPSW; the download keeps the base name
)

// A device's firmware: its IPSW and the members of it install reads. A watch has no OS
// cryptex: its shared cache is on the System volume.
type firmwareSet struct {
	ipswSize        int64
	systemImage     string
	systemSize      uint64
	cryptexImage    string // "" when the firmware has none
	cryptexSize     uint64
	appCryptexImage string // "" when the firmware has none (Safari's App cryptex)
	appCryptexSize  uint64
	deviceTree      string
	deviceTreeSize  uint64
}

// Sizes are unpacked. Device.java and docker/fetch-firmware.py also use the
// compressed sizes from the IPSW's central directory for their range downloads.
var firmwares = map[string]firmwareSet{
	// iPhone 14, 16.5 (20F66). OS, Cryptex1,SystemOS and Cryptex1,AppOS from BuildManifest.
	phoneDevice: {
		ipswSize:    6764973801,
		systemImage: "096-03698-076.dmg", systemSize: 5227222637,
		cryptexImage: "096-03596-078.dmg", cryptexSize: 2902458368,
		appCryptexImage: "096-03536-083.dmg", appCryptexSize: 10485760,
		deviceTree: "DeviceTree.d27ap.im4p", deviceTreeSize: 49750,
	},
	"Watch7,1": {5578255034, "141-08453-168.dmg.aea", 5033164800, "", 0, "", 0, "DeviceTree.n207sap.im4p", 39613},
	// MacBook Air (M1): macOS 27.2.1 (26B131).
	macDevice: {25595954706, "141-12228-174.dmg.aea", 11274289152, "141-12293-176.dmg.aea", 2415919104, "141-12233-179.dmg", 54525952, "DeviceTree.j313ap.im4p", 43208},
	// iPad mini (6th generation), Wi-Fi: iPadOS 27.2.1 (24B156).
	"iPad14,1": {11076975641, "141-10472-224.dmg.aea", 8053063680, "141-09336-234.dmg.aea", 2415919104, "141-08824-252.dmg", 16777216, "DeviceTree.j310ap.im4p", 40079},
}

// members are what install reads of the firmware's IPSW, the device tree first; the
// System and AEA images are read in place. Both iOS 16 cryptexes are deflated.
func (f firmwareSet) members() []ipswMember {
	m := []ipswMember{{deviceTreeDir + f.deviceTree, f.deviceTreeSize, false}}
	if f.appCryptexImage != "" {
		m = append(m, ipswMember{f.appCryptexImage, f.appCryptexSize, false})
	}
	if f.cryptexImage != "" {
		m = append(m, ipswMember{f.cryptexImage, f.cryptexSize, strings.HasSuffix(f.cryptexImage, ".aea")})
	}
	return append(m, ipswMember{f.systemImage, f.systemSize, true})
}

const (
	iosCacheDir    = "System/Library/Caches/com.apple.dyld"
	macCacheDir    = "System/Library/dyld"
	iosCryptexRoot = "private/preboot/Cryptexes/OS"
	macCryptexRoot = "System/Volumes/Preboot/Cryptexes/OS"
	cacheMainName  = "dyld_shared_cache_arm64e"
)

// Match the candidate paths under /System/Cryptexes/OS in kernel/loader.cpp.
// The installer must know which directory to rebase before starting its workers.
var cryptexCacheDirs = [...]string{iosCacheDir, macCacheDir}

func phoneCryptexCacheDir(im *image) (string, error) {
	r, err := im.reader()
	if err != nil {
		return "", err
	}
	for _, dir := range cryptexCacheDirs {
		if _, err = r.Lookup(filepath.Join(dir, cacheMainName)); err == nil {
			return dir, nil
		}
	}
	return "", fmt.Errorf("cannot locate %s in the OS cryptex: %w", cacheMainName, err)
}

// Only filter the volume that holds the cache. On the phone, writing the symbols
// just to remove them in prepareCache would cost another 1.25 GB.
func installEntries(system bool, cacheDir string) entryFilter {
	return func(dir string, entries []apfs.Entry) []apfs.Entry {
		if system && dir == "" {
			// The APFS driver's placeholder does not belong in the root.
			return slices.DeleteFunc(entries, func(e apfs.Entry) bool { return e.Name == ".file" })
		}
		if cacheDir == "" || dir != cacheDir {
			return entries
		}
		entries = slices.DeleteFunc(entries, func(e apfs.Entry) bool {
			return e.Type == uint16(types.DT_REG) && discardCacheFile(e.Name)
		})
		// The largest subcache sorts last by name. Start it alongside the others.
		for i, e := range entries {
			if strings.HasSuffix(e.Name, ".dyldlinkedit") {
				entries[0], entries[i] = entries[i], entries[0]
				break
			}
		}
		return entries
	}
}

// Rebase and rewrite each subcache while its pages are still hot. Waiting for the
// entire volume to be written can cost a second read of several GB on a phone.
func installOptions(dest string, system bool, cacheDir string) extractOptions {
	opts := extractOptions{filter: installEntries(system, cacheDir)}
	if cacheDir != "" {
		prefix := filepath.Join(dest, cacheDir) + "/"
		host := HostOptions()
		opts.afterWrite = func(path string) error {
			if name, ok := strings.CutPrefix(path, prefix); ok && cacheFileName.MatchString(name) {
				return prepareCacheFile(path, host, false)
			}
			return nil
		}
	}
	return opts
}

// Read the version from the actual System volume before replacing a staging
// root or running the guest's newfs_apfs. This also covers loose downloads.
func checkPhoneSystem(im *image) error {
	r, err := im.reader()
	if err != nil {
		return err
	}
	entry, err := r.Lookup("System/Library/CoreServices/SystemVersion.plist")
	if err != nil {
		return err
	}
	f, err := r.OpenFileID(entry.ID)
	if err != nil {
		return err
	}
	if !f.Mode.IsRegular() || f.Size <= 0 || f.Size > 1<<20 {
		return fmt.Errorf("invalid SystemVersion.plist")
	}
	b := make([]byte, f.Size)
	if _, err := io.ReadFull(io.NewSectionReader(f, 0, f.Size), b); err != nil {
		return err
	}
	return checkPhoneVersion(b)
}

func checkPhoneVersion(b []byte) error {
	var version struct{ ProductVersion, ProductBuildVersion string }
	if _, err := plist.Unmarshal(b, &version); err != nil {
		return fmt.Errorf("parse SystemVersion.plist: %w", err)
	}
	if version.ProductVersion != phoneVersion || version.ProductBuildVersion != phoneBuild {
		return fmt.Errorf("found %s (%s), expected iOS %s (%s) for %s",
			version.ProductVersion, version.ProductBuildVersion, phoneVersion, phoneBuild, phoneDevice)
	}
	return nil
}

// A matching System volume cannot vouch for a separately downloaded cryptex.
func checkPhoneCache(dir string) error {
	f, err := os.Open(filepath.Join(dir, cacheMainName))
	if err != nil {
		return err
	}
	defer f.Close()
	var header [0x68]byte
	if _, err := io.ReadFull(f, header[:]); err != nil {
		return err
	}
	if string(header[:7]) != "dyld_v1" || fmt.Sprintf("%x", header[0x58:]) != ios16CacheUUID {
		return fmt.Errorf("expected the iOS %s (%s) dyld shared cache", phoneVersion, phoneBuild)
	}
	return nil
}

// install makes a root ikernel boots out of the downloaded members, in `root`, which must
// not exist yet or be what an interrupted install left (it is started over).
func install(args []string) error {
	fl := flag.NewFlagSet("install", flag.ExitOnError)
	firmware := fl.String("firmware", "", "directory of the downloaded members")
	root := fl.String("root", "", "the root to make")
	ikernel := fl.String("ikernel", "", "ikernel, which runs the firmware's newfs_apfs for the disk")
	local := fl.Bool("local-ipsw", false, "read a seekable IPSW on stdin or a passed descriptor")
	socket := fl.String("local-ipsw-socket", "", "private Unix socket for IPSW descriptor")
	keep := fl.Bool("keep", false, "keep the images afterwards")
	device := fl.String("device", phoneDevice, "the device the firmware is for")
	fl.Parse(args)
	if *firmware == "" || *root == "" || *ikernel == "" {
		usage()
	}
	fw, ok := firmwares[*device]
	if !ok {
		return fmt.Errorf("no firmware known for %s", *device)
	}
	if *device == phoneDevice {
		// A previous installation may hold an entire iOS 27 Data volume.
		// Only a fresh or interrupted staging directory can be started over.
		for _, marker := range []string{".system-volume", "private/var/.data-volume"} {
			if _, err := os.Lstat(filepath.Join(*root, marker)); err == nil {
				return fmt.Errorf("refusing to replace installed root %s; use a fresh directory for iOS %s", *root, phoneVersion)
			} else if !os.IsNotExist(err) {
				return err
			}
		}
	}
	img := func(name string) string { return filepath.Join(*firmware, name) }
	open := func(name string) (*image, error) { return openImage(img(name)) }
	if *local {
		if err := os.MkdirAll(*firmware, 0700); err != nil {
			return err
		}
		source := os.Stdin
		if *socket != "" {
			var err error
			source, err = receiveFirmwareFD(*socket)
			if err != nil {
				return err
			}
			defer source.Close()
		}
		archive, err := openLocalIPSW(source, fw)
		if err != nil {
			return err
		}
		tree, err := archive.tree()
		if err != nil {
			return err
		}
		// Keep the tiny device tree separate; the System image is read in place.
		if err := os.WriteFile(img(fw.deviceTree)+".local", tree, 0600); err != nil {
			return err
		}
		defer os.Remove(img(fw.deviceTree) + ".local")
		open = func(name string) (*image, error) {
			return archive.openImage(name, img(name))
		}
	} else if *device == phoneDevice {
		for _, m := range fw.members() {
			path := img(filepath.Base(m.name))
			st, err := os.Stat(path)
			if err != nil {
				return err
			}
			if !st.Mode().IsRegular() || st.Size() != int64(m.size) {
				return fmt.Errorf("%s: integrity check failed (expected %d bytes)", path, m.size)
			}
		}
	}

	// CI and the app's fwprep.log both capture stderr. Keep the progress
	// protocol on stdout independent of the timings.
	var current string
	var started time.Time
	step := func(name string) {
		if current != "" {
			fmt.Fprintf(os.Stderr, "fwprep: %s took %s\n", current, time.Since(started).Round(time.Millisecond))
		}
		current, started = name, time.Now()
		fmt.Println("step", name)
	}

	// The System volume, with what restore leaves of the Data volume under private/var.
	step("system")
	im, err := open(fw.systemImage)
	if err != nil {
		return err
	}
	if *device == phoneDevice {
		if err := checkPhoneSystem(im); err != nil {
			im.Close()
			return fmt.Errorf("system volume: %w", err)
		}
	}
	if err := os.RemoveAll(*root); err != nil {
		im.Close()
		return err
	}
	systemCache := ""
	if fw.cryptexImage == "" {
		systemCache = iosCacheDir
	}
	err = extract(im, "", *root, installOptions(*root, true, systemCache), progressBytes)
	im.Close()
	if err != nil {
		return fmt.Errorf("system volume: %w", err)
	}

	// The OS cryptex, where the System volume's System/Cryptexes/OS points, and the shared
	// cache in it; without one the cache is on the System volume.
	cacheDir := filepath.Join(*root, systemCache)
	if fw.cryptexImage != "" {
		step("cryptex")
		im, err = open(fw.cryptexImage)
		if err != nil {
			return err
		}
		cryptexRoot := filepath.Join(*root, iosCryptexRoot)
		cryptexCache := iosCacheDir
		if *device == phoneDevice {
			cryptexCache, err = phoneCryptexCacheDir(im)
			if err != nil {
				im.Close()
				return fmt.Errorf("OS cryptex: %w", err)
			}
		} else if *device == macDevice {
			cryptexRoot = filepath.Join(*root, macCryptexRoot)
			cryptexCache = macCacheDir
		}
		err = extract(im, "", cryptexRoot, installOptions(cryptexRoot, false, cryptexCache), progressBytes)
		im.Close()
		if err != nil {
			return fmt.Errorf("OS cryptex: %w", err)
		}
		cacheDir = filepath.Join(cryptexRoot, cryptexCache)
		if *device == macDevice {
			linkDir := filepath.Join(*root, "System/Cryptexes")
			if err := os.MkdirAll(linkDir, 0o755); err != nil {
				return err
			}
			link := filepath.Join(linkDir, "OS")
			if _, lerr := os.Lstat(link); os.IsNotExist(lerr) {
				if err := os.Symlink("../Volumes/Preboot/Cryptexes/OS", link); err != nil {
					return err
				}
			}
		}
		if fw.appCryptexImage != "" {
			im, err = open(fw.appCryptexImage)
			if err != nil {
				return err
			}
			// Where the System volume's System/Cryptexes/App points: on the phone and the
			// iPad a link the volume has, which without this dangles, and with it
			// System/Library/PreferenceBundles/MobileSafariSettings.bundle (issue #3163).
			appCryptexRoot := filepath.Join(*root, "private/preboot/Cryptexes/App")
			if *device == macDevice {
				appCryptexRoot = filepath.Join(*root, "System/Volumes/Preboot/Cryptexes/App")
			}
			// No progress of its own: it is in the cryptex step, whose count the OS cryptex
			// has just brought to its end, and a second count from zero would take the
			// app's bar back. The image is small beside it.
			err = extract(im, "", appCryptexRoot, extractOptions{}, nil)
			im.Close()
			if err != nil {
				return fmt.Errorf("App cryptex: %w", err)
			}
			if *device == macDevice {
				linkDir := filepath.Join(*root, "System/Cryptexes")
				if err := os.MkdirAll(linkDir, 0o755); err != nil {
					return err
				}
				link := filepath.Join(linkDir, "App")
				if _, lerr := os.Lstat(link); os.IsNotExist(lerr) {
					if err := os.Symlink("../Volumes/Preboot/Cryptexes/App", link); err != nil {
						return err
					}
				}
			}
		}
	}

	step("cache")
	if *device == phoneDevice {
		if err := checkPhoneCache(cacheDir); err != nil {
			return fmt.Errorf("%s: integrity check failed: %w", img(fw.cryptexImage), err)
		}
	}
	if err := patchCache(cacheDir); err != nil {
		return fmt.Errorf("shared cache: %w", err)
	}

	step("registry")
	if _, err := ensureDeviceIdentity(*root); err != nil {
		return fmt.Errorf("device identity: %w", err)
	}
	treePath := img(fw.deviceTree)
	if *local {
		treePath += ".local"
	}
	if err := installRegistry(*root, treePath); err != nil {
		return fmt.Errorf("registry: %w", err)
	}

	step("data")
	if *device == macDevice {
		if err := prepareMacOSData(*root); err != nil {
			return fmt.Errorf("macOS data volume: %w", err)
		}
	} else {
		if err := prepareData(*root, *ikernel, false, "no"); err != nil {
			return fmt.Errorf("data volume: %w", err)
		}
	}

	// What scripts/demo.sh marks a root it installed with.
	var stamp []byte
	if *device == phoneDevice {
		stamp = []byte(phoneBuild + "\n")
	}
	if err := os.WriteFile(filepath.Join(*root, "private/var/.data-volume"), nil, 0o644); err != nil {
		return err
	}
	if err := os.WriteFile(filepath.Join(*root, ".system-volume"), stamp, 0o644); err != nil {
		return err
	}
	if !*keep && !*local {
		for _, name := range []string{fw.systemImage, fw.cryptexImage, fw.appCryptexImage} {
			if name == "" {
				continue
			}
			os.Remove(img(name))
			os.Remove(img(name) + ".key")
		}
	}
	step("done")
	return nil
}

func progressBytes(files, bytes int64) { fmt.Printf("progress %d %d\n", bytes, files) }

func writePlist(path string, v any) error {
	b, err := plist.Marshal(v, plist.BinaryFormat)
	if err != nil {
		return err
	}
	return os.WriteFile(path, b, 0o644)
}

func lastLines(b []byte, n int) string {
	lines := bytes.Split(bytes.TrimSpace(b), []byte("\n"))
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return string(bytes.Join(lines, []byte("\n")))
}
