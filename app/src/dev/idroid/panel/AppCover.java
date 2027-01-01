// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * What app mode's window shows where iOS is not showing the app: its icon and name on black,
 * over the panel, while iOS boots, while it brings the app to the front, and as the window goes,
 * so that the Home Screen under it is never seen. It takes every touch while it is up.
 */
final class AppCover extends FrameLayout {
    private final ImageView icon;
    private final TextView name;
    private final TextView status;
    private final ProgressBar progress;

    AppCover(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        setClickable(true);  // the panel below gets no touch through it
        float dp = c.getResources().getDisplayMetrics().density;
        LinearLayout column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        icon = new ImageView(c);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        final float corner = 22 * dp;
        icon.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
            }
        });
        icon.setClipToOutline(true);
        int side = Math.round(96 * dp);
        column.addView(icon, new LinearLayout.LayoutParams(side, side));
        name = new TextView(c);
        name.setTextColor(Color.WHITE);
        name.setTextSize(20);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nameParams.topMargin = Math.round(16 * dp);
        column.addView(name, nameParams);
        progress = new ProgressBar(c);
        progress.setIndeterminate(true);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                Math.round(28 * dp), Math.round(28 * dp));
        progressParams.topMargin = Math.round(24 * dp);
        column.addView(progress, progressParams);
        status = new TextView(c);
        status.setTextColor(0xB3FFFFFF);
        status.setTextSize(14);
        status.setGravity(Gravity.CENTER);
        int pad = Math.round(32 * dp);
        status.setPadding(pad, Math.round(12 * dp), pad, 0);
        column.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        addView(column, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    /** Covers the window at once, for the app (or, with a null icon, for iOS itself). */
    void show(Bitmap appIcon, CharSequence appName, CharSequence what) {
        animate().cancel();
        setAlpha(1f);
        setVisibility(VISIBLE);
        icon.setVisibility(appIcon != null ? VISIBLE : GONE);
        if (appIcon != null) icon.setImageBitmap(appIcon);
        name.setText(appName);
        progress.setVisibility(VISIBLE);
        status.setText(what);
    }

    /** What the wait is at now, with the spinner still turning. */
    void status(CharSequence what) {
        if (progress.getVisibility() == VISIBLE) status.setText(what);
    }

    /** Something went wrong: said, with no spinner. */
    void fail(CharSequence why) {
        progress.setVisibility(GONE);
        status.setText(why);
    }

    /** The app is in front: the cover fades away. */
    void reveal() {
        if (getVisibility() != VISIBLE) return;
        animate().alpha(0f).setDuration(120).withEndAction(() -> setVisibility(GONE)).start();
    }

    boolean up() {
        return getVisibility() == VISIBLE && getAlpha() > 0f;
    }
}
