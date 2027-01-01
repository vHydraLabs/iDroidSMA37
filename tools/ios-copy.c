// SPDX-License-Identifier: GPL-3.0-or-later

// libhydraioscopy.so: a program named as a library (so that the package unpacks it) that copies
// an installed iOS from another app's data, the project's iDroid, into this one's
// (app/src/.../ImportOfficial.java). tar would not do: the guest keeps what iOS knows of a file
// and Linux does not (its owner, its flags, its links and more: kernel/darwin.cpp) in user.*
// extended attributes, which Android's tar leaves behind.
//
//   ios-copy size DIR                  the bytes DIR's copy takes on disk, on stdout
//   ios-copy send DIR                  DIR as a stream, on stdout
//   ios-copy recv DIR [OLD NEW]        a stream from stdin into DIR, which it creates; a
//                                      symlink's absolute target in /data naming the package
//                                      OLD names NEW instead. Progress on stdout, a line
//                                      "p BYTES" every 64 MiB, then "done FILES BYTES".
//
// send runs as the other app's user (run-as, through Shizuku) or as root; recv as this app's.
// Left out: sockets, pipes and devices (there are none to keep: the guest's are made at each
// boot), and at DIR's top and one folder below it the folders named "firmware", what was
// downloaded from Apple to install (Kernel.hasFirmware asks for root/sbin/launchd alone).
//
// The stream, numbers little-endian:
//   entry   u8 type, u16 path length, path (relative, no "..", no leading "/"),
//           u32 mode, i64 mtime seconds, i64 mtime nanoseconds,
//           u16 attributes, each: u16 name length, name, u32 value length, value;
//           then by type: 'd' nothing; 'l' u16 length, target; 'h' u16 length, the path of
//           the file it is a hard link of, sent before; 'f' u64 size, then runs of
//           u64 offset, u64 length, bytes, ended by an offset of all ones (holes stay holes)
//   end     u8 'e', u64 entries, u64 bytes of file data
// A directory's mode and time are set once all of it has come, so that it is writable meanwhile.

#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/xattr.h>
#include <unistd.h>

#define PATH_LEN 4096
#define CHUNK (1 << 20)
#define PROGRESS (64ull << 20)

static void die(const char* fmt, ...) {
  va_list a;
  va_start(a, fmt);
  fputs("ios-copy: ", stderr);
  vfprintf(stderr, fmt, a);
  fputc('\n', stderr);
  va_end(a);
  exit(1);
}

// ---- output and input, buffered ----

static unsigned char obuf[1 << 16];
static size_t olen;

static void oflush(void) {
  size_t at = 0;
  while (at < olen) {
    ssize_t n = write(1, obuf + at, olen - at);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) die("write: %s", strerror(errno));
    at += (size_t)n;
  }
  olen = 0;
}

static void out(const void* p, size_t n) {
  const unsigned char* b = p;
  while (n) {
    if (olen == sizeof obuf) oflush();
    size_t k = sizeof obuf - olen < n ? sizeof obuf - olen : n;
    memcpy(obuf + olen, b, k);
    olen += k, b += k, n -= k;
  }
}

static void out_u8(unsigned v) { unsigned char b = (unsigned char)v; out(&b, 1); }
static void out_le(uint64_t v, int bytes) {
  unsigned char b[8];
  for (int i = 0; i < bytes; i++) b[i] = (unsigned char)(v >> (8 * i));
  out(b, (size_t)bytes);
}

static unsigned char ibuf[1 << 16];
static size_t ilen, iat;

static void in(void* p, size_t n) {
  unsigned char* b = p;
  while (n) {
    if (iat == ilen) {
      ssize_t r = read(0, ibuf, sizeof ibuf);
      if (r < 0 && errno == EINTR) continue;
      if (r < 0) die("read: %s", strerror(errno));
      if (r == 0) die("the stream ended early");
      ilen = (size_t)r, iat = 0;
    }
    size_t k = ilen - iat < n ? ilen - iat : n;
    memcpy(b, ibuf + iat, k);
    iat += k, b += k, n -= k;
  }
}

static uint64_t in_le(int bytes) {
  unsigned char b[8];
  in(b, (size_t)bytes);
  uint64_t v = 0;
  for (int i = 0; i < bytes; i++) v |= (uint64_t)b[i] << (8 * i);
  return v;
}

// ---- hard links: the (device, inode) of each file with more than one name, and its first ----

struct link { dev_t dev; ino_t ino; char* path; struct link* next; };
static struct link* links[4096];

static const char* seen_link(const struct stat* st, const char* path) {
  size_t h = (size_t)(st->st_ino ^ (st->st_dev << 7)) % 4096;
  for (struct link* l = links[h]; l; l = l->next)
    if (l->dev == st->st_dev && l->ino == st->st_ino) return l->path;
  struct link* l = malloc(sizeof *l);
  if (!l || !(l->path = strdup(path))) die("out of memory");
  l->dev = st->st_dev, l->ino = st->st_ino, l->next = links[h];
  links[h] = l;
  return NULL;
}

// ---- send and size ----

static int skipped(const char* rel, int depth, const struct stat* st) {
  if (!S_ISREG(st->st_mode) && !S_ISDIR(st->st_mode) && !S_ISLNK(st->st_mode)) return 1;
  if (S_ISDIR(st->st_mode) && depth <= 2) {
    const char* base = strrchr(rel, '/');
    base = base ? base + 1 : rel;
    if (!strcmp(base, "firmware")) return 1;
  }
  return 0;
}

static uint64_t entries, data_bytes, disk_bytes;
static int sizing;

static void send_attrs(const char* full) {
  static char names[1 << 16];
  static char value[1 << 16];
  ssize_t n = llistxattr(full, names, sizeof names);
  if (n < 0) n = 0;  // a file system without them, or a symlink: none
  uint16_t count = 0;
  for (ssize_t i = 0; i < n; i += (ssize_t)strlen(names + i) + 1)
    if (!strncmp(names + i, "user.", 5)) count++;
  out_le(count, 2);
  for (ssize_t i = 0; i < n; i += (ssize_t)strlen(names + i) + 1) {
    if (strncmp(names + i, "user.", 5)) continue;
    ssize_t v = lgetxattr(full, names + i, value, sizeof value);
    if (v < 0) die("%s: attribute %s: %s", full, names + i, strerror(errno));
    size_t len = strlen(names + i);
    out_le(len, 2), out(names + i, len);
    out_le((uint64_t)v, 4), out(value, (size_t)v);
  }
}

static void send_file(const char* full, const struct stat* st) {
  int fd = open(full, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0) die("%s: %s", full, strerror(errno));
  static unsigned char buf[CHUNK];
  out_le((uint64_t)st->st_size, 8);
  off_t at = 0, end = st->st_size;
  while (at < end) {
    off_t data = lseek(fd, at, SEEK_DATA);
    if (data < 0 && errno == ENXIO) break;  // only a hole is left
    if (data < 0) data = at;                // no SEEK_DATA here: all of it
    off_t hole = lseek(fd, data, SEEK_HOLE);
    if (hole < 0 || hole > end) hole = end;
    while (data < hole) {
      size_t want = hole - data < CHUNK ? (size_t)(hole - data) : CHUNK;
      ssize_t r = pread(fd, buf, want, data);
      if (r < 0 && errno == EINTR) continue;
      if (r < 0) die("%s: %s", full, strerror(errno));
      if (r == 0) die("%s: changed while it was read", full);
      out_le((uint64_t)data, 8), out_le((uint64_t)r, 8), out(buf, (size_t)r);
      data += r, data_bytes += (uint64_t)r;
    }
    at = hole;
  }
  out_le(UINT64_MAX, 8);
  close(fd);
}

static void walk(char* full, size_t root_len, int depth) {
  DIR* d = opendir(full);
  if (!d) die("%s: %s", full, strerror(errno));
  size_t len = strlen(full);
  struct dirent* e;
  while ((e = readdir(d))) {
    if (!strcmp(e->d_name, ".") || !strcmp(e->d_name, "..")) continue;
    size_t n = strlen(e->d_name);
    if (len + 1 + n >= PATH_LEN) die("%s/%s: path too long", full, e->d_name);
    full[len] = '/';
    memcpy(full + len + 1, e->d_name, n + 1);
    const char* rel = full + root_len + 1;
    struct stat st;
    if (lstat(full, &st)) die("%s: %s", full, strerror(errno));
    if (skipped(rel, depth, &st)) { full[len] = 0; continue; }
    entries++;
    if (sizing) {
      disk_bytes += (uint64_t)st.st_blocks * 512;
      if (S_ISDIR(st.st_mode)) walk(full, root_len, depth + 1);
      full[len] = 0;
      continue;
    }
    const char* first = S_ISREG(st.st_mode) && st.st_nlink > 1 ? seen_link(&st, rel) : NULL;
    size_t rel_len = strlen(rel);
    if (rel_len > 0xffff) die("%s: path too long", full);
    out_u8(first ? 'h' : S_ISDIR(st.st_mode) ? 'd' : S_ISLNK(st.st_mode) ? 'l' : 'f');
    out_le(rel_len, 2), out(rel, rel_len);
    out_le(st.st_mode & 07777, 4);
    out_le((uint64_t)st.st_mtim.tv_sec, 8), out_le((uint64_t)st.st_mtim.tv_nsec, 8);
    send_attrs(full);
    if (first) {
      size_t f = strlen(first);
      out_le(f, 2), out(first, f);
    } else if (S_ISLNK(st.st_mode)) {
      char target[PATH_LEN];
      ssize_t t = readlink(full, target, sizeof target);
      if (t < 0 || t >= (ssize_t)sizeof target) die("%s: link: %s", full, strerror(errno));
      out_le((uint64_t)t, 2), out(target, (size_t)t);
    } else if (S_ISREG(st.st_mode)) {
      send_file(full, &st);
    } else {
      walk(full, root_len, depth + 1);
    }
    full[len] = 0;
  }
  closedir(d);
}

// ---- recv ----

struct dir { char* path; mode_t mode; struct timespec t; };
static struct dir* dirs;
static size_t ndirs, capdirs;

static void safe_path(const char* p) {
  if (!*p || *p == '/') die("a bad path in the stream: \"%s\"", p);
  for (const char* s = p; *s;) {
    const char* e = strchr(s, '/');
    size_t n = e ? (size_t)(e - s) : strlen(s);
    if (n == 0 || (n == 1 && s[0] == '.') || (n == 2 && s[0] == '.' && s[1] == '.'))
      die("a bad path in the stream: \"%s\"", p);
    s += n + (e ? 1 : 0);
  }
}

static char* in_string(size_t n) {
  char* s = malloc(n + 1);
  if (!s) die("out of memory");
  in(s, n);
  s[n] = 0;
  if (memchr(s, 0, n)) die("a bad name in the stream");
  return s;
}

static void recv(const char* dir, const char* old_pkg, const char* new_pkg) {
  if (mkdir(dir, 0700) && errno != EEXIST) die("%s: %s", dir, strerror(errno));
  int root = open(dir, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  if (root < 0) die("%s: %s", dir, strerror(errno));
  static unsigned char buf[CHUNK];
  uint64_t got_entries = 0, got_bytes = 0, reported = 0;
  for (;;) {
    int type = (int)in_le(1);
    if (type == 'e') {
      uint64_t want_entries = in_le(8), want_bytes = in_le(8);
      if (want_entries != got_entries || want_bytes != got_bytes)
        die("the stream is short: %" PRIu64 " of %" PRIu64 " entries", got_entries, want_entries);
      break;
    }
    if (type != 'd' && type != 'f' && type != 'l' && type != 'h') die("a bad entry in the stream");
    char* path = in_string((size_t)in_le(2));
    safe_path(path);
    mode_t mode = (mode_t)in_le(4) & 07777;
    struct timespec t[2];
    t[1].tv_sec = (time_t)in_le(8), t[1].tv_nsec = (long)in_le(8);
    t[0] = t[1];
    // Attributes go on once the file is there; they are kept until then.
    uint16_t nattr = (uint16_t)in_le(2);
    char** names = calloc(nattr ? nattr : 1, sizeof *names);
    char** values = calloc(nattr ? nattr : 1, sizeof *values);
    size_t* lens = calloc(nattr ? nattr : 1, sizeof *lens);
    if (!names || !values || !lens) die("out of memory");
    for (int i = 0; i < nattr; i++) {
      names[i] = in_string((size_t)in_le(2));
      lens[i] = (size_t)in_le(4);
      values[i] = malloc(lens[i] ? lens[i] : 1);
      if (!values[i]) die("out of memory");
      in(values[i], lens[i]);
    }
    got_entries++;
    if (type == 'd') {
      if (mkdirat(root, path, 0700) && errno != EEXIST) die("%s: %s", path, strerror(errno));
      if (ndirs == capdirs) {
        capdirs = capdirs ? capdirs * 2 : 1024;
        dirs = realloc(dirs, capdirs * sizeof *dirs);
        if (!dirs) die("out of memory");
      }
      dirs[ndirs].path = strdup(path), dirs[ndirs].mode = mode, dirs[ndirs].t = t[1];
      if (!dirs[ndirs++].path) die("out of memory");
    } else if (type == 'l') {
      char* target = in_string((size_t)in_le(2));
      char fixed[PATH_LEN];
      const char* use = target;
      if (old_pkg && !strncmp(target, "/data/", 6)) {
        char needle[300];
        snprintf(needle, sizeof needle, "/%s/", old_pkg);
        char* at = strstr(target, needle);
        if (at && strlen(target) - strlen(needle) + strlen(new_pkg) + 2 < sizeof fixed) {
          snprintf(fixed, sizeof fixed, "%.*s/%s/%s", (int)(at - target), target, new_pkg, at + strlen(needle));
          use = fixed;
        }
      }
      unlinkat(root, path, 0);
      if (symlinkat(use, root, path)) die("%s: %s", path, strerror(errno));
      free(target);
    } else if (type == 'h') {
      char* first = in_string((size_t)in_le(2));
      safe_path(first);
      unlinkat(root, path, 0);
      if (linkat(root, first, root, path, 0)) die("%s: link to %s: %s", path, first, strerror(errno));
      free(first);
    } else {
      int fd = openat(root, path, O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW | O_CLOEXEC, 0600);
      if (fd < 0) die("%s: %s", path, strerror(errno));
      uint64_t size = in_le(8);
      for (;;) {
        uint64_t off = in_le(8);
        if (off == UINT64_MAX) break;
        uint64_t len = in_le(8);
        if (off > size || len > size - off) die("%s: a bad run in the stream", path);
        while (len) {
          size_t k = len < CHUNK ? (size_t)len : CHUNK;
          in(buf, k);
          for (size_t w = 0; w < k;) {
            ssize_t n = pwrite(fd, buf + w, k - w, (off_t)(off + w));
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) die("%s: %s", path, strerror(errno));
            w += (size_t)n;
          }
          off += k, len -= k, got_bytes += k;
          if (got_bytes - reported >= PROGRESS) {
            reported = got_bytes;
            printf("p %" PRIu64 "\n", got_bytes);
            fflush(stdout);
          }
        }
      }
      if (ftruncate(fd, (off_t)size)) die("%s: %s", path, strerror(errno));
      if (fchmod(fd, mode)) die("%s: %s", path, strerror(errno));
      close(fd);
    }
    // Linux keeps no user.* attribute on a symlink: what iOS knew of one is lost with it, as
    // it is in the app that sent it (the guest does not keep any there either).
    if (type != 'l')
      for (int i = 0; i < nattr; i++) {
        char full[PATH_LEN];
        snprintf(full, sizeof full, "%s/%s", dir, path);
        if (lsetxattr(full, names[i], values[i], lens[i], 0))
          die("%s: attribute %s: %s", path, names[i], strerror(errno));
      }
    if (type != 'd') {
      if (type != 'h' && utimensat(root, path, t, AT_SYMLINK_NOFOLLOW))
        die("%s: time: %s", path, strerror(errno));
    }
    for (int i = 0; i < nattr; i++) free(names[i]), free(values[i]);
    free(names), free(values), free(lens), free(path);
  }
  // Deepest first, as they came after their parents.
  while (ndirs--) {
    struct dir* d = &dirs[ndirs];
    struct timespec t[2] = {d->t, d->t};
    if (fchmodat(root, d->path, d->mode, 0)) die("%s: %s", d->path, strerror(errno));
    if (utimensat(root, d->path, t, 0)) die("%s: time: %s", d->path, strerror(errno));
  }
  printf("done %" PRIu64 " %" PRIu64 "\n", got_entries, got_bytes);
  fflush(stdout);
}

int main(int argc, char** argv) {
  if (argc >= 3 && !strcmp(argv[1], "size")) {
    char full[PATH_LEN];
    snprintf(full, sizeof full, "%s", argv[2]);
    sizing = 1;
    walk(full, strlen(full), 1);
    printf("%" PRIu64 " %" PRIu64 "\n", disk_bytes, entries);
    return 0;
  }
  if (argc >= 3 && !strcmp(argv[1], "send")) {
    char full[PATH_LEN];
    snprintf(full, sizeof full, "%s", argv[2]);
    walk(full, strlen(full), 1);
    out_u8('e'), out_le(entries, 8), out_le(data_bytes, 8);
    oflush();
    return 0;
  }
  if (argc == 3 && !strcmp(argv[1], "recv")) { recv(argv[2], NULL, NULL); return 0; }
  if (argc == 5 && !strcmp(argv[1], "recv")) { recv(argv[2], argv[3], argv[4]); return 0; }
  fprintf(stderr, "usage: ios-copy size DIR | send DIR | recv DIR [OLD_PACKAGE NEW_PACKAGE]\n");
  return 2;
}
