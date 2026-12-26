package com.litpdf.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** Small toolkit: all screens are built in code, which avoids layout inflation at start-up. */
final class Ui {
    interface Text { void got(String s); }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }
    static int col(Context c, int id) { return c.getColor(id); }

    static TextView text(Context c, CharSequence s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(sp); t.setTextColor(col(c, color));
        return t;
    }
    static Typeface medium() { return Typeface.create("sans-serif-medium", Typeface.NORMAL); }

    static GradientDrawable round(int color, float r) { GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(r); return g; }
    static RippleDrawable press(Context c, android.graphics.drawable.Drawable bg, float r) {
        return new RippleDrawable(ColorStateList.valueOf(col(c, R.color.ink) & 0xffffff | 0x22000000), bg, round(Color.WHITE, r));
    }

    static ImageView icon(Context c, int res, String label, View.OnClickListener l) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setImageTintList(ColorStateList.valueOf(col(c, R.color.ink)));
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setContentDescription(label);
        v.setTooltipText(label);
        v.setBackground(press(c, null, dp(c, 24)));
        v.setOnClickListener(l);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 46), dp(c, 48)));
        return v;
    }

    /** Icon above a word, for bottom bars. */
    static LinearLayout tool(Context c, int res, String label, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.VERTICAL); b.setGravity(Gravity.CENTER);
        ImageView i = new ImageView(c);
        i.setImageResource(res);
        TextView t = text(c, label, 11, R.color.ink);
        t.setMaxLines(1); t.setGravity(Gravity.CENTER); t.setPadding(0, dp(c, 3), 0, 0);
        b.addView(i, dp(c, 24), dp(c, 24)); b.addView(t);
        b.setBackground(press(c, null, dp(c, 14)));
        b.setOnClickListener(l);
        b.setContentDescription(label);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, dp(c, 58), 1));
        active(b, false);
        return b;
    }
    static void active(LinearLayout tool, boolean on) {
        Context c = tool.getContext();
        int k = col(c, on ? R.color.accent : R.color.ink);
        ((ImageView) tool.getChildAt(0)).setImageTintList(ColorStateList.valueOf(k));
        ((TextView) tool.getChildAt(1)).setTextColor(k);
        tool.setBackground(press(c, on ? round(col(c, R.color.accentSoft), dp(c, 14)) : null, dp(c, 14)));
        tool.setSelected(on);
    }

    static TextView button(Context c, String s, boolean primary, View.OnClickListener l) {
        TextView t = text(c, s, 15, primary ? R.color.onAccent : R.color.accent);
        t.setTypeface(medium()); t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 18), dp(c, 12), dp(c, 18), dp(c, 12));
        t.setBackground(press(c, round(col(c, primary ? R.color.accent : R.color.accentSoft), dp(c, 14)), dp(c, 14)));
        t.setOnClickListener(l);
        return t;
    }

    static void toast(Context c, String s) { Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_LONG).show(); }

    static String size(long b) {
        if (b < 1024) return b + " B";
        if (b < 1 << 20) return Math.round(b / 1024f) + " KB";
        return String.format(Locale.ROOT, b < 100L << 20 ? "%.1f MB" : "%.0f MB", b / 1048576f);
    }

    /** Bottom sheet with a title and rows. */
    static final class Sheet {
        final Dialog d; final LinearLayout box; final Context c;
        Sheet(Context c, String title, String sub) {
            this.c = c;
            d = new Dialog(c);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            int p = dp(c, 20);
            box.setPadding(p, p, p, dp(c, 16));
            if (title != null) {
                TextView t = text(c, title, 19, R.color.ink); t.setTypeface(medium());
                t.setMaxLines(2); t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                box.addView(t);
            }
            if (sub != null) { TextView t = text(c, sub, 14, R.color.soft); t.setPadding(0, dp(c, 4), 0, 0); t.setLineSpacing(0, 1.15f); box.addView(t); }
            space(10);
        }
        Sheet space(int h) { box.addView(new View(c), 1, dp(c, h)); return this; }
        Sheet row(int icon, String title, String sub, Runnable r) {
            LinearLayout l = new LinearLayout(c);
            l.setGravity(Gravity.CENTER_VERTICAL);
            l.setPadding(dp(c, 6), dp(c, 10), dp(c, 6), dp(c, 10));
            l.setMinimumHeight(dp(c, 52));
            if (icon != 0) {
                ImageView i = new ImageView(c); i.setImageResource(icon);
                i.setImageTintList(ColorStateList.valueOf(col(c, icon == R.drawable.ic_trash ? R.color.danger : R.color.accent)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24)); lp.setMarginEnd(dp(c, 16));
                l.addView(i, lp);
            }
            LinearLayout v = new LinearLayout(c); v.setOrientation(LinearLayout.VERTICAL);
            v.addView(text(c, title, 16, icon == R.drawable.ic_trash ? R.color.danger : R.color.ink));
            if (sub != null) v.addView(text(c, sub, 13, R.color.soft));
            l.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
            l.setBackground(press(c, null, dp(c, 12)));
            l.setOnClickListener(x -> { d.dismiss(); r.run(); });
            box.addView(l, -1, -2);
            return this;
        }
        /** Row of equal buttons; the last one is the main action. */
        Sheet buttons(Object... labelAndAction) {
            space(8);
            LinearLayout l = new LinearLayout(c);
            for (int i = 0; i < labelAndAction.length; i += 2) {
                Runnable r = (Runnable) labelAndAction[i + 1];
                TextView b = button(c, (String) labelAndAction[i], i + 2 == labelAndAction.length, v -> { d.dismiss(); if (r != null) r.run(); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                if (i > 0) lp.setMarginStart(dp(c, 10));
                l.addView(b, lp);
            }
            box.addView(l, -1, -2);
            return this;
        }
        Sheet show() {
            ScrollView s = new ScrollView(c);
            s.addView(box);
            s.setBackground(round(col(c, R.color.bar), dp(c, 24)));
            s.setClipToOutline(true);
            d.setContentView(s);
            Window w = d.getWindow();
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.setGravity(Gravity.BOTTOM);
            WindowManager.LayoutParams a = w.getAttributes();
            a.width = Math.min(c.getResources().getDisplayMetrics().widthPixels - dp(c, 16), dp(c, 520));
            a.height = -2; a.y = dp(c, 8);
            w.setAttributes(a);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (!((Activity) c).isFinishing()) d.show();
            return this;
        }
    }

    static EditText field(Context c, String value, boolean multi) {
        EditText e = new EditText(c);
        e.setText(value); e.setTextSize(17); e.setTextColor(col(c, R.color.ink));
        e.setBackground(round(col(c, R.color.bg), dp(c, 12)));
        e.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | (multi ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        e.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        if (multi) { e.setMinLines(2); e.setMaxLines(8); e.setGravity(Gravity.TOP | Gravity.START); }
        return e;
    }
    static Sheet ask(Context c, String title, String sub, String value, int input, String ok, Text r) {
        Sheet s = new Sheet(c, title, sub);
        EditText e = field(c, value, (input & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0);
        if (input != 0) e.setInputType(input);
        e.setSelection(e.length());
        s.box.addView(e, -1, -2);
        s.buttons("Cancel", null, ok, (Runnable) () -> r.got(e.getText().toString()));
        if ((input & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0) {
            e.setImeOptions(EditorInfo.IME_ACTION_DONE);
            e.setOnEditorActionListener((v, a, k) -> { s.d.dismiss(); r.got(e.getText().toString()); return true; });
        }
        s.show();
        s.d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        e.requestFocus();
        return s;
    }

    /** Runs long work off the main thread behind a cancellable progress sheet. */
    interface Work<T> { T run(Job j) throws Exception; }
    interface Done<T> { void got(T t); }
    static final class Job implements com.litpdf.core.Pdf.Progress {
        volatile boolean cancelled; private final Activity a; private final ProgressBar bar; private long last;
        Job(Activity a, ProgressBar b) { this.a = a; bar = b; }
        @Override public boolean at(int done, int total) {
            long n = android.os.SystemClock.uptimeMillis();
            if (n - last > 60) { last = n; a.runOnUiThread(() -> { bar.setIndeterminate(false); bar.setMax(total); bar.setProgress(done); }); }
            return !cancelled;
        }
        void check() throws com.litpdf.core.Pdf.Cancelled { if (cancelled) throw new com.litpdf.core.Pdf.Cancelled(); }
    }
    static <T> Dialog work(Activity a, String title, Work<T> w, Done<T> done) {
        Sheet s = new Sheet(a, title, null);
        ProgressBar b = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        b.setIndeterminate(true);
        s.box.addView(b, -1, dp(a, 24));
        Job j = new Job(a, b);
        s.space(6);
        s.box.addView(button(a, "Cancel", false, v -> { j.cancelled = true; s.d.dismiss(); }), -1, -2);
        s.d.setCancelable(false);
        s.show();
        new Thread(() -> {
            T r = null; Throwable e = null;
            try { r = w.run(j); } catch (Throwable t) { e = t; android.util.Log.w("litPDF", title, t); }
            final T fr = r; final Throwable fe = e;
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                if (s.d.isShowing()) s.d.dismiss();
                if (j.cancelled || fe instanceof com.litpdf.core.Pdf.Cancelled) return;
                if (fe != null) toast(a, fe instanceof OutOfMemoryError ? "Not enough memory. Try a lower resolution." : fe.getMessage() == null ? "That did not work" : fe.getMessage());
                else done.got(fr);
            });
        }, "work").start();
        return s.d;
    }

    /** Pads bars for the status and navigation areas. */
    interface Lift { boolean on(); }
    static void insets(View root, View top, View bottom, Runnable changed) { insets(root, top, bottom, changed, null); }
    /** With lift, the bottom bar rides on top of the keyboard while it returns true. */
    static void insets(View root, View top, View bottom, Runnable changed, Lift lift) {
        root.setOnApplyWindowInsetsListener((v, in) -> {
            top.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), 0);
            int under = in.getSystemWindowInsetBottom();
            if (lift != null && lift.on() && android.os.Build.VERSION.SDK_INT >= 30) under = Math.max(under, in.getInsets(android.view.WindowInsets.Type.ime()).bottom);
            if (bottom != null) bottom.setPadding(in.getSystemWindowInsetLeft(), 0, in.getSystemWindowInsetRight(), under);
            if (changed != null) v.post(changed);
            return in;
        });
    }
    static ViewGroup.LayoutParams fill() { return new ViewGroup.LayoutParams(-1, -1); }
}
