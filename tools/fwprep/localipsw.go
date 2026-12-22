// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"archive/zip"
	"crypto/sha256"
	"fmt"
	"io"
	"os"
	"path/filepath"
)

// Published whole-file checksum for iPhone14,7_16.5_20F66_Restore.ipsw.
// The stored System DMG is read at random offsets and bypasses zip.File.Open's CRC.
const phoneIPSWChecksum = "be21743bc203fb4cbe2d8438399428b70d3408848cb0cc2c2a012dacb2b5df4d"

type ipswMember struct {
	name   string
	size   uint64
	stored bool
}

type localIPSW struct {
	source  io.ReaderAt
	size    int64
	members map[string]*zip.File
	tree_   string // the device tree's member
}

func openLocalIPSW(f *os.File, fw firmwareSet) (*localIPSW, error) {
	size, err := f.Seek(0, io.SeekEnd)
	if err != nil {
		return nil, fmt.Errorf("local IPSW must be seekable: %w", err)
	}
	if size != fw.ipswSize {
		return nil, fmt.Errorf("wrong IPSW size: %d (expected %d)", size, fw.ipswSize)
	}
	a, err := parseLocalIPSW(f, size, fw.members())
	if err != nil {
		return nil, err
	}
	if fw == firmwares[phoneDevice] {
		h := sha256.New()
		if _, err := io.CopyBuffer(h, io.NewSectionReader(f, 0, size), make([]byte, 1<<20)); err != nil {
			return nil, err
		}
		if fmt.Sprintf("%x", h.Sum(nil)) != phoneIPSWChecksum {
			return nil, fmt.Errorf("invalid IPSW checksum for iOS %s (%s)", phoneVersion, phoneBuild)
		}
	}
	return a, nil
}
func parseLocalIPSW(source io.ReaderAt, size int64, members []ipswMember) (*localIPSW, error) {
	z, err := zip.NewReader(source, size)
	if err != nil {
		return nil, err
	}
	a := &localIPSW{source, size, map[string]*zip.File{}, members[0].name}
	for _, m := range members {
		for _, f := range z.File {
			if f.Name != m.name {
				continue
			}
			if a.members[m.name] != nil {
				return nil, fmt.Errorf("duplicate member %s", m.name)
			}
			a.members[m.name] = f
		}
		f := a.members[m.name]
		if f == nil || f.UncompressedSize64 != m.size {
			return nil, fmt.Errorf("missing or wrong-sized member %s", m.name)
		}
		if f.Method != zip.Store && f.Method != zip.Deflate {
			return nil, fmt.Errorf("unsupported compression method %d for %s", f.Method, m.name)
		}
		if f.Method == zip.Store && f.CompressedSize64 != m.size {
			return nil, fmt.Errorf("wrong-sized stored member %s", m.name)
		}
		if m.stored && f.Method != zip.Store {
			return nil, fmt.Errorf("%s is compressed; direct reading requires ZIP Store", m.name)
		}
	}
	return a, nil
}
func (a *localIPSW) section(name string) (io.ReaderAt, int64, error) {
	f := a.members[name]
	if f == nil || f.Method != zip.Store {
		return nil, 0, fmt.Errorf("not a stored member: %s", name)
	}
	off, err := f.DataOffset()
	n := int64(f.UncompressedSize64)
	if err != nil || off < 0 || n < 0 || off > a.size || n > a.size-off {
		return nil, 0, fmt.Errorf("invalid member range: %s", name)
	}
	return io.NewSectionReader(a.source, off, n), n, nil
}

// A seekable image is needed for APFS. The two iOS 16 cryptexes are compressed
// in the ZIP, including a 2.9 GB OS image. Stream one at a time to an unlinked
// file so a stopped install releases the space even when the process is killed.
func (a *localIPSW) openImage(name, path string) (*image, error) {
	f := a.members[name]
	if f == nil {
		return nil, fmt.Errorf("missing member: %s", name)
	}
	if f.Method == zip.Store {
		r, size, err := a.section(name)
		if err != nil {
			return nil, err
		}
		return openImageSource(path, r, size)
	}
	r, err := f.Open()
	if err != nil {
		return nil, err
	}
	defer r.Close()
	out, err := os.CreateTemp(filepath.Dir(path), ".ipsw-*")
	if err != nil {
		return nil, err
	}
	if err := os.Remove(out.Name()); err != nil {
		out.Close()
		return nil, err
	}
	n, err := io.Copy(out, io.LimitReader(r, int64(f.UncompressedSize64)+1))
	if err != nil {
		out.Close()
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	if uint64(n) != f.UncompressedSize64 {
		out.Close()
		return nil, fmt.Errorf("%s: size mismatch (%d != %d)", name, n, f.UncompressedSize64)
	}
	im, err := openImageSource(path, out, n)
	if err != nil {
		out.Close()
		return nil, err
	}
	im.file = out
	return im, nil
}
func (a *localIPSW) tree() ([]byte, error) {
	f := a.members[a.tree_]
	r, err := f.Open()
	if err != nil {
		return nil, err
	}
	defer r.Close()
	b, err := io.ReadAll(io.LimitReader(r, int64(f.UncompressedSize64)+1))
	if err != nil {
		return nil, err
	}
	if uint64(len(b)) != f.UncompressedSize64 {
		return nil, fmt.Errorf("device tree size mismatch")
	}
	return b, nil
}
