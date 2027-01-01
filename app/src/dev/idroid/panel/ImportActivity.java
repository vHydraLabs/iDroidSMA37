// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The setup guide's way to the iOS already installed in the project's iDroid (ImportOfficial):
 * what it takes, Shizuku's permission, the copy and its progress, and then the other app's
 * uninstall, which gives back the room the copy took.
 */
public class ImportActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView access;
    private TextView state;
    private ProgressBar bar;
    private Button grant;
    private Button start;
    private Button uninstall;
    private Button finish;
    private boolean resumed;

    private final Runnable tick = this::show;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(AppLanguage.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        float dp = getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * dp);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, pad * 2, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.import_title);
        title.setTextSize(26);
        column.addView(title);
        column.addView(words(getString(R.string.import_body), dp));
        access = words("", dp);
        column.addView(access);
        grant = button(R.string.import_grant, v -> {
            if (!HostPrivilege.requestShizukuOrOpenManager(this))
                startActivity(new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://shizuku.rikka.app/guide/setup/")));
        });
        column.addView(grant);
        start = button(R.string.import_start, v -> {
            ImportOfficial.start(this);
            show();
        });
        column.addView(start);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setPadding(0, pad, 0, 0);
        column.addView(bar);
        state = words("", dp);
        column.addView(state);
        uninstall = button(R.string.import_uninstall, v -> startActivity(ImportOfficial.uninstallOfficial()));
        column.addView(uninstall);
        finish = button(R.string.import_continue, v -> finish());
        column.addView(finish);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
    }

    private TextView words(String s, float dp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15);
        t.setPadding(0, Math.round(12 * dp), 0, 0);
        return t;
    }

    private Button button(int label, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(onClick);
        return b;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        show();
    }

    @Override
    protected void onPause() {
        resumed = false;
        main.removeCallbacks(tick);
        super.onPause();
    }

    private void show() {
        main.removeCallbacks(tick);
        if (!resumed) return;
        ImportOfficial.Status s = ImportOfficial.status;
        ImportOfficial.Phase p = s.phase;
        boolean busy = ImportOfficial.running();
        boolean done = p == ImportOfficial.Phase.DONE && Kernel.hasFirmware(this);
        boolean official = ImportOfficial.officialInstalled(this);
        ImportOfficial.Access a = ImportOfficial.access();
        boolean can = a == ImportOfficial.Access.SHIZUKU || a == ImportOfficial.Access.ROOT;

        access.setText(a == ImportOfficial.Access.SHIZUKU ? R.string.import_access_shizuku
                : a == ImportOfficial.Access.ROOT ? R.string.import_access_root
                : a == ImportOfficial.Access.SHIZUKU_NOT_GRANTED ? R.string.import_access_grant
                : R.string.import_access_none);
        grant.setVisibility(!can && !busy && !done ? View.VISIBLE : View.GONE);
        start.setVisibility(!busy && !done && official ? View.VISIBLE : View.GONE);
        start.setEnabled(can);
        start.setText(p == ImportOfficial.Phase.FAILED ? R.string.retry : R.string.import_start);
        if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        bar.setVisibility(busy ? View.VISIBLE : View.GONE);
        bar.setIndeterminate(p != ImportOfficial.Phase.COPYING || s.total <= 0);
        if (s.total > 0) bar.setProgress((int) Math.min(1000, s.done * 1000 / s.total));
        switch (p) {
            case STOPPING: state.setText(R.string.import_stopping); break;
            case MEASURING: state.setText(R.string.import_measuring); break;
            case COPYING:
                state.setText(getString(R.string.import_copying, Setup.bytes(s.done), Setup.bytes(s.total)));
                break;
            case PLACING: state.setText(R.string.import_placing); break;
            case DONE: state.setText(done ? R.string.import_done : R.string.import_nothing); break;
            case FAILED: state.setText(getString(R.string.import_failed, s.error)); break;
            default: state.setText(official ? "" : getString(R.string.import_no_official));
        }
        uninstall.setVisibility(done && official ? View.VISIBLE : View.GONE);
        finish.setVisibility(done || !official ? View.VISIBLE : View.GONE);
        main.postDelayed(tick, busy ? 500 : 1500);
    }
}
