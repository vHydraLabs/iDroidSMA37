// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.graphics.Canvas;
import android.graphics.Paint;

/** The two uprights of the Hydra 16 mark grow towards one another, then the crossbar joins them. */
final class BootAnimation {
    static final float INTRO = 1.5f;
    static final float WIDTH = 44, TOP = -25, BOTTOM = 25;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);

    BootAnimation() {
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeWidth(13);
    }

    /** Coordinates match ic_launcher_foreground.xml with the origin translated to its centre. */
    void draw(Canvas canvas, float cx, float cy, float unit, float t) {
        canvas.save();
        canvas.translate(cx, cy);
        canvas.scale(unit, unit);
        float left = ease(t / 0.62f);
        float right = ease((t - 0.12f) / 0.62f);
        float join = ease((t - 0.53f) / 0.52f);
        stroke.setColor(0xFF45E3CF);
        stroke.setAlpha((int) (255 * left));
        canvas.drawLine(-15.5f, -18.5f, -15.5f, -18.5f + 37 * left, stroke);
        stroke.setColor(0xFFB6A0FF);
        stroke.setAlpha((int) (255 * right));
        canvas.drawLine(15.5f, 18.5f, 15.5f, 18.5f - 37 * right, stroke);
        stroke.setColor(0xFFF6FAFF);
        stroke.setAlpha((int) (255 * Math.min(1, 3 * join)));
        canvas.drawLine(-15.5f, 5.5f, -15.5f + 31 * join, 5.5f - 11 * join, stroke);
        canvas.restore();
    }

    private static float ease(float t) {
        float x = Math.max(0, Math.min(1, t));
        return x * x * (3 - 2 * x);
    }
}
