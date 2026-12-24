# Running iOS 18: what it would take

**Hydra 18 does not run iOS 18.** The "18" is part of the app's name. The phone profile
downloads and boots iOS 27.2.1 (24B156) for iPhone14,7, as iDroid does.

The app does not draw a lock screen, Home Screen, Control Center or notifications of its
own: those are the firmware's SpringBoard. Their look and behaviour can only become iOS 18's
by booting an iOS 18 firmware. Nothing here imitates them.

## Why changing the version is not enough

Found by reading the code. What has been tried with an iOS 18 firmware is under Measured.

| Tied to iOS / Darwin 27 | Where |
| --- | --- |
| IPSW address, size, member names and member sizes | `app/src/dev/idroid/panel/Device.java`, `tools/fwprep/install.go`, `docker/fetch-firmware.py`. A local IPSW of any other size or layout is refused (`tools/fwprep/localipsw.go`). |
| Shared cache patches, by instruction address and checksum | `codePatches` in `tools/fwprep/cache.go`. On another cache the checksums do not match and preparation is expected to stop. Each patch has to be found again, or shown to be unneeded. |
| Guest identity and kernel version | `kernel/identity.h`, `kernel/bsd_sysctl.cpp`, `tools/fwprep/registry.go` |
| Record layouts observed on 27.2.1 | among others `kernel/iokit.cpp`, `kernel/gpu.cpp`, `kernel/vm.cpp`, `kernel/wifi.cpp` |
| Features enabled only for build 24B156 | `kernel/bluetooth.cpp`; comments in `tools/fwprep/cache.go` and the app name more |
| Generated tables | `kernel/gen/` (system call and MIG names; `island_phones.inc` for 27.2.1) |
| Components built for iOS 27.0 and later | `-miphoneos-version-min=27.0` in `scripts/build-*.sh`; `IOS_MIN` in `scripts/build-gpu.sh` |
| Metal bundle and GPU patches against this system's Metal interfaces | `gpu/` |

## Measured

With iOS 18.6.2 (22G100) for iPhone14,7, on an x86_64 computer. Nothing was booted.

| Step | Result |
| --- | --- |
| Open the IPSW's images with `fwprep ls` and `fwprep extract` | Works. The OS cryptex is `043-19195-102.dmg.aea`, the System volume `043-19442-102.dmg.aea`, the App cryptex `043-18958-102.dmg`. |
| `fwprep registry` on its device tree | Writes a registry. Whether `ikernel` and iOS 18 accept it is not known. |
| Code patches against its shared cache | Of 44, none fits: 43 find other code at their address, and 1 records nothing to compare with. |

The patch count comes from this, run on a copy of the cache (it is rewritten in place):

```bash
build/host/fwprep cache -check DIR
```

Where each patch may be now, comparing with 27.2.1 (on which the check finds 43 that fit and
the same unverified one):

```bash
python3 tools/port_patches.py OLD_CHECK_LOG OLD_CACHE_DIR NEW_CACHE_DIR
```

It looks in the function of the same name, or in the whole library, by the surrounding
instructions with their offsets masked. Comparing 27.2.1 with itself it finds all 44. For
iOS 18.6.2:

| Result | Patches | Meaning |
| --- | --- | --- |
| likely | 12 | One place looks the same. Still to be read and rewritten: targets and checksums differ. |
| ambiguous | 1 | More than one place looks the same. |
| changed | 24 | The function is there, its code is different. |
| not found | 7 | Neither the name nor similar code was found. |

A patch of this kind may also turn out to be unneeded on iOS 18, or iOS 18 may need one that
27 does not. Only booting it tells.

## An order to try it in

It needs a supported arm64 device, an iOS 18 IPSW obtained from Apple by the person who uses
it, and a Mac with Xcode. No firmware or anything taken out of it goes into this repository
([CONTRIBUTING.md](../CONTRIBUTING.md)).

1. Add a separate, clearly experimental firmware profile. Keep 27.2.1 working.
2. Unpack it and prepare the shared cache; rework the patches that do not fit.
3. Boot with `ikernel --log missing` and implement what `launchd` and the daemons ask for,
   until SpringBoard draws.
4. Build the guest components for iOS 18, then the Metal bundle.
5. Run `scripts/test-guest.sh` and `scripts/test-abi.sh` before calling any of it supported.

This is a porting project of unknown size, and it may hit something that cannot be done.
