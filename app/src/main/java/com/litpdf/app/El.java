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
    // Text that takes the place of words already on the page
    float angle, scaleX = 1; String family = "sans-serif"; int style;
    boolean anchored, right; float ax, ay;       // the baseline start (or end, for right-to-left) stays put while typing
    int[] erase; boolean clean; float[] old; int paper = 0xffffffff;   // old: baseline x, y, length, size of the words replaced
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
        if (anchored) settle();
    }
    private TextPaint paint() {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        p.setTextSize(size); p.setColor(color); p.setTextScaleX(scaleX); p.setTypeface(android.graphics.Typeface.create(family, style));
        return p;
    }
    void relayout() {
        layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint(), Math.max(1, (int) Math.ceil(w)))
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build();
        h = layout.getHeight();
    }
    private void settle() {
        double a = Math.toRadians(angle), c = Math.cos(a), s = Math.sin(a), b = layout.getLineBaseline(0), back = right ? w : 0;
        x = (float) (ax - back * c + b * s); y = (float) (ay - back * s - b * c);
    }
    /** Upright box around the item as drawn. */
    RectF box() {
        RectF r = new RectF(0, 0, w, h);
        if (angle != 0) { android.graphics.Matrix m = new android.graphics.Matrix(); m.setRotate(angle); m.mapRect(r); }
        r.offset(x, y);
        return r;
    }
    /** Corners of the words being replaced. */
    double[] oldQuad() {
        double a = Math.toRadians(angle), c = Math.cos(a), s = Math.sin(a), t = -old[3] * .92, d = old[3] * (right ? .42 : .24),   // Arabic reaches further down
                 l = -old[3] * .05, r = old[2] + old[3] * .05;
        double[] u = {l, r, r, l}, v = {t, t, d, d}, q = new double[8];
        for (int i = 0; i < 4; i++) { q[i * 2] = old[0] + u[i] * c - v[i] * s; q[i * 2 + 1] = old[1] + u[i] * s + v[i] * c; }
        return q;
    }

    void moveBy(float dx, float dy) {
        x += dx; y += dy; ax += dx; ay += dy;
        if (type == INK) for (int i = 0; i < n; i++) pts[i] += (i & 1) == 0 ? dx : dy;
        path = null;
    }
    /** Resizes from the bottom-right corner. Text and pictures keep their proportions. */
    void resize(float dx, float dy) {
        float nw = Math.max(6, w + dx), nh = Math.max(4, h + dy);
        if (type == TEXT) {
            RectF b = box(); boolean tall = Math.abs(Math.sin(Math.toRadians(angle))) > .7;
            float k = Math.max(.2f, tall ? (b.height() + dy) / b.height() : (b.width() + dx) / b.width());
            if (size * k < 2) return;
            size *= k; w *= k; relayout(); if (anchored) settle();
        }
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
    void draw(Canvas c) { draw(c, true); }
    void draw(Canvas c, boolean hideOld) {
        Paint p = Looper() ? P : new Paint(P);
        p.setXfermode(null); p.setStyle(Paint.Style.FILL); p.setColor(color);
        switch (type) {
            case TEXT:
                if (layout == null) relayout();
                if (old != null && hideOld) {
                    double[] q = oldQuad(); Path o = new Path(); o.moveTo((float) q[0], (float) q[1]); for (int i = 2; i < 8; i += 2) o.lineTo((float) q[i], (float) q[i + 1]); o.close();
                    p.setColor(paper); c.drawPath(o, p);
                }
                c.save(); c.translate(x, y); c.rotate(angle); layout.draw(c); c.restore();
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
