<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# Apps only (app mode)

**Settings → Apps and files → Apps only** (iPhone and iPad). iOS runs in the background with no
Home Screen in sight, and each app installed in it opens alone from Android's launcher.

## What the person sees

- Hydra 18's icon opens **iOS apps** (`IosAppsActivity`): the installed apps, **Install IPA**,
  **Start iOS** and the settings. A tap opens an app; a long press adds it to Android's home
  screen or uninstalls it. An app installed since the list was first read is offered for the
  home screen once (Android lets only an app in the foreground ask the launcher).
- Every app is also a dynamic shortcut (the menu of Hydra 18's icon and the launcher's search), as
  many as the launcher allows. A pinned app that is uninstalled in iOS is disabled, not left
  to open nothing.
- Opening an app covers the window with its icon and name (`AppCover`) until iOS has it in front;
  the recent apps show its name and icon. Android's back, and the right edge's swipe that
  otherwise is iOS's Home, leave the app. iOS's own back swipe from the left edge stays iOS's.

## How it works

- `AppMode` keeps the list and the icons under `files/ios-apps/<device>/`, read from the guest
  daemon's `apps.list` while iOS runs, so the launcher's entries and the list work while iOS is
  off. Icons are read from the app's bundle: Xcode writes them as Apple's CgBI PNG (raw deflate,
  premultiplied BGRA), which `AppMode.decodeIosPng` turns into an ordinary bitmap.
- `AppSession` is one visit of the window: it waits for `HomeReady` and the daemon's socket,
  calls `apps.launch`, waits for `apps.foreground` to name the app, then polls `apps.foreground`
  every 600 ms. SpringBoard in front (the app ended, or a swipe up from the bottom edge) covers
  the window and moves its task back.
- Leaving the window (`MainActivity.onStop`) sends iOS's Home behind it. iOS then suspends the
  app as an iPhone does, and the Home Screen under the gone window draws nothing. iOS's Low Power
  Mode goes on while no app is shown (unless it was on already), and off when one is.
- Turning the mode on applies the daemon's `trimmed` service profile (`GuestServiceProfile.swift`:
  Siri, Find My, Wallet, iCloud sync, telemetry and more; about −29% memory and −26% idle CPU as
  measured there). It takes effect at the next boot of iOS; turning the mode off applies `none`,
  which turns back on only what the profile turned off. While iOS is off the change waits for the
  next Home Screen.

## What it does not do

- SpringBoard is not removed. On iOS it is the process that shows apps (FrontBoard's server),
  not only the Home Screen: nothing is on the screen without it. It runs, unseen.
- iOS has to be running for an app to open, so the first app after a boot waits for the boot.
- A swipe up from the bottom edge still reaches iOS first: its Home Screen can show for a moment
  (up to one poll) before the cover. Launcher entries are shortcuts of Hydra 18, not apps of their
  own in the app drawer.
