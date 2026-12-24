// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"path/filepath"
	"strings"
)

// What `fwprep cache -check` says of a code patch.
const (
	patchFits       = "fits"       // the code is what the patch was made for, or it is made already
	patchDiffers    = "differs"    // something else is at that address
	patchUnverified = "unverified" // mapped, but the patch records nothing to compare with
	patchUnmapped   = "unmapped"   // no file of the cache maps the address
)

// patchState compares p with the words at off in b, without changing them.
func patchState(b []byte, off uint64, p *codePatch) string {
	n := uint64(max(len(p.words), len(p.expect))) * 4
	if off > uint64(len(b)) || uint64(len(b))-off < n {
		return patchDiffers
	}
	made := true
	for i, w := range p.words {
		made = made && le.Uint32(b[off+uint64(i)*4:]) == w
	}
	if made {
		return patchFits
	}
	for i, w := range p.expect {
		if le.Uint32(b[off+uint64(i)*4:]) != w {
			return patchDiffers
		}
	}
	if p.sum != "" {
		if have := sha256.Sum256(b[off : off+uint64(len(p.words))*4]); hex.EncodeToString(have[:]) != p.sum {
			return patchDiffers
		}
		return patchFits
	}
	if len(p.expect) != 0 {
		return patchFits
	}
	return patchUnverified
}

// checkCache prepares the cache in dir without any code patch, as the patches' sums are of
// the prepared code, and writes a line for each patch (its address, state and length in instructions) and the totals to w. It is for a
// firmware the patches were not made for: they can then be found again one by one.
func checkCache(dir string, o Options, w io.Writer) error {
	all, err := filepath.Glob(filepath.Join(dir, "dyld_shared_cache_arm64e*"))
	if err != nil {
		return err
	}
	state := make([]string, len(codePatches))
	files := 0
	for _, path := range all {
		if !cacheFileName.MatchString(filepath.Base(path)) {
			continue
		}
		files++
		if err := prepareCacheFile(path, o, false); err != nil {
			return fmt.Errorf("%s: %w", filepath.Base(path), err)
		}
		if err := mapFile(path, func(b []byte) error {
			if !strings.HasPrefix(string(b[:7]), "dyld_v1") {
				return nil
			}
			maps, err := plainMappings(b)
			if err != nil {
				return err
			}
			for i := range codePatches {
				p := &codePatches[i]
				for _, m := range maps {
					if p.addr >= m.addr && p.addr < m.addr+m.size {
						state[i] = patchState(b, m.foff+p.addr-m.addr, p)
						break
					}
				}
			}
			return nil
		}); err != nil {
			return fmt.Errorf("%s: %w", filepath.Base(path), err)
		}
	}
	if files == 0 {
		return fmt.Errorf("no shared cache in %s", dir)
	}
	count := map[string]int{}
	for i, s := range state {
		if s == "" {
			s = patchUnmapped
		}
		count[s]++
		fmt.Fprintf(w, "patch %#x %s %d\n", codePatches[i].addr, s, max(len(codePatches[i].words), len(codePatches[i].expect)))
	}
	_, err = fmt.Fprintf(w, "%d patches: %d fit, %d differ, %d unverified, %d unmapped\n", len(codePatches),
		count[patchFits], count[patchDiffers], count[patchUnverified], count[patchUnmapped])
	return err
}
