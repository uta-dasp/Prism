// Adapted from DAS TV ListeningRoomEdges. MIT, Copyright (c) 2026 Free My TV contributors.
// See assets/licenses/das-tv.txt.
package com.prism.music.ui.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import java.nio.ByteBuffer;

/** Soft edge lighting around an unlit center, driven by the backlight's brightness envelope. */
final class TvGlowEdges {
    private static final int CONTOUR_STEPS = 32;
    private static final int RIDGES = 6, ROWS = CONTOUR_STEPS + 1;
    private static final float FEATHER = .65f;
    private static final int MOTE_COUNT = 19;
    private static final float TAU = 6.283185f;

    private final float width, height, sideDepth, endDepth;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // Each cross-section has two lit vertices and two transparent outer vertices.
    // Draw all six ridges as one indexed mesh instead of tessellating six paths per frame.
    private final Paint contourPaint = new Paint();
    private final float[] contourXY = new float[RIDGES * ROWS * 4 * 2];
    private final int[] contourColors = new int[contourXY.length];
    private final short[] contourIndices = new short[RIDGES * CONTOUR_STEPS * 3 * 6];
    private final float[] arch = new float[ROWS];
    private final int[] contourLight = new int[ROWS];
    private final float[] motes = new float[MOTE_COUNT * 4];

    private final Paint tint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF bounds = new RectF();
    private int ice;

    // A one-pixel ramp quantizes every pixel along an entire TV row/column together.
    // Bake gentle spatial dithering before 8-bit quantization. Keep it fixed to the panel,
    // taper to zero at black, and tile only across the axis perpendicular to the falloff.
    // Four native-resolution tiles per edge keep the shared alpha cache under 360 KiB.
    private static final int TILES = 4;
    private static final Bitmap SIDE = mask(596, 1080 / TILES, false, false);
    private static final Bitmap END = mask(1920 / TILES, 196, true, false);
    private static final Bitmap BLOOM = mask(320, 320, false, true);

    private static Bitmap mask(int w, int h, boolean vertical, boolean radial) {
        Bitmap result = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
        byte[] pixels = new byte[result.getByteCount()];
        int seed = 0x87231;
        for (int y = 0; y < h; y++) {
            float v = (y + .5f) / h;
            int row = y * result.getRowBytes();
            for (int x = 0; x < w; x++) {
                float u = (x + .5f) / w;
                float t = vertical ? v : u;
                if (radial) {
                    float dx = 2 * u - 1, dy = 2 * v - 1;
                    t = (float) Math.sqrt(dx * dx + dy * dy);
                    if (t >= 1f) continue;
                }
                float tail = 1f - t;
                float alpha = tail * tail * (radial ? 222f * (1f - .38f * t) : 115f);
                // The end wash runs at lower opacity, so allow slightly more variation there.
                seed ^= seed << 13;
                seed ^= seed >>> 17;
                seed ^= seed << 5;
                float noise = (seed >>> 8) * (2f / 16777216f) - 1f;
                float amplitude = Math.min(alpha, radial ? 1.25f : vertical ? 4f : 2.25f);
                pixels[row + x] = (byte) Math.round(alpha + noise * amplitude);
            }
        }
        result.copyPixelsFromBuffer(ByteBuffer.wrap(pixels));
        result.prepareToDraw();
        return result;
    }

    private static int alpha(int color, float a) {
        return (Math.round((color >>> 24) * a) << 24) | (color & 0xFFFFFF);
    }

    TvGlowEdges(float width, float height) {
        this.width = width;
        this.height = height;
        sideDepth = width * SIDE.getWidth() / 1920f;
        endDepth = height * END.getHeight() / 1080f;
        paint.setStrokeCap(Paint.Cap.ROUND);
        contourPaint.setColor(0xffffffff);
        int at = 0;
        for (int step = 0; step < ROWS; step++) {
            float t = step / (float) CONTOUR_STEPS;
            arch[step] = sin(t * 3.141593f);
            for (int ridge = 0; ridge < RIDGES; ridge++) {
                int base = (ridge * ROWS + step) * 4;
                for (int i = 0; i < 4; i++) contourXY[2 * (base + i) + 1] = height * t;
                if (step == CONTOUR_STEPS) continue;
                // Each of the three strips joins only adjacent rows of its own ridge.
                for (int strip = 0; strip < 3; strip++) {
                    int v = base + strip;
                    contourIndices[at++] = (short) v;
                    contourIndices[at++] = (short) (v + 1);
                    contourIndices[at++] = (short) (v + 4);
                    contourIndices[at++] = (short) (v + 4);
                    contourIndices[at++] = (short) (v + 1);
                    contourIndices[at++] = (short) (v + 5);
                }
            }
        }
    }

    void setPalette(int accent, int ice) {
        this.ice = ice;
        tint.setColor(accent);
        float[] stops = {0, .15f, .36f, .64f, .83f, 1};
        int[] colors = {alpha(accent, 0), alpha(accent, .26f), alpha(ice, .76f),
                alpha(accent, .51f), alpha(ice, .30f), alpha(accent, 0)};
        int i = 0;
        for (int step = 0; step < ROWS; step++) {
            float t = step / (float) CONTOUR_STEPS;
            while (t > stops[i + 1]) i++;
            contourLight[step] = androidx.core.graphics.ColorUtils.blendARGB(colors[i], colors[i + 1], (t - stops[i]) / (stops[i + 1] - stops[i]));
        }
    }

    void draw(Canvas canvas, float phase, float pulse, float[] bands, boolean immersive) {
        drawWash(canvas, SIDE, sideDepth, height / TILES, false, 48 + Math.round(160 * pulse));
        drawWash(canvas, END, width / TILES, endDepth, true, 21 + Math.round(64 * pulse));
        drawBloom(canvas, -23, height * (.52f + .16f * sin(phase * .52f)),
                sideDepth * (.81f + .19f * bands[2]), height * .49f,
                43 + Math.round(185 * pulse));
        drawBloom(canvas, width + 23, height * (.48f + .17f * sin(phase * .46f + 2.4f)),
                sideDepth * (.81f + .19f * bands[5]), height * .49f,
                43 + Math.round(185 * pulse));

        if (!immersive) return;
        drawContours(canvas, phase, pulse, bands);
        drawMotes(canvas, phase, pulse, bands);
    }

    private void drawWash(Canvas canvas, Bitmap wash, float w, float h, boolean vertical, int opacity) {
        tint.setAlpha(opacity);
        int saved = canvas.save();
        for (int side = 0; side < 2; side++) {
            if (side == 1) {
                if (vertical) canvas.scale(1, -1, 0, height / 2f);
                else canvas.scale(-1, 1, width / 2f, 0);
            }
            for (int tile = 0; tile < TILES; tile++) {
                float x = vertical ? tile * w : 0, y = vertical ? 0 : tile * h;
                bounds.set(x, y, x + w, y + h);
                canvas.drawBitmap(wash, null, bounds, tint);
            }
        }
        canvas.restoreToCount(saved);
    }

    private void drawBloom(Canvas canvas, float x, float y, float rx, float ry, int opacity) {
        tint.setAlpha(opacity);
        bounds.set(x - rx, y - ry, x + rx, y + ry);
        canvas.drawBitmap(BLOOM, null, bounds, tint);
    }

    private void drawContours(Canvas canvas, float phase, float pulse, float[] bands) {
        int vertex = 0;
        for (int ridge = 0; ridge < RIDGES; ridge++) {
            boolean mirrored = ridge >= 3;
            int layer = ridge % 3;
            float travel = mirrored ? phase * -.68f + 1.9f : phase * .64f;
            float spacing = 34 + 43 * layer;
            float half = layer == 0 ? 1.65f : .95f;
            int opacity = 57 - 10 * layer + Math.round((146 - 21 * layer) * pulse);
            for (int step = 0; step < ROWS; step++, vertex += 4) {
                float t = step / (float) CONTOUR_STEPS;
                float band = bands[Math.min(bands.length - 1, (int) (t * bands.length))];
                float drift = sin(t * 9.3f + travel - layer * .46f) * (16 + 34 * band);
                float fold = sin(t * 18.6f - travel * .79f + layer * .51f) * (9 + 13 * band);
                float x = spacing + arch[step] * (93 + drift + fold);
                if (mirrored) x = width - x;
                int p = vertex * 2;
                contourXY[p] = x - half - FEATHER;
                contourXY[p + 2] = x - half + FEATHER;
                contourXY[p + 4] = x + half - FEATHER;
                contourXY[p + 6] = x + half + FEATHER;
                int light = contourLight[step];
                int alpha = ((light >>> 24) * opacity + 127) / 255;
                int color = (light & 0x00ffffff) | (alpha << 24);
                contourColors[vertex + 1] = contourColors[vertex + 2] = color;
            }
        }
        // Canvas expects a float count for the coordinates and a short count for the indices.
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, contourXY.length, contourXY, 0,
                null, 0, contourColors, 0, contourIndices, 0, contourIndices.length, contourPaint);
    }

    private void drawMotes(Canvas canvas, float phase, float pulse, float[] bands) {
        int at = 0;
        for (int side = 0; side < 2; side++) {
            for (int i = 0; i < MOTE_COUNT; i++) {
                float seed = ((i * 7 + side * 3) % MOTE_COUNT) / (float) MOTE_COUNT;
                float drift = phase * (.022f + seed * .031f) + i * .096f + side * .41f;
                float t = drift - (float) Math.floor(drift);
                float band = bands[i % bands.length];
                float x = 27 + seed * 143 + 13 * sin(TAU * t + seed * 8) + 11 * band;
                motes[at++] = side == 0 ? x : width - x;
                motes[at++] = height * (.08f + .84f * t);
            }
        }
        paint.setColor(ice);
        paint.setAlpha(37 + Math.round(110 * pulse));
        paint.setStrokeWidth(2.4f + 1.25f * pulse);
        canvas.drawPoints(motes, paint);
    }

    private static float sin(float value) {
        return (float) Math.sin(value);
    }
}
