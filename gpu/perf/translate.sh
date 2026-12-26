#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later

# translate.sh [ROUNDS] [PROFILE.json]: times metal2vulkan's Metal-to-SPIR-V translation (what a
# pipeline's first creation costs the GPU host's CPU) on this machine, under two release
# profiles: reims-vgpu's own (thin LTO, 16 codegen units) and the one scripts/build-gpu.sh ships
# (fat LTO, one codegen unit). The input is every metallib committed in the reims-vgpu and
# metal2vulkan working copies (scripts/gpu-sources.sh); each round parses them all and compiles
# each of their functions as a compute pipeline for PROFILE (default: an RDNA2 driver's, the
# architecture of Samsung's Xclipse GPUs). The two builds run in turn (A B B A ...), so neither
# always follows the other on a machine whose speed drifts; each line is one run's best and
# median round. The numbers are this machine's, not a phone's: what carries over is the ratio.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/../env.sh"
ROUNDS=${1:-5}
PROFILE=${2:-$M2V/crates/metal2vulkan-validation/profiles/amd-rdna2-apu-radv.json}
OUT=${TRANSLATE_OUT:-$REPO/build/translate-bench}
[ -d "$M2V" ] || { echo "translate.sh: no $M2V (scripts/gpu-sources.sh)" >&2; exit 1; }
mkdir -p "$OUT/libs"
find "$RVG" "$M2V" -path '*/target' -prune -o -name '*.metallib' -print | while read -r f; do
    cp "$f" "$OUT/libs/"
done
echo "translate.sh: $(ls "$OUT/libs" | wc -l) metallibs, profile $(basename "$PROFILE")"
# The example is built inside the working copy (git-ignored), with its toolchain and lock.
cp "$HERE/translate/translate_bench.rs" "$M2V/crates/metal2vulkan/examples/"
build() {
    (cd "$M2V" && CARGO_PROFILE_RELEASE_LTO=$2 CARGO_PROFILE_RELEASE_CODEGEN_UNITS=$3 \
        CARGO_PROFILE_RELEASE_OVERFLOW_CHECKS=false CARGO_TARGET_DIR="$OUT/$1" \
        cargo build -q --release --example translate_bench -p metal2vulkan)
}
build thin thin 16
build fat fat 1
for _ in 1 2 3 4; do
    for v in thin fat fat thin; do
        echo "$v $("$OUT/$v/release/examples/translate_bench" "$OUT/libs" "$PROFILE" "$ROUNDS" 2>/dev/null)"
    done
done | sort
