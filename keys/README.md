<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# Hydra 18's signing key

`hydra18.keystore` signs every APK that `.github/workflows/apk.yml` builds, unless the repository
has an `ANDROID_KEYSTORE` secret. It is a PKCS#12 store with the passwords `android` and the
alias `debug`, the names `scripts/build-apk.sh` uses. Android installs an update over an
installed app only when both have the same signature, and uninstalling Hydra 18 deletes the iOS
inside it. One key for every build lets each build install over the last, with iOS kept.

The repository's owner chose to keep the key here because they could not set repository secrets
from where they worked. The repository is public, so **anyone can sign an APK that installs over
Hydra 18** and then reads its data. Only install Hydra 18 APKs built by this repository's Actions.

To stop publishing the key, keep its signature so updates still install:

1. Add its base64 (`base64 -w0 keys/hydra18.keystore`) as the repository secret
   `ANDROID_KEYSTORE`. The workflow uses the secret first.
2. Delete this folder. The key stays in the git history, so this hides it from people who look
   later, not from anyone who has it already.
3. The only fix for a key that was seen is a new key. Android then needs Hydra 18 uninstalled,
   so copy iOS off first.
