<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# Hydra 18: this fork as its own app

Hydra 18 is iDroid changed, so it has its own name, picture and package, as TRADEMARKS.md asks:

- **Package** `io.github.vhydralabs.hydra18` (`app/build.gradle.kts`). The Java package is still
  `dev.idroid.panel`. The providers' authorities follow the package (`${applicationId}.*` in the
  manifest, and the same strings in `AirDropProvider`, `IosFiles`, `LogProvider` and
  `PrivilegeBinderProvider`), so Android installs it beside the project's iDroid with no clash.
- **Name and picture**: "Hydra 18" in every language, and a three-headed hydra drawn by
  `tools/gen_logo.py` (the launcher icon, `assets/hydra18-logo.svg`) and by `BootAnimation`.
  The assistant that iOS gets (`guest/share`) has the same name and picture.
- **Updates** come from this repository's releases (`UpdateSite.REPO`), as `Hydra18-*.apk`.

## The iOS already installed in iDroid

An app can't update another app that was signed with a different key, and uninstalling iDroid
deletes its data, including iOS. So Hydra 18 copies iOS instead. When iDroid is installed and
Hydra 18 has no iOS yet, the setup guide's download page offers **Use the iOS from iDroid**
(`ImportActivity`, `ImportOfficial`).

Android gives no app another app's data. iDroid is debuggable, though, so the shell user reaches
its data with `run-as`. On the phone alone, with no computer, the shell user is
[Shizuku](https://shizuku.rikka.app/), started with wireless debugging. Root works too.

The copy, step by step:

1. `am force-stop dev.idroid.panel`. This stops iDroid and its iOS, whose processes belong to
   iDroid, so nothing changes while the copy runs.
2. `run-as dev.idroid.panel libhydraioscopy.so size files` gives the room the copy needs. The copy
   starts only if that room plus 1 GiB is free.
3. `run-as dev.idroid.panel libhydraioscopy.so send files` sends the data, and
   `libhydraioscopy.so recv files/.hydra-import` runs as Hydra 18 to write it. The program is
   `tools/ios-copy.c`. tar would not do, because the guest keeps what iOS knows of a file
   (owner, flags, links) in `user.*` extended attributes. The copier keeps those, and also keeps
   hard links, holes, modes and times. A symlink into `/data/.../dev.idroid.panel/` is pointed
   at Hydra 18's folder instead.
4. What came over replaces whatever Hydra 18 had made in its `files/`, which is nothing of value
   with no iOS installed.

These are not copied:

- the `firmware` folders, which hold what was downloaded from Apple to install;
- sockets, which the guest makes again at each boot;
- iDroid's settings.

iDroid keeps its own copy of iOS, so the copy needs as much room again. When the copy is done,
the screen offers to uninstall iDroid, which gives that room back.

This was not run on a device when it was written. `tests/host/test_ios_copy.py` checks the
copier on Linux.

## Building it on GitHub, with the GPU

`.github/workflows/apk.yml` builds the fork as it builds iDroid:

- iOS's parts with Xcode 27.2 on the `xcode-27` runner;
- on Linux: ikernel, the GPU host and its library (reims-vgpu), and the Vulkan drivers
  (Turnip, PanVK);
- then the APK.

A push to `main` or `app-mode` builds it, and so does **Run workflow** on the Actions tab. A fork
has no tags, so the workflow fetches the project's tags, and the version counts from its last
release.

The APK of each run is kept as an artifact of that run. To have the same key sign every build, so
that each one installs over the last, and to have each build of `main` or `app-mode` published as
the `beta` pre-release (`Hydra18-beta.apk`), add a keystore as the repository secret
`ANDROID_KEYSTORE`, in base64. Its passwords must be `android` and its alias `debug`, as
`scripts/build-apk.sh` makes one:

    keytool -genkeypair -keystore hydra.keystore -storepass android -keypass android -alias debug \
      -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Hydra 18"
    base64 -w0 hydra.keystore    # the secret's value

Keep the keystore file somewhere safe: a build signed with another key doesn't install over this
one. Never commit it.
