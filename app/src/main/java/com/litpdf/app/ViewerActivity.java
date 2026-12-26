package com.litpdf.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.graphics.pdf.content.PdfPageTextContent;
import android.graphics.pdf.models.PageMatchBounds;
import android.graphics.pdf.models.selection.PageSelection;
import android.graphics.pdf.models.selection.SelectionBoundary;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** Reads, marks up and exports one PDF. */
public final class ViewerActivity extends Activity implements PdfView.Host {
    private static final int SAVE_AS = 1, PICTURE = 2;
    private static final int[] COLORS = {0xff111111, 0xffd32f2f, 0xff1565c0, 0xff2e7d32, 0xffef6c00, 0xffffffff};
    private static final int[] MARKS = {0xffffee58, 0xffa5e887, 0xff90d5ff, 0xffffb3c7};

    private PdfView view; private FrameLayout root;
    private LinearLayout top, bottom, topRow, tools, options;
    private TextView title, count; private EditText find;
    private String name = "Document.pdf", id; private File file; private Uri uri;
    private Doc doc; private boolean dirty, editing, barsOff;
    private Runnable afterLoad; private File pendingSave; private boolean pendingIsDoc; private Runnable afterSave;
    private long started; private String password;
    private int searchRun; private String picked;
    private LinearLayout undoTool;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        started = SystemClock.elapsedRealtime();
        Intent i = getIntent();
        String path = i.getStringExtra("path");
        uri = Intent.ACTION_SEND.equals(i.getAction()) ? i.getParcelableExtra(Intent.EXTRA_STREAM) : i.getData();
        if (path != null) file = new File(path);
        else if (uri != null && "file".equals(uri.getScheme())) file = new File(String.valueOf(uri.getPath()));
        id = file != null ? file.getPath() : String.valueOf(uri);
        if (file == null && uri == null) { finish(); return; }
        load(null, -1);           // the file opens on its own thread while the screen is being built
        build();
    }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); }

    // ------------------------------------------------------------ opening

    private void load(File work, int page) {
        Doc.IO.post(() -> {
            Doc d = null; Throwable e = null; String n = null;
            try {
                n = file != null ? file.getName() : Doc.name(this, uri);
                int from = page >= 0 ? page : Store.page(this, id);
                d = work != null ? Doc.open(work, null) : file != null ? Doc.open(file, password) : Doc.open(this, uri, password);
                d.early = Doc.picture(d.r, Math.min(from, d.count - 1), getResources().getDisplayMetrics().widthPixels);
            } catch (Throwable t) { e = t; }
            Log.i("litPDF", "file ready " + (SystemClock.elapsedRealtime() - started) + " ms");
            final Doc fd = d; final Throwable fe = e; final String fn = n;
            final int start = page >= 0 ? page : Store.page(this, id);
            runOnUiThread(() -> {
                if (isDestroyed()) { if (fd != null) fd.close(); return; }
                if (fn != null) { name = fn; title.setText(fn); }
                if (fd == null) { failed(fe); return; }
                Doc old = doc; doc = fd;
                view.show(fd, start);
                if (old != null) old.close();
                if (afterLoad != null) { Runnable r = afterLoad; afterLoad = null; r.run(); }
                if (work == null && (file != null || keepable())) Store.opened(this, id, name, fd.size, start);
            });
        });
    }
    private boolean keepable() {
        for (android.content.UriPermission p : getContentResolver().getPersistedUriPermissions()) if (p.getUri().equals(uri)) return true;
        return false;
    }
    private void failed(Throwable e) {
        Log.w("litPDF", "open", e);
        if (e instanceof SecurityException && Build.VERSION.SDK_INT >= 35 && !(e.getMessage() != null && e.getMessage().contains("Permission"))) {
            Ui.Sheet s = Ui.ask(this, "Password needed", password == null ? name : "That password did not open it. Try again.", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, "Open", p -> { password = p; load(null, -1); });
            s.d.setOnCancelListener(x -> finish());
            return;
        }
        boolean noAccess = file != null && Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager();
        String m = noAccess ? "litPDF does not have file access. Allow it on the home screen under On this phone." : e instanceof SecurityException ? "This PDF is locked, or litPDF has no access to it." : e instanceof java.io.FileNotFoundException ? "The file is no longer there." : "This file is damaged or is not a PDF.";
        Ui.Sheet s = new Ui.Sheet(this, "Cannot open this file", m).buttons("Close", (Runnable) this::finish);
        s.d.setOnCancelListener(x -> finish());
        s.show();
        if (!noAccess && e instanceof java.io.FileNotFoundException) Store.moved(this, id, null, null);
    }
    @Override public void firstPage() {
        long now = SystemClock.elapsedRealtime();
        Log.i("litPDF", "OPEN_MS " + (now - started) + " since screen start, " + (now - android.os.Process.getStartElapsedRealtime()) + " since process start");
        reportFullyDrawn();
    }

    // ------------------------------------------------------------ screen

    private void build() {
        root = new FrameLayout(this);
        view = new PdfView(this); view.host = this;
        root.addView(view, Ui.fill());

        top = new LinearLayout(this); top.setOrientation(LinearLayout.VERTICAL); top.setBackgroundColor(getColor(R.color.bar)); top.setElevation(Ui.dp(this, 3)); top.setClickable(true);
        topRow = new LinearLayout(this); topRow.setGravity(Gravity.CENTER_VERTICAL); topRow.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        top.addView(topRow, -1, Ui.dp(this, 56));
        title = Ui.text(this, "", 16, R.color.ink); title.setTypeface(Ui.medium()); title.setSingleLine(); title.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START); title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        count = Ui.text(this, " ", 12.5f, R.color.soft);
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        bottom = new LinearLayout(this); bottom.setOrientation(LinearLayout.VERTICAL); bottom.setBackgroundColor(getColor(R.color.bar)); bottom.setElevation(Ui.dp(this, 3)); bottom.setClickable(true);
        options = new LinearLayout(this); options.setGravity(Gravity.CENTER_VERTICAL); options.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), 0);
        tools = new LinearLayout(this); tools.setPadding(Ui.dp(this, 6), Ui.dp(this, 5), Ui.dp(this, 6), Ui.dp(this, 5));
        bottom.addView(options, -1, -2); bottom.addView(tools, -1, -2);
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        Ui.insets(root, top, bottom, this::pads, () -> typing != null);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        top.addOnLayoutChangeListener((v, l, t, r, bb, ol, ot, or, ob) -> pads());
        bottom.addOnLayoutChangeListener((v, l, t, r, bb, ol, ot, or, ob) -> pads());
        setContentView(root);
        readBars();
        Log.i("litPDF", "screen built " + (SystemClock.elapsedRealtime() - started) + " ms");
    }
    private void pads() { if (!barsOff && top.getHeight() > 0) view.bars(top.getHeight(), bottom.getHeight()); }

    private void head(View... right) {
        topRow.removeAllViews();
        topRow.addView(Ui.icon(this, editing ? R.drawable.ic_close : R.drawable.ic_back, editing ? "Leave editing" : "Back", v -> onBackPressed()));
        LinearLayout t = new LinearLayout(this); t.setOrientation(LinearLayout.VERTICAL); t.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        if (title.getParent() != null) ((ViewGroup) title.getParent()).removeAllViews();
        t.addView(title); t.addView(count);
        topRow.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        for (View v : right) topRow.addView(v);
    }
    private void readBars() {
        editing = false; options.removeAllViews(); tools.removeAllViews();
        view.mode(PdfView.VIEW);
        TextView save = Ui.button(this, "Save", true, v -> saveSheet());
        save.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        View search = Ui.icon(this, R.drawable.ic_search, "Search", v -> search());
        View share = Ui.icon(this, R.drawable.ic_share, "Share", v -> shareDoc());
        View more = Ui.icon(this, R.drawable.ic_more, "More", v -> more());
        if (dirty) head(save, search, share, more); else head(search, share, more);
        tools.addView(Ui.tool(this, R.drawable.ic_pages, "Pages", v -> pages()));
        tools.addView(Ui.tool(this, R.drawable.ic_select, "Select", v -> toggle((LinearLayout) v, PdfView.SELECT, "Drag across text to select it")));
        tools.addView(Ui.tool(this, R.drawable.ic_shot, "Screenshot", v -> toggle((LinearLayout) v, PdfView.SHOT, "Drag a box, or tap for the whole page")));
        tools.addView(Ui.tool(this, R.drawable.ic_edit, "Edit", v -> { if (doc != null) editBars(); }));
        tools.addView(Ui.tool(this, R.drawable.ic_export, "Export", v -> { if (doc != null) exportSheet(); }));
    }
    private void toggle(LinearLayout v, int mode, String hint) {
        if (doc == null || mode == PdfView.SELECT && !textReady()) return;
        boolean on = view.mode != mode;
        picked = null;
        view.mode(on ? mode : PdfView.VIEW);
        for (int i = 0; i < tools.getChildCount(); i++) Ui.active((LinearLayout) tools.getChildAt(i), on && tools.getChildAt(i) == v);
        hint(on ? hint : null);
    }
    private void hint(String s) {
        options.removeAllViews();
        if (s != null) { TextView t = Ui.text(this, s, 13.5f, R.color.soft); t.setGravity(Gravity.CENTER); options.addView(t, -1, -2); }
    }
    private boolean textReady() {
        if (Build.VERSION.SDK_INT >= 35) return true;
        Ui.toast(this, "Finding and selecting text needs Android 15 or newer");
        return false;
    }

    @Override public void tapped() {
        if (editing || view.mode != PdfView.VIEW || find != null) return;
        barsOff = !barsOff;
        top.animate().translationY(barsOff ? -top.getHeight() : 0).setDuration(160);
        bottom.animate().translationY(barsOff ? bottom.getHeight() : 0).setDuration(160);
        if (Build.VERSION.SDK_INT >= 30 && root.getWindowInsetsController() != null) {
            if (barsOff) root.getWindowInsetsController().hide(android.view.WindowInsets.Type.statusBars()); else root.getWindowInsetsController().show(android.view.WindowInsets.Type.statusBars());
        }
    }
    @Override public void pageChanged(int p) { if (doc != null) count.setText((p + 1) + " of " + doc.count + (dirty ? "  ·  not saved" : "")); }
    @Override protected void onPause() {
        super.onPause();
        if (doc != null && view.ready() && (file != null || keepable())) Store.opened(this, id, name, doc.size, view.page());
    }
    @Override protected void onDestroy() { super.onDestroy(); searchRun++; reader.shutdownNow(); if (doc != null) doc.close(); }
    @Override public void onTrimMemory(int level) { super.onTrimMemory(level); if (level >= TRIM_MEMORY_BACKGROUND && view != null) view.clearBitmaps(); }
    @Override protected void onResume() { super.onResume(); if (view != null) view.requestJob(); }
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (find != null) { closeSearch(); return; }
        if (typing != null) { endTyping(false); hintText(); return; }
        if (editing) {
            if (view.els.isEmpty()) readBars();
            else new Ui.Sheet(this, "Leave without keeping these edits?", null).buttons("Discard", (Runnable) () -> { view.els = new ArrayList<>(); readBars(); }, "Keep editing", null).show();
            return;
        }
        if (view != null && view.mode != PdfView.VIEW) { readBars(); return; }
        if (dirty) { new Ui.Sheet(this, "Save changes?", name).buttons("Discard", (Runnable) this::finish, "Save", (Runnable) () -> { afterSave = this::finish; saveSheet(); }).show(); return; }
        super.onBackPressed();
    }

    // ------------------------------------------------------------ menus

    private void more() {
        if (doc == null) return;
        Ui.Sheet s = new Ui.Sheet(this, name, Ui.size(doc.size) + "  ·  " + doc.count + (doc.count == 1 ? " page" : " pages"));
        s.row(R.drawable.ic_goto, "Go to page", null, () -> Ui.ask(this, "Go to page", "1 to " + doc.count, "", InputType.TYPE_CLASS_NUMBER, "Go", t -> { try { view.goTo(Integer.parseInt(t.trim()) - 1, false); } catch (NumberFormatException ignored) { } }));
        s.row(R.drawable.ic_moon, view.night() ? "Normal colours" : "Night colours", null, () -> view.night(!view.night()));
        s.row(R.drawable.ic_save, "Save as", "A copy under a new name or place", () -> saveAs(null));
        s.row(R.drawable.ic_info, "Details", null, () -> new Ui.Sheet(this, name,
                (file != null ? file.getPath() : "Opened from another app") + "\n" + Ui.size(doc.size) + ", " + doc.count + " pages\nPage 1 is " + Math.round(doc.w0 * 25.4f / 72) + " × " + Math.round(doc.h0 * 25.4f / 72) + " mm").buttons("Close", null).show());
        s.show();
    }

    private void exportSheet() {
        Ui.Sheet s = new Ui.Sheet(this, "Export", Ui.size(doc.size));
        s.row(R.drawable.ic_shrink, "Reduce size", "Choose the resolution and see the new size first", () -> reduce(false));
        s.row(R.drawable.ic_image, "Turn pages into images", "A PDF whose text can't be selected or edited", () -> reduce(true));
        s.row(R.drawable.ic_pages, "Save pages as pictures", "JPG or PNG, into your photos", this::picturesSheet);
        s.row(R.drawable.ic_print, "Print", null, this::print);
        s.row(R.drawable.ic_save, "Save as", "A copy under a new name or place", () -> saveAs(null));
        s.show();
    }
    private void print() {
        Doc d = doc; String n = Ops.base(name) + ".pdf";
        android.print.PrintAttributes at = new android.print.PrintAttributes.Builder().setMediaSize(d.w0 > d.h0 ? android.print.PrintAttributes.MediaSize.ISO_A4.asLandscape() : android.print.PrintAttributes.MediaSize.ISO_A4).build();
        getSystemService(android.print.PrintManager.class).print(n, new android.print.PrintDocumentAdapter() {
            @Override public void onLayout(android.print.PrintAttributes o, android.print.PrintAttributes w, android.os.CancellationSignal c, LayoutResultCallback cb, Bundle x) {
                cb.onLayoutFinished(new android.print.PrintDocumentInfo.Builder(n).setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(d.count).build(), false);
            }
            @Override public void onWrite(android.print.PageRange[] p, android.os.ParcelFileDescriptor fd, android.os.CancellationSignal c, WriteResultCallback cb) {
                new Thread(() -> {
                    try (OutputStream o = new FileOutputStream(fd.getFileDescriptor())) { d.copyTo(o); runOnUiThread(() -> cb.onWriteFinished(new android.print.PageRange[]{android.print.PageRange.ALL_PAGES})); }
                    catch (IOException e) { runOnUiThread(() -> cb.onWriteFailed("Could not read this PDF")); }
                }).start();
            }
        }, at);
    }
    private void reduce(boolean images) {
        Doc d = doc; float[][] sizes = new float[d.count][];
        for (int i = 0; i < d.count; i++) sizes[i] = new float[]{view.pageWidth(i), view.pageHeight(i)};
        new Reduce(this, d, sizes, images, (flat, dpi, q, grey) -> Ui.work(this, flat ? "Turning pages into images" : "Reducing size", j -> flat ? Ops.flatten(this, d, dpi, q, grey, j) : Ops.shrink(this, d, dpi, q, j), f -> result(f, flat ? " images" : " small")));
    }
    private void picturesSheet() {
        int p = view.page(); Doc d = doc; String base = Ops.base(name);
        Ui.Sheet s = new Ui.Sheet(this, "Save pages as pictures", "Saved in Pictures/litPDF");
        s.row(R.drawable.ic_image, "This page, JPG", null, () -> pictures(d, base, p, p + 1, false));
        s.row(R.drawable.ic_image, "This page, PNG", "No quality loss, larger", () -> pictures(d, base, p, p + 1, true));
        if (d.count > 1) s.row(R.drawable.ic_pages, "All " + d.count + " pages, JPG", null, () -> pictures(d, base, 0, d.count, false));
        s.show();
    }
    private void pictures(Doc d, String base, int a, int b, boolean png) {
        Ui.work(this, "Saving pictures", j -> Ops.pictures(this, d, base, a, b, 200, png, j), n -> Ui.toast(this, n == 1 ? "Saved to Pictures/litPDF" : n + " pictures saved to Pictures/litPDF"));
    }
    /** A finished export: offer what to do with it. */
    private void result(File f, String suffix) {
        long a = doc.size, b = f.length();
        String diff = b < a ? Math.round(100 - 100f * b / a) + "% smaller" : Math.round(100f * b / a - 100) + "% larger";
        String out = Ops.base(name) + suffix + ".pdf";
        new Ui.Sheet(this, Ui.size(a) + "  →  " + Ui.size(b), diff)
                .row(R.drawable.ic_save, "Save as", null, () -> pick(f, out, false))
                .row(R.drawable.ic_share, "Share", null, () -> { try { File s = Ops.shared(this, out); Ops.copy(f, new FileOutputStream(s)); Ops.send(this, Collections.singletonList(s), "application/pdf"); } catch (IOException e) { Ui.toast(this, "Could not share this file"); } })
                .row(R.drawable.ic_edit, "Use it here", "Replaces what is open; saved only when you press Save", () -> use(f, view.page()))
                .show();
    }
    private void use(File f, int page) { dirty = true; load(f, page); readBars(); count.setText(""); }

    private void shareDoc() {
        if (doc == null) return;
        Doc d = doc; String n = Ops.base(name) + ".pdf";
        Ui.work(this, "Preparing", j -> { File f = Ops.shared(this, n); try (OutputStream o = new FileOutputStream(f)) { d.copyTo(o); } return f; }, f -> Ops.send(this, Collections.singletonList(f), "application/pdf"));
    }

    // ------------------------------------------------------------ saving

    private boolean writable() { return file != null ? file.canWrite() : uri != null && checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED; }

    private void saveSheet() {
        Ui.Sheet s = new Ui.Sheet(this, "Save changes", password != null ? "The saved file will open without a password." : null);
        if (writable()) s.row(R.drawable.ic_save, "Save to this file", name, this::saveHere);
        s.row(R.drawable.ic_file, "Save as a new file", "The original stays as it was", () -> saveAs(null));
        s.d.setOnCancelListener(x -> afterSave = null);
        s.show();
    }
    private void saveHere() {
        Doc d = doc;
        Ui.work(this, "Saving", j -> {
            File t = Doc.temp(this, "save.pdf");
            try (OutputStream o = new FileOutputStream(t)) { d.copyTo(o); }
            if (file != null) { Ops.replace(file, t); android.media.MediaScannerConnection.scanFile(this, new String[]{file.getPath()}, null, null); }
            else Ops.copy(t, getContentResolver().openOutputStream(uri, "wt"));
            t.delete();
            return true;
        }, ok -> saved());
    }
    private void saved() {
        dirty = false; password = null;
        Ui.toast(this, "Saved");
        if (afterSave != null) { Runnable r = afterSave; afterSave = null; r.run(); return; }
        if (!editing) readBars();
        pageChanged(view.page());
    }
    private void saveAs(Runnable then) { if (then != null) afterSave = then; pick(null, Ops.base(name) + (dirty ? " edited" : " copy") + ".pdf", true); }
    private void pick(File f, String n, boolean isDoc) {
        pendingSave = f; pendingIsDoc = isDoc;
        try { startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf").putExtra(Intent.EXTRA_TITLE, n), SAVE_AS); }
        catch (android.content.ActivityNotFoundException e) { Ui.toast(this, "No file picker on this phone"); }
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        Uri u = res == RESULT_OK && data != null ? data.getData() : null;
        if (req == PICTURE) { if (u != null) addPicture(u); return; }
        if (req != SAVE_AS) return;
        if (u == null) { afterSave = null; return; }
        File f = pendingSave; boolean isDoc = pendingIsDoc; Doc d = doc; pendingSave = null;
        if (f == null && d == null) return;
        Ui.work(this, "Saving", j -> {
            OutputStream o = getContentResolver().openOutputStream(u, "wt");
            if (f != null) Ops.copy(f, o); else try (OutputStream x = o) { if (x == null) throw new IOException("Cannot write there"); d.copyTo(x); }
            try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); } catch (SecurityException ignored) { }
            return Doc.name(this, u);
        }, n -> {
            Store.opened(this, u.toString(), n, f != null ? f.length() : d.size, isDoc ? view.page() : 0);
            if (isDoc) { uri = u; file = null; id = u.toString(); name = n; title.setText(n); saved(); }
            else Ui.toast(this, "Saved as " + n);
        });
    }

    // ------------------------------------------------------------ text: search and select

    private void search() {
        if (doc == null || !textReady()) return;
        readBars();
        topRow.removeAllViews();
        topRow.addView(Ui.icon(this, R.drawable.ic_back, "Close search", v -> closeSearch()));
        find = Ui.field(this, "", false); find.setSingleLine(); find.setHint("Find in document"); find.setHintTextColor(getColor(R.color.soft)); find.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        find.setPadding(Ui.dp(this, 12), Ui.dp(this, 9), Ui.dp(this, 12), Ui.dp(this, 9)); find.setTextSize(16);
        topRow.addView(find, new LinearLayout.LayoutParams(0, -2, 1));
        TextView n = Ui.text(this, "", 13, R.color.soft); n.setPadding(Ui.dp(this, 8), 0, 0, 0);
        topRow.addView(n);
        topRow.addView(Ui.icon(this, R.drawable.ic_up, "Previous", v -> step(-1, n)));
        topRow.addView(Ui.icon(this, R.drawable.ic_down, "Next", v -> step(1, n)));
        find.setOnEditorActionListener((v, a, k) -> { ime(false); run(find.getText().toString().trim(), n); return true; });
        find.requestFocus(); find.post(() -> ime(true));
    }
    private void ime(boolean on) {
        InputMethodManager m = getSystemService(InputMethodManager.class);
        if (find == null) return;
        if (on) m.showSoftInput(find, 0); else m.hideSoftInputFromWindow(find.getWindowToken(), 0);
    }
    private void closeSearch() { searchRun++; ime(false); find = null; view.hits = new ArrayList<>(); view.hit = -1; readBars(); }
    private void step(int by, TextView n) {
        if (view.hits.isEmpty()) return;
        view.hit = (view.hit + by + view.hits.size()) % view.hits.size();
        PdfView.Hit h = view.hits.get(view.hit); n.setText((view.hit + 1) + "/" + view.hits.size());
        view.showBox(h.page, h.boxes.get(0)); view.invalidate();
    }
    private void run(String q, TextView n) {
        int run = ++searchRun; view.hits = new ArrayList<>(); view.hit = -1; view.invalidate();
        if (q.isEmpty() || doc == null) { n.setText(""); return; }
        n.setText("…");
        find(doc, q, view.page(), 0, run, n);
    }
    /** One page per step, so drawing pages can slip in between. */
    private void find(Doc d, String q, int start, int done, int run, TextView n) {
        if (Build.VERSION.SDK_INT < 35) return;
        Doc.IO.post(() -> {
            if (d.isClosed() || run != searchRun) return;
            int p = (start + done) % d.count; List<PdfView.Hit> got = new ArrayList<>();
            try (PdfRenderer.Page pg = d.r.openPage(p)) { for (PageMatchBounds m : pg.searchText(q)) if (!m.getBounds().isEmpty()) got.add(new PdfView.Hit(p, m.getBounds())); } catch (RuntimeException e) { Log.w("litPDF", "search", e); }
            runOnUiThread(() -> {
                if (run != searchRun || isDestroyed()) return;
                boolean was = view.hits.isEmpty();
                PdfView.Hit cur = view.hit >= 0 ? view.hits.get(view.hit) : null;
                view.hits.addAll(got); view.hits.sort((a, b) -> a.page - b.page);
                if (cur != null) view.hit = view.hits.indexOf(cur);
                if (was && !got.isEmpty()) { view.hit = -1; step(1, n); } else if (view.hit >= 0) n.setText((view.hit + 1) + "/" + view.hits.size());
                if (!got.isEmpty()) view.invalidate();
                if (done + 1 < d.count) find(d, q, start, done + 1, run, n);
                else if (view.hits.isEmpty()) n.setText("None");
            });
        });
    }

    private float[] dragNow; private boolean dragBusy;
    @Override public void textDrag(int page, float x0, float y0, float x1, float y1, boolean done) {
        if (Build.VERSION.SDK_INT < 35) return;
        dragNow = new float[]{page, x0, y0, x1, y1, done ? 1 : 0};
        if (!dragBusy) drag();
    }
    private void drag() {
        if (Build.VERSION.SDK_INT < 35 || dragNow == null || doc == null) return;
        float[] q = dragNow; dragNow = null; dragBusy = true; Doc d = doc;
        Doc.IO.post(() -> {
            StringBuilder t = new StringBuilder(); List<RectF> boxes = new ArrayList<>();
            if (!d.isClosed()) try (PdfRenderer.Page p = d.r.openPage((int) q[0])) {
                PageSelection s = p.selectContent(new SelectionBoundary(new Point(Math.round(q[1]), Math.round(q[2]))), new SelectionBoundary(new Point(Math.round(q[3]), Math.round(q[4]))));
                if (s != null) for (PdfPageTextContent c : s.getSelectedTextContents()) { t.append(c.getText()); boxes.addAll(c.getBounds()); }
            } catch (RuntimeException e) { Log.w("litPDF", "select", e); }
            runOnUiThread(() -> {
                dragBusy = false;
                if (isDestroyed() || editing || view.mode != PdfView.SELECT) return;
                String text = t.toString().replace("\r\n", "\n").trim();
                if (boxes.isEmpty() || text.isEmpty()) { view.marked = null; picked = null; if (q[5] == 1 && view.mode == PdfView.SELECT) hint("No selectable text there. This page may be an image."); }
                else { view.marked = new PdfView.Hit((int) q[0], boxes); picked = text; if (q[5] == 1) selectBar(); }
                view.invalidate();
                if (dragNow != null) drag();
            });
        });
    }
    private void selectBar() {
        PdfView.Hit h = view.marked;
        options.removeAllViews();
        option("Copy", v -> { getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("text", picked)); if (Build.VERSION.SDK_INT < 33) Ui.toast(this, "Copied"); });
        option("Share", v -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, picked), null)));
        option("Highlight", v -> { editBars(); view.remember(); for (RectF b : h.boxes) view.els.add(box(El.MARK, h.page, b, view.markColor)); changed(); view.invalidate(); });
        option("Edit line", v -> { RectF b = h.boxes.get(0); editBars(); pickTool(tools.getChildAt(0), PdfView.TEXT); textAt(null, h.page, b.centerX(), b.centerY()); });
    }
    private void option(String s, View.OnClickListener l) {
        TextView b = Ui.button(this, s, false, l); b.setTextSize(14); b.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1); if (options.getChildCount() > 0) p.setMarginStart(Ui.dp(this, 8));
        options.addView(b, p);
    }
    private static El box(int type, int page, RectF b, int color) { El e = new El(type, page); e.x = b.left; e.y = b.top; e.w = b.width(); e.h = b.height(); e.color = color; return e; }

    // ------------------------------------------------------------ screenshot

    @Override public void shot(int page, RectF content) {
        if (view.mode == PdfView.COPY) { copied(page, content); return; }
        view.capture(content, 99, b -> {
            if (b == null) { Ui.toast(this, "Could not take that picture"); view.clearFrame(); return; }
            Ui.Sheet s = new Ui.Sheet(this, "Screenshot", b.getWidth() + " × " + b.getHeight());
            ImageView i = new ImageView(this); i.setImageBitmap(b); i.setAdjustViewBounds(true); i.setMaxHeight(Ui.dp(this, 240)); i.setBackgroundColor(getColor(R.color.desk));
            s.box.addView(i, -1, -2); s.space(6);
            String n = Ops.base(name) + " " + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(new java.util.Date());
            s.row(R.drawable.ic_share, "Share", null, () -> shotFile(b, n, f -> Ops.send(this, Collections.singletonList(f), "image/png")));
            s.row(R.drawable.ic_copy, "Copy", null, () -> shotFile(b, n, f -> { getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newUri(getContentResolver(), "picture", ShareProvider.uri(f))); if (Build.VERSION.SDK_INT < 33) Ui.toast(this, "Copied"); }));
            s.row(R.drawable.ic_image, "Save to photos", null, () -> Ui.work(this, "Saving", j -> Ops.savePicture(this, b, n, true), u -> Ui.toast(this, "Saved to Pictures/litPDF")));
            s.d.setOnDismissListener(x -> view.clearFrame());
            s.show();
        });
    }
    private void shotFile(Bitmap b, String n, Ui.Done<File> done) {
        Ui.work(this, "Preparing", j -> { File f = Ops.shared(this, n + ".png"); try (OutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); } return f; }, done);
    }

    // ------------------------------------------------------------ editing

    private void editBars() {
        editing = true; view.night(false); view.mode(PdfView.MOVE);
        options.removeAllViews(); tools.removeAllViews();
        TextView done = Ui.button(this, "Done", true, v -> finishEdit());
        done.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        head(done);
        tools.addView(Ui.tool(this, R.drawable.ic_text, "Text", v -> pickTool(v, PdfView.TEXT)));
        tools.addView(Ui.tool(this, R.drawable.ic_image, "Picture", v -> {
            pickTool(null, PdfView.MOVE);
            try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), PICTURE); } catch (android.content.ActivityNotFoundException e) { Ui.toast(this, "No picture picker on this phone"); }
        }));
        tools.addView(Ui.tool(this, R.drawable.ic_window, "Copy", v -> pickTool(v, PdfView.COPY)));
        tools.addView(Ui.tool(this, R.drawable.ic_pen, "Pen", v -> pickTool(v, PdfView.PEN)));
        tools.addView(Ui.tool(this, R.drawable.ic_mark, "Highlight", v -> pickTool(v, PdfView.MARK)));
        tools.addView(Ui.tool(this, R.drawable.ic_cover, "Cover", v -> pickTool(v, PdfView.COVER)));
        undoTool = Ui.tool(this, R.drawable.ic_undo, "Undo", v -> view.undo()); tools.addView(undoTool);
        changed(); selection(null);
    }
    private void pickTool(View v, int mode) {
        boolean on = v != null && view.mode != mode;
        view.mode(on ? mode : PdfView.MOVE);
        for (int i = 0; i < tools.getChildCount(); i++) Ui.active((LinearLayout) tools.getChildAt(i), on && tools.getChildAt(i) == v);
        if (!on) { selection(null); return; }
        if (mode == PdfView.TEXT) { hintText(); Doc d = doc; int p = view.page(); reader.execute(() -> content(d, p)); }   // read ahead so the first tap answers at once
        else if (mode == PdfView.COPY) copyBar();
        else if (mode == PdfView.COVER) hint("Drag over what you want to hide");
        else {
            hint(null);
            int[] cs = mode == PdfView.MARK ? MARKS : COLORS;
            swatches(cs, mode == PdfView.MARK ? view.markColor : view.color, c -> { if (mode == PdfView.MARK) view.markColor = c; else view.color = c; });
            if (mode == PdfView.PEN) for (float w : new float[]{1, 2, 4}) {
                TextView t = Ui.button(this, "●", false, null); t.setTextSize(w == 1 ? 9 : w == 2 ? 16 : 26); t.setPadding(0, 0, 0, 0); t.setIncludeFontPadding(false);
                t.setContentDescription(w == 1 ? "Thin" : w == 2 ? "Medium" : "Thick");
                t.setAlpha(view.stroke == w ? 1 : .5f);
                t.setOnClickListener(x -> { view.stroke = w; ViewGroup g = (ViewGroup) x.getParent(); for (int i = 0; i < g.getChildCount(); i++) if (g.getChildAt(i) instanceof TextView) g.getChildAt(i).setAlpha(g.getChildAt(i) == x ? 1 : .5f); });
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)); p.setMarginStart(Ui.dp(this, 5)); options.addView(t, p);
            }
        }
    }
    private void swatches(int[] cs, int now, java.util.function.IntConsumer set) {
        for (int c : cs) {
            View s = new View(this); android.graphics.drawable.GradientDrawable g = Ui.round(c, Ui.dp(this, 16));
            g.setStroke(Ui.dp(this, c == now ? 3 : 1), getColor(c == now ? R.color.accent : R.color.soft)); s.setBackground(g);
            s.setTag(c); s.setContentDescription("Colour " + Integer.toHexString(c & 0xffffff));
            s.setOnClickListener(v -> {
                set.accept(c); ViewGroup p = (ViewGroup) v.getParent();
                for (int i = 0; i < p.getChildCount(); i++) if (p.getChildAt(i).getTag() != null) ((android.graphics.drawable.GradientDrawable) p.getChildAt(i).getBackground()).setStroke(Ui.dp(this, p.getChildAt(i) == v ? 3 : 1), getColor(p.getChildAt(i) == v ? R.color.accent : R.color.soft));
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30)); p.setMargins(Ui.dp(this, 4), Ui.dp(this, 3), Ui.dp(this, 4), Ui.dp(this, 3));
            options.addView(s, p);
        }
    }
    @Override public void changed() { if (undoTool != null) { undoTool.setAlpha(view.canUndo() ? 1 : .35f); undoTool.setEnabled(view.canUndo()); } }

    @Override public void selection(El e) {
        if (!editing || view.mode != PdfView.MOVE) return;
        options.removeAllViews();
        if (e == null) { hint(view.els.isEmpty() ? "Choose a tool. Two fingers move and zoom." : "Tap an item to move, resize or delete it"); return; }
        if (e.type != El.IMAGE) swatches(e.type == El.MARK ? MARKS : COLORS, e.color, c -> { view.remember(); e.color = c; if (e.type == El.TEXT) e.fitText(100000); view.invalidate(); });
        View gap = new View(this); options.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        if (e.type == El.TEXT) options.addView(Ui.icon(this, R.drawable.ic_edit, "Change words", v -> { pickTool(tools.getChildAt(0), PdfView.TEXT); textAt(e, e.page, 0, 0); }));
        options.addView(Ui.icon(this, R.drawable.ic_trash, "Delete item", v -> view.remove(e)));
    }

    // ------------------------------------------------------------ typing on the page

    private El typing; private String was;   // the untouched words of a line that was just opened
    private EditText keys; private com.litpdf.core.Pdf reading; private Doc readingOf; private com.litpdf.core.Content content; private int contentPage; private int lookup;
    private final java.util.concurrent.ExecutorService reader = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** What the page draws, read on a background thread and kept for the next tap. */
    private com.litpdf.core.Content content(Doc d, int page) {
        try {
            if (readingOf != d) { reading = d.parse(this, false); readingOf = d; content = null; }
            if (content == null || contentPage != page) { content = reading.content(page, true); contentPage = page; }
            return content;
        } catch (IOException | RuntimeException | OutOfMemoryError e) { Log.w("litPDF", "content", e); readingOf = null; return null; }
    }

    @Override public void textAt(El e, int page, float x, float y) {
        endTyping(true);
        if (e != null) { view.remember(); type(e); return; }
        Doc d = doc; int run = ++lookup; float vw = view.pageWidth(page), vh = view.pageHeight(page), slack = view.visibleWidth(page) / 45;
        hint("Reading the text…");
        reader.execute(() -> {
            com.litpdf.core.Content c = content(d, page); com.litpdf.core.Content.Line l = null; float kx = 1, ky = 1;
            if (c != null) { com.litpdf.core.Pdf.Page p = reading.pages().get(page); kx = (float) (vw / p.w); ky = (float) (vh / p.h); l = c.lineAt(x / kx, y / ky, slack); }
            final com.litpdf.core.Content.Line fl = l; final float fx = kx, fy = ky;
            runOnUiThread(() -> {
                if (isDestroyed() || run != lookup || d != doc || !editing || view.mode != PdfView.TEXT) return;
                if (fl != null) change(page, fl, fx, fy); else fresh(page, x, y);
            });
        });
    }
    private void fresh(int page, float x, float y) {
        El e = new El(El.TEXT, page); e.text = ""; e.color = view.color == 0xffffffff ? 0xff111111 : view.color;
        e.size = Math.max(4, Math.min(400, view.visibleWidth(page) / 28));   // same size on screen whatever the zoom or paper size
        e.anchored = true; e.ax = x; e.ay = y + e.size * .35f; e.fitText(100000);
        view.add(e); type(e);
    }
    /** Puts an editable copy exactly over the words that were tapped. */
    private void change(int page, com.litpdf.core.Content.Line l, float kx, float ky) {
        El e = new El(El.TEXT, page); String f = l.font.toLowerCase(java.util.Locale.ROOT);
        boolean most = l.unknown * 2 < l.text.length(); e.text = l.readable || most ? l.text : ""; e.color = 0xff000000 | l.color; e.size = (float) l.size * ky; e.angle = (float) l.angle;
        e.family = f.contains("courier") || f.contains("mono") || f.contains("consol") ? "monospace" : f.contains("narrow") || f.contains("cond") ? "sans-serif-condensed"
                : (f.contains("times") || f.contains("serif") && !f.contains("sans") || f.contains("roman") || f.contains("georgia") || f.contains("cambria") || f.contains("garamond")) ? "serif" : "sans-serif";
        e.style = (f.contains("bold") || f.contains("black") || f.contains("heavy") ? android.graphics.Typeface.BOLD : 0) | (f.contains("italic") || f.contains("oblique") ? android.graphics.Typeface.ITALIC : 0);
        e.erase = l.ids; e.clean = l.clean && !l.hidden;
        e.old = new float[]{(float) l.x * kx, (float) l.y * ky, (float) l.len * kx, e.size};
        e.paper = view.paper(page, (float) (l.box[0] * kx - 1), (float) ((l.box[1] + l.box[3]) / 2 * ky));
        double a = Math.toRadians(l.angle);
        e.anchored = true; e.right = !e.text.isEmpty() && android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(e.text, 0, e.text.length());
        e.ax = e.old[0] + (e.right ? (float) (e.old[2] * Math.cos(a)) : 0); e.ay = e.old[1] + (e.right ? (float) (e.old[2] * Math.sin(a)) : 0);
        if (!e.text.isEmpty()) { e.fitText(100000); float w = e.w - e.size * .2f; if (w > 1) e.scaleX = Math.max(.7f, Math.min(1.35f, e.old[2] / w)); }   // match the width of the original font
        e.fitText(100000);
        view.add(e); type(e); was = e.text;
        if (!l.readable) Ui.toast(this, most ? "Some letters could not be read. Check the words." : "This font hides its letters, so type the words again");
    }
    private void type(El e) {
        typing = e; was = null; view.select(null);
        options.removeAllViews(); tools.setVisibility(View.GONE);
        keys = Ui.field(this, e.text, true); keys.setMinLines(1); keys.setMaxLines(4); keys.setHint(e.old != null ? "Empty removes the words" : "Type here"); keys.setHintTextColor(getColor(R.color.soft));
        keys.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        options.addView(Ui.icon(this, R.drawable.ic_close, "Cancel typing", v -> endTyping(false)));
        options.addView(keys, new LinearLayout.LayoutParams(0, -2, 1));
        options.addView(Ui.icon(this, R.drawable.ic_check, "Finish typing", v -> { endTyping(true); hintText(); }));
        keys.setSelection(keys.length());
        keys.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { e.text = s.toString(); e.fitText(100000); view.invalidate(); }
        });
        keys.requestFocus();
        keys.post(() -> { if (keys != null) getSystemService(InputMethodManager.class).showSoftInput(keys, 0); });
        root.requestApplyInsets();
        root.postDelayed(() -> { if (typing == e) view.focus(e.page, e.box(), e.size, e.right); }, 450);
    }
    private void endTyping(boolean keep) {
        if (typing == null) return;
        El e = typing; typing = null;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(keys.getWindowToken(), 0); keys = null;
        options.removeAllViews(); tools.setVisibility(View.VISIBLE); root.requestApplyInsets();
        if (!keep || e.text.equals(was) || e.text.trim().isEmpty() && e.old == null) view.undo();
        view.invalidate();
    }
    private void hintText() { hint("Tap words to change them, or an empty spot to add text"); }

    // ------------------------------------------------------------ copying part of a page

    private Bitmap clip; private float clipW, clipH;

    @Override public void pictureAt(int page, float x, float y) {
        Doc d = doc; int run = ++lookup; float vw = view.pageWidth(page), vh = view.pageHeight(page);
        reader.execute(() -> {
            com.litpdf.core.Content c = content(d, page); RectF b = null;
            if (c != null) {
                com.litpdf.core.Pdf.Page p = reading.pages().get(page); float kx = (float) (vw / p.w), ky = (float) (vh / p.h);
                for (com.litpdf.core.Content.Pic q : c.pics) { RectF r = new RectF((float) q.x * kx, (float) q.y * ky, (float) (q.x + q.w) * kx, (float) (q.y + q.h) * ky); if (r.contains(x, y) && (b == null || r.width() * r.height() <= b.width() * b.height())) b = r; }
            }
            final RectF fb = b;
            runOnUiThread(() -> {
                if (isDestroyed() || run != lookup || d != doc || view.mode != PdfView.COPY) return;
                if (fb == null) { copyBar(); Ui.toast(this, "No picture there. Drag a window around what you want."); } else view.frame(page, fb);
            });
        });
    }
    private void copied(int page, RectF content) {
        float pt = view.points(page);
        view.capture(content, 300 / 72f * pt * Math.max(1, 200 / Math.max(content.width() * pt, content.height() * pt)), b -> {
            if (b == null) { Ui.toast(this, "Could not copy that part"); return; }
            clip = b; clipW = content.width() * pt; clipH = content.height() * pt;
            copyBar();
        });
    }
    private void copyBar() {
        if (clip == null) { hint("Tap a picture, or drag a window over part of it"); return; }
        options.removeAllViews();
        option("Paste", v -> {
            float[] c = view.centre(); int p = (int) c[0]; float k = Math.min(1, Math.min(view.pageWidth(p) / clipW, view.pageHeight(p) / clipH));
            El e = new El(El.IMAGE, p); e.image = clip; e.w = clipW * k; e.h = clipH * k;
            e.x = Math.max(0, Math.min(c[1] - e.w / 2, view.pageWidth(p) - e.w)); e.y = Math.max(0, Math.min(c[2] - e.h / 2, view.pageHeight(p) - e.h));
            pickTool(null, PdfView.MOVE); view.add(e); view.select(e);
        });
        String n = Ops.base(name) + " part " + new java.text.SimpleDateFormat("HHmmss", java.util.Locale.ROOT).format(new java.util.Date());
        option("Copy", v -> shotFile(clip, n, f -> { getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newUri(getContentResolver(), "picture", ShareProvider.uri(f))); if (Build.VERSION.SDK_INT < 33) Ui.toast(this, "Copied"); }));
        option("Save", v -> Ui.work(this, "Saving", j -> Ops.savePicture(this, clip, n, true), u -> Ui.toast(this, "Saved to Pictures/litPDF")));
        option("Share", v -> shotFile(clip, n, f -> Ops.send(this, Collections.singletonList(f), "image/png")));
    }

    private void addPicture(Uri u) {
        Ui.work(this, "Adding picture", j -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), u), (d, info, src) -> {
            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int m = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
            if (m > 2200) d.setTargetSize(Math.max(1, info.getSize().getWidth() * 2200 / m), Math.max(1, info.getSize().getHeight() * 2200 / m));
        }), b -> {
            if (!editing) editBars();
            float[] c = view.centre(); int p = (int) c[0];
            El e = new El(El.IMAGE, p); e.image = b;
            e.w = Math.min(view.visibleWidth(p), view.pageWidth(p)) * .5f; e.h = e.w * b.getHeight() / b.getWidth();
            if (e.h > view.pageHeight(p) * .8f) { e.h = view.pageHeight(p) * .8f; e.w = e.h * b.getWidth() / b.getHeight(); }
            e.x = Math.max(0, Math.min(c[1] - e.w / 2, view.pageWidth(p) - e.w)); e.y = Math.max(0, Math.min(c[2] - e.h / 2, view.pageHeight(p) - e.h));
            view.mode(PdfView.MOVE); view.add(e); view.select(e);
        });
    }
    private void finishEdit() {
        endTyping(true);
        if (view.els.isEmpty()) { readBars(); return; }
        Doc d = doc; List<El> els = view.snapshot(); int p = view.page();
        Ui.work(this, "Adding to the PDF", j -> Ops.bake(this, d, els, j), f -> { afterLoad = this::saveSheet; use(f, p); });
    }

    // ------------------------------------------------------------ pages

    private void pages() {
        if (doc == null) return;
        Doc d = doc; HashSet<Integer> sel = new HashSet<>();
        Ui.Sheet s = new Ui.Sheet(this, "Pages", "Tap a page to open it");
        TextView sub = (TextView) s.box.getChildAt(1);
        GridView g = new GridView(this); g.setNumColumns(3); int gap = Ui.dp(this, 10); g.setHorizontalSpacing(gap); g.setVerticalSpacing(gap); g.setSelector(android.R.color.transparent);
        LinearLayout act = new LinearLayout(this);
        java.util.HashMap<Integer, Bitmap> thumbs = new java.util.HashMap<>();
        BaseAdapter a = new BaseAdapter() {
            @Override public int getCount() { return d.count; }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View v, ViewGroup parent) {
                LinearLayout l = (LinearLayout) v; ImageView im; TextView t;
                if (l == null) {
                    l = new LinearLayout(ViewerActivity.this); l.setOrientation(LinearLayout.VERTICAL); l.setGravity(Gravity.CENTER); l.setPadding(gap / 2, gap / 2, gap / 2, gap / 2);
                    im = new ImageView(ViewerActivity.this); im.setScaleType(ImageView.ScaleType.FIT_CENTER); t = Ui.text(ViewerActivity.this, "", 12, R.color.soft); t.setGravity(Gravity.CENTER);
                    l.addView(im, -1, Ui.dp(ViewerActivity.this, 124)); l.addView(t, -1, -2);
                    l.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
                }
                im = (ImageView) l.getChildAt(0); t = (TextView) l.getChildAt(1);
                t.setText(String.valueOf(i + 1)); l.setTag(i);
                l.setBackground(Ui.round(getColor(sel.contains(i) ? R.color.accentSoft : i == view.page() ? R.color.desk : R.color.bg), Ui.dp(ViewerActivity.this, 10)));
                Bitmap b = thumbs.get(i); im.setImageBitmap(b);
                if (b == null) { LinearLayout row = l; thumb(d, i, () -> Integer.valueOf(i).equals(row.getTag()) && s.d.isShowing(), x -> { thumbs.put(i, x); if (Integer.valueOf(i).equals(row.getTag())) ((ImageView) row.getChildAt(0)).setImageBitmap(x); }); }
                return l;
            }
        };
        g.setAdapter(a);
        boolean[] choosing = {false};
        Runnable refresh = () -> { act.setVisibility(sel.isEmpty() ? View.GONE : View.VISIBLE); sub.setText(sel.isEmpty() ? choosing[0] ? "Tap the pages to rotate, extract or delete" : "Tap a page to open it" : sel.size() + " chosen"); a.notifyDataSetChanged(); };
        TextView choose = Ui.button(this, "Choose pages", false, null);
        choose.setOnClickListener(v -> { choosing[0] = !choosing[0]; sel.clear(); choose.setText(choosing[0] ? "Cancel choosing" : "Choose pages"); refresh.run(); });
        g.setOnItemClickListener((p, v, i, x) -> { if (!choosing[0]) { s.d.dismiss(); view.goTo(i, false); } else { if (!sel.remove(i)) sel.add(i); refresh.run(); } });
        s.box.addView(g, -1, Math.min(Ui.dp(this, 470), getResources().getDisplayMetrics().heightPixels * 55 / 100));
        g.setOnTouchListener((v, e) -> { v.getParent().requestDisallowInterceptTouchEvent(true); return false; });
        act.addView(Ui.tool(this, R.drawable.ic_rotate, "Rotate", v -> { s.d.dismiss(); int[] o = new int[d.count], t = new int[d.count]; for (int i = 0; i < d.count; i++) { o[i] = i; t[i] = sel.contains(i) ? 90 : 0; } arrange(d, o, t, view.page()); }));
        act.addView(Ui.tool(this, R.drawable.ic_export, "Extract", v -> { s.d.dismiss(); int[] o = d.count == 0 ? null : sel.stream().sorted().mapToInt(i -> i).toArray(); Ui.work(this, "Extracting", j -> Ops.arrange(this, d, o, null, j), f -> result(f, " pages")); }));
        act.addView(Ui.tool(this, R.drawable.ic_trash, "Delete", v -> {
            if (sel.size() == d.count) { Ui.toast(this, "A PDF needs at least one page"); return; }
            s.d.dismiss(); int[] o = new int[d.count - sel.size()]; int k = 0; for (int i = 0; i < d.count; i++) if (!sel.contains(i)) o[k++] = i;
            arrange(d, o, null, Math.min(view.page(), o.length - 1));
        }));
        s.space(8); s.box.addView(act, -1, -2); act.setVisibility(View.GONE); s.box.addView(choose, -1, -2);
        s.show(); g.setSelection(Math.max(0, view.page() - 3));
    }
    private void arrange(Doc d, int[] order, int[] turn, int page) { Ui.work(this, "Updating pages", j -> Ops.arrange(this, d, order, turn, j), f -> { use(f, page); Ui.toast(this, "Press Save to keep this change"); }); }
    private interface Want { boolean still(); }
    private void thumb(Doc d, int i, Want w, Ui.Done<Bitmap> done) {
        Doc.IO.post(() -> {
            if (d.isClosed() || !w.still()) return;
            try (PdfRenderer.Page p = d.r.openPage(i)) {
                float k = 260f / Math.max(p.getWidth(), p.getHeight());
                Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(p.getWidth() * k)), Math.max(1, Math.round(p.getHeight() * k)), Bitmap.Config.ARGB_8888);
                b.eraseColor(0xffffffff); p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                runOnUiThread(() -> done.got(b));
            } catch (RuntimeException | OutOfMemoryError ignored) { }
        });
    }
}
