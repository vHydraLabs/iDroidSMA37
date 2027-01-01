// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/**
 * Takes over the iOS installed in the project's iDroid (package dev.idroid.panel), so that this
 * fork, a different app under its own name and signature, needs no download or install of its
 * own. Android gives no app another's data; but the project's app is debuggable, so the shell
 * user (Shizuku, started by wireless debugging on the phone itself) reaches it with run-as, and
 * root does directly. The copy is tools/ios-copy.c's, which keeps the extended attributes the
 * guest needs; the other app is stopped first, and its own copy is left as it was.
 *
 * It takes as much room again as the iOS it copies, until the other app is uninstalled.
 */
final class ImportOfficial {
    private static final String TAG = "Hydra";
    static final String OFFICIAL = "dev.idroid.panel";
    private static final String STAGING = ".hydra-import";
    private static final String EXE = "libhydraioscopy.so";
    /** Room that must stay free besides the copy, for the system and the guest's first start. */
    private static final long MARGIN = 1L << 30;

    enum Access { SHIZUKU, ROOT, SHIZUKU_NOT_GRANTED, NONE }

    enum Phase { IDLE, STOPPING, MEASURING, COPYING, PLACING, DONE, FAILED }

    /** What the copy is doing, read by ImportActivity; one at a time. */
    static final class Status {
        volatile Phase phase = Phase.IDLE;
        volatile long done;
        volatile long total;
        volatile long need;
        volatile long free;
        volatile String error;
    }

    static final Status status = new Status();
    private static Thread worker;

    private ImportOfficial() { }

    static boolean officialInstalled(Context c) {
        if (OFFICIAL.equals(c.getPackageName())) return false;
        try {
            c.getPackageManager().getPackageInfo(OFFICIAL, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Whether the setup guide offers it: the other app is there, and this one has no iOS yet. */
    static boolean offered(Context c) {
        return officialInstalled(c) && !Kernel.hasFirmware(c);
    }

    static Access access() {
        if (HostPrivilege.isShizukuGranted()) return Access.SHIZUKU;
        if (HostPrivilege.hasSuBinary()) return Access.ROOT;
        if (HostPrivilege.isShizukuRunning()) return Access.SHIZUKU_NOT_GRANTED;
        return Access.NONE;
    }

    static Intent uninstallOfficial() {
        return new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + OFFICIAL));
    }

    static synchronized boolean running() {
        return worker != null && worker.isAlive();
    }

    static synchronized void start(Context context) {
        if (running()) return;
        Context c = context.getApplicationContext();
        status.phase = Phase.STOPPING;
        status.done = status.total = status.need = status.free = 0;
        status.error = null;
        worker = new Thread(() -> {
            try {
                run(c);
                status.phase = Phase.DONE;
            } catch (Exception e) {
                Log.w(TAG, "import from " + OFFICIAL + " failed", e);
                status.error = e.getMessage() != null ? e.getMessage() : e.toString();
                status.phase = Phase.FAILED;
                FirmwareInstall.deleteTree(new File(c.getFilesDir(), STAGING));
            }
        }, "import iOS");
        worker.start();
    }

    private static void run(Context c) throws Exception {
        Access a = access();
        if (a != Access.SHIZUKU && a != Access.ROOT) throw new IOException(c.getString(R.string.import_no_access));
        String exe = new File(c.getApplicationInfo().nativeLibraryDir, EXE).getPath();
        if (!new File(exe).canExecute()) throw new IOException("no " + exe);
        int user = android.os.Process.myUid() / 100000;
        File files = c.getFilesDir();
        File staging = new File(files, STAGING);
        FirmwareInstall.deleteTree(staging);  // an earlier one, cut short

        // The other app and its iOS, which are its processes, stop: nothing changes during the copy.
        exec(a, "am force-stop --user " + user + " " + OFFICIAL);

        status.phase = Phase.MEASURING;
        String sized = exec(a, other(a, user, exe, "size")).trim();
        String[] parts = sized.split("\\s+");
        long size;
        try {
            size = Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            throw new IOException("size: " + sized);
        }
        if (parts.length < 2 || Long.parseLong(parts[1]) == 0)
            throw new IOException(c.getString(R.string.import_nothing));
        status.total = size;
        status.need = size + MARGIN;
        status.free = new StatFs(files.getPath()).getAvailableBytes();
        if (status.free < status.need)
            throw new IOException(c.getString(R.string.import_no_room, Setup.bytes(status.need), Setup.bytes(status.free)));

        status.phase = Phase.COPYING;
        Process recv = new ProcessBuilder(exe, "recv", staging.getPath(), OFFICIAL, c.getPackageName()).start();
        Remote send = remote(a, other(a, user, exe, "send"));
        StringBuilder errors = new StringBuilder();
        Thread sendErr = drain(send.err(), errors, "send");
        Thread recvErr = drain(recv.getErrorStream(), errors, "recv");
        Thread pump = new Thread(() -> {
            byte[] buf = new byte[1 << 20];
            try (InputStream in = send.out(); OutputStream out = recv.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (IOException e) {
                Log.w(TAG, "import: the stream broke", e);
            }
        }, "import stream");
        pump.start();
        String last = "";
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(recv.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = lines.readLine()) != null; ) {
                last = line;
                if (line.startsWith("p ")) status.done = Long.parseLong(line.substring(2).trim());
            }
        }
        int recvExit = recv.waitFor();
        pump.join();
        int sendExit = send.waitFor();
        sendErr.join(1000);
        recvErr.join(1000);
        if (sendExit != 0 || recvExit != 0 || !last.startsWith("done ")) {
            String why;
            synchronized (errors) { why = errors.toString().trim(); }
            throw new IOException(why.isEmpty() ? "send " + sendExit + ", recv " + recvExit : why);
        }

        // In place: what it brought goes where the project's app had it, in place of anything this
        // app made meanwhile (no iOS: nothing of value).
        status.phase = Phase.PLACING;
        File trash = Kernel.trash(c);
        String[] names = staging.list();
        if (names == null) throw new IOException("cannot list " + staging);
        for (String name : names) {
            File to = new File(files, name);
            if (to.exists() || java.nio.file.Files.isSymbolicLink(to.toPath())) {
                trash.mkdirs();
                if (!to.renameTo(new File(trash, "before-import-" + name + "-" + System.nanoTime())))
                    throw new IOException("cannot move " + to + " aside");
            }
            if (!new File(staging, name).renameTo(to)) throw new IOException("cannot move " + name + " into place");
        }
        FirmwareInstall.deleteTree(staging);
        FirmwareInstall.deleteTree(trash);
        if (!Kernel.hasFirmware(c)) throw new IOException(c.getString(R.string.import_nothing));
    }

    /** The copier's command for the other app's files: as that app (run-as), or root's. */
    private static String other(Access a, int user, String exe, String mode) {
        if (a == Access.ROOT) return q(exe) + " " + mode + " " + q("/data/user/" + user + "/" + OFFICIAL + "/files");
        return "run-as " + OFFICIAL + (user != 0 ? " --user " + user : "") + " " + q(exe) + " " + mode + " files";
    }

    private static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    // ---- a command as the shell user (Shizuku) or root ----

    interface Remote {
        InputStream out();
        InputStream err();
        int waitFor() throws Exception;
    }

    private static Remote remote(Access a, String cmd) throws Exception {
        if (a == Access.ROOT) {
            Process p = new ProcessBuilder("su", "-c", cmd).start();
            p.getOutputStream().close();
            return new Remote() {
                public InputStream out() { return p.getInputStream(); }
                public InputStream err() { return p.getErrorStream(); }
                public int waitFor() throws Exception { return p.waitFor(); }
            };
        }
        IShizukuService service = IShizukuService.Stub.asInterface(Shizuku.getBinder());
        if (service == null) throw new IOException("Shizuku is not running");
        IRemoteProcess p = service.newProcess(new String[] {"/system/bin/sh", "-c", cmd}, null, null);
        try {
            new ParcelFileDescriptor.AutoCloseOutputStream(p.getOutputStream()).close();
        } catch (Exception ignored) { }
        InputStream out = new ParcelFileDescriptor.AutoCloseInputStream(p.getInputStream());
        InputStream err = new ParcelFileDescriptor.AutoCloseInputStream(p.getErrorStream());
        return new Remote() {
            public InputStream out() { return out; }
            public InputStream err() { return err; }
            public int waitFor() throws Exception { return p.waitFor(); }
        };
    }

    /** Runs a short command to its end: its output, or its error as an exception. */
    private static String exec(Access a, String cmd) throws Exception {
        Remote r = remote(a, cmd);
        StringBuilder err = new StringBuilder();
        Thread e = drain(r.err(), err, null);
        StringBuilder out = new StringBuilder();
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(r.out(), StandardCharsets.UTF_8))) {
            for (String line; (line = lines.readLine()) != null; ) out.append(line).append('\n');
        }
        int exit = r.waitFor();
        e.join(1000);
        if (exit != 0) {
            String why;
            synchronized (err) { why = err.toString().trim(); }
            throw new IOException(cmd.split(" ")[0] + ": " + (why.isEmpty() ? "exit " + exit : why));
        }
        return out.toString();
    }

    /** Keeps the last few KiB of a stream's text, for the error shown. */
    private static Thread drain(InputStream in, StringBuilder into, String who) {
        Thread t = new Thread(() -> {
            try (BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                for (String line; (line = lines.readLine()) != null; ) {
                    Log.w(TAG, "import" + (who != null ? " " + who : "") + ": " + line);
                    synchronized (into) {
                        into.append(line).append('\n');
                        if (into.length() > 4096) into.delete(0, into.length() - 4096);
                    }
                }
            } catch (IOException ignored) { }
        }, "import log");
        t.start();
        return t;
    }
}
