package com.litpdf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;

import java.util.Arrays;

/** Something added on top of a page. All positions are page points from the top-left corner. */
final class El implements Cloneable {
    static final int TEXT = 0, IMAGE = 1, INK = 2, MARK = 3, COVER = 4;
    final int type; final int page;
    float x, y, w, h;
    int color = 0xff000000;
    String text; float size = 14;
    Bitmap image;
    float[] pts = new float[64]; int n; float stroke = 2;
    private StaticLayout layout; private Path path; private int pathN; private RectF pathBox;

    El(int type, int page) { this.type = type; this.page = page; }

    El copy() {
        try {
            El e = (El) clone();
            e.pts = pts == null ? null : Arrays.copyOf(pts, pts.length);
            e.path = null; e.layout = null;
            return e;
        } catch (CloneNotSupportedException x) { throw new AssertionError(x); }
    }
    void point(float px, float py) {
        if (n + 2 > pts.length) pts = Arrays.copyOf(pts, pts.length * 2);
        pts[n++] = px; pts[n++] = py;
        float l = n == 2 ? px : Math.min(x, px), t = n == 2 ? py : Math.min(y, py);
        float r = n == 2 ? px : Math.max(x + w, px), b = n == 2 ? py : Math.max(y + h, py);
        x = l; y = t; w = r - l; h = b - t;
    }
    /** Picks a box as wide as the longest line, limited to the given width. */
    void fitText(float max) {
        TextPaint p = paint();
        float best = 1;
        for (String l : text.split("\n", -1)) best = Math.max(best, p.measureText(l));
        w = Math.min(max, best + size * .2f);
        relayout();
    }
    private TextPaint paint() {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        p.setTextSize(size); p.setColor(color);
        return p;
    }
    void relayout() {
        layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint(), Math.max(1, (int) Math.ceil(w)))
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build();
        h = layout.getHeight();
    }
    RectF box() { return new RectF(x, y, x + w, y + h); }

    void moveBy(float dx, float dy) {
        x += dx; y += dy;
        if (type == INK) for (int i = 0; i < n; i++) pts[i] += (i & 1) == 0 ? dx : dy;
        path = null;
    }
    /** Resizes from the bottom-right corner. Text and pictures keep their proportions. */
    void resize(float nw, float nh) {
        nw = Math.max(6, nw); nh = Math.max(4, nh);
        if (type == TEXT) { float k = nw / w; size = Math.max(3, size * k); w = nw; relayout(); }
        else if (type == IMAGE) { h *= nw / w; w = nw; }
        else if (type == INK) {
            float kx = w > 1 ? nw / w : 1, ky = h > 1 ? nh / h : 1;
            for (int i = 0; i + 1 < n; i += 2) { pts[i] = x + (pts[i] - x) * kx; pts[i + 1] = y + (pts[i + 1] - y) * ky; }
            if (w > 1) w = nw; if (h > 1) h = nh;
            path = null;
        } else { w = nw; h = nh; }
    }

    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final PorterDuffXfermode MULTIPLY = new PorterDuffXfermode(PorterDuff.Mode.MULTIPLY);

    /** Main thread or a bitmap being exported; the canvas is already scaled to points. */
    void draw(Canvas c) {
        Paint p = Looper() ? P : new Paint(P);
        p.setXfermode(null); p.setStyle(Paint.Style.FILL); p.setColor(color);
        switch (type) {
            case TEXT:
                if (layout == null) relayout();
                c.save(); c.translate(x, y); layout.draw(c); c.restore();
                break;
            case IMAGE: p.setColor(0xff000000); c.drawBitmap(image, null, box(), p); break;
            case MARK: p.setXfermode(MULTIPLY); c.drawRect(x, y, x + w, y + h, p); p.setXfermode(null); break;
            case COVER: c.drawRect(x, y, x + w, y + h, p); break;
            default:
                if (path == null || pathN != n) {
                    path = new Path(); pathN = n;
                    path.moveTo(pts[0], pts[1]);
                    if (n < 4) path.lineTo(pts[0] + .01f, pts[1]);
                    for (int i = 2; i + 1 < n; i += 2) path.quadTo(pts[i - 2], pts[i - 1], (pts[i - 2] + pts[i]) / 2, (pts[i - 1] + pts[i + 1]) / 2);
                    if (n >= 4) path.lineTo(pts[n - 2], pts[n - 1]);
                }
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(stroke); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
                c.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
        }
    }
    private static boolean Looper() { return android.os.Looper.myLooper() == android.os.Looper.getMainLooper(); }
}
