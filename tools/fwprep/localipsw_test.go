// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"archive/zip"
	"bytes"
	"encoding/hex"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/blacktop/go-plist"
)

func TestLocalIPSW(t *testing.T) {
	for _, device := range []string{phoneDevice, "Watch7,1", "iPad14,1", macDevice} {
		t.Run(device, func(t *testing.T) { testLocalIPSW(t, firmwares[device].members()) })
	}
}

func testLocalIPSW(t *testing.T, localMembers []ipswMember) {
	for i := range localMembers {
		localMembers[i].size = 3
	}
	build := func(compressed bool, duplicate bool) []byte {
		var b bytes.Buffer
		w := zip.NewWriter(&b)
		for i, m := range localMembers {
			method := uint16(zip.Store)
			if i == 0 || compressed {
				method = zip.Deflate
			}
			f, e := w.CreateHeader(&zip.FileHeader{Name: m.name, Method: method})
			if e != nil {
				t.Fatal(e)
			}
			f.Write([]byte("abc"))
		}
		if duplicate {
			f, _ := w.Create(localMembers[0].name)
			f.Write([]byte("abc"))
		}
		if e := w.Close(); e != nil {
			t.Fatal(e)
		}
		return b.Bytes()
	}
	raw := build(false, false)
	a, e := parseLocalIPSW(bytes.NewReader(raw), int64(len(raw)), localMembers)
	if e != nil {
		t.Fatal(e)
	}
	tree, e := a.tree()
	if e != nil || string(tree) != "abc" {
		t.Fatal(tree, e)
	}
	r, n, e := a.section(localMembers[1].name)
	if e != nil || n != 3 {
		t.Fatal(n, e)
	}
	b := make([]byte, 3)
	if _, e = r.ReadAt(b, 0); e != nil || string(b) != "abc" {
		t.Fatal(b, e)
	}
	if _, e = r.ReadAt(b, 3); e != io.EOF {
		t.Fatal(e)
	}
	// Corrupt the device tree CRC in the central directory.
	a.members[localMembers[0].name].CRC32 ^= 1
	if _, e = a.tree(); e == nil {
		t.Fatal("device tree CRC corruption accepted")
	}
	for _, bad := range [][]byte{build(true, false), build(false, true)} {
		if _, e = parseLocalIPSW(bytes.NewReader(bad), int64(len(bad)), localMembers); e == nil {
			t.Fatal("invalid archive accepted")
		}
	}
}

func TestLocalPhoneCryptex(t *testing.T) {
	fw := firmwares[phoneDevice]
	members := fw.members()
	if fw.ipswSize != 6764973801 || len(members) != 4 || members[2].size != 2902458368 ||
		members[2].stored || members[3].size != 5227222637 || !members[3].stored {
		t.Fatalf("incorrect iOS 16.5 ZIP layout: %+v", members)
	}
	var data bytes.Buffer
	w := zip.NewWriter(&data)
	payload := bytes.Repeat([]byte("test image"), 200000)
	for i, member := range members {
		members[i].size = uint64(len(payload))
		method := uint16(zip.Deflate)
		if member.stored {
			method = zip.Store
		}
		f, err := w.CreateHeader(&zip.FileHeader{Name: member.name, Method: method})
		if err != nil {
			t.Fatal(err)
		}
		if _, err := f.Write(payload); err != nil {
			t.Fatal(err)
		}
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	a, err := parseLocalIPSW(bytes.NewReader(data.Bytes()), int64(data.Len()), members)
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	for _, m := range members[1:] {
		im, err := a.openImage(m.name, filepath.Join(dir, m.name))
		if err != nil {
			t.Fatal(err)
		}
		if (im.file != nil) == m.stored {
			t.Errorf("wrong backing for %s", m.name)
		}
		b := make([]byte, 17)
		if _, err := im.source.ReadAt(b, im.size-int64(len(b))); err != nil || !bytes.Equal(b, payload[len(payload)-len(b):]) {
			t.Errorf("reading end of %s: %v", m.name, err)
		}
		im.Close()
	}
	a.members[fw.cryptexImage].CRC32 ^= 1
	if _, err := a.openImage(fw.cryptexImage, filepath.Join(dir, fw.cryptexImage)); err == nil {
		t.Fatal("accepted a corrupt OS cryptex")
	}
	if entries, err := os.ReadDir(dir); err != nil || len(entries) != 0 {
		t.Fatalf("scratch files left behind: %v %v", entries, err)
	}
}

func TestPhoneVersion(t *testing.T) {
	for _, tc := range []struct {
		version, build string
		ok             bool
	}{
		{"16.5", "20F66", true},
		{"16.5", "20F75", false},
		{"16.5.1", "20F66", false},
		{"27.2.1", "24B156", false},
		{"", "", false},
	} {
		b, err := plist.Marshal(map[string]string{"ProductVersion": tc.version, "ProductBuildVersion": tc.build}, plist.BinaryFormat)
		if err != nil {
			t.Fatal(err)
		}
		if err := checkPhoneVersion(b); (err == nil) != tc.ok {
			t.Errorf("version %q (%q): %v", tc.version, tc.build, err)
		}
	}
	if err := checkPhoneVersion(nil); err == nil {
		t.Fatal("accepted missing SystemVersion.plist")
	}
}

func TestPhoneCache(t *testing.T) {
	dir := t.TempDir()
	if err := checkPhoneCache(dir); err == nil {
		t.Fatal("accepted missing shared cache")
	}
	header := make([]byte, 0x68)
	copy(header, "dyld_v1  arm64e")
	if _, err := hex.Decode(header[0x58:], []byte(ios16CacheUUID)); err != nil {
		t.Fatal(err)
	}
	for _, ok := range []bool{true, false} {
		if err := os.WriteFile(filepath.Join(dir, "dyld_shared_cache_arm64e"), header, 0600); err != nil {
			t.Fatal(err)
		}
		if err := checkPhoneCache(dir); (err == nil) != ok {
			t.Fatalf("cache matching=%v: %v", ok, err)
		}
		header[0x58] ^= 1
	}
}

func TestInstalledCacheDir(t *testing.T) {
	root := t.TempDir()
	if dir := installedCacheDir(root); dir != "" {
		t.Fatalf("unexpected cache directory %s", dir)
	}
	// Add from lowest to highest priority. The OS cryptex must win even
	// when leftover files exist at one of the other locations.
	for _, rel := range []string{
		"System/Library/Caches/com.apple.dyld",
		"System/Volumes/Preboot/Cryptexes/OS/System/Library/dyld",
		"private/preboot/Cryptexes/OS/System/Library/dyld",
		"private/preboot/Cryptexes/OS/System/Library/Caches/com.apple.dyld",
	} {
		dir := filepath.Join(root, rel)
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "dyld_shared_cache_arm64e"), nil, 0600); err != nil {
			t.Fatal(err)
		}
		if got := installedCacheDir(root); got != dir {
			t.Errorf("found %q, want %q", got, dir)
		}
	}
}

func TestPhonePreservesInstalledRoot(t *testing.T) {
	for _, marker := range []string{".system-volume", "private/var/.data-volume"} {
		root := t.TempDir()
		path := filepath.Join(root, marker)
		if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte("existing"), 0600); err != nil {
			t.Fatal(err)
		}
		err := install([]string{"-root", root, "-firmware", t.TempDir(), "-ikernel", "unused"})
		if err == nil || !strings.Contains(err.Error(), "refusing to replace installed root") {
			t.Fatalf("existing %s: %v", marker, err)
		}
		if b, err := os.ReadFile(path); err != nil || string(b) != "existing" {
			t.Fatalf("changed %s: %v", marker, err)
		}
	}
}
