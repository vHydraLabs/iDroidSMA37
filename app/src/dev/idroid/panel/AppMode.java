// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Icon;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * App mode: iOS runs in the background with no Home Screen in sight, and each app installed in
 * it is an entry of Android's launcher of its own. Opening one shows that app alone
 * (MainActivity, AppSession); leaving it sends iOS to its Home Screen behind the hidden window,
 * so that iOS suspends the app as an iPhone does, and the system rests with nothing to draw.
 *
 * SpringBoard keeps running: on iOS it is the process that shows apps (FrontBoard's server), not
 * only the Home Screen, and nothing is shown without it. What goes is what apps do not need: the
 * daemon's "trimmed" service profile (GuestServiceProfile.swift) turns off over a hundred of
 * iOS's services at the next boot.
 *
 * The list of apps and their icons is kept on the Android side (cacheDir below), so the launcher's
 * entries and IosAppsActivity work while iOS is off; it is refreshed whenever iOS runs.
 */
final class AppMode {
    private static final String TAG = "iDroid";

    /** The preference, in the "panel" preferences. */
    static final String PREF = "app_mode";
    /** The trimmed service profile was asked for while iOS was off: applied at the next Home Screen. */
    private static final String TRIM_PENDING = "app_mode_trim_pending";
    /** Low Power Mode was turned on here when iOS went to the background, and is turned off here. */
    private static final String LOW_POWER_OURS = "app_mode_low_power_ours";
    /** Apps whose pin to the home screen was offered already. */
    private static final String OFFERED = "app_mode_offered";
    /** The light mode (light()), on unless turned off. */
    static final String LIGHT = "app_mode_light";
    /** Reduce Motion was turned on by app mode, and goes off with it. */
    private static final String REDUCE_MOTION_OURS = "app_mode_reduce_motion_ours";

    /** Opens one iOS app (MainActivity). */
    static final String ACTION_OPEN = "dev.idroid.panel.OPEN_IOS_APP";
    /** Starts iOS in the background with no app (MainActivity), and returns. */
    static final String ACTION_WARM = "dev.idroid.panel.WARM_IOS";
    static final String EXTRA_BUNDLE = "bundle_id";
    static final String EXTRA_NAME = "name";

    static final String SPRINGBOARD = "com.apple.springboard";
    private static final String SHORTCUT_PREFIX = "ios.";

    /** One app installed in iOS, as the cache has it. */
    static final class App {
        final String id;
        final String name;

        App(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private AppMode() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE);
    }

    /** Whether app mode is on, for the system the app runs now (iPhone or iPad). */
    static boolean on(Context c) {
        return Device.current(c).ios() && prefs(c).getBoolean(PREF, false);
    }

    /**
     * Turns app mode on or off. On: iOS's unneeded services go at its next boot (now if it runs,
     * else at the next Home Screen). Off: the services the profile turned off come back, and the
     * launcher's entries go.
     */
    static void set(Context c, boolean on) {
        Context app = c.getApplicationContext();
        prefs(app).edit().putBoolean(PREF, on).putBoolean(TRIM_PENDING, true).apply();
        if (!on) GuestRest.off();
        new Thread(() -> {
            applyTrimIfPending(app);
            if (on) refresh(app);
            else removeShortcuts(app);
        }, "app mode").start();
    }

    // ---- The guest and its daemon ----

    static File root(Context c) {
        return new File(Kernel.home(c), "root");
    }

    /** Whether iOS is up to its Home Screen and its daemon answers. */
    static boolean guestReady(Context c) {
        return HomeReady.isSince(c, 0) && DaemonClient.socketFile(root(c)).exists();
    }

    private static DaemonClient daemon(Context c) {
        return DaemonClient.forRoot(root(c));
    }

    private static Map<String, Object> call(Context c, String method, Map<String, Object> params, int timeoutMs)
            throws IOException {
        return daemon(c).call(method, params, timeoutMs);
    }

    private static Map<String, Object> params(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** What iOS shows in front: the app's bundle id, SPRINGBOARD for the Home Screen, "" unknown. */
    static String foreground(Context c) {
        try {
            Map<String, Object> r = call(c, "apps.foreground", params(), 3000);
            Object id = r.get("bundle_id");
            return id instanceof String ? (String) id : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** Brings the app to the front of iOS, starting it if it is not running. */
    static void launch(Context c, String bundleId) throws IOException {
        call(c, "apps.launch", params("bundle_id", bundleId), 20_000);
    }

    static void uninstall(Context c, String bundleId) throws IOException {
        call(c, "apps.uninstall", params("bundle_id", bundleId, "force", true), DaemonClient.UNINSTALL_TIMEOUT_MS);
    }

    /**
     * The light mode, on with app mode unless turned off: iOS drawn at 2x rather than 3x (Device's
     * phoneDisplay), with no transparency (Locales.reduceTransparency), at 60 Hz at most
     * (Gpu.RefreshMode) and with Reduce Motion (applyTrimIfPending). The first three at iOS's next
     * boot.
     */
    static boolean light(Context c) {
        return on(c) && prefs(c).getBoolean(LIGHT, true);
    }

    static void setLight(Context c, boolean light) {
        Context app = c.getApplicationContext();
        prefs(app).edit().putBoolean(LIGHT, light).putBoolean(TRIM_PENDING, true).apply();
        new Thread(() -> applyTrimIfPending(app), "app mode light").start();
    }

    /**
     * An app is shown: the Low Power Mode an earlier version turned on, with iOS left, goes off.
     * iOS is stopped now instead (GuestRest), which takes no power at all.
     */
    static void wake(Context c) {
        Context app = c.getApplicationContext();
        if (!prefs(app).getBoolean(LOW_POWER_OURS, false)) return;
        new Thread(() -> {
            try {
                call(app, "power.low_power_mode", params("enabled", false), 5000);
                prefs(app).edit().putBoolean(LOW_POWER_OURS, false).apply();
            } catch (IOException e) {
                Log.w(TAG, "app mode: cannot turn off Low Power Mode", e);
            }
        }, "app mode wake").start();
    }

    /**
     * The trimmed service profile, or none, as app mode is on or off: launchd's overrides, which
     * take effect at the next boot of iOS. Kept pending while iOS is off.
     */
    static void applyTrimIfPending(Context c) {
        if (!guestReady(c)) return;
        SharedPreferences p = prefs(c);
        long boot = bootStamp(c);
        // Also once at each boot of iOS: the profile is idempotent, and what a boot's firmware
        // preparation put back on, or an apply that failed, is seen to at the next one.
        if (!p.getBoolean(TRIM_PENDING, false) && boot == p.getLong(TRIM_BOOT, -1)) return;
        boolean on = p.getBoolean(PREF, false);
        boolean strong = on && light(c);
        try {
            Map<String, Object> params = params("profile", on ? "trimmed" : "none", "force", true);
            if (strong) params.put("disable", java.util.Arrays.asList(STRONG));
            Map<String, Object> r = call(c, "services.profile.apply", params, 60_000);
            int owned = r.get("owned") instanceof Number ? ((Number) r.get("owned")).intValue() : 0;
            int failed = r.get("failed") instanceof List ? ((List<?>) r.get("failed")).size() : 0;
            boolean reboot = Boolean.TRUE.equals(r.get("reboot_required"));
            trimLog(c, "applied " + (on ? "trimmed" : "none") + (strong ? " + strong" : "") + ": owned " + owned
                    + ", disabled now " + r.get("disabled") + ", enabled now " + r.get("enabled")
                    + ", failed " + r.get("failed") + ", skipped " + r.get("skipped") + ", reboot " + reboot);
            p.edit().putString(TRIM_STATUS, on ? c.getString(reboot ? R.string.app_mode_trim_reboot
                            : failed > 0 ? R.string.app_mode_trim_failed_some : R.string.app_mode_trim_done, owned, failed)
                            : null)
                    .putLong(TRIM_BOOT, boot).apply();
            reduceMotion(c, light(c));
            p.edit().putBoolean(TRIM_PENDING, false).apply();
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "app mode: cannot apply the service profile", e);
            trimLog(c, "cannot apply the service profile: " + e);
            if (on) p.edit().putString(TRIM_STATUS, c.getString(R.string.app_mode_trim_error, String.valueOf(e.getMessage()))).apply();
        }
    }

    private static final String TRIM_BOOT = "app_mode_trim_boot";
    private static final String TRIM_STATUS = "app_mode_trim_status";

    /**
     * With light mode, launchd jobs beyond the trimmed profile's list: daemons that ran on a 6 GB
     * phone and were shed there for memory, for features app mode has no use for: News,
     * translation, on-device dictation, repair, MetricKit uploads, storage attribution, Kerberos
     * and device management. None is in fwprep's launchdReenabledLabels: its notes name the
     * daemons apps turned out to need, and fwprep turns those on again at each boot. Off again
     * with light mode.
     */
    static final String[] STRONG = {
            "com.apple.newsd", "com.apple.translationd", "com.apple.localspeechrecognition",
            "com.apple.mobilerepaird", "com.apple.metrickitd", "com.apple.spaceattributiond",
            "com.apple.GSSCred", "com.apple.manageddeviced",
    };

    /** What the last apply of the profile did, for the settings, or null. */
    static String trimStatus(Context c) {
        return on(c) ? prefs(c).getString(TRIM_STATUS, null) : null;
    }

    /** files/app-mode.log, which the logs take along: what the profile did, and when. */
    static synchronized void trimLog(Context c, String line) {
        File f = new File(Kernel.home(c), "app-mode.log");
        try {
            if (f.length() > 64 * 1024) {
                File old = new File(f.getPath() + ".1");
                old.delete();
                f.renameTo(old);
            }
            try (OutputStream o = new java.io.FileOutputStream(f, true)) {
                o.write((new java.util.Date() + " " + line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            Log.w(TAG, "app mode: cannot write app-mode.log", e);
        }
    }

    /**
     * Reduce Motion, which makes an app's opening a short fade instead of a zoom out of the Home
     * Screen, and spares the GPU the parallax and the springs. Turned off again only where app
     * mode turned it on: one the person turned on stays.
     */
    private static void reduceMotion(Context c, boolean want) throws IOException {
        SharedPreferences p = prefs(c);
        if (want) {
            Map<String, Object> now = call(c, "accessibility.get", params("feature", "reduce_motion"), 5000);
            Object features = now.get("features");
            Object was = features instanceof Map ? ((Map<?, ?>) features).get("reduce_motion") : null;
            if (Boolean.TRUE.equals(was)) return;
            call(c, "accessibility.set", params("feature", "reduce_motion", "value", true), 5000);
            p.edit().putBoolean(REDUCE_MOTION_OURS, true).apply();
        } else if (p.getBoolean(REDUCE_MOTION_OURS, false)) {
            call(c, "accessibility.set", params("feature", "reduce_motion", "value", false), 5000);
            p.edit().putBoolean(REDUCE_MOTION_OURS, false).apply();
        }
    }

    // ---- The apps used last, loaded into iOS ahead of time ----

    private static final String RECENT = "app_mode_recent";
    /** How many of the apps used last are loaded after a boot (prewarm). */
    static final int PREWARM = 2;
    private static final long PREWARM_SHOW_MS = 25_000;
    /** The memory Android has free, at least, for apps to be loaded ahead. */
    private static final long PREWARM_FREE_BYTES = 3L << 30;
    /** After an app showed: its first screen drawn, so that it is suspended whole. */
    private static final long PREWARM_SETTLE_MS = 2_500;

    /** An app was shown: first in the list of those used last. */
    static void used(Context c, String bundleId) {
        java.util.ArrayList<String> ids = new java.util.ArrayList<>(recent(c));
        ids.remove(bundleId);
        ids.add(0, bundleId);
        while (ids.size() > 6) ids.remove(ids.size() - 1);
        prefs(c).edit().putString(RECENT, android.text.TextUtils.join(",", ids)).apply();
    }

    static List<String> recent(Context c) {
        String s = prefs(c).getString(RECENT, "");
        List<String> out = new ArrayList<>();
        for (String id : s.split(",")) if (!id.isEmpty()) out.add(id);
        return out;
    }

    /** Which boot of iOS this is: when its Home Screen came (HomeReady's mark), 0 with none. */
    static long bootStamp(Context c) {
        return new File(root(c), "private/var/idroid/home-ready").lastModified();
    }

    /**
     * After a boot, before iOS rests: the apps used last are opened, unseen, the most recent last,
     * so that each is in iOS's memory and opens from there, as a suspended app opens on an
     * iPhone, not from nothing (seconds, on an iPhone that runs on an Android phone). The app left
     * in front is the one opened last, which then shows with no opening at all. Stops as soon as
     * `stop` says a visit began: it opens its own app.
     */
    static void prewarm(Context c, java.util.function.BooleanSupplier stop) {
        // With little memory free, an app loaded ahead only pushes others out: iOS sheds suspended
        // apps (jetsam) and Android swaps iOS out, so each opening would start from nothing anyway
        // and wait more for it. A 6 GB phone with iOS running had about 1 GB left.
        android.app.ActivityManager am = c.getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo mem = new android.app.ActivityManager.MemoryInfo();
        if (am != null) am.getMemoryInfo(mem);
        if (am == null || mem.lowMemory || mem.availMem < PREWARM_FREE_BYTES) {
            Log.i(TAG, "app mode: no apps loaded ahead, " + (mem.availMem >> 20) + " MiB free");
            return;
        }
        List<String> ids = new ArrayList<>();
        java.util.Set<String> installed = new java.util.HashSet<>();
        for (App a : cached(c)) installed.add(a.id);
        for (String id : recent(c)) if (installed.contains(id) && ids.size() < PREWARM) ids.add(id);
        if (ids.isEmpty()) return;
        String front = foreground(c);
        // The one in front stays there: it is opened last again.
        if (ids.contains(front)) { ids.remove(front); ids.add(0, front); }
        long began = android.os.SystemClock.uptimeMillis();
        for (int i = ids.size() - 1; i >= 0; i--) {
            String id = ids.get(i);
            if (stop.getAsBoolean()) return;
            if (i == 0 && id.equals(front) && ids.size() == 1) break;  // nothing to load
            try {
                launch(c, id);
            } catch (IOException e) {
                Log.w(TAG, "app mode: cannot load " + id + " ahead", e);
                continue;
            }
            long by = android.os.SystemClock.uptimeMillis() + PREWARM_SHOW_MS;
            while (!stop.getAsBoolean() && android.os.SystemClock.uptimeMillis() < by
                    && !id.equals(foreground(c))) android.os.SystemClock.sleep(200);
            if (stop.getAsBoolean()) return;
            android.os.SystemClock.sleep(PREWARM_SETTLE_MS);
        }
        Log.i(TAG, "app mode: loaded " + ids + " ahead in "
                + (android.os.SystemClock.uptimeMillis() - began) + " ms");
    }

    // ---- How long the last app took to show (AppSession) ----

    private static final String LAST_OPEN = "app_mode_last_open";

    static void lastOpen(Context c, String timing) {
        prefs(c).edit().putString(LAST_OPEN, timing).apply();
    }

    /** "2.4 s: wake 0.1, boot 0, launch 1.9, show 0.4", or null before the first. */
    static String lastOpenText(Context c) {
        String t = prefs(c).getString(LAST_OPEN, null);
        if (t == null) return null;
        String[] f = t.split("\\|");
        if (f.length < 7) return null;
        return c.getString(R.string.app_mode_last_open, f[0], f[1], f[2], f[3], f[4],
                c.getString("true".equals(f[6]) ? R.string.app_mode_last_open_front
                        : "true".equals(f[5]) ? R.string.app_mode_last_open_paused : R.string.app_mode_last_open_running));
    }

    // ---- The cache of apps and icons ----

    private static File cacheDir(Context c) {
        File d = new File(c.getFilesDir(), "ios-apps/" + Device.current(c).name().toLowerCase(Locale.ROOT));
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static File listFile(Context c) {
        return new File(cacheDir(c), "apps.tsv");
    }

    static File iconFile(Context c, String bundleId) {
        return new File(cacheDir(c), "icon-" + bundleId.replaceAll("[^A-Za-z0-9._-]", "_") + ".png");
    }

    /** The apps as last seen in iOS, by name. */
    static List<App> cached(Context c) {
        List<App> apps = new ArrayList<>();
        File f = listFile(c);
        if (!f.exists()) return apps;
        try {
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                apps.add(new App(line.substring(0, tab), line.substring(tab + 1)));
            }
        } catch (IOException e) {
            Log.w(TAG, "app mode: cannot read the list of apps", e);
        }
        return apps;
    }

    static App cached(Context c, String bundleId) {
        for (App a : cached(c)) if (a.id.equals(bundleId)) return a;
        return null;
    }

    /**
     * Reads the user's apps from iOS, with their icons from their bundles, into the cache, and
     * brings the launcher's entries in line. Off the main thread. Null where iOS did not answer.
     */
    static synchronized List<App> refresh(Context c) {
        if (!guestReady(c)) return null;
        List<Object> listed;
        try {
            Object apps = call(c, "apps.list", params("filter", "user"), 15_000).get("apps");
            if (!(apps instanceof List)) return null;
            //noinspection unchecked
            listed = (List<Object>) apps;
        } catch (IOException e) {
            Log.w(TAG, "app mode: cannot list the apps", e);
            return null;
        }
        List<App> apps = new ArrayList<>();
        File root = root(c);
        for (Object o : listed) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Object id = m.get("bundle_id");
            if (!(id instanceof String) || ((String) id).isEmpty()) continue;
            Object name = m.get("name");
            String label = name instanceof String && !((String) name).isEmpty() ? (String) name : (String) id;
            label = label.replace('\t', ' ').replace('\n', ' ');
            apps.add(new App((String) id, label));
            Object path = m.get("path");
            if (path instanceof String && !((String) path).isEmpty()) {
                File icon = iconFile(c, (String) id);
                if (!icon.exists()) saveIcon(hostPath(root, (String) path), icon);
            }
        }
        Collections.sort(apps, (a, b) -> a.name.compareToIgnoreCase(b.name));
        StringBuilder sb = new StringBuilder();
        for (App a : apps) sb.append(a.id).append('\t').append(a.name).append('\n');
        try {
            File f = listFile(c);
            File part = new File(f.getPath() + ".part");
            Files.write(part.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(f)) throw new IOException("cannot replace " + f);
        } catch (IOException e) {
            Log.w(TAG, "app mode: cannot save the list of apps", e);
        }
        publishShortcuts(c, apps);
        return apps;
    }

    /** A guest path, on Android: /var and /tmp are links to /private's on iOS. */
    private static File hostPath(File root, String guest) {
        String p = guest;
        if (p.startsWith("/var/") || p.startsWith("/tmp/") || p.startsWith("/etc/")) p = "/private" + p;
        return new File(root, p.startsWith("/") ? p.substring(1) : p);
    }

    // ---- Icons ----

    /** The app's largest icon image in its bundle, as an ordinary PNG; nothing where there is none. */
    private static void saveIcon(File bundle, File out) {
        File[] files = bundle.listFiles();
        if (files == null) return;
        File best = null;
        int bestSize = 0;
        for (File f : files) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (!n.endsWith(".png") || !n.contains("icon")) continue;
            int w = IosIcon.pngWidth(f);
            if (w > bestSize) {
                best = f;
                bestSize = w;
            }
        }
        if (best == null) return;
        Bitmap b = decodeIosPng(best);
        if (b == null) return;
        try (OutputStream o = new FileOutputStream(out)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        } catch (IOException e) {
            Log.w(TAG, "app mode: cannot save an icon", e);
        }
    }

    /**
     * Decodes an icon from an iOS app's bundle. Xcode stores them as Apple's "CgBI" PNG: a raw
     * deflate stream with no zlib header, and premultiplied BGRA pixels, which Android's decoder
     * does not read. Ordinary PNGs go to Android's decoder.
     */
    static Bitmap decodeIosPng(File f) {
        byte[] data;
        try {
            data = Files.readAllBytes(f.toPath());
        } catch (IOException e) {
            return null;
        }
        int[] size = new int[3];
        int[] pixels = IosIcon.cgbiPixels(data, size);
        if (size[2] == 0) return BitmapFactory.decodeByteArray(data, 0, data.length);
        return pixels == null ? null : Bitmap.createBitmap(pixels, size[0], size[1], Bitmap.Config.ARGB_8888);
    }

    /** The app's icon, or a letter on a colour where its bundle had none. */
    static Bitmap icon(Context c, App app) {
        File f = iconFile(c, app.id);
        Bitmap b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
        return b != null ? b : letter(app);
    }

    private static Bitmap letter(App app) {
        int size = 192;
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        float[] hsv = {(app.id.hashCode() & 0x7FFFFFFF) % 360, 0.55f, 0.85f};
        canvas.drawColor(Color.HSVToColor(hsv));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextSize(size * 0.5f);
        p.setTextAlign(Paint.Align.CENTER);
        String l = app.name.isEmpty() ? "?" : app.name.substring(0, app.name.offsetByCodePoints(0, 1))
                .toUpperCase(Locale.ROOT);
        Rect bounds = new Rect();
        p.getTextBounds(l, 0, l.length(), bounds);
        canvas.drawText(l, size / 2f, size / 2f + bounds.height() / 2f, p);
        return b;
    }

    /**
     * The icon for Android's launcher: an adaptive icon, whose mask shows the middle two thirds,
     * so the iOS icon fills that middle and its edge colour the rest.
     */
    private static Icon launcherIcon(Context c, App app) {
        Bitmap src = icon(c, app);
        int size = 432, inner = 288;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(src.getPixel(1, src.getHeight() / 2) | 0xFF000000);
        float o = (size - inner) / 2f;
        canvas.drawBitmap(src, null, new RectF(o, o, o + inner, o + inner), new Paint(Paint.FILTER_BITMAP_FLAG));
        return Icon.createWithAdaptiveBitmap(out);
    }

    // ---- Android's launcher ----

    /** Opens the app in iOS: the intent of its launcher entry. */
    static Intent openIntent(Context c, App app) {
        return new Intent(ACTION_OPEN)
                .setClassName(c.getPackageName(), MainActivity.class.getName())
                .putExtra(EXTRA_BUNDLE, app.id)
                .putExtra(EXTRA_NAME, app.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private static ShortcutInfo shortcut(Context c, App app, int rank) {
        return new ShortcutInfo.Builder(c, SHORTCUT_PREFIX + app.id)
                .setShortLabel(app.name)
                .setLongLabel(app.name)
                .setIcon(launcherIcon(c, app))
                .setIntent(openIntent(c, app))
                .setRank(rank)
                .build();
    }

    /**
     * Every app is a dynamic shortcut (the menu of iDroid's icon, and the launcher's search) as far
     * as Android allows, and the pinned ones of removed apps are disabled.
     */
    private static void publishShortcuts(Context c, List<App> apps) {
        ShortcutManager sm = c.getSystemService(ShortcutManager.class);
        if (sm == null) return;
        try {
            // The manifest's settings shortcut takes one place.
            int room = Math.max(0, sm.getMaxShortcutCountPerActivity() - 1);
            List<ShortcutInfo> dynamic = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < apps.size(); i++) {
                App app = apps.get(i);
                ids.add(SHORTCUT_PREFIX + app.id);
                if (i < room) dynamic.add(shortcut(c, app, i));
            }
            sm.setDynamicShortcuts(dynamic);
            List<ShortcutInfo> pinnedNow = new ArrayList<>();
            List<String> gone = new ArrayList<>();
            for (ShortcutInfo s : sm.getPinnedShortcuts()) {
                if (!s.getId().startsWith(SHORTCUT_PREFIX)) continue;
                if (!ids.contains(s.getId())) gone.add(s.getId());
            }
            for (int i = 0; i < apps.size(); i++) {
                App app = apps.get(i);
                for (ShortcutInfo s : sm.getPinnedShortcuts())
                    if (s.getId().equals(SHORTCUT_PREFIX + app.id)) pinnedNow.add(shortcut(c, app, i));
            }
            if (!pinnedNow.isEmpty()) {
                sm.enableShortcuts(idsOf(pinnedNow));
                sm.updateShortcuts(pinnedNow);
            }
            if (!gone.isEmpty()) sm.disableShortcuts(gone, c.getString(R.string.app_mode_removed));
        } catch (RuntimeException e) {  // IllegalStateException when rate-limited, and the like
            Log.w(TAG, "app mode: cannot publish the launcher's shortcuts", e);
        }
    }

    private static List<String> idsOf(List<ShortcutInfo> shortcuts) {
        List<String> ids = new ArrayList<>();
        for (ShortcutInfo s : shortcuts) ids.add(s.getId());
        return ids;
    }

    private static void removeShortcuts(Context c) {
        ShortcutManager sm = c.getSystemService(ShortcutManager.class);
        if (sm == null) return;
        try {
            sm.removeAllDynamicShortcuts();
            List<String> pinned = new ArrayList<>();
            for (ShortcutInfo s : sm.getPinnedShortcuts())
                if (s.getId().startsWith(SHORTCUT_PREFIX)) pinned.add(s.getId());
            if (!pinned.isEmpty()) sm.disableShortcuts(pinned, c.getString(R.string.app_mode_off_shortcut));
        } catch (RuntimeException e) {
            Log.w(TAG, "app mode: cannot remove the launcher's shortcuts", e);
        }
    }

    /** Whether the app is on the launcher's home screen already. */
    static boolean pinned(Context c, App app) {
        ShortcutManager sm = c.getSystemService(ShortcutManager.class);
        if (sm == null) return false;
        for (ShortcutInfo s : sm.getPinnedShortcuts())
            if (s.getId().equals(SHORTCUT_PREFIX + app.id) && s.isEnabled()) return true;
        return false;
    }

    /**
     * Asks the launcher to put the app on its home screen (the launcher asks the person). From an
     * activity in the foreground only: Android refuses it from the background.
     */
    static boolean requestPin(Context c, App app) {
        ShortcutManager sm = c.getSystemService(ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) return false;
        try {
            return sm.requestPinShortcut(shortcut(c, app, 0), null);
        } catch (RuntimeException e) {
            Log.w(TAG, "app mode: cannot pin " + app.id, e);
            return false;
        }
    }

    /** The apps not offered for the home screen before, now marked offered. */
    static List<App> newlyOffered(Context c, List<App> apps) {
        Set<String> offered = new HashSet<>(prefs(c).getStringSet(OFFERED, Collections.emptySet()));
        List<App> fresh = new ArrayList<>();
        for (App a : apps) if (offered.add(a.id)) fresh.add(a);
        if (!fresh.isEmpty()) prefs(c).edit().putStringSet(OFFERED, offered).apply();
        return fresh;
    }
}
