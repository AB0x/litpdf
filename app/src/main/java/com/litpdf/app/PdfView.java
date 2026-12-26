package com.litpdf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scrolling, zooming page view. Each page has one screen-width picture; when zoomed in, only the visible
 * part is drawn again at full sharpness. One job runs at a time and the next is chosen from what is on
 * screen at that moment, so fast scrolling never builds up a queue.
 */
final class PdfView extends View {
    static final int VIEW = 0, SELECT = 1, SHOT = 2, MOVE = 3, PEN = 4, MARK = 5, COVER = 6, TEXT = 7, COPY = 8;

    interface Host {
        void tapped();
        void pageChanged(int page);
        void selection(El e);
        void changed();
        /** Text tool: a tap on an added item, or on the page. */
        void textAt(El e, int page, float x, float y);
        /** Copy tool: a tap, to find the picture there. */
        void pictureAt(int page, float x, float y);
        void textDrag(int page, float x0, float y0, float x1, float y1, boolean done);
        void shot(int page, RectF content);
        void firstPage();
    }
    static final class Hit { final int page; final List<RectF> boxes; Hit(int p, List<RectF> b) { page = p; boxes = b; } }

    private static final int MAX_BASE = 5_000_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint pic = new Paint(Paint.FILTER_BITMAP_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final OverScroller scroller;
    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;
    Host host;

    private Doc doc; private int gen;
    private float[] pw, ph; private boolean[] known; private int unknown;
    private double[] top; private double total;
    float zoom = 1; private double sx, sy;
    private int padTop, padBottom;
    private int startPage = -1; private boolean first;
    private boolean night;

    private final LinkedHashMap<Integer, Bitmap> base = new LinkedHashMap<>(16, .75f, true);
    private long baseBytes; private final long budget;
    private Bitmap detail; private float detailZoom; private double detailX, detailY;
    private boolean busy, scaling; private long lastMove;
    private int failedPage = -1;
    private int current = -1;

    int mode = VIEW;
    int color = 0xffd32f2f; float stroke = 2; int markColor = 0xffffee58;
    List<El> els = new ArrayList<>(); El selected;
    private final ArrayList<List<El>> undo = new ArrayList<>();
    List<Hit> hits = new ArrayList<>(); int hit = -1;
    Hit marked;                                  // text being selected
    private El drawing; private RectF frame;     // in-progress stroke or screenshot box (screen px)
    private int grab;                            // 0 none, 1 move, 2 resize, 3 page handle
    private boolean grabbed, toolOn; private float downX, downY, lastX, lastY; private int downPage; private float dpx, dpy;
    private long showHandle;

    PdfView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        setBackgroundColor(c.getColor(R.color.desk));
        label.setTextAlign(Paint.Align.CENTER); label.setTextSize(13 * dp); label.setTypeface(Ui.medium());
        line.setStyle(Paint.Style.STROKE);
        budget = Math.min(160L << 20, Math.max(40L << 20, Runtime.getRuntime().maxMemory() / 2));
        scroller = new OverScroller(c);
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            float fx, fy;
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { scaling = true; fx = d.getFocusX(); fy = d.getFocusY(); scroller.forceFinished(true); return doc != null; }
            @Override public boolean onScale(ScaleGestureDetector d) {
                sx -= d.getFocusX() - fx; sy -= d.getFocusY() - fy; fx = d.getFocusX(); fy = d.getFocusY();
                zoomTo(zoom * d.getScaleFactor(), fx, fy);
                return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector d) { scaling = false; moved(); }
        });
        scaler.setQuickScaleEnabled(false);
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { scroller.forceFinished(true); return true; }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { sx += dx; sy += dy; moved(); return true; }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                scroller.fling((int) sx, (int) sy, (int) -vx, (int) -vy, (int) minX(), (int) maxX(), (int) minY(), (int) maxY());
                postInvalidateOnAnimation();
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { if (host != null && mode != MOVE && mode != SHOT) host.tapped(); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (mode == VIEW || mode == SELECT) animateZoom(zoom > 1.3f ? 1 : 2.6f, e.getX(), e.getY());
                return true;
            }
        });
        gestures.setIsLongpressEnabled(false);   // holding a finger still never does anything
    }

    // ------------------------------------------------------------ document

    void show(Doc d, int page) {
        gen++; doc = d; failedPage = -1;
        clearBitmaps();
        int n = d.count;
        pw = new float[n]; ph = new float[n]; known = new boolean[n];
        java.util.Arrays.fill(pw, d.w0); java.util.Arrays.fill(ph, d.h0);
        known[0] = true; unknown = n - 1;
        hits = new ArrayList<>(); hit = -1; marked = null; els = new ArrayList<>(); undo.clear(); selected = null;
        startPage = Math.min(page, n - 1); current = -1; first = true; zoom = 1; sx = 0;
        relayout();
        requestJob();
    }
    Doc doc() { return doc; }
    void clearBitmaps() { base.clear(); baseBytes = 0; detail = null; }
    void bars(int t, int b) {
        if (t == padTop && b == padBottom) return;
        boolean atTop = sy <= -padTop + 1;
        padTop = t; padBottom = b;
        double was = sy;
        if (atTop) sy = -padTop;
        clamp();
        if (frame != null) frame.offset(0, (float) (was - sy));   // the frame stays on what it framed
        invalidate();
    }
    void night(boolean on) {
        night = on;
        pic.setColorFilter(on ? new ColorMatrixColorFilter(new ColorMatrix(new float[]{-.88f, 0, 0, 0, 244, 0, -.88f, 0, 0, 244, 0, 0, -.88f, 0, 244, 0, 0, 0, 1, 0})) : null);
        invalidate();
    }
    boolean night() { return night; }

    private void relayout() {
        int w = getWidth();
        if (doc == null || w == 0) return;
        double[] t = new double[doc.count + 1]; double y = 0;
        for (int i = 0; i < doc.count; i++) { t[i] = y; y += w * (double) ph[i] / pw[i] + 8 * dp; }
        t[doc.count] = y;
        top = t; total = y - 8 * dp;
        if (startPage >= 0) { sy = startPage == 0 ? -padTop : top[startPage] * zoom - padTop; if (known[startPage]) startPage = -1; }
        clamp();
    }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (doc == null) return;
        if (ow > 0 && ow != w && top != null) {
            int p = pageAt(sy + padTop); double in = (sy + padTop) / zoom - top[p];
            clearBitmaps(); zoom = 1; relayout();
            sy = top[p] + in * w / ow - padTop;
        } else relayout();
        clamp(); requestJob();
    }

    private double pageH(int i) { return getWidth() * (double) ph[i] / pw[i]; }
    /** Pixels per point for a page at the current zoom. */
    private float scale(int i) { return getWidth() * zoom / pw[i]; }
    private int pageAt(double y) {
        double v = y / zoom; int lo = 0, hi = doc.count - 1;
        while (lo < hi) { int m = (lo + hi + 1) >>> 1; if (top[m] <= v) lo = m; else hi = m - 1; }
        return lo;
    }
    int page() { return Math.max(0, current); }
    void goTo(int p, boolean smooth) {
        if (doc == null || top == null) return;
        p = Math.max(0, Math.min(p, doc.count - 1));
        scroller.forceFinished(true);
        sy = top[p] * zoom - padTop;
        moved();
    }
    private double minX() { double w = getWidth() * (double) zoom; return w <= getWidth() ? (w - getWidth()) / 2 : 0; }
    private double maxX() { double w = getWidth() * (double) zoom; return w <= getWidth() ? minX() : w - getWidth(); }
    private double minY() { double free = getHeight() - padTop - padBottom - total * zoom; return free > 0 ? -padTop - free / 2 : -padTop; }
    private double maxY() { return Math.max(minY(), total * zoom - getHeight() + padBottom); }
    private void clamp() {
        if (doc == null || top == null) return;
        sx = Math.max(minX(), Math.min(maxX(), sx)); sy = Math.max(minY(), Math.min(maxY(), sy));
    }
    private void zoomTo(float z, float fx, float fy) {
        float least = 1;
        if (getWidth() > getHeight()) least = .4f;   // landscape: allow a whole page on screen
        z = Math.max(least, Math.min(z, 24));
        double k = z / (double) zoom;
        sx = (sx + fx) * k - fx; sy = (sy + fy) * k - fy; zoom = z;
        moved();
    }
    private void animateZoom(float to, float fx, float fy) {
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(zoom, to);
        a.setDuration(200);
        a.addUpdateListener(v -> zoomTo((Float) v.getAnimatedValue(), fx, fy));
        a.start();
    }
    private void moved() { if (mode == COPY && !toolOn) frame = null; lastMove = SystemClock.uptimeMillis(); showHandle = lastMove; clamp(); invalidate(); requestJob(); }
    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) { sx = scroller.getCurrX(); sy = scroller.getCurrY(); moved(); postInvalidateOnAnimation(); }
    }

    // ------------------------------------------------------------ rendering jobs

    private final Runnable again = this::requestJob;
    static double baseScale(double w, double h) { return Math.min(1, Math.min(Math.sqrt(MAX_BASE / (w * h)), 4096 / Math.max(w, h))); }
    private float baseScale(int p) { return (float) baseScale(getWidth(), pageH(p)); }

    void requestJob() {
        main.removeCallbacks(again);
        if (doc == null || top == null || getWidth() == 0 || doc.isClosed()) return;
        if (doc.early != null) { Doc.Picture o = doc.early; doc.early = null; if (o.forWidth == getWidth()) { keep(o); invalidate(); } }
        if (busy) return;
        int a = pageAt(sy), b = pageAt(sy + getHeight());
        // The page nearest the middle first, then its neighbours.
        int mid = pageAt(sy + getHeight() / 2.0);
        if (!has(mid)) { renderBase(mid); return; }
        for (int i = a; i <= b; i++) if (!has(i)) { renderBase(i); return; }
        boolean blurry = false;
        for (int i = a; i <= b; i++) if (zoom > baseScale(i) * 1.04f) blurry = true;
        if (blurry && !detailCovers()) {
            long wait = scaling ? 120 : lastMove + 70 - SystemClock.uptimeMillis();
            if (wait > 0) { main.postDelayed(again, wait); return; }
            renderDetail(a, b);
            return;
        }
        if (unknown > 0) { measure(mid); return; }
        for (int i : new int[]{b + 1, a - 1, b + 2}) if (i >= 0 && i < doc.count && !has(i)) { renderBase(i); return; }
    }
    private boolean has(int i) { return base.containsKey(i) || i == failedPage; }

    private void renderBase(int i) {
        busy = true;
        final int g = gen; final Doc d = doc; final int vw = getWidth();
        Doc.IO.post(() -> {
            final Doc.Picture o = d.isClosed() ? null : Doc.picture(d.r, i, vw);
            main.postAtFrontOfQueue(() -> {
                busy = false;
                if (g != gen) { requestJob(); return; }
                if (o == null) failedPage = i; else if (vw == getWidth()) keep(o);
                invalidate(); requestJob();
            });
        });
    }
    private void keep(Doc.Picture o) {
        size(o.page, o.w, o.h);
        base.put(o.page, o.b); baseBytes += o.b.getAllocationByteCount();
        for (Iterator<Map.Entry<Integer, Bitmap>> it = base.entrySet().iterator(); baseBytes > budget && base.size() > 4 && it.hasNext(); ) { baseBytes -= it.next().getValue().getAllocationByteCount(); it.remove(); }
        if (first) { first = false; if (host != null) host.firstPage(); }
    }

    /** Learns a page's true size, keeping what is on screen where it is. */
    private void size(int i, float w, float h) {
        if (known[i]) return;
        known[i] = true; unknown--;
        if (w == pw[i] && h == ph[i]) { if (startPage == i) startPage = -1; return; }
        int p = pageAt(sy + padTop); double in = sy - top[p] * zoom;
        pw[i] = w; ph[i] = h;
        relayout();
        if (startPage < 0) { sy = top[p] * zoom + in; clamp(); }
        detail = null;
    }
    private void measure(int from) {
        busy = true;
        final int g = gen; final Doc d = doc; final boolean[] k = known; final int n = d.count;
        Doc.IO.post(() -> {
            final List<float[]> out = new ArrayList<>();
            long end = SystemClock.uptimeMillis() + 12;
            for (int s = 0; s < n && SystemClock.uptimeMillis() < end; s++) {
                int i = (from + s) % n;
                if (k[i]) continue;
                if (d.isClosed()) break;
                try (PdfRenderer.Page p = d.r.openPage(i)) { out.add(new float[]{i, p.getWidth(), p.getHeight()}); } catch (RuntimeException e) { out.add(new float[]{i, d.w0, d.h0}); }
            }
            main.post(() -> {
                busy = false;
                if (g == gen) {
                    boolean diff = false;
                    int p = pageAt(sy + padTop); double in = sy - top[p] * zoom;
                    for (float[] f : out) {
                        int i = (int) f[0];
                        if (known[i]) continue;
                        known[i] = true; unknown--;
                        if (f[1] != pw[i] || f[2] != ph[i]) { pw[i] = f[1]; ph[i] = f[2]; diff = true; }
                    }
                    if (diff) { relayout(); if (startPage < 0) { sy = top[p] * zoom + in; clamp(); } detail = null; invalidate(); }
                }
                requestJob();
            });
        });
    }

    private boolean detailCovers() {
        if (detail == null || Math.abs(detailZoom / zoom - 1) > .002f) return false;
        double r = getWidth() * (double) zoom, b = total * zoom;
        return detailX <= Math.max(0, sx) + 1 && detailY <= Math.max(0, sy) + 1
                && detailX + detail.getWidth() >= Math.min(r, sx + getWidth()) - 1 && detailY + detail.getHeight() >= Math.min(b, sy + getHeight()) - 1;
    }
    private static final class Part { int page; float sx, sy, x, y; Rect clip; }

    /** Which pages fall in a box (in zoomed content pixels), and how to draw them there. */
    private List<Part> parts(double x, double y, int w, int h, float z) {
        List<Part> l = new ArrayList<>();
        float vw = getWidth() * z;
        for (int i = 0; i < doc.count; i++) {
            double t = top[i] * z - y, hh = pageH(i) * z;
            if (t + hh <= 0) continue;
            if (t >= h) break;
            Part p = new Part(); p.page = i; p.sx = vw / pw[i]; p.sy = (float) (hh / ph[i]); p.x = (float) -x; p.y = (float) t;
            p.clip = new Rect(Math.max(0, (int) Math.floor(-x)), Math.max(0, (int) Math.floor(t)), Math.min(w, (int) Math.ceil(-x + vw)), Math.min(h, (int) Math.ceil(t + hh)));
            if (!p.clip.isEmpty()) l.add(p);
        }
        return l;
    }
    private static Bitmap render(Doc d, List<Part> ps, int w, int h, int back, boolean print) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        if (back != 0) b.eraseColor(back);
        Canvas c = new Canvas(b); Paint white = new Paint(); white.setColor(0xffffffff);
        for (Part p : ps) { c.drawRect(p.clip, white); Doc.draw(d.r, p.page, b, p.sx, p.sy, p.x, p.y, p.clip, print); }
        return b;
    }
    private void renderDetail(int a, int b) {
        busy = true;
        double cw = getWidth() * (double) zoom, ch = total * zoom;
        double mx = getWidth() * .15, my = getHeight() * .15;
        final double x0 = Math.floor(Math.max(0, sx - mx)), y0 = Math.floor(Math.max(0, sy - my));
        final int w = (int) Math.max(1, Math.min(cw, sx + getWidth() + mx) - x0), h = (int) Math.max(1, Math.min(ch, sy + getHeight() + my) - y0);
        final float z = zoom; final int g = gen; final Doc d = doc; final double[] layout = top;
        final List<Part> ps = parts(x0, y0, w, h, z);
        Doc.IO.post(() -> {
            Bitmap r = null;
            try { if (!d.isClosed()) { r = render(d, ps, w, h, 0, false); r.prepareToDraw(); } } catch (RuntimeException | OutOfMemoryError e) { Log.w("litPDF", "detail", e); }
            final Bitmap fr = r;
            main.post(() -> {
                busy = false;
                if (g == gen && layout == top && fr != null) { detail = fr; detailZoom = z; detailX = x0; detailY = y0; invalidate(); }
                if (fr != null) requestJob();
            });
        });
    }

    // ------------------------------------------------------------ drawing

    @Override protected void onDraw(Canvas c) {
        if (doc == null || top == null) return;
        int vw = getWidth(), vh = getHeight();
        int a = pageAt(sy), b = pageAt(sy + vh);
        RectF r = new RectF();
        for (int i = a; i <= b; i++) {
            place(i, r);
            fill.setColor(night ? 0xff0b0b0b : 0xffffffff);
            c.drawRect(r, fill);
            Bitmap m = base.get(i);
            if (m != null) c.drawBitmap(m, null, r, pic);
            else if (i == failedPage) { label.setColor(0xff888888); c.drawText("This page could not be drawn", r.centerX(), Math.max(r.top + 40 * dp, vh / 2f), label); }
        }
        if (detail != null && zoom > .9f) {
            double k = zoom / (double) detailZoom; float x = (float) (detailX * k - sx), y = (float) (detailY * k - sy);
            r.set(x, y, x + (float) (detail.getWidth() * k), y + (float) (detail.getHeight() * k));
            c.drawBitmap(detail, null, r, pic);
        }
        for (int i = a; i <= b; i++) {
            place(i, r);
            c.save(); c.clipRect(r); c.translate(r.left, r.top); c.scale(scale(i), scale(i));
            for (int k = 0; k < hits.size(); k++) if (hits.get(k).page == i) boxes(c, hits.get(k), k == hit ? 0x99ff9800 : 0x55ffc107);
            if (marked != null && marked.page == i) boxes(c, marked, 0x5522a58c);
            paint(c, i);
            c.restore();
        }
        if (selected != null) {
            RectF s = screen(selected);
            line.setColor(getContext().getColor(R.color.accent)); line.setStrokeWidth(1.5f * dp);
            s.inset(-3 * dp, -3 * dp); c.drawRect(s, line);
            fill.setColor(line.getColor()); c.drawCircle(s.right, s.bottom, 9 * dp, fill);
            fill.setColor(0xffffffff); c.drawCircle(s.right, s.bottom, 4 * dp, fill);
        }
        if (frame != null) {
            fill.setColor(0x66000000);
            c.drawRect(0, 0, vw, frame.top, fill); c.drawRect(0, frame.bottom, vw, vh, fill);
            c.drawRect(0, frame.top, frame.left, frame.bottom, fill); c.drawRect(frame.right, frame.top, vw, frame.bottom, fill);
            line.setColor(0xffffffff); line.setStrokeWidth(2 * dp); c.drawRect(frame, line);
        }
        handle(c);
        int now = pageAt(sy + padTop + (vh - padTop - padBottom) * .4);
        if (now != current) { current = now; if (host != null) host.pageChanged(now); }
    }
    private void boxes(Canvas c, Hit h, int col) { fill.setColor(col); for (RectF b : h.boxes) c.drawRect(b, fill); }
    private void paint(Canvas c, int page) {
        for (El e : els) if (e.page == page && e.type != El.TEXT) e.draw(c);
        for (El e : els) if (e.page == page && e.type == El.TEXT) e.draw(c);
        if (drawing != null && drawing.page == page) drawing.draw(c);
    }
    private void place(int i, RectF r) {
        float l = (float) -sx, t = (float) (top[i] * zoom - sy);
        r.set(l, t, l + getWidth() * zoom, t + (float) (pageH(i) * zoom));
    }
    RectF screen(El e) {
        RectF r = new RectF(), b = e.box(); place(e.page, r); float s = scale(e.page);
        return new RectF(r.left + b.left * s, r.top + b.top * s, r.left + b.right * s, r.top + b.bottom * s);
    }
    private boolean handleUsable() { return doc != null && doc.count > 2 && mode == VIEW && maxY() - minY() > getHeight() * 1.5; }
    private float handleY() { float t = padTop + 28 * dp, b = getHeight() - padBottom - 28 * dp; return t + (float) ((sy - minY()) / Math.max(1, maxY() - minY())) * (b - t); }
    private void handle(Canvas c) {
        long age = SystemClock.uptimeMillis() - showHandle;
        if (!handleUsable() || (age > 1500 && grab != 3)) return;
        float y = handleY(), x = getWidth() - 4 * dp;
        String s = (page() + 1) + " / " + doc.count;
        float w = label.measureText(s) + 24 * dp;
        fill.setColor(grab == 3 ? getContext().getColor(R.color.accent) : 0xcc26302d);
        c.drawRoundRect(x - w, y - 16 * dp, x, y + 16 * dp, 16 * dp, 16 * dp, fill);
        label.setColor(grab == 3 ? getContext().getColor(R.color.onAccent) : 0xffffffff);
        c.drawText(s, x - w / 2, y + 4.5f * dp, label);
        if (grab != 3) postInvalidateDelayed(1550 - age);
    }

    // ------------------------------------------------------------ touch

    private boolean locate(float x, float y) {
        if (doc == null || top == null) return false;
        downPage = pageAt(sy + y);
        RectF r = new RectF(); place(downPage, r);
        dpx = (x - r.left) / scale(downPage); dpy = (y - r.top) / scale(downPage);
        return r.contains(x, y);
    }
    private float px(float x) { RectF r = new RectF(); place(downPage, r); return Math.max(0, Math.min(pw[downPage], (x - r.left) / scale(downPage))); }
    private float py(float y) { RectF r = new RectF(); place(downPage, r); return Math.max(0, Math.min(ph[downPage], (y - r.top) / scale(downPage))); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (doc == null || top == null) return false;
        scaler.onTouchEvent(e);
        int act = e.getActionMasked();
        if (e.getPointerCount() > 1) {   // two fingers always move and zoom, whatever the tool
            if (toolOn) { toolOn = false; drawing = null; frame = null; grab = 0; invalidate(); }
            grabbed = true;
            return true;
        }
        if (act == MotionEvent.ACTION_DOWN) {
            grabbed = false; toolOn = false; grab = 0;
            downX = lastX = e.getX(); downY = lastY = e.getY();
            if (handleUsable() && SystemClock.uptimeMillis() - showHandle < 1500 && downX > getWidth() - 72 * dp && Math.abs(downY - handleY()) < 30 * dp) { grab = 3; scroller.forceFinished(true); invalidate(); return true; }
            boolean on = locate(downX, downY);
            if (mode == MOVE) {
                if (selected != null) {
                    RectF s = screen(selected);
                    if (Math.hypot(downX - s.right, downY - s.bottom) < 26 * dp) grab = 2;
                    else { s.inset(-8 * dp, -8 * dp); if (s.contains(downX, downY)) grab = 1; }
                }
                if (grab == 0) {
                    El f = null;
                    for (El x : els) { RectF s = screen(x); s.inset(-8 * dp, -8 * dp); if (s.contains(downX, downY)) f = x; }
                    if (f != null) { select(f); grab = 1; }
                }
                if (grab != 0) { toolOn = true; downPage = selected.page; pending = snapshot(); return true; }
            } else if (mode != VIEW && mode != TEXT && (on || mode == SHOT)) {
                toolOn = true;
                if (mode == PEN) { drawing = new El(El.INK, downPage); drawing.color = color; drawing.stroke = stroke; drawing.point(dpx, dpy); }
                else if (mode == MARK || mode == COVER) { drawing = new El(mode == MARK ? El.MARK : El.COVER, downPage); drawing.color = mode == MARK ? markColor : paper(downPage, dpx, dpy); drawing.x = dpx; drawing.y = dpy; }
                invalidate();
                return true;
            }
        }
        if (grab == 3) {
            if (act == MotionEvent.ACTION_MOVE) {
                float t = padTop + 28 * dp, b = getHeight() - padBottom - 28 * dp;
                sy = minY() + (maxY() - minY()) * Math.max(0, Math.min(1, (e.getY() - t) / (b - t)));
                moved();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) { grab = 0; showHandle = SystemClock.uptimeMillis(); invalidate(); }
            return true;
        }
        if (toolOn) { tool(e, act); return true; }
        if (grabbed) { if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) grabbed = false; return true; }   // the finger left after a pinch
        if (mode == TEXT && act == MotionEvent.ACTION_UP && Math.hypot(e.getX() - downX, e.getY() - downY) < 10 * dp && locate(downX, downY)) {
            El f = null;
            for (El x : els) if (x.type == El.TEXT) { RectF s = screen(x); s.inset(-6 * dp, -6 * dp); if (s.contains(downX, downY)) f = x; }
            host.textAt(f, downPage, dpx, dpy);
        }
        if (mode == MOVE && act == MotionEvent.ACTION_UP && Math.hypot(e.getX() - downX, e.getY() - downY) < 10 * dp) select(null);
        gestures.onTouchEvent(e);
        return true;
    }

    private List<El> pending;
    private void tool(MotionEvent e, int act) {
        float x = e.getX(), y = e.getY();
        boolean up = act == MotionEvent.ACTION_UP, end = up || act == MotionEvent.ACTION_CANCEL;
        boolean far = Math.hypot(x - downX, y - downY) > 6 * dp;
        if (mode == MOVE) {
            float s = scale(selected.page);
            if (act == MotionEvent.ACTION_MOVE && (pending == null || far)) {
                if (pending != null) { push(pending); pending = null; }
                if (grab == 1) selected.moveBy((x - lastX) / s, (y - lastY) / s);
                else selected.resize((x - lastX) / s, (y - lastY) / s);
                lastX = x; lastY = y;
                invalidate();
            }
            if (end) { toolOn = false; grab = 0; pending = null; host.selection(selected); }
            return;
        }
        if (mode == PEN) {
            for (int i = 0; i < e.getHistorySize(); i++) drawing.point(px(e.getHistoricalX(i)), py(e.getHistoricalY(i)));
            drawing.point(px(x), py(y));
        } else if (mode == MARK || mode == COVER) {
            float ax = Math.min(dpx, px(x)), ay = Math.min(dpy, py(y));
            drawing.w = Math.abs(px(x) - dpx); drawing.h = Math.abs(py(y) - dpy); drawing.x = ax; drawing.y = ay;
        } else if (mode == SHOT || mode == COPY) {
            if (mode == SHOT || far) frame = new RectF(Math.min(downX, x), Math.min(downY, y), Math.max(downX, x), Math.max(downY, y));
        } else if (mode == SELECT) {
            if (far) host.textDrag(downPage, dpx, dpy, px(x), py(y), end);
            else if (up) { marked = null; host.textDrag(downPage, dpx, dpy, dpx, dpy, true); }
        }
        if (end) {
            toolOn = false;
            El d = drawing; drawing = null;
            if (up && d != null && (d.type == El.INK || d.w > 2 && d.h > 2)) add(d);
            if (mode == COPY && up && !far) { frame = null; host.pictureAt(downPage, dpx, dpy); }
            else if ((mode == SHOT || mode == COPY) && up) {
                if (mode == COPY) { RectF r = new RectF(); place(downPage, r); if (frame == null || !frame.intersect(r)) { frame = null; invalidate(); return; } }
                if (!far) { RectF r = new RectF(); locate(downX, downY); place(downPage, r); frame = r; }   // a tap takes the whole page
                RectF f = new RectF((float) ((frame.left + sx) / zoom), (float) ((frame.top + sy) / zoom), (float) ((frame.right + sx) / zoom), (float) ((frame.bottom + sy) / zoom));
                if (frame.width() > 8 * dp && frame.height() > 8 * dp) host.shot(downPage, f); else frame = null;
            }
        }
        invalidate();
    }

    // ------------------------------------------------------------ edits

    void mode(int m) { mode = m; frame = null; drawing = null; if (m != MOVE) select(null); if (m != SELECT) marked = null; invalidate(); }
    /** Frames a box given in page points, as if it had been dragged. */
    void frame(int page, RectF b) {
        RectF r = new RectF(); place(page, r); float s = scale(page);
        RectF f = new RectF(r.left + b.left * s, r.top + b.top * s, r.left + b.right * s, r.top + b.bottom * s);
        if (!f.intersect(r)) return;
        frame = f; invalidate();
        host.shot(page, new RectF((float) ((f.left + sx) / zoom), (float) ((f.top + sy) / zoom), (float) ((f.right + sx) / zoom), (float) ((f.bottom + sy) / zoom)));
    }
    /** Points per content unit, to size a copied piece like the original. */
    float points(int page) { return pw[page] / getWidth(); }
    void clearFrame() { frame = null; invalidate(); }
    void select(El e) { if (selected == e) return; selected = e; invalidate(); if (host != null) host.selection(e); }
    List<El> snapshot() { List<El> l = new ArrayList<>(); for (El e : els) l.add(e.copy()); return l; }
    private void push(List<El> s) { undo.add(s); if (undo.size() > 60) undo.remove(0); if (host != null) host.changed(); }
    /** Call before changing an item. */
    void remember() { push(snapshot()); }
    void add(El e) { remember(); els.add(e); invalidate(); host.changed(); }
    void remove(El e) { remember(); els.remove(e); select(null); invalidate(); host.changed(); }
    boolean canUndo() { return !undo.isEmpty(); }
    void undo() { if (undo.isEmpty()) return; els = undo.remove(undo.size() - 1); select(null); invalidate(); host.changed(); }

    float pageWidth(int p) { return pw[p]; }
    float pageHeight(int p) { return ph[p]; }
    /** Middle of what is on screen, as a page position. */
    float[] centre() { locate(getWidth() / 2f, padTop + (getHeight() - padTop - padBottom) / 2f); return new float[]{downPage, Math.max(0, Math.min(pw[downPage], dpx)), Math.max(0, Math.min(ph[downPage], dpy))}; }
    float visibleWidth(int p) { return getWidth() / scale(p); }

    /** Background colour of the page near a point: the most common shade around it. */
    int paper(int page, float x, float y) {
        Bitmap b = base.get(page);
        if (b == null) return 0xffffffff;
        float k = b.getWidth() / pw[page]; int cx = (int) (x * k), cy = (int) (y * k), best = 0xffffffff, most = 0;
        android.util.SparseIntArray n = new android.util.SparseIntArray();
        for (int j = -12; j <= 12; j += 2) for (int i = -12; i <= 12; i += 2) {
            int u = cx + i, v = cy + j;
            if (u < 0 || v < 0 || u >= b.getWidth() || v >= b.getHeight()) continue;
            int c = b.getPixel(u, v) | 0xff000000, t = n.get(c) + 1;
            n.put(c, t); if (t > most) { most = t; best = c; }
        }
        return best;
    }

    /** Draws a content box again at high resolution, with any unsaved additions. */
    void capture(RectF f, float most, Ui.Done<Bitmap> done) {
        float z = (float) Math.min(Math.min(Math.max(zoom, 3000 / Math.max(f.width(), f.height())), most), Math.sqrt(16e6 / (f.width() * f.height())));
        final int w = Math.max(1, Math.round(f.width() * z)), h = Math.max(1, Math.round(f.height() * z));
        final List<Part> ps = parts(f.left * z, f.top * z, w, h, z);
        final Doc d = doc;
        Doc.IO.post(() -> {
            Bitmap r = null;
            try { r = render(d, ps, w, h, 0xffffffff, true); } catch (RuntimeException | OutOfMemoryError e) { Log.w("litPDF", "capture", e); }
            final Bitmap b = r;
            main.post(() -> {
                if (b != null) {
                    b.setHasAlpha(false);
                    Canvas c = new Canvas(b);
                    for (Part p : ps) { c.save(); c.clipRect(p.clip); c.translate(p.x, p.y); c.scale(p.sx, p.sy); paint(c, p.page); c.restore(); }
                }
                done.got(b);
            });
        });
    }

    void showBox(int page, RectF b) {
        if (top == null) return;
        float s = scale(page); double y = top[page] * zoom + b.centerY() * s, x = b.centerX() * s;
        scroller.forceFinished(true);
        if (y < sy + padTop + 40 * dp || y > sy + getHeight() - padBottom - 40 * dp) sy = y - padTop - (getHeight() - padTop - padBottom) * .35;
        if (x < sx + 20 * dp || x > sx + getWidth() - 20 * dp) sx = x - getWidth() / 2.0;
        moved();
    }
    /** Brings a line being typed into view, zooming in when it would be too small to read. */
    void focus(int page, RectF b, float size, boolean right) {
        if (top == null) return;
        scroller.forceFinished(true);
        float px = size * scale(page), want = 15 * dp;
        if (px < want) { zoom = Math.min(24, zoom * want / px); detail = null; }
        float s = scale(page), room = getWidth() - 32 * dp; double x = b.left * s, w = b.width() * s;
        sy = top[page] * zoom + b.centerY() * s - padTop - (getHeight() - padTop - padBottom) * .4;
        if (px < want || x < sx || x + w > sx + getWidth()) sx = w > room ? (right ? x + w + 16 * dp - getWidth() : x - 16 * dp) : x + w / 2 - getWidth() / 2.0;
        moved();
    }
    boolean ready() { return top != null; }
    /** Screen-size pictures already made, for the page grid. */
    Bitmap cached(int page) { return base.get(page); }
}
