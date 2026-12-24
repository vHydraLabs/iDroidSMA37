<p align="center">
  <img src="assets/hydra18-logo.svg" alt="Hydra 18" width="96" height="96">
</p>

<h1 align="center">Hydra 18</h1>

<p align="center">
  A fork of <a href="https://github.com/tiann/iDroid">iDroid</a>: unmodified iOS running on arm64 Android, inside an ordinary app.<br>
  No flashing. No root. No CPU emulation.
</p>

---

Hydra 18 runs an unmodified iOS system on Android natively on your phone's arm64 CPU, inside
an ordinary app. A small program, `ikernel`, stands in for Apple's XNU kernel. All of that is
iDroid's work; this fork changes its name, picture, application ID, update source and the
look of the app's own screens.

> [!IMPORTANT]
> **The system it runs is iOS 27.2.1, not iOS 18.** The "18" is part of the app's name. The
> Home Screen, Control Center and apps are the firmware's own, so they look like iOS 27.
> [docs/ios18.md](docs/ios18.md) explains what running iOS 18 would take.

> **Work in progress.** Hydra 18 contains no Apple software: the app downloads the firmware
> from Apple's servers onto your device. It is not an Apple product.

## What differs from iDroid

| | iDroid | Hydra 18 |
| --- | --- | --- |
| Name and picture | iDroid, Android robot with an apple | Hydra 18, a three-headed hydra (original drawing, `tools/gen_logo.py`) |
| Application ID | `dev.idroid.panel` | `io.github.vhydralabs.hydra18` |
| Updates offered in the app | `tiann/iDroid` releases | this fork's releases (there are none yet) |
| Setup guide, settings, dialogs | iDroid's style | grouped lists, colours and corners in the style of iOS 18 |
| Guest system | iOS 27.2.1 | the same |

Because the application ID differs, Hydra 18 installs **beside** iDroid and does not update
it. It does not see iDroid's data: it downloads and prepares the firmware again, and apps
installed in iDroid stay there.

## What it can do

- **Ordinary app, no flashing or root.** Your Android system and data stay untouched.
  Switching away keeps iOS running in the background; force-stopping or uninstalling the app
  shuts it down cleanly.
- **Native speed.** iOS code runs directly on your phone's CPU with no instruction
  translation. After initial setup, iOS boots to the Home Screen in under a minute.
- **Hardware-accelerated graphics (up to 120 FPS).** Metal runs on your phone's GPU via
  Vulkan at up to your screen's refresh rate. Devices without a supported GPU are not
  supported; CPU rendering can be chosen there, and is slow.
- **Full-screen touch, gestures, keys, and sound.** Displays edge-to-edge around camera
  cutouts, supports iOS edge swipes (Home, Control Center) and Android volume keys, and
  plays iOS audio through your speaker.
- **Internet access.** iOS apps share your Android device's outbound network connection,
  while internal listening services stay confined to loopback.
- **Install `.ipa` apps.** Share an `.ipa` file to Hydra 18 or open it with *"Install in
  iOS"* to install unencrypted builds onto the Home Screen. (App Store downloads are
  encrypted and will not run.) The same installer accepts IPA-format `.tipa` files.
  For downloads inside iOS, install **Hydra 18 Assistant** in Android settings
  within Hydra 18, then share a file from Files to Hydra 18 and confirm in iOS.
  This does not provide TrollStore privileges.
- **Browse an Android folder in Files (experimental).** Choose *Shared Android folder*
  in Hydra 18 settings and grant read access to one folder. In the iOS assistant, tap
  *Connect or refresh Android folder*, then enable *Hydra 18* in *Files → Browse → … → Edit*.
  Update the assistant in Hydra 18 settings after upgrading the bundled provider.
  Refresh from the assistant after changes. Stopping sharing blocks new reads but
  does not erase copies already downloaded to iOS.

## How it works

Android phones and iPhones share the arm64 architecture, so only the kernel is replaced:

- **`ikernel` plays XNU.** Every system call iOS makes is intercepted via `seccomp` and
  answered by `ikernel` (BSD calls, Mach IPC, IOKit, and more).
- **Real processes.** Each iOS process runs as a Linux process inside the app's sandbox,
  sharing kernel state through shared memory.
- **Metal on your GPU.** On supported GPUs, Metal is translated to Vulkan through
  [reims-vgpu](https://github.com/steelbrain/reims-vgpu) and `metal2vulkan`, with CPU
  rendering as fallback.
- **Hardware described, not emulated.** The display, touch, volume keys, speaker, and motion
  sensors (accelerometer, gyroscope, magnetometer, with device motion and which way up the
  phone is held, so the screen turns with it), and the ambient light sensor (for True Tone)
  are exposed directly to iOS as its own devices.

For technical details, see [docs/architecture.md](docs/architecture.md) and
[gpu/README.md](gpu/README.md).

## Requirements

The in-app setup guide checks your device automatically. See
[KNOWN-ISSUES.md](KNOWN-ISSUES.md) for current device and GPU compatibility.

| Requirement | Details |
| --- | --- |
| **Processor** | arm64 with LSE atomics |
| **Kernel** | Linux 4.19+ without pointer authentication. With it, Linux 5.13+ or a kernel with PAC key control backported (e.g. Android 5.10 GKI). |
| **Memory** | 6 GB RAM for iOS, 8 GB recommended. Support for 4 GB is experimental. Enable memory expansion if available. |
| **Free storage** | 50 GB free (less when using a local IPSW file) |
| **GPU** | Android 11 or later and a supported GPU ([KNOWN-ISSUES.md](KNOWN-ISSUES.md#gpu)). Other devices are not supported: iOS starts there only once you choose CPU rendering, which is slow. |
| **Firmware** | iOS 27.2.1 for iPhone 14, downloaded from Apple's servers during setup (Apple's software, under Apple's license; complying with that license is up to you) |

## Getting started

1. Build the APK ([Building](#building)) and install it:

   ```sh
   adb install build/apk/idroid.apk
   ```

2. Follow the first-run setup guide:
   - **Check device:** checks processor, kernel, memory, storage, and GPU.
   - **Allow processes:** lifts Android's child-process ("phantom process") limit
     (Developer options on Android 13+, ADB on Android 12) and allows background running.
   - **Get firmware:** downloads the required firmware (~11 GB, resumable) from Apple's
     servers, or lets you pick a local IPSW file already on your phone.
   - **Prepare:** unpacks and prepares the firmware on the phone (about two minutes).
3. **Boot iOS.** The first boot takes a few minutes at the Apple logo, like setting up a
   newly restored iPhone. Later boots take under a minute and go straight to the Home Screen
   (there is no lock screen, and the side button does not lock).

### External keyboards

Connect a physical keyboard to Android before boot or while iOS is running. The phone
accepts up to eight keyboards independently, including standalone keypads that
Android identifies by their ten numeric keypad keys. To select a layout in iOS, open
**Settings → General → Keyboard → Hardware Keyboard**. Android forwards key presses.
iOS handles input methods and key repeat. Leaving the panel releases held keys.
Unplugging the last keyboard removes it from iOS and restores software input.
Android can reserve system shortcuts and some keyboards handle Fn internally. Lock lights
can follow iOS only when Android exposes them as individually controllable lights.

### External mice

Connect a mouse to Android before or while iOS is running. iOS receives up to eight
independent mice with relative movement, horizontal and vertical scrolling and up to
eight buttons when Android delivers the extra buttons as distinct keys. Apps can
use `GCMouse` directly. Hydra 18 does not draw a cursor or turn clicks into touches.
If a typing keyboard also advertises a mouse, its pointer appears only after actual
movement, a mouse button press or scrolling. Typing alone does not capture the pointer.

For the iPhone system pointer, enable **Settings → Accessibility → Touch → AssistiveTouch**
in iOS. **Pointer Style** controls automatic hiding. **Always Show Menu** controls the
floating menu button.

### Game controllers

Connect up to four controllers to Android before boot or while iOS is running.
Each has its own sticks, triggers, buttons, player indicator and vibration output.
Disconnecting one releases its controls without resetting the others. Games use the
system Game Controller framework. Controller-specific features depend on what Android
exposes. Player lights and independent motors require support from the controller and
Android. Nintendo player assignment stays in iOS because Android's Switch LED driver can
block input across the entire phone. Hydra 18 never opens a light session on these
controllers or drives raw brightness LEDs as player indicators. Rumble needs Android
to expose a controller vibrator. For instance, a Switch-compatible controller can
provide motion but not vibration on a kernel built without Nintendo force feedback.

A left and right Joy-Con automatically share one slot. Existing pairs stay together.
Disconnect either half to use the other separately. With several unmatched
halves, Android device order decides the pairs.

On Android 12 or later, controllers can supply their own accelerometer and gyroscope
and receive RGB light commands. DualShock 4 and DualSense touchpads need absolute
Android touchpad events. Elite paddles and M1–M4 need distinct key codes. Buttons
that firmware maps to the same codes as face buttons remain indistinguishable.
An unambiguously matched USB controller headset can play the guest's audio. Other
audio routes stay with Android. There is no controller microphone input, programmable
DualSense trigger resistance, HD audio haptics or vendor configuration editor.

For local builds, run `scripts/build-gamepad.sh` before `scripts/build-apk.sh` to include
the feedback plug-in. No USB takeover or root is needed.

### Running in Docker

On an `arm64` Linux host or an Apple Silicon Mac, build the image from this repository
(the `ghcr.io/tiann/idroid` images are iDroid's, not this fork):

```sh
docker compose up --build
```

Then open http://127.0.0.1:8080. It needs 8 GB of RAM for Docker and about 40 GB of disk.

### Troubleshooting & bug reports

Read [KNOWN-ISSUES.md](KNOWN-ISSUES.md) (iDroid's list, which applies to this fork's engine).
Right after a problem, before reopening the app, long-press the Hydra 18 icon → **Settings** →
**Feedback and diagnostics** → **Share logs**. Report problems of this fork in this fork, not
to the iDroid project.

## Building

The components that run inside iOS need a Mac with Xcode (iOS SDK). The rest needs the Android
SDK (platform 37, build-tools), NDK 29, CMake, Ninja, a JDK, Go, Python 3 and `zip`.
[docs/building.md](docs/building.md) has the details and the GPU build.

```sh
scripts/build.sh
scripts/build-camera.sh
scripts/build-airplay.sh
scripts/build-audio.sh
scripts/build-gamepad.sh
scripts/build-dns.sh
scripts/build-installer.sh
scripts/build-location.sh
scripts/build-apk.sh
```

The result is `build/apk/idroid.apk` (the file name is unchanged; the app in it is Hydra 18).
Without the GPU build, iOS draws on the CPU only where you choose it, and slowly.

## Tests

These need no device, Android SDK or firmware:

```bash
python3 tests/android/test_brand.py
```

```bash
python3 tests/android/test_translations.py
```

```bash
python3 scripts/check-translations.py
```

```bash
python3 -m unittest discover -s tests/host -p 'test_*.py'
```

The Java unit tests and the device tests are listed in
[.github/workflows/test.yml](.github/workflows/test.yml) and
[docs/development.md](docs/development.md).

## Documentation

Want to build iDroid from source, inspect how it works, or contribute?

| Document | Contents |
| --- | --- |
| [docs/building.md](docs/building.md) | Building from source, deploying from a computer, and host-side firmware setup |
| [docs/development.md](docs/development.md) | Running tests, `ikernel` options, remote panel/audio tools, and debugging |
| [docs/architecture.md](docs/architecture.md) | System internals, Android app details, host links, and repository layout |
| [gpu/README.md](gpu/README.md) | Hardware rendering, GPU build, tests, and frame-rate benchmarks |
| [docs/gpu/README.md](docs/gpu/README.md) | GPU engineering notes and driver workarounds |
| [KNOWN-ISSUES.md](KNOWN-ISSUES.md) | Known issues, device requirements, and GPU support status |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Licensing rules, DCO sign-off, and clean-room policy |

## Attribution and legal

Hydra 18 is a modified version of [iDroid](https://github.com/tiann/iDroid), by the iDroid
authors (each commit's author, in the git history). It was changed in December 2026. The iDroid
name and picture belong to that project ([TRADEMARKS.md](TRADEMARKS.md)), which did not make,
test or endorse Hydra 18.

Hydra 18 is not affiliated with or endorsed by Apple or Google.
iOS and iPhone are trademarks of Apple Inc.; Android is a trademark of Google LLC.

This repository contains no firmware and no code of Apple's. `kernel/gen/` holds names of
system calls and MIG routines taken from the tables in Apple's open-source XNU;
`gpu/bundle/compat/` declares a few calls and records as those sources give them, and names
one class of the firmware's IOGPU framework, for the link.

## License

Copyright (C) 2026 the iDroid authors (each commit's author, in the git history).

iDroid is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 3
of the License, or (at your option) any later version ([LICENSE](LICENSE)). It is
distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the
implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. Each source file
names its license on its first line (`SPDX-License-Identifier`).

As section 7(e) of the GPL allows, the license grants no rights under trademark law to the
name "iDroid" or to the project's picture: a changed version takes a name and an icon of its
own ([TRADEMARKS.md](TRADEMARKS.md)).

Other people's work in the repository and in the app stays under its own license:

- `gpu/patches/` holds changes to `reims-vgpu` and `metal2vulkan`, which are their authors'
  under the GNU GPL (version 2 or later) or LGPL (version 3 or later); the patches, and
  `gpu/bundle/compat/` that the bundle's build uses, carry those licenses
  (`GPL-2.0-or-later OR LGPL-3.0-or-later`). The app carries the two built from their
  sources at the commits `gpu/sources.lock` pins, with these patches.
- `tools/fwprep/aea/` is blacktop's, under the MIT license
  ([its LICENSE](tools/fwprep/aea/LICENSE)).

Contributions are under the license of the files they change, signed off under the
Developer Certificate of Origin: [CONTRIBUTING.md](CONTRIBUTING.md).
