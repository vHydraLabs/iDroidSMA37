// SPDX-License-Identifier: GPL-3.0-or-later
// Portable checks for the phone boot ABI. Optionally pass the path of a
// prepared or original main dyld cache to verify its actual subcache table.
#include <cassert>
#include <cstdio>
#include <fcntl.h>
#include <initializer_list>
#include "../../kernel/identity.h"
#include "../../kernel/phone_cache.h"
#include "../../kernel/pthread_registration.h"

using namespace idroid;
namespace cache = idroid::loader::phone_cache;

static void check_header() {
  cache::Header h{};
  memcpy(h, "dyld_v1  arm64e", 16);
  auto put = [&](unsigned offset, uint32_t v) { memcpy(h + offset, &v, sizeof v); };
  put(0x10, 0x200);
  put(0xd8, 2);
  put(0x16c, 0x100500);
  put(0x18c, 44);
  assert(!cache::matches(h));
  memcpy(h + 0x58, "\xb6\x2e\x67\xfd\x30\x1a\x30\x68\x8f\x8a\xb5\x5f\xab\xef\x67\xe4", 16);
  assert(cache::matches(h));
  put(0x16c, 0x1b0201);
  assert(!cache::matches(h));
  put(0x16c, 0x100500);
  put(0x18c, 43);
  assert(!cache::matches(h));

  cache::Table t{};
  int index = 0;
  for (auto& entry : t) {
    entry.offset = ++index * 0x4000;
    snprintf(entry.suffix, sizeof entry.suffix, ".%02d", index);
  }
  strcpy(t[26].suffix, ".27.dylddata");
  strcpy(t[27].suffix, ".28.dyldlinkedit");
  strcpy(t[42].suffix, ".43.dylddata");
  strcpy(t[43].suffix, ".44.dyldlinkedit");
  assert(cache::valid_table(t));
  strcpy(t[10].suffix, ".11/other");
  assert(!cache::valid_table(t));
  memset(t[10].suffix, '0', sizeof t[10].suffix);
  assert(!cache::valid_table(t));
}

template<typename T> static T read_at(const uint8_t* p) {
  T result;
  memcpy(&result, p, sizeof result);
  return result;
}

static void check_abi() {
  identity::Identity root;
  assert(root.is_phone() && !strcmp(root.machine, "iPhone14,7"));
  assert(!strcmp(root.os_build, "20F66") && !strcmp(root.os_version, "16.5"));
  assert(!strcmp(root.os_release(), "22.5.0") && strstr(root.kernel_version(), "22.5.0"));
  strcpy(root.machine, "iPad14,1");
  assert(!root.is_phone() && !strcmp(root.os_release(), "27.2.0"));
  assert(strstr(root.kernel_version(), "27.2.0"));

  uint8_t buf[56]{};
  cache::write_dynamic_data(buf, 42, 0x1111222233334444ull);
  assert(!memcmp(buf, "dyld_data    v0", 16));
  assert(read_at<uint64_t>(buf + 16) == 42);
  assert(read_at<uint64_t>(buf + 24) == 0x1111222233334444ull);
  assert(!buf[32]);
  for (bool packed : {true, false}) {
    memset(buf, 0xaa, sizeof buf);
    threads::registration_reply(buf, packed, 0x8ff, 0x16f000000ull, 0x100);
    assert(read_at<uint64_t>(buf + 16) == 0x8ff);
    assert(read_at<uint32_t>(buf + 32) == 0xaaaaaaaa);
    assert(read_at<uint64_t>(buf + (packed ? 36 : 40)) == 0x16f000000ull);
    assert(read_at<uint32_t>(buf + (packed ? 44 : 48)) == 0x100);
    assert(read_at<uint32_t>(buf + (packed ? 48 : 52)) == 0xaaaaaaaa);
  }
}

int main(int argc, char** argv) {
  check_header();
  check_abi();
  if (argc == 2) {
    int fd = open(argv[1], O_RDONLY);
    cache::Table table;
    if (fd < 0 || !cache::read_table(fd, table)) return 1;
    close(fd);
    puts("phonecachetest: real 20F66 header and 44 subcache entries verified");
  }
  puts("phonecachetest: all ok");
}
