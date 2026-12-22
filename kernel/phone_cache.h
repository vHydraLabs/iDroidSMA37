// SPDX-License-Identifier: GPL-3.0-or-later

// dyld-1066.8, cache-builder/dyld_cache_format.h: dyld_cache_header,
// dyld_subcache_entry and dyld_cache_dynamic_data_header. The release UUID
// identifies the same iPhone14,7 20F66 cache selected by fwprep.
#pragma once
#include <cstdint>
#include <cstring>
#include <unistd.h>

namespace idroid::loader::phone_cache {

using Header = uint8_t[0x200];
struct Subcache {
  uint8_t uuid[16];
  uint64_t offset;
  char suffix[32];
};
static_assert(sizeof(Subcache) == 56);
using Table = Subcache[44];

inline uint32_t word(const Header& h, unsigned offset) {
  uint32_t result;
  memcpy(&result, h + offset, sizeof result);
  return result;
}

inline bool matches(const Header& h) {
  constexpr uint8_t uuid[] = {0xb6, 0x2e, 0x67, 0xfd, 0x30, 0x1a, 0x30, 0x68,
                              0x8f, 0x8a, 0xb5, 0x5f, 0xab, 0xef, 0x67, 0xe4};
  return !memcmp(h, "dyld_v1  arm64e", 16) && word(h, 0x10) == sizeof h &&
         !memcmp(h + 0x58, uuid, sizeof uuid) && word(h, 0xd8) == 2 &&
         word(h, 0x16c) == 0x100500 && word(h, 0x18c) == sizeof(Table) / sizeof(Subcache);
}

inline bool valid_table(const Table& table) {
  uint64_t previous = 0;
  int i = 0;
  for (const auto& entry : table) {
    ++i;
    const char* s = entry.suffix;
    if (entry.offset <= previous || !memchr(s, 0, sizeof entry.suffix) ||
        s[0] != '.' || s[1] != '0' + i / 10 || s[2] != '0' + i % 10 ||
        (s[3] && strcmp(s + 3, ".dylddata") && strcmp(s + 3, ".dyldlinkedit"))) return false;
    previous = entry.offset;
  }
  return true;
}

inline bool read_table(int fd, Table& table) {
  Header h;
  return pread(fd, h, sizeof h, 0) == sizeof h && matches(h) &&
         pread(fd, table, sizeof table, word(h, 0x188)) == sizeof table && valid_table(table);
}

// dyld-1066 compares all 16 bytes of the v0 magic. The v0 payload stops
// immediately after the two 64-bit file identifiers.
inline void write_dynamic_data(uint8_t* out, uint64_t dev, uint64_t ino) {
  memcpy(out, "dyld_data    v0", 16);
  memcpy(out + 16, &dev, 8);
  memcpy(out + 24, &ino, 8);
}

}  // namespace idroid::loader::phone_cache
