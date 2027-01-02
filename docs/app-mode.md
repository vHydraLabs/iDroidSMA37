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
  every 250 ms. SpringBoard in front (the app ended) covers the window and moves its task back.
- A touch that starts at the bottom edge never reaches iOS (`MainActivity.appEdgeTouch`). A
  swipe up from there leaves the app for Android, with the app still in front of iOS, as a
  swipe up leaves any Android app. On an iPhone it would go to the Home Screen. iOS keeps only
  its home indicator at that edge, so no tap is lost.
- When you leave the window (`MainActivity.onStop`), the app stays in front of iOS, and
  `GuestRest` stops iOS entirely `GRACE_MS` (10 s) later:
  - Every ikernel process gets SIGSTOP, so iOS uses no processor time while no app is shown.
    ikernel keeps a process stopped by the host correct (`kernel/shm.cpp`, `continue_owner`).
  - The next visit continues them with SIGCONT. The app that was left is still in front, so it
    shows with no launch at all.
  - A visit holds iOS awake. A daemon call (`DaemonClient.beforeCall`) or a byte into one of iOS's
    FIFOs (`Installer.signal`) wakes it for a while: 2 minutes for an IPA.
  - The list of apps doesn't wake it, and shows what it had.
  - After each boot of iOS, before it first rests, the apps used last (`AppMode.PREWARM`, two
    with the one in front) are opened unseen (`AppMode.prewarm`), the one in front last. Each is
    then in iOS's memory, suspended, and the next visit to it resumes it instead of opening it
    from nothing. A visit stops this at once. It happens only with 3 GiB or more free
    (`PREWARM_FREE_BYTES`). With less, a loaded app only pushes others out. On a 6 GB phone iOS
    left about 1 GiB free, with 3.7 GiB swapped. iOS shed its suspended apps there (jetsam,
    "shed suspended app"), and YouTube and Stumble Guys started from nothing each time.
  - Opening an app waits less: the launch is tried every 400 ms, the front is asked for every
    40 ms, and the window shows 100 ms after.
  - An app that leaves the front within 15 s of showing is reported on the window (it closed as
    it opened), instead of the window closing with no word.
- Light mode (`AppMode.light`) is on with the mode unless turned off. It makes iOS:
  - draw at 2x instead of 3x (`Device.phoneDisplay`), about 44% fewer pixels;
  - have no transparency (`Locales.reduceTransparency`);
  - run at 60 Hz at most (`Gpu.RefreshMode.current`);
  - use Reduce Motion (the daemon's `accessibility.set`), so an app opens with a short fade.
    Reduce Motion is turned off again only if the mode turned it on.

  - turn off more launchd jobs than the trimmed profile (`AppMode.STRONG`, sent as the
    profile's `disable`). These are daemons that ran and were shed for memory on a 6 GB phone,
    none of them in fwprep's `launchdReenabledLabels`.

  The first three take effect at the next boot of iOS.
- The profile is applied again once at each boot of iOS (idempotent), off the opening's path.
  fwprep turns `launchdReenabledLabels` on again at each boot, so a profile label among them
  does not stay off. The result is a `profile` line of the measurements (see Validation).
- Turning the mode on applies the daemon's `trimmed` service profile (`GuestServiceProfile.swift`:
  Siri, Find My, Wallet, iCloud sync, telemetry and more; about −29% memory and −26% idle CPU as
  measured there). It takes effect at the next boot of iOS; turning the mode off applies `none`,
  which turns back on only what the profile turned off. While iOS is off the change waits for the
  next Home Screen.

## What it does not do

- SpringBoard is not removed. On iOS it is the process that shows apps (FrontBoard's server),
  not only the Home Screen: nothing is on the screen without it. It runs, unseen.
- iOS has to be running for an app to open, so the first app after a boot waits for the boot.
- Launcher entries are shortcuts of Hydra 18, not apps of their own in the app drawer.

## Validation

A change to apps-only mode is measured on a phone before it stays:

- `AppModeMetrics` writes one JSON object per line to `files/app-mode-metrics.jsonl` (kept with
  `.1`, 256 KiB each). The logs take it along. Nothing of it shows on the screen.
- `scripts/app-mode-metrics.py BASELINE.zip CANDIDATE.zip` summarizes both. It exits with 1
  when the candidate meets a rollback condition.

| Metric | From | Rollback when |
| --- | --- | --- |
| M1 iOS's footprint: Pss + SwapPss of its processes, at the first rest of each boot | `rest.fp` | over 5% above the baseline |
| M2 iOS's processes at that rest | `rest.fp.procs` | (reported) |
| M3 warm opening: visit start to the app reported in front, P50/P90 | `open` with `cold` false | P90 over 5% above the baseline |
| M4 share of openings that started the app from nothing | `open.cold` (its process changed in the boot) | (reported) |
| M5 processor time while hidden: in the grace period, and while stopped | `rest.grace_cpu_ms`, `top_cpu`; `wake.stopped_cpu_ms` | a process over 5 s of processor time in one grace period of 10 s |
| M6 crash reports | `rest.fp.crashes` | more than the baseline |

- A footprint walks every process's mappings, so it is taken only when iOS stops: at the first
  rest of a boot and then at most every 10 minutes. It is never taken on an opening's path.
- `wake.ms` is what continuing iOS costs an opening, its `/proc` scan included.
- `stopped_cpu_ms` also counts the moments between the measurement and the SIGSTOP, and between
  the SIGCONT and the measurement, so about 0 means iOS stayed stopped.

