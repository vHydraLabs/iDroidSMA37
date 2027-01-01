// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Outline;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * App mode's own screen, where iDroid's icon leads instead of iOS's Home Screen: the apps
 * installed in iOS, each opened alone in its own window (MainActivity), pinned to Android's home
 * screen or removed; and the IPA installer. It reads the cache AppMode keeps, so it works while
 * iOS is off, and refreshes it while iOS runs.
 */
public class IosAppsActivity extends Activity {
    private static final long REFRESH_MS = 4000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private GridLayout grid;
    private TextView state;
    private TextView empty;
    private boolean resumed;
    private boolean refreshing;

    private final Runnable refresh = this::refresh;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(AppLanguage.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!AppMode.on(this)) {  // turned off since: iOS, as before
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }
        float dp = getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * dp);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, pad * 2, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.app_mode_list_title);
        title.setTextSize(28);
        column.addView(title);
        state = new TextView(this);
        state.setTextSize(14);
        state.setAlpha(0.7f);
        state.setPadding(0, Math.round(4 * dp), 0, Math.round(16 * dp));
        column.addView(state);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.addView(button(R.string.ipa_pick, v -> InstallActivity.pick(this)));
        buttons.addView(button(R.string.app_mode_start, v -> startActivity(
                new Intent(AppMode.ACTION_WARM).setClass(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))));
        buttons.addView(button(R.string.settings_title, v -> startActivity(new Intent(this, SettingsActivity.class))));
        column.addView(buttons);

        empty = new TextView(this);
        empty.setText(R.string.app_mode_empty);
        empty.setAlpha(0.7f);
        empty.setPadding(0, pad, 0, 0);
        column.addView(empty);

        grid = new GridLayout(this);
        grid.setColumnCount(Math.max(3, Math.round(getResources().getConfiguration().screenWidthDp / 96f)));
        grid.setPadding(0, pad, 0, 0);
        column.addView(grid);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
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
        show(AppMode.cached(this));
        refresh();
    }

    @Override
    protected void onPause() {
        resumed = false;
        main.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        InstallActivity.picked(this, request, result, data);
    }

    /** From iOS, while it runs and this screen is up: new apps come, and removed ones go. */
    private void refresh() {
        main.removeCallbacks(refresh);
        if (!resumed) return;
        // A stopped iOS (GuestRest) is not woken for the list: the cache is what it had.
        boolean paused = GuestRest.frozen();
        boolean up = AppMode.guestReady(this) && !paused;
        CharSequence now = getString(paused ? R.string.app_mode_state_paused
                : up ? R.string.app_mode_state_running : R.string.app_mode_state_off);
        String last = AppMode.lastOpenText(this);
        state.setText(last == null ? now : now + "\n" + last);
        if (up && !refreshing) {
            refreshing = true;
            android.content.Context app = getApplicationContext();
            new Thread(() -> {
                boolean known = !AppMode.cached(app).isEmpty();
                List<AppMode.App> apps = AppMode.refresh(app);
                main.post(() -> {
                    refreshing = false;
                    if (apps == null || !resumed) return;
                    show(apps);
                    // Android lets only a foreground app ask the launcher: here, once per app that
                    // came since the list was first read (the apps there before are not asked
                    // about, one launcher dialog after the other), and one at a time.
                    List<AppMode.App> fresh = AppMode.newlyOffered(this, apps);
                    if (!known) return;
                    for (AppMode.App a : fresh) {
                        if (AppMode.pinned(this, a)) continue;
                        AppMode.requestPin(this, a);
                        break;
                    }
                });
            }, "app mode list").start();
        }
        main.postDelayed(refresh, REFRESH_MS);
    }

    private void show(List<AppMode.App> apps) {
        grid.removeAllViews();
        empty.setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
        float dp = getResources().getDisplayMetrics().density;
        int side = Math.round(64 * dp), cell = Math.round(92 * dp);
        for (AppMode.App app : apps) {
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER_HORIZONTAL);
            tile.setPadding(0, Math.round(8 * dp), 0, Math.round(8 * dp));
            ImageView icon = new ImageView(this);
            icon.setImageBitmap(AppMode.icon(this, app));
            icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            final float corner = 15 * dp;
            icon.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
                }
            });
            icon.setClipToOutline(true);
            tile.addView(icon, new LinearLayout.LayoutParams(side, side));
            TextView name = new TextView(this);
            name.setText(app.name);
            name.setTextSize(12);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            tile.addView(name, new LinearLayout.LayoutParams(cell, LinearLayout.LayoutParams.WRAP_CONTENT));
            tile.setOnClickListener(v -> startActivity(AppMode.openIntent(this, app)));
            tile.setOnLongClickListener(v -> {
                options(app);
                return true;
            });
            grid.addView(tile, new GridLayout.LayoutParams());
        }
    }

    private void options(AppMode.App app) {
        String[] items = {getString(R.string.app_mode_pin), getString(R.string.app_mode_uninstall)};
        new android.app.AlertDialog.Builder(this)
                .setTitle(app.name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        if (!AppMode.requestPin(this, app))
                            Toast.makeText(this, R.string.app_mode_pin_unsupported, Toast.LENGTH_LONG).show();
                    } else {
                        confirmUninstall(app);
                    }
                })
                .show();
    }

    private void confirmUninstall(AppMode.App app) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.app_mode_uninstall_title, app.name))
                .setMessage(R.string.app_mode_uninstall_detail)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.app_mode_uninstall, (d, w) -> {
                    if (!AppMode.guestReady(this)) {
                        Toast.makeText(this, R.string.app_mode_needs_ios, Toast.LENGTH_LONG).show();
                        return;
                    }
                    android.content.Context c = getApplicationContext();
                    new Thread(() -> {
                        String error = null;
                        try {
                            AppMode.uninstall(c, app.id);
                            //noinspection ResultOfMethodCallIgnored
                            AppMode.iconFile(c, app.id).delete();
                        } catch (java.io.IOException e) {
                            error = e.getMessage();
                        }
                        List<AppMode.App> apps = AppMode.refresh(c);
                        String said = error;
                        main.post(() -> {
                            if (said != null) Toast.makeText(this, said, Toast.LENGTH_LONG).show();
                            if (apps != null && resumed) show(apps);
                        });
                    }, "app mode uninstall").start();
                })
                .show();
    }
}
