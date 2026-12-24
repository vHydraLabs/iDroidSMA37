#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Says where each code patch of tools/fwprep/cache.go may be in another system's cache.

    port_patches.py OLD_CHECK_LOG OLD_CACHE_DIR NEW_CACHE_DIR

OLD_CHECK_LOG is what `fwprep cache -check` wrote for OLD, the list of patches. The others
are directories that `fwprep cache -check` prepared, with the .symbols file. OLD is the
system the patches were made for. A patch is looked for in the function of the same name of
the same library, or failing that in all of the library's code, by the instructions around it with their addresses and offsets masked.
What it finds is a place to read, not a patch: nothing is changed, and each one has to be
checked before it goes into cache.go.
"""

import bisect
import glob
import mmap
import os
import struct
import sys

CONTEXT = 8  # instructions compared on each side of the patched ones


def mask(word):
    """The instruction without what moves when code is rebuilt."""
    if word & 0x7C000000 == 0x14000000:  # b, bl
        return word & 0xFC000000
    if word & 0x1F000000 == 0x10000000:  # adr, adrp
        return word & 0x9F00001F
    if word & 0xFF000010 == 0x54000000:  # b.cond
        return word & 0xFF00001F
    if word & 0x7E000000 == 0x34000000:  # cbz, cbnz
        return word & 0xFF00001F
    if word & 0x7E000000 == 0x36000000:  # tbz, tbnz
        return word & 0xFFF8001F
    if word & 0x3B000000 == 0x18000000:  # ldr (literal)
        return word & 0xFF00001F
    if word & 0x3B000000 == 0x39000000:  # ldr, str (unsigned offset)
        return word & 0xFFC003FF
    if word & 0x7F800000 == 0x11000000:  # add (immediate)
        return word & 0xFFC003FF
    return word


class Cache:
    def __init__(self, directory):
        self.maps, self.files = [], {}
        main = os.path.join(directory, "dyld_shared_cache_arm64e")
        for path in sorted(glob.glob(main + "*")):
            with open(path, "rb") as f:
                if f.read(7) != b"dyld_v1":
                    continue
                b = self.files[path] = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
            if path.endswith(".symbols"):
                continue
            off, count = struct.unpack_from("<II", b, 0x10)
            for i in range(count):
                addr, size, fileoff = struct.unpack_from("<QQQ", b, off + i * 32)
                self.maps.append((addr, size, b, fileoff))
        self.maps.sort(key=lambda m: m[0])
        self.base = self.maps[0][0]
        head = self.files[main]
        off, count = struct.unpack_from("<II", head, 0x1C0)
        self.images = {}
        for i in range(count):
            addr, _, _, path = struct.unpack_from("<QQQI", head, off + i * 32)
            self.images[head[path:head.find(b"\0", path)].decode()] = addr
        self._locals(self.files[main + ".symbols"])
        self._ranges, self._symbols = None, {}

    def _locals(self, b):
        start = struct.unpack_from("<Q", b, 0x48)[0]
        nlist, _, strings, _, entries, count = struct.unpack_from("<6I", b, start)
        self.locals = (b, start + nlist, start + strings)
        self.entries = {}
        for i in range(count):
            dylib, first, n = struct.unpack_from("<QII", b, start + entries + i * 16)
            self.entries[dylib] = (first, n)

    def at(self, addr):
        i = bisect.bisect_right(self.maps, addr, key=lambda m: m[0]) - 1
        start, size, b, fileoff = self.maps[i]
        if i < 0 or addr >= start + size:
            raise KeyError(hex(addr))
        return b, fileoff + addr - start

    def word(self, addr):
        b, off = self.at(addr)
        return struct.unpack_from("<I", b, off)[0]

    def commands(self, header):
        b, off = self.at(header)
        count = struct.unpack_from("<I", b, off + 16)[0]
        off += 32
        for _ in range(count):
            cmd, size = struct.unpack_from("<II", b, off)
            yield cmd, b, off
            off += size

    def text(self, image):
        """The start and end of the library's __TEXT."""
        for cmd, b, off in self.commands(self.images[image]):
            if cmd == 0x19 and b[off + 8:off + 24].rstrip(b"\0") == b"__TEXT":
                vm, size = struct.unpack_from("<QQ", b, off + 24)
                return vm, vm + size
        raise KeyError(image)

    def image_of(self, addr):
        """The library whose code holds addr, or None."""
        if self._ranges is None:
            self._ranges = []
            for name in self.images:
                self._ranges.append((*self.text(name), name))
            self._ranges.sort()
        i = bisect.bisect_right(self._ranges, addr, key=lambda r: r[0]) - 1
        if i >= 0 and addr < self._ranges[i][1]:
            return self._ranges[i][2]
        return None

    def symbols(self, image):
        """The library's functions: sorted start addresses, and the names at each."""
        if image in self._symbols:
            return self._symbols[image]
        header = self.images[image]
        linkedit = symtab = starts = None
        for cmd, b, off in self.commands(header):
            if cmd == 0x19 and b[off + 8:off + 24].rstrip(b"\0") == b"__LINKEDIT":
                vm, _, fileoff = struct.unpack_from("<QQQ", b, off + 24)
                linkedit = vm - fileoff
            elif cmd == 0x2:
                symtab = struct.unpack_from("<4I", b, off + 8)
            elif cmd == 0x26:
                starts = struct.unpack_from("<II", b, off + 8)
        names = {}

        def take(b, table, strings, count):
            for i in range(count):
                strx, kind, _, _, value = struct.unpack_from("<IBBHQ", b, table + i * 16)
                if value and not kind & 0xE0 and strx:
                    s = strings + strx
                    name = b[s:b.find(b"\0", s)].decode(errors="replace")
                    if name != "<redacted>":
                        names.setdefault(value, set()).add(name)

        if symtab:
            table, strings = self.at(linkedit + symtab[0]), self.at(linkedit + symtab[2])
            take(table[0], table[1], strings[1], symtab[1])
        first, n = self.entries.get(header - self.base, (0, 0))
        b, table, strings = self.locals
        take(b, table + first * 16, strings, n)
        functions = set(names)
        if starts:
            b, off = self.at(linkedit + starts[0])
            data, addr, value, shift = b[off:off + starts[1]], header, 0, 0
            for byte in data:
                value |= (byte & 0x7F) << shift
                shift += 7
                if not byte & 0x80:
                    if not value:
                        break
                    addr += value
                    functions.add(addr)
                    value, shift = 0, 0
        result = self._symbols[image] = (sorted(functions), names)
        return result


def patches(log):
    """The address and the number of instructions of each patch `cache -check` listed."""
    with open(log) as f:
        for line in f:
            fields = line.split()
            if fields[:1] == ["patch"]:
                yield int(fields[1], 16), int(fields[3])


def best_match(old, new, addr, count, candidates):
    """(score, address) of the two candidates most like the old code at addr."""
    want = [mask(old.word(addr + 4 * i)) for i in range(-CONTEXT, count + CONTEXT)]
    scores = []
    for at in candidates:
        same = 0
        for i, w in enumerate(want):
            try:
                same += mask(new.word(at + 4 * (i - CONTEXT))) == w
            except KeyError:
                pass
        scores.append((same / len(want), at))
    scores.sort(key=lambda s: (-s[0], s[1]))
    return scores[:2]


def locate(old, new, addr, count):
    """(verdict, description) for the patch at addr of the old cache."""
    image = old.image_of(addr)
    if image is None:
        return "outside", "not in a library's code"
    short = image.rsplit("/", 1)[-1]
    functions, names = old.symbols(image)
    start = functions[bisect.bisect_right(functions, addr) - 1]
    where = f"{short} {min(names.get(start, {'(unnamed)'}))}+{addr - start:#x}"
    if image not in new.images:
        return "no library", where
    new_functions, new_names = new.symbols(image)
    same = {a for a, n in new_names.items() if n & names.get(start, set())}
    if len(same) == 1:
        there = same.pop()
        after = bisect.bisect_right(new_functions, there)
        end = new_functions[after] if after < len(new_functions) else there + 0x4000
        candidates = range(there, min(end, there + 0x8000), 4)
    else:
        # No such name: every place in the library with the same first instruction.
        there = None
        low, high = new.text(image)
        first = mask(old.word(addr))
        candidates = (a for a in range(low, high, 4) if mask(new.word(a)) == first)
    scores = best_match(old, new, addr, count, candidates)
    if not scores:
        return "not found", where
    score, at = scores[0]
    unique = len(scores) < 2 or scores[1][0] < score - 0.15
    identical = all(mask(old.word(addr + 4 * i)) == mask(new.word(at + 4 * i)) for i in range(count))
    if score >= 0.75 and identical:
        verdict = "likely" if unique else "ambiguous"
    else:
        verdict = "changed" if there else "not found"
    offset = f" (+{at - there:#x})" if there else ""
    return verdict, f"{where} -> {at:#x}{offset} {score:.0%} alike"


def main(argv):
    if len(argv) != 4:
        sys.exit("usage: port_patches.py OLD_CHECK_LOG OLD_CACHE_DIR NEW_CACHE_DIR")
    old, new = Cache(argv[2]), Cache(argv[3])
    count = {}
    for addr, words in patches(argv[1]):
        verdict, what = locate(old, new, addr, words)
        count[verdict] = count.get(verdict, 0) + 1
        print(f"{addr:#x} {verdict:11} {what}")
    print(sum(count.values()), "patches:", ", ".join(f"{n} {v}" for v, n in sorted(count.items())))


if __name__ == "__main__":
    main(sys.argv)
