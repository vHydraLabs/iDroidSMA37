// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;

/**
 * One visit of app mode's window (AppMode): waits until iOS is up, brings the app to the front,
 * tells when iOS shows it, and then watches what iOS has in front, so that the Home Screen is
 * never what the window shows: when the app goes and SpringBoard comes back (the app ended, or a
 * swipe up from the bottom), the host covers the window and leaves.
 *
 * A thread of its own: every question is a call to the daemon's socket. The host hears on the
 * main thread, and nothing after stop().
 */
final class AppSession {
    interface Host {
        /** iOS shows the app, or the system is up for a visit with no app (bundleId null). */
        void shown(String bundleId);
        /** iOS went to its Home Screen: the window should go. */
        void wentHome();
        /** The app could not be opened (why: for the person). */
        void failed(String why);
        /** What the wait is at now (a string resource), shown on the cover with its seconds. */
        default void phase(int what) { }
    }

    private static final String TAG = "iDroid";
    /** How long a boot may take to reach the Home Screen: a first boot takes minutes. */
    private static final long BOOT_WAIT_MS = 10 * 60_000L;
    private static final long READY_POLL_MS = 150;
    private static final int LAUNCH_TRIES = 15;
    private static final long LAUNCH_RETRY_MS = 400;
    /** Until iOS says the app is in front; after that it is taken as shown all the same. */
    private static final long SHOW_WAIT_MS = 8_000;
    private static final long SHOW_POLL_MS = 40;
    /** Past the opening's fade (Reduce Motion, AppMode.light), which starts from the Home Screen. */
    private static final long SETTLE_MS = 100;
    private static final long WATCH_POLL_MS = 250;
    /** An app gone from the front this soon after it showed did not really open: it is said so. */
    private static final long QUIT_EARLY_MS = 15_000;

    private final Context app;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;
    private volatile int generation;

    AppSession(Context c, Host host) {
        this.app = c.getApplicationContext();
        this.host = host;
    }

    /** Opens the app (or, with null, only waits for iOS to be up). Replaces a visit under way. */
    synchronized void open(String bundleId) {
        stop();
        final int mine = ++generation;
        worker = new Thread(() -> run(mine, bundleId), "app session");
        worker.start();
    }

    synchronized void stop() {
        generation++;
        if (worker != null) worker.interrupt();
        worker = null;
    }

    private boolean live(int mine) {
        return generation == mine && !Thread.currentThread().isInterrupted();
    }

    private void tell(int mine, Runnable r) {
        main.post(() -> { if (generation == mine) r.run(); });
    }

    private void run(int mine, String bundleId) {
        try {
            long t0 = SystemClock.uptimeMillis();
            tell(mine, () -> host.phase(R.string.app_mode_phase_wake));
            boolean wasPaused = GuestRest.frozen();
            GuestRest.use(GuestRest.GRACE_MS);  // iOS stopped while no app was shown: on again
            long tWake = SystemClock.uptimeMillis();
            long until = tWake + BOOT_WAIT_MS;
            if (!AppMode.guestReady(app)) tell(mine, () -> host.phase(R.string.app_mode_phase_boot));
            while (!AppMode.guestReady(app)) {
                if (SystemClock.uptimeMillis() > until) {
                    tell(mine, () -> host.failed(app.getString(R.string.app_mode_boot_slow)));
                    return;
                }
                Thread.sleep(READY_POLL_MS);
                if (!live(mine)) return;
            }
            long tReady = SystemClock.uptimeMillis();
            // Not in the opening's way: the profile's launchd overrides take seconds, and count at
            // the next boot.
            new Thread(() -> AppMode.applyTrimIfPending(app), "app mode profile").start();
            if (bundleId == null) {
                tell(mine, () -> host.shown(null));
                AppMode.refresh(app);
                return;
            }
            long tLaunch = tReady, tFront = tReady;
            boolean inFront = bundleId.equals(AppMode.foreground(app));
            if (!inFront) {
                tell(mine, () -> host.phase(R.string.app_mode_phase_launch));
                IOException last = null;
                for (int i = 0; i < LAUNCH_TRIES && live(mine); i++) {
                    try {
                        AppMode.launch(app, bundleId);
                        last = null;
                        break;
                    } catch (IOException e) {  // a Home Screen still settling after its boot
                        last = e;
                        Thread.sleep(LAUNCH_RETRY_MS);
                    }
                }
                if (!live(mine)) return;
                if (last != null) {
                    Log.w(TAG, "app mode: cannot open " + bundleId, last);
                    String why = last.getMessage();
                    tell(mine, () -> host.failed(app.getString(R.string.app_mode_open_failed,
                            why == null ? "" : why)));
                    return;
                }
                tLaunch = SystemClock.uptimeMillis();
                tell(mine, () -> host.phase(R.string.app_mode_phase_show));
                long shownBy = tLaunch + SHOW_WAIT_MS;
                while (live(mine) && SystemClock.uptimeMillis() < shownBy
                        && !bundleId.equals(AppMode.foreground(app))) Thread.sleep(SHOW_POLL_MS);
                if (!live(mine)) return;
                tFront = SystemClock.uptimeMillis();
                Thread.sleep(SETTLE_MS);
            }
            tell(mine, () -> host.shown(bundleId));
            AppMode.used(app, bundleId);
            // Where the time went, for the list's state line and the log: each step's seconds.
            String timing = String.format(java.util.Locale.ROOT, "%.1f|%.1f|%.1f|%.1f|%.1f|%s|%s",
                    (SystemClock.uptimeMillis() - t0) / 1000.0, (tWake - t0) / 1000.0, (tReady - tWake) / 1000.0,
                    (tLaunch - tReady) / 1000.0, (tFront - tLaunch) / 1000.0, wasPaused, inFront);
            Log.i(TAG, "app mode: " + bundleId + " shown: total|wake|boot|launch|front|paused|in front = " + timing);
            AppMode.lastOpen(app, timing);
            long shownAt = SystemClock.uptimeMillis();
            // From here on, the Home Screen in front means the app is gone.
            while (live(mine)) {
                Thread.sleep(WATCH_POLL_MS);
                if (!live(mine)) return;
                if (AppMode.SPRINGBOARD.equals(AppMode.foreground(app))) {
                    if (SystemClock.uptimeMillis() - shownAt < QUIT_EARLY_MS) {
                        // It ended (or crashed) as it opened: the window says so, not a silent close.
                        AppMode.App a = AppMode.cached(app, bundleId);
                        String name = a != null ? a.name : bundleId;
                        Log.w(TAG, "app mode: " + bundleId + " left the front as it opened");
                        tell(mine, () -> host.failed(app.getString(R.string.app_mode_quit_early, name)));
                    } else {
                        tell(mine, host::wentHome);
                    }
                    return;
                }
            }
        } catch (InterruptedException e) {
            // stop()
        }
    }
}
