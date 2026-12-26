<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# Performance work: measurements and what they cover

This note records what was measured, on what, and what each change in the optimization branch
rests on. Every number here was measured; where a number is a cloud machine's or an emulator's
rather than a phone's, it says so. No number in it is a phone's frame rate: the machine these
were taken on has no Android device, no GPU and no macOS.

## The target

The Galaxy A37 (SM-A376B) uses the **Exynos 1480**: four Cortex-A78 at 2.75 GHz and four
Cortex-A55 at 2.0 GHz, two `cpufreq` policies, and a **Samsung Xclipse 530** GPU (AMD RDNA2
architecture, Samsung's Vulkan driver). It is the Galaxy A55's chipset.

- **CPU placement.** `gpu-host` pins its frame threads to the performance cores it reads from
  `cpufreq` (`docs/gpu/soc-cpu-placement.md`). On the 1480's layout that reading gives the four
  A78s (CPUs 4–7), and with one of them out of the cpuset it still pins to the three left; the
  guest's `hw.perflevel` split is 4 P / 4 E. Both are now host tests
  (`tests/host/gpuperftest.cpp`, `tests/host/cputopotest.cpp`), so a change to the thresholds
  that would leave this chip unpinned fails there.
- **The GPU.** No Xclipse GPU is in `KNOWN-ISSUES.md`'s table, and no Xclipse device record is
  in `gpu/record/`: whether Samsung's driver on the 1480 meets metal2vulkan's floor, the small
  floor, or only `--adapt`, is not known from this tree. The driver selection is vendor-neutral
  (it tries the system driver at each floor in turn; PanVK and Turnip are offered only on a Mali
  or Adreno node), so an Xclipse phone takes Samsung's driver. The setup guide's GPU step is
  what decides it on the phone.

## GPU library: one optimization unit (`scripts/build-gpu.sh`)

`libreims_vgpu.so` carries metal2vulkan, which translates each Metal pipeline (AIR) to SPIR-V on
the CPU the first time it is created: the stall a screen shows the first time it opens. It was
built with reims-vgpu's own release profile, thin LTO over 16 codegen units. It is now built with
fat LTO and one codegen unit (`GPU_LTO`, `GPU_CGU` override both).

`gpu/perf/translate.sh` measures it: every metallib committed in the two working copies (73,
113 compute pipelines a round), parsed and compiled for the RDNA2 profile, five rounds a run,
the two builds run in turn (A B B A, four times).

| Machine | Thin LTO, 16 units | Fat LTO, 1 unit | Change |
| --- | --- | --- | --- |
| x86-64 cloud VM, 4 vCPUs (median of 8 runs' medians) | 177.4 ms | 158.0 ms | −10.9 % |
| x86-64 cloud VM (fastest round of all runs) | 169.8 ms | 153.3 ms | −9.7 % |
| arm64 under qemu-user (fastest round of 4 runs) | 1804 ms | 1626 ms | −9.9 % |

Every fat-LTO run was faster than every thin-LTO run on the x86 machine. The qemu row is an
emulator's: its times follow the arm64 instruction stream, not a Cortex-A78's pipeline, and say
only that the gain is not an x86 artifact.

The library for Android arm64 (NDK 29, `aarch64-linux-android`):

| | Thin LTO, 16 units | Fat LTO, 1 unit |
| --- | --- | --- |
| `libreims_vgpu.so` stripped (what the APK packs) | 23,096,600 B | 19,667,360 B (−14.8 %) |
| unstripped | 180,941,736 B | 146,621,576 B |
| exported dynamic symbols | 47 | 47, the same names |
| build on 4 vCPUs (`build-gpu.sh lib`, warm dependencies) | 4 min 10 s | 8 min 20 s |

A smaller library is fewer pages for the GPU host to map and fault in at start. The longer
build is paid only where CI's `gpu-dist` cache misses. `gpu-host` links against it unchanged.

The profile was flat: no function of the translator above 4 % of its time, the allocator about a
tenth (on Android the library links jemalloc already). No source change to the translator is
justified by it.

## Considered and not changed

- **LTO for ikernel.** `kernel/avc.cpp` is compiled with `-ffixed-x18` because guest callbacks run
  host code with the guest's x18. Cross-unit inlining could carry code across that line, which
  no test here would catch: left as it is.
- **`-O3` or `-mcpu` for ikernel or gpu-host.** No way to measure either here, and a `-mcpu`
  above ARMv8.0 would refuse phones the floor accepts. Not done blind.
- **The trap path** (`kernel/trap.cpp`) already reads the clock every 16th trap only, and its log
  checks are one mask test; the CPU scaler (`kernel/scaler.cpp`) already has specialized loops
  and a worker pool. Nothing found there worth a change that could not be measured.

## Measuring on the phone

What this tree's tools measure on a device, before and after an APK:

```sh
gpu/perf/boot-wait.sh        # boot with the frame log, wait for the Home Screen
gpu/perf/drag.sh             # frame gaps while dragging the Home Screen (SurfaceFlinger)
gpu/perf/app-drag.sh home    # the GPU host's deliveries to the app
gpu/perf/cpu.sh              # CPU by thread
```

A first-open stall is where the translation change shows: open an app never opened before
(its pipeline cache empty) and compare the first frames' gaps.

## Reproducing

```sh
scripts/gpu-sources.sh reims-vgpu metal2vulkan
gpu/perf/translate.sh                 # both profiles, interleaved (about 15 minutes on 4 vCPUs)
scripts/build-gpu.sh lib              # the shipped profile; GPU_LTO=thin GPU_CGU=16 for the old one
scripts/test-host.sh build            # host tests; run build/host/* on a device (or qemu-aarch64)
```

The APK with hardware rendering needs a Mac for its iOS parts (the Metal bundle, the guest
daemons). In a fork, `.github/workflows/apk.yml` builds them on GitHub's hosted Intel Mac
(`macos-15-intel`) with the newest Xcode the image has when the pinned 27.2 is not there, and a
manual run (Actions → APK → Run workflow, on this branch) builds the APK as its artifact. A
manual run publishes nothing: only `main` and `v*` tags release.

## Changelog

- `scripts/build-gpu.sh`: `libreims_vgpu.so` built with fat LTO and one codegen unit (pipeline
  translation about 10 % faster, the stripped library 15 % smaller, the same exports).
- `gpu/perf/translate.sh`, `gpu/perf/translate/translate_bench.rs`: the translation benchmark.
- `tests/host/gpuperftest.cpp`, `tests/host/cputopotest.cpp`: the Exynos 1480's placement.
- `.github/workflows/apk.yml`: a fork's `ios` job on a hosted Mac.
