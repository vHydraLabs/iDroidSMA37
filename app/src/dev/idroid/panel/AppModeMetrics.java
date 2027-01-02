// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * App mode's measurements, for checking a change on a phone against the one before it: one JSON
 * object a line in files/app-mode-metrics.jsonl, which the logs take along (LogShare), and which
 * scripts/app-mode-metrics.py reads. Nothing of it is shown on the screen.
 *
 * Events, each with "ev", wall time "t" (ms), uptime "up" (ms) and iOS's boot "boot" (the Home
 * Screen's mark, HomeReady):
 * <ul>
 *   <li>"open": an app shown (AppSession). ms from the visit's start to iOS reporting the app in
 *   front, and its parts: wake (continuing a stopped iOS), boot, launch, front. "cold": the app's
 *   process is not the one it had at its last showing in this boot (or it had none), so it
 *   started from nothing. "in_front": it was still in front, with no launch at all.</li>
 *   <li>"rest": iOS stopped (GuestRest). The processor time its processes used since the visit
 *   ended ("grace_cpu_ms", the top three in "top_cpu"), and how long stopping took. At the first
 *   rest of a boot, and then at most every REST_FOOTPRINT_MS, also "fp": iOS's footprint.</li>
 *   <li>"wake": iOS continued: how long that took ("ms", a /proc scan included), how long it was
 *   stopped, and the processor time its processes used while stopped (0 unless one was
 *   continued by something else).</li>
 *   <li>"profile": what applying the service profile did.</li>
 * </ul>
 *
 * A footprint ("fp") is the sum of smaps_rollup's Pss and SwapPss over iOS's processes, their
 * count, the largest five, the host's MemAvailable and swap in use, and the crash reports there
 * are. smaps_rollup walks each process's mappings, so a footprint costs processor time: it is
 * never taken on an opening's path.
 */
final class AppModeMetrics {
    private static final String TAG = "Hydra";
    static final String FILE = "app-mode-metrics.jsonl";
    private static final long MAX_BYTES = 256 * 1024;
    private static final long REST_FOOTPRINT_MS = 10 * 60_000;
    private static final long TICK_MS = Math.max(1, 1000 / Math.max(1, Os.sysconf(OsConstants._SC_CLK_TCK)));

    private static long footprintBoot = -1;
    private static long footprintAt;
    /** The app's process at its last showing, by bundle id, in footprintBoot's boot. */
    private static final Map<String, Integer> shownPid = new HashMap<>();
    private static long pidsBoot = -1;

    private AppModeMetrics() { }

    // ---- events ----

    static void open(Context c, String bundleId, int pid, long totalMs, long wakeMs, long bootMs,
                     long launchMs, long frontMs, boolean wasPaused, boolean inFront) {
        long boot = AppMode.bootStamp(c);
        boolean cold;
        synchronized (AppModeMetrics.class) {
            if (boot != pidsBoot) {
                shownPid.clear();
                pidsBoot = boot;
            }
            Integer before = pid > 0 ? shownPid.put(bundleId, pid) : shownPid.get(bundleId);
            cold = pid <= 0 ? !inFront : before == null || before != pid;
        }
        JSONObject o = event("open");
        put(o, "bundle", bundleId);
        put(o, "pid", pid);
        put(o, "ms", totalMs);
        put(o, "wake_ms", wakeMs);
        put(o, "boot_ms", bootMs);
        put(o, "launch_ms", launchMs);
        put(o, "front_ms", frontMs);
        put(o, "paused", wasPaused);
        put(o, "in_front", inFront);
        put(o, "cold", cold);
        write(c, o);
    }

    /** The processor time, ticks by pid, of the processes given: for rest's and wake's deltas. */
    static Map<Integer, Long> cpu(Collection<Integer> pids) {
        Map<Integer, Long> out = new HashMap<>();
        for (int pid : pids) {
            long t = ticks(pid);
            if (t >= 0) out.put(pid, t);
        }
        return out;
    }

    static void rest(Context c, Map<Integer, Long> atLeave, Map<Integer, Long> atRest,
                     int stopped, long stopMs, Collection<Integer> pids) {
        JSONObject o = event("rest");
        put(o, "procs", stopped);
        put(o, "stop_ms", stopMs);
        if (atLeave != null) {
            put(o, "grace_cpu_ms", delta(atLeave, atRest) * TICK_MS);
            put(o, "top_cpu", top(atLeave, atRest));
        }
        long boot = AppMode.bootStamp(c);
        long now = SystemClock.uptimeMillis();
        boolean take;
        synchronized (AppModeMetrics.class) {
            take = boot != footprintBoot || now - footprintAt >= REST_FOOTPRINT_MS;
            if (take) {
                footprintBoot = boot;
                footprintAt = now;
            }
        }
        if (take) put(o, "fp", footprint(c, pids));
        write(c, o);
    }

    static void wake(Context c, long ms, long stoppedMs, Map<Integer, Long> atRest, Map<Integer, Long> atWake) {
        JSONObject o = event("wake");
        put(o, "ms", ms);
        put(o, "stopped_ms", stoppedMs);
        if (atRest != null) put(o, "stopped_cpu_ms", delta(atRest, atWake) * TICK_MS);
        write(c, o);
    }

    static void profile(Context c, JSONObject fields) {
        JSONObject o = event("profile");
        try {
            for (java.util.Iterator<String> k = fields.keys(); k.hasNext(); ) {
                String key = k.next();
                o.put(key, fields.get(key));
            }
        } catch (JSONException ignored) { }
        write(c, o);
    }

    // ---- the footprint ----

    private static JSONObject footprint(Context c, Collection<Integer> pids) {
        long began = SystemClock.uptimeMillis();
        long pss = 0, swap = 0;
        int counted = 0;
        List<long[]> each = new ArrayList<>();  // {pid, pss, swap}
        for (int pid : pids) {
            long[] r = rollup(pid);
            if (r == null) continue;
            pss += r[0];
            swap += r[1];
            counted++;
            each.add(new long[]{pid, r[0], r[1]});
        }
        each.sort((a, b) -> Long.compare(b[1] + b[2], a[1] + a[2]));
        JSONArray largest = new JSONArray();
        for (int i = 0; i < Math.min(5, each.size()); i++) {
            JSONObject p = new JSONObject();
            put(p, "comm", comm((int) each.get(i)[0]));
            put(p, "pss_kb", each.get(i)[1]);
            put(p, "swap_kb", each.get(i)[2]);
            largest.put(p);
        }
        Map<String, Long> mem = meminfo();
        JSONObject o = new JSONObject();
        put(o, "procs", counted);
        put(o, "pss_kb", pss);
        put(o, "swap_kb", swap);
        put(o, "largest", largest);
        put(o, "mem_total_kb", mem.getOrDefault("MemTotal", -1L));
        put(o, "mem_avail_kb", mem.getOrDefault("MemAvailable", -1L));
        put(o, "swap_used_kb", mem.getOrDefault("SwapTotal", 0L) - mem.getOrDefault("SwapFree", 0L));
        put(o, "crashes", crashes(c));
        put(o, "ms", SystemClock.uptimeMillis() - began);
        return o;
    }

    /** {Pss, SwapPss} in kB from smaps_rollup (Swap where the kernel has no SwapPss), or null. */
    private static long[] rollup(int pid) {
        String s = read("/proc/" + pid + "/smaps_rollup");
        if (s == null) return null;
        long pss = field(s, "Pss:"), swapPss = field(s, "SwapPss:");
        if (pss < 0) return null;
        return new long[]{pss, swapPss >= 0 ? swapPss : Math.max(0, field(s, "Swap:"))};
    }

    private static long field(String s, String name) {
        int i = s.indexOf("\n" + name);  // at a line's start: not SwapPss for Pss
        if (i < 0) return -1;
        int at = i + 1 + name.length();
        while (at < s.length() && s.charAt(at) == ' ') at++;
        int end = at;
        while (end < s.length() && Character.isDigit(s.charAt(end))) end++;
        return end > at ? Long.parseLong(s.substring(at, end)) : -1;
    }

    private static Map<String, Long> meminfo() {
        Map<String, Long> out = new HashMap<>();
        String s = read("/proc/meminfo");
        if (s == null) return out;
        for (String k : new String[]{"MemTotal", "MemAvailable", "SwapTotal", "SwapFree"}) {
            long v = field("\n" + s, k + ":");  // the first line has no newline before it
            if (v >= 0) out.put(k, v);
        }
        return out;
    }

    private static int crashes(Context c) {
        int n = 0;
        for (String d : new String[]{"root/private/var/mobile/Library/Logs/CrashReporter",
                "root/private/var/root/Library/Logs/CrashReporter"}) {
            String[] names = new File(Kernel.home(c), d).list();
            if (names == null) continue;
            for (String name : names) if (name.endsWith(".ips")) n++;
        }
        return n;
    }

    // ---- processor time ----

    /** utime + stime of the process, in ticks, or -1. */
    private static long ticks(int pid) {
        String stat = read("/proc/" + pid + "/stat");
        if (stat == null) return -1;
        int paren = stat.lastIndexOf(')');
        if (paren < 0) return -1;
        String[] f = stat.substring(paren + 2).split(" ");
        // After the name: state is field 3; utime and stime are fields 14 and 15.
        if (f.length < 13) return -1;
        try {
            return Long.parseLong(f[11]) + Long.parseLong(f[12]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static long delta(Map<Integer, Long> from, Map<Integer, Long> to) {
        long d = 0;
        for (Map.Entry<Integer, Long> e : to.entrySet()) {
            Long was = from.get(e.getKey());
            d += Math.max(0, e.getValue() - (was != null ? was : 0));  // a new process: all of it
        }
        return d;
    }

    private static JSONArray top(Map<Integer, Long> from, Map<Integer, Long> to) {
        List<long[]> each = new ArrayList<>();
        for (Map.Entry<Integer, Long> e : to.entrySet()) {
            Long was = from.get(e.getKey());
            long d = e.getValue() - (was != null ? was : 0);
            if (d > 0) each.add(new long[]{e.getKey(), d});
        }
        each.sort((a, b) -> Long.compare(b[1], a[1]));
        JSONArray out = new JSONArray();
        for (int i = 0; i < Math.min(3, each.size()); i++) {
            JSONObject p = new JSONObject();
            put(p, "comm", comm((int) each.get(i)[0]));
            put(p, "cpu_ms", each.get(i)[1] * TICK_MS);
            out.put(p);
        }
        return out;
    }

    // ---- the file ----

    private static JSONObject event(String name) {
        JSONObject o = new JSONObject();
        put(o, "ev", name);
        put(o, "t", System.currentTimeMillis());
        put(o, "up", SystemClock.uptimeMillis());
        return o;
    }

    private static synchronized void write(Context c, JSONObject o) {
        put(o, "boot", AppMode.bootStamp(c));
        File f = new File(Kernel.home(c), FILE);
        try {
            if (f.length() > MAX_BYTES) {
                File old = new File(f.getPath() + ".1");
                old.delete();
                f.renameTo(old);
            }
            try (OutputStream out = new FileOutputStream(f, true)) {
                out.write((o + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            Log.w(TAG, "app mode: cannot write " + FILE, e);
        }
    }

    private static String comm(int pid) {
        String s = read("/proc/" + pid + "/comm");
        return s != null ? s.trim() : "?";
    }

    private static String read(String path) {
        try {
            return new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.US_ASCII);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (JSONException ignored) { }
    }
}
