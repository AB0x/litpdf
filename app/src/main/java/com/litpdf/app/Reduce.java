package com.litpdf.app;

import android.app.Activity;
import android.graphics.pdf.PdfRenderer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.litpdf.core.Pdf;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Choose a resolution and see the resulting file size before doing anything. Sizes come from really re-encoding samples. */
final class Reduce {
    interface Go { void run(boolean flat, int dpi, int quality, boolean grey); }
    private static final int LOW = 36, HIGH = 600;
    private static final int[] QUALITY = {45, 68, 85};

    private final Activity a; private final Doc d; private final float[][] sizes; private final Go go;
    private final Ui.Sheet s; private final TextView now, dpiLabel, size, diff, note; private final SeekBar bar; private final LinearLayout modes, quality, presets; private final TextView greyChip, start;
    private final Handler main = new Handler(Looper.getMainLooper()), wait = new Handler(Looper.getMainLooper()); private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private boolean flat, grey, moving; private int dpi = 110, q = 1; private volatile int run;
    // touched only on bg
    private Pdf pdf; private List<Pdf.Image> images; private long rest; private PdfRenderer renderer; private final Map<Long, Long> known = new HashMap<>();
    private boolean looked; private int best;   // main thread

    Reduce(Activity a, Doc d, float[][] sizes, boolean flat, Go go) {
        this.a = a; this.d = d; this.sizes = sizes; this.flat = flat; this.go = go;
        if (flat) dpi = 150;
        s = new Ui.Sheet(a, "Reduce size", null);
        now = Ui.text(a, "Now " + Ui.size(d.size) + ". Checking the pictures…", 14, R.color.soft); now.setLineSpacing(0, 1.15f); s.box.addView(now);
        modes = row(14); chip(modes, "Keep text", () -> { this.flat = false; refresh(); }); chip(modes, "Pages as images", () -> { this.flat = true; refresh(); });
        LinearLayout h = row(16); h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(Ui.text(a, "Target resolution", 15, R.color.ink), new LinearLayout.LayoutParams(0, -2, 1));
        dpiLabel = Ui.button(a, "", false, v -> Ui.ask(a, "Target resolution", LOW + " to " + HIGH + " dpi", String.valueOf(dpi), InputType.TYPE_CLASS_NUMBER, "Set", t -> { try { set(Integer.parseInt(t.trim())); } catch (NumberFormatException ignored) { } }));
        dpiLabel.setPadding(Ui.dp(a, 14), Ui.dp(a, 7), Ui.dp(a, 14), Ui.dp(a, 7)); dpiLabel.setContentDescription("Type a resolution"); h.addView(dpiLabel);
        bar = new SeekBar(a); bar.setMax(1000); bar.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10)); s.box.addView(bar, -1, -2);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) { if (user) { double v = LOW * Math.pow(HIGH / (double) LOW, p / 1000.0); dpi = (int) (Math.round(v / 5) * 5); label(); later(); } }
            @Override public void onStartTrackingTouch(SeekBar b) { moving = true; }
            @Override public void onStopTrackingTouch(SeekBar b) { moving = false; later(); }
        });
        presets = row(2); for (int v : new int[]{72, 100, 150, 200, 300}) chip(presets, String.valueOf(v), () -> set(v));
        LinearLayout ql = row(14); ql.addView(Ui.text(a, "Picture quality", 15, R.color.ink));
        quality = row(6); String[] n = {"Low", "Medium", "High"}; for (int i = 0; i < 3; i++) { int k = i; chip(quality, n[i], () -> { q = k; refresh(); }); }
        greyChip = Ui.button(a, "", false, v -> { grey = !grey; refresh(); }); greyChip.setTextSize(14); LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, -2); gp.topMargin = Ui.dp(a, 8); s.box.addView(greyChip, gp);
        size = Ui.text(a, "…", 26, R.color.ink); size.setTypeface(Ui.medium()); size.setPadding(0, Ui.dp(a, 16), 0, 0); s.box.addView(size);
        diff = Ui.text(a, "", 14, R.color.soft); s.box.addView(diff);
        note = Ui.text(a, "", 13.5f, R.color.soft); note.setLineSpacing(0, 1.15f); note.setPadding(0, Ui.dp(a, 6), 0, 0); s.box.addView(note);
        LinearLayout end = row(14);
        end.addView(Ui.button(a, "Cancel", false, v -> s.d.dismiss()), new LinearLayout.LayoutParams(0, -2, 1));
        start = Ui.button(a, "", true, v -> { s.d.dismiss(); go.run(this.flat, dpi, QUALITY[q], grey); }); LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1); sp.setMarginStart(Ui.dp(a, 10)); end.addView(start, sp);
        s.d.setOnDismissListener(x -> { run++; main.removeCallbacksAndMessages(null); wait.removeCallbacksAndMessages(null); bg.execute(() -> { if (renderer != null) renderer.close(); }); bg.shutdown(); });
        s.show(); set(dpi);
        bg.execute(this::look);
    }
    private LinearLayout row(int top) { LinearLayout l = new LinearLayout(a); LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = Ui.dp(a, top); s.box.addView(l, p); return l; }
    private void chip(LinearLayout l, String t, Runnable r) {
        TextView c = Ui.button(a, t, false, v -> r.run()); c.setTextSize(14); c.setPadding(0, Ui.dp(a, 9), 0, Ui.dp(a, 9));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1); if (l.getChildCount() > 0) p.setMarginStart(Ui.dp(a, 6)); l.addView(c, p);
    }
    private void mark(ViewGroup l, int on) {
        for (int i = 0; i < l.getChildCount(); i++) { TextView c = (TextView) l.getChildAt(i); boolean y = i == on; c.setSelected(y); c.setTextColor(a.getColor(y ? R.color.onAccent : R.color.accent)); c.setBackground(Ui.press(a, Ui.round(a.getColor(y ? R.color.accent : R.color.accentSoft), Ui.dp(a, 14)), Ui.dp(a, 14))); }
    }
    private void set(int v) { dpi = Math.max(LOW, Math.min(HIGH, v)); bar.setProgress((int) Math.round(1000 * Math.log(dpi / (double) LOW) / Math.log(HIGH / (double) LOW))); refresh(); }
    private void label() { dpiLabel.setText(dpi + " dpi"); int[] v = {72, 100, 150, 200, 300}; int on = -1; for (int i = 0; i < 5; i++) if (v[i] == dpi) on = i; mark(presets, on); }
    private void refresh() {
        label(); mark(modes, flat ? 1 : 0); mark(quality, q);
        greyChip.setVisibility(flat ? View.VISIBLE : View.GONE); greyChip.setText(grey ? "Greyscale  ·  tap for colour" : "Colour  ·  tap for greyscale");
        start.setText(flat ? "Convert" : "Reduce");
        note.setText(flat ? "Every page becomes a picture. Text can no longer be selected, searched or edited."
                : looked && best == 0 ? "This file has no pictures to reduce: it is made of text and lines. Use Pages as images instead."
                : looked && dpi >= best ? "The target is at or above the current resolution, so only the quality setting makes a difference." : "Text and lines stay sharp and selectable. Only pictures lose detail.");
        later();
    }
    private void later() {
        int k = ++run; size.setAlpha(.45f); wait.removeCallbacksAndMessages(null);
        wait.postDelayed(() -> { boolean f = flat, g = grey; int v = dpi, u = QUALITY[q]; if (!bg.isShutdown()) bg.execute(() -> estimate(k, f, v, u, g)); }, moving ? 250 : 80);
    }

    /** Reads the current state of the file: how many pictures, how heavy, at what resolution. */
    private void look() {
        String t; int top = 0;
        try {
            pdf = d.parse(a, false); images = pdf.images((x, y) -> !bg.isShutdown());
            long sum = 0; double w = 0, lo = 1e9, hi = 0; int n = 0;
            for (Pdf.Image i : images) { sum += i.bytes; if (i.dpi > 0) { w += i.dpi * i.bytes; lo = Math.min(lo, i.dpi); hi = Math.max(hi, i.dpi); n++; } }
            if (n == 0) t = "Now " + Ui.size(d.size) + ", " + d.count + (d.count == 1 ? " page" : " pages") + ", no pictures inside.\nIt is only text and lines, so there is no resolution to lower unless pages become images.";
            else {
                top = (int) Math.round(hi);
                t = "Now " + Ui.size(d.size) + ". " + n + (n == 1 ? " picture takes " : " pictures take ") + Ui.size(sum) + " of it.\nCurrent resolution: " + (hi - lo < hi * .08 ? Math.round(hi) + " dpi" : Math.round(w / Math.max(1, sum)) + " dpi on average (" + Math.round(lo) + " to " + Math.round(hi) + ")");
            }
            rest = pdf.rest(images, (x, y) -> !bg.isShutdown());
        } catch (IOException | RuntimeException | OutOfMemoryError e) { Log.w("litPDF", "look", e); images = null; t = "Now " + Ui.size(d.size) + ". The pictures inside could not be read, so use Pages as images."; }
        final int ft = top; final String tx = t; final boolean none = images == null || images.isEmpty();
        main.post(() -> { now.setText(tx); looked = true; best = ft; if (none) flat = true; refresh(); });
    }

    private void estimate(int k, boolean f, int v, int quality, boolean g) {
        if (k != run) return;
        long r = -1;
        try {
            if (f) {
                if (renderer == null) renderer = d.another();
                r = Ops.guessFlat(renderer, d.count, sizes, v, quality, g, () -> k != run);
            } else if (images != null) {
                Pdf.Codec c = Ops.codec(a, quality); long sum = rest, end = SystemClock.uptimeMillis() + 5000; double px = 0, by = 0;
                for (int i = 0; i < images.size(); i++) {
                    if (k != run) return;
                    Pdf.Image m = images.get(i); long key = (long) i << 32 | (long) v << 8 | quality; Long z = known.get(key);
                    if (z == null && SystemClock.uptimeMillis() < end) { z = pdf.shrunk(m, v, c); known.put(key, z); }
                    double p = Pdf.pixels(m, v);
                    if (z == null) z = Math.min(m.bytes, (long) (p * by / Math.max(1, px)));   // out of time: go by the ones already measured
                    else { px += p; by += z; }
                    sum += z;
                }
                r = sum;
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) { Log.w("litPDF", "estimate", e); }
        final long fr = r;
        Log.i("litPDF", "ESTIMATE " + (f ? "images" : "keep") + " " + v + " dpi q" + quality + " = " + fr);
        main.post(() -> {
            if (k != run) return;
            size.setAlpha(1);
            if (fr < 0) { size.setText("Size unknown"); diff.setText(""); return; }
            size.setText("About " + Ui.size(fr));
            long p = Math.round(100.0 * fr / d.size); diff.setText(p < 98 ? (100 - p) + "% smaller than now" : p <= 102 ? "About the same as now" : p < 300 ? (p - 100) + "% larger than now" : Math.round(p / 100.0) + " times larger than now");
            diff.setTextColor(a.getColor(p < 98 ? R.color.accent : R.color.danger));
        });
    }
}
