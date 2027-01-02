// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * App mode's rest (AppMode): with no iOS app on the screen, iOS stops altogether. Every one of its
 * processes gets SIGSTOP, so it takes no processor time and the phone does not warm up. The next
 * app is opened with no boot: the processes continue (SIGCONT) where they stopped, and the app
 * that was left is still in front.
 *
 * ikernel keeps a process stopped by the host correct as XNU keeps one stopped by a signal: one
 * that holds a lock another process waits for is continued until it lets go, and then stops
 * itself (kernel/shm.cpp, continue_owner). So a process is stopped at any point, and a few passes
 * catch the ones that stopped late. watchdogd does not run in the guest (tools/fwprep), so the
 * time that went by while iOS was stopped is taken as time, not as a hang.
 *
 * Used: a visit holds iOS awake (hold, release); any call to iOS's daemon (DaemonClient) and an
 * IPA handed to iOS wake it for a while. It stops GRACE_MS after the last of those.
 */
final class GuestRest {
    private static final String TAG = "Hydra";
    /** After the last use: the app that was left gets to save what it has, as on an iPhone. */
    static final long GRACE_MS = 10_000;
    /** An IPA handed to iOS: time for its installer, which runs inside iOS. */
    static final long INSTALL_MS = 120_000;
    private static final int PASSES = 4;

    private static Context app;
    private static Handler handler;
    private static int holds;
    private static long awakeUntil;
    private static boolean frozen;
    /** A new process of the app: iOS may have been left stopped by the one before it. */
    private static boolean unknown = true;
    private static final Set<Integer> stopped = new HashSet<>();

    private static final Runnable check = GuestRest::check;

    private GuestRest() { }

    static synchronized void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        HandlerThread t = new HandlerThread("guest rest");
        t.start();
        handler = new Handler(t.getLooper());
        DaemonClient.beforeCall = () -> use(GRACE_MS);
        // iOS may have been left stopped by the app's last process: it stops again once unused.
        if (AppMode.on(app)) awake(GRACE_MS);
    }

    /** Whether iOS is stopped now: not after a shutdown or a new boot ended the processes stopped. */
    static synchronized boolean frozen() {
        if (!frozen) return false;
        for (int pid : stopped) if (state(pid) == 'T') return true;
        stopped.clear();
        frozen = false;
        return false;
    }

    /** A visit: iOS is not stopped until release(). Its thread continues it (use): not the main one. */
    static synchronized void hold(Context c) {
        init(c);
        holds++;
        handler.removeCallbacks(check);
    }

    static synchronized void release(Context c) {
        init(c);
        if (holds > 0) holds--;
        awake(GRACE_MS);
        // For the rest's measurement: what iOS's processes used from here until it stops.
        if (holds == 0) handler.post(() -> {
            Map<Integer, Long> cpu = AppModeMetrics.cpu(guest(android.os.Process.myPid(), android.os.Process.myUid()));
            synchronized (GuestRest.class) {
                if (holds == 0 && !frozen) leaveCpu = cpu;
            }
        });
    }

    /** iOS's processor time when the last visit ended, and when it stopped: AppModeMetrics. */
    private static Map<Integer, Long> leaveCpu, restCpu;
    private static long restAt;

    /** iOS is asked for something: it runs, and for `ms` after. */
    static synchronized void use(long ms) {
        thawLocked();
        if (app != null) awake(ms);
    }

    /** App mode turned off: iOS runs as before. */
    static synchronized void off() {
        thawLocked();
        if (handler != null) handler.removeCallbacks(check);
    }

    private static void awake(long ms) {
        awakeUntil = Math.max(awakeUntil, SystemClock.uptimeMillis() + ms);
        if (holds > 0) return;
        handler.removeCallbacks(check);
        handler.postAtTime(check, awakeUntil + 50);
    }

    private static void check() {
        synchronized (GuestRest.class) {
            if (frozen() || holds > 0 || !AppMode.on(app)) return;
            long now = SystemClock.uptimeMillis();
            if (now < awakeUntil) {
                handler.postAtTime(check, awakeUntil + 50);
                return;
            }
            if (Installer.busy()) {  // an IPA still being unpacked for iOS
                awakeUntil = now + INSTALL_MS;
                handler.postAtTime(check, awakeUntil + 50);
                return;
            }
            if (!AppMode.guestReady(app)) return;  // no iOS, or one still booting: a visit waits for it
            long boot = AppMode.bootStamp(app);
            android.content.SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (boot != 0 && boot != p.getLong(WARMED, 0)) {
                // A new boot: the apps used last go into iOS's memory first. Kept across a restart
                // of this process, so one boot is warmed once.
                p.edit().putLong(WARMED, boot).apply();
                handler.post(GuestRest::prewarm);
                return;
            }
            freezeLocked();
        }
    }

    private static final String PREFS = "guest_rest";
    private static final String WARMED = "warmed_boot";

    private static void prewarm() {
        try {
            AppMode.prewarm(app, () -> { synchronized (GuestRest.class) { return holds > 0; } });
        } catch (RuntimeException e) {
            Log.w(TAG, "app mode: loading apps ahead failed", e);
        }
        synchronized (GuestRest.class) {
            awake(1_000);  // then rest
        }
    }

    // ---- the processes ----

    private static void freezeLocked() {
        long began = SystemClock.uptimeMillis();
        int self = android.os.Process.myPid(), uid = android.os.Process.myUid();
        Set<Integer> before = guest(self, uid);
        Map<Integer, Long> atRest = AppModeMetrics.cpu(before);
        began = SystemClock.uptimeMillis();
        for (int pass = 0; pass < PASSES; pass++) {
            int sent = 0;
            for (int pid : guest(self, uid)) {
                if (state(pid) == 'T') continue;
                try {
                    Os.kill(pid, OsConstants.SIGSTOP);
                    stopped.add(pid);
                    sent++;
                } catch (ErrnoException ignored) { }  // gone
            }
            if (sent == 0 && pass > 0) break;
            SystemClock.sleep(150);
        }
        frozen = true;
        unknown = false;
        long stopMs = SystemClock.uptimeMillis() - began;
        Log.i(TAG, "app mode: iOS stopped, " + stopped.size() + " processes, " + stopMs + " ms");
        restCpu = atRest;
        restAt = SystemClock.uptimeMillis();
        Map<Integer, Long> atLeave = leaveCpu;
        leaveCpu = null;
        Set<Integer> pids = new HashSet<>(stopped);
        int count = stopped.size();
        handler.post(() -> AppModeMetrics.rest(app, atLeave, atRest, count, stopMs, pids));
    }

    private static void thawLocked() {
        if (!frozen && !unknown) return;
        long began = SystemClock.uptimeMillis();
        boolean wasFrozen = frozen;
        int self = android.os.Process.myPid(), uid = android.os.Process.myUid();
        int sent = 0;
        // Those this process stopped; and, the first time, any of iOS's left stopped before it.
        for (int pid : guest(self, uid)) {
            if (!stopped.contains(pid) && !(unknown && state(pid) == 'T')) continue;
            try {
                Os.kill(pid, OsConstants.SIGCONT);
                sent++;
            } catch (ErrnoException ignored) { }
        }
        long ms = SystemClock.uptimeMillis() - began;
        if (frozen || sent > 0) Log.i(TAG, "app mode: iOS continued, " + sent + " processes, " + ms + " ms");
        if (wasFrozen && app != null) {
            Map<Integer, Long> atRest = restCpu;
            long stoppedMs = SystemClock.uptimeMillis() - restAt;
            Set<Integer> pids = new HashSet<>(stopped);
            restCpu = null;
            handler.post(() -> AppModeMetrics.wake(app, ms, stoppedMs, atRest, AppModeMetrics.cpu(pids)));
        }
        stopped.clear();
        frozen = false;
        unknown = false;
    }

    /** iOS's processes: ikernel's, of this app's user, not the watch's. */
    private static Set<Integer> guest(int self, int uid) {
        Set<Integer> out = new HashSet<>();
        File[] all = new File("/proc").listFiles();
        if (all == null) return out;
        for (File f : all) {
            int pid;
            try {
                pid = Integer.parseInt(f.getName());
            } catch (NumberFormatException e) {
                continue;
            }
            if (pid == self) continue;
            try {
                if (Os.stat(f.getPath()).st_uid != uid) continue;  // another app's: one stat (Kernel.killAll)
                String exe = Os.readlink(f + "/exe");
                if (!exe.endsWith("/libikernel.so")) continue;
                String cwd = Os.readlink(f + "/cwd");
                if (cwd.endsWith("/files/watch") || cwd.endsWith("/files/watch/gpu")) continue;
                out.add(pid);
            } catch (ErrnoException ignored) { }
        }
        return out;
    }

    /** The process's state letter from /proc (T: stopped), or 0. */
    private static char state(int pid) {
        try {
            String stat = new String(Files.readAllBytes(new File("/proc/" + pid + "/stat").toPath()),
                    StandardCharsets.US_ASCII);
            int paren = stat.lastIndexOf(')');
            return paren > 0 && paren + 2 < stat.length() ? stat.charAt(paren + 2) : 0;
        } catch (Exception e) {
            return 0;
        }
    }
}
