// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <cstring>

namespace idroid::threads {

// libpthread-514.100.2, kern/kern_internal.h, _pthread_registration_data.
// iOS 16 packs the 64-bit hint directly after mach_thread_self_offset.
// Using the newer aligned offsets would overwrite joinable_offset_bits.
inline void registration_reply(uint8_t* data, bool packed, uint64_t main_qos,
                               uint64_t stack_hint, uint32_t policy) {
  const unsigned hint_offset = packed ? 36 : 40;
  memcpy(data + 16, &main_qos, sizeof main_qos);
  memcpy(data + hint_offset, &stack_hint, sizeof stack_hint);
  memcpy(data + hint_offset + sizeof stack_hint, &policy, sizeof policy);
}

}  // namespace idroid::threads
