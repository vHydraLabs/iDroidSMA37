// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"testing"
)

func TestPatchState(t *testing.T) {
	old := []byte{1, 0, 0, 0, 2, 0, 0, 0}
	sum := sha256.Sum256(old)
	words := []uint32{3, 4}
	for _, c := range []struct {
		name string
		p    codePatch
		off  uint64
		want string
	}{
		{"expected", codePatch{words: words, expect: []uint32{1}}, 0, patchFits},
		{"unexpected", codePatch{words: words, expect: []uint32{9}}, 0, patchDiffers},
		{"sum", codePatch{words: words, sum: hex.EncodeToString(sum[:])}, 0, patchFits},
		{"other sum", codePatch{words: words, sum: "00"}, 0, patchDiffers},
		{"made already", codePatch{words: []uint32{1, 2}, sum: "00"}, 0, patchFits},
		{"nothing recorded", codePatch{words: words}, 0, patchUnverified},
		{"past the end", codePatch{words: words}, 4, patchDiffers},
	} {
		b := bytes.Clone(old)
		if got := patchState(b, c.off, &c.p); got != c.want {
			t.Errorf("%s: %s, want %s", c.name, got, c.want)
		}
		if !bytes.Equal(b, old) {
			t.Errorf("%s: the code was changed", c.name)
		}
	}
}

func TestCheckCacheWithoutACache(t *testing.T) {
	if err := checkCache(t.TempDir(), Options{}, &bytes.Buffer{}); err == nil {
		t.Fatal("an empty directory passed")
	}
}
