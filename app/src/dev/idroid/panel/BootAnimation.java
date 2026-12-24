// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;

/**
 * What the panel shows while the guest system is not there yet: Hydra 18's picture coming
 * together. The body rises, three necks grow out of it, a head opens at the end of each,
 * and "18" shows on the body; after that the heads blink and sway while it waits. The app's
 * icon is this picture (tools/gen_logo.py, which has the same shapes).
 *
 * The picture is a function of the time alone and is drawn in its own units: it is at most
 * WIDTH wide, its middle at x = 0, y grows downwards.
 */
final class BootAnimation {
    /** Seconds after which the story has been told; from then on the picture only idles. */
    static final float INTRO = 4.3f;
    /** The picture's width and how far it reaches above and below the origin. */
    static final float WIDTH = 232, TOP = -150, BOTTOM = 74;

    private static final int TEAL = 0xFF2EC4B6, WHITE = 0xFFF5F5F7;

    private static final float NECK_WIDTH = 30, HEAD = 26, EYE = 6, EYE_DX = 10, EYE_DY = -3;
    private static final float[][] HEADS = {{-78, -86}, {0, -118}, {78, -86}};
    private static final float DIGIT_WIDTH = 7;

    // The story, in seconds. The necks grow one after another, the middle one first.
    private static final float BODY_IN = 0.6f;
    private static final float[] GROW = {1.0f, 0.5f, 1.5f};
    private static final float GROWTH = 1.1f;
    private static final float SHOW = 3.1f, SHOWN = 3.7f;
    private static final float BLINK_EVERY = 4.2f, BREATH = 2.8f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path body = new Path(), digits = new Path(), part = new Path();
    private final PathMeasure[] necks = new PathMeasure[3];
    private final float[] tip = new float[2];

    BootAnimation() {
        body.moveTo(-72, 74);
        body.cubicTo(-72, 28, -40, -4, 0, -4);
        body.cubicTo(40, -4, 72, 28, 72, 74);
        body.close();
        necks[0] = neck(-36, 30, -80, 10, -92, -30, -78, -86);
        necks[1] = neck(0, 10, -18, -30, 18, -70, 0, -118);
        necks[2] = neck(36, 30, 80, 10, 92, -30, 78, -86);
        digits.moveTo(-22, 30);
        digits.lineTo(-12, 22);
        digits.lineTo(-12, 60);
        digits.addCircle(13, 31, 9, Path.Direction.CW);
        digits.addCircle(13, 50, 10, Path.Direction.CW);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
    }

    private static PathMeasure neck(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3) {
        Path p = new Path();
        p.moveTo(x0, y0);
        p.cubicTo(x1, y1, x2, y2, x3, y3);
        return new PathMeasure(p, false);
    }

    /** Draws the picture at `t` seconds, its origin at (cx, cy), `unit` pixels to a unit. */
    void draw(Canvas c, float cx, float cy, float unit, float t) {
        c.save();
        c.translate(cx, cy);
        c.scale(unit, unit);
        float in = smooth(seg(t, 0, BODY_IN));
        float breath = t < INTRO ? 0 : 0.5f - 0.5f * (float) Math.cos(2 * Math.PI * (t - INTRO) / BREATH);

        for (int i = 0; i < 3; i++) {
            float grown = smooth(seg(t, GROW[i], GROW[i] + GROWTH));
            if (grown <= 0) continue;
            float length = necks[i].getLength() * grown;
            part.rewind();
            necks[i].getSegment(0, length, part, true);
            necks[i].getPosTan(length, tip, null);
            stroke.setColor(TEAL);
            stroke.setStrokeWidth(NECK_WIDTH);
            c.drawPath(part, stroke);
            drawHead(c, t, i, tip[0], tip[1] - 2 * breath, grown);
        }

        // The body is in front of where the necks begin.
        c.save();
        c.translate(0, (1 - in) * 20);
        fill.setColor(TEAL);
        fill.setAlpha((int) (255 * in));
        c.drawPath(body, fill);
        float show = smooth(seg(t, SHOW, SHOWN));
        if (show > 0) {
            stroke.setColor(WHITE);
            stroke.setAlpha((int) (255 * show * (1 - 0.22f * breath)));
            stroke.setStrokeWidth(DIGIT_WIDTH);
            c.drawPath(digits, stroke);
        }
        c.restore();
        c.restore();
    }

    /** A head at (x, y), as large as its neck is grown; its eyes open once it is up. */
    private void drawHead(Canvas c, float t, int i, float x, float y, float grown) {
        float size = 0.55f + 0.45f * grown;
        fill.setColor(TEAL);
        c.drawCircle(x, y, HEAD * size, fill);
        float open = smooth(seg(t, GROW[i] + GROWTH, GROW[i] + GROWTH + 0.25f));
        if (t >= INTRO) {  // one head after another blinks
            float blink = Math.abs((t + i * BLINK_EVERY / 3) % BLINK_EVERY - BLINK_EVERY / 2);
            if (blink < 0.08f) open = smooth(blink / 0.08f);
        }
        if (open <= 0) return;
        fill.setColor(WHITE);
        for (int side = -1; side <= 1; side += 2)
            c.drawOval(x + side * EYE_DX - EYE, y + EYE_DY - EYE * open, x + side * EYE_DX + EYE, y + EYE_DY + EYE * open,
                    fill);
    }

    private static float seg(float t, float from, float to) {
        return Math.max(0, Math.min(1, (t - from) / (to - from)));
    }

    private static float smooth(float u) {
        return u * u * (3 - 2 * u);
    }
}
