// SPDX-License-Identifier: GPL-3.0-or-later

// Which device the firmware in the root is for: what sysctl and the framebuffer report.
// fwprep writes it beside the IOKit registry (/System/Library/Caches/idroid/identity, lines
// of key=value) from the device tree and the root's SystemVersion.plist; a root without
// the file uses the phone defaults. The loader checks the cache separately before boot.
#pragma once
#include <cstdint>
#include <cstring>

namespace idroid::identity {

struct Identity {
  char machine[32] = "iPhone14,7";      // hw.machine, hw.product
  char board[32] = "D27AP";             // hw.model, hw.target
  char target_type[32] = "D27";         // hw.targettype
  char hostname[32] = "iPhone";
  char os_build[32] = "20F66";          // kern.osversion
  char os_version[32] = "16.5";         // kern.osproductversion
  char kern_version[192] = {};          // optional override from the root
  uint32_t panel_width = 1170, panel_height = 2532, panel_ppi = 460;

  bool is_phone() const { return !strncmp(machine, "iPhone", 6); }
  const char* os_release() const { return is_phone() ? "22.5.0" : "27.2.0"; }
  const char* kernel_version() const {
    if (*kern_version) return kern_version;
    // The 20F66 phone uses Darwin 22. Other device profiles keep Darwin 27.
    return is_phone()
        ? "Darwin Kernel Version 22.5.0: Mon Apr 24 21:09:37 PDT 2023; root:xnu-8796.122.4~1/RELEASE_ARM64_T8110"
        : "Darwin Kernel Version 27.2.0: Tue Oct 13 21:26:30 PDT 2026; root:xnu-13432.42.3~28/RELEASE_ARM64_T8110";
  }
};

// Optional phone display for this boot. The dimensions are backing pixels.
bool configure_display(const char* spec);
unsigned display_scale();

// Read once a process, from the root set at start.
const Identity& get();
// Whether the root is a phone's (the firmware iDroid was made for), a watch's, or a Mac's.
bool phone();
bool watch();
bool mac();
// Whether the root's system is iOS, a phone's or an iPad's (iPadOS): what the two have in
// common and a watch's has not (launchd's personas).
bool ios();

}  // namespace idroid::identity
