package com.litpdf.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** File list: recent PDFs, and every PDF on the phone once access is allowed. */
public final class HomeActivity extends Activity {
    private static final int OPEN = 1;
    private static final class Row { String id, name, where; long size, time; File file; }

    private final ExecutorService bg = Executors.newSingleThreadExecutor(), pics = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> thumbs = new LruCache<>(80);
    private final List<Row> all = new ArrayList<>(), shown = new ArrayList<>();
    private LinearLayout top, chips, banner; private TextView empty; private EditText find; private ListView list; private View open;
    private boolean phone; private int sort; private String query = "";
    private final BaseAdapter adapter = new Rows();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        phone = getPreferences(0).getBoolean("phone", false); sort = getPreferences(0).getInt("sort", 0);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(getColor(R.color.bg));
        top = new LinearLayout(this); top.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 6));
        TextView t = Ui.text(this, "litPDF", 26, R.color.ink); t.setTypeface(Ui.medium());
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(Ui.icon(this, R.drawable.ic_print, "Make PDFs from other apps", v -> MakeActivity.help(this)));
        head.addView(Ui.icon(this, R.drawable.ic_sort, "Sort", v -> sortSheet()));
        top.addView(head);
        find = Ui.field(this, "", false); find.setHint("Search files"); find.setHintTextColor(getColor(R.color.soft)); find.setSingleLine(); find.setTextSize(16);
        find.setBackground(Ui.round(getColor(R.color.bar), Ui.dp(this, 14)));
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int c, int d) { query = s.toString().trim().toLowerCase(Locale.ROOT); filter(); }
            @Override public void afterTextChanged(Editable e) { }
        });
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-1, -2); fp.setMargins(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 8));
        top.addView(find, fp);
        chips = new LinearLayout(this); chips.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 8)); top.addView(chips);
        root.addView(top, -1, -2);
        banner = new LinearLayout(this); banner.setOrientation(LinearLayout.VERTICAL); banner.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 16)); banner.setBackground(Ui.round(getColor(R.color.bar), Ui.dp(this, 18)));
        TextView bt = Ui.text(this, "To list, rename, move and delete every PDF on this phone, litPDF needs file access. Nothing leaves the phone: the app has no internet permission.", 14.5f, R.color.ink); bt.setLineSpacing(0, 1.15f); banner.addView(bt);
        TextView allow = Ui.button(this, "Allow file access", true, v -> askAccess()); LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, -2); ap.topMargin = Ui.dp(this, 12); banner.addView(allow, ap);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2); bp.setMargins(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 8)); root.addView(banner, bp);
        empty = Ui.text(this, "", 15, R.color.soft); empty.setGravity(Gravity.CENTER); empty.setPadding(Ui.dp(this, 32), Ui.dp(this, 48), Ui.dp(this, 32), 0); root.addView(empty, -1, -2);
        list = new ListView(this); list.setDivider(null); list.setAdapter(adapter); list.setClipToPadding(false); list.setSelector(android.R.color.transparent);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bottom = new LinearLayout(this); bottom.setBackgroundColor(getColor(R.color.bg));
        open = Ui.button(this, "Open a file", true, v -> { try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), OPEN); } catch (android.content.ActivityNotFoundException e) { Ui.toast(this, "No file picker on this phone"); } });
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(-1, -2); op.setMargins(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 12)); bottom.addView(open, op);
        root.addView(bottom, -1, -2);
        Ui.insets(root, top, bottom, null);
        root.setFocusableInTouchMode(true); root.requestFocus();
        setContentView(root);
        bg.execute(this::tidy);
    }
    /** Removes leftovers from earlier sessions. */
    private void tidy() {
        File[] f = new File(getCacheDir(), "work").listFiles(); long now = System.currentTimeMillis();
        if (f != null) for (File x : f) if (now - x.lastModified() > 24 * 3600_000L) x.delete();
    }
    @Override protected void onResume() { super.onResume(); refresh(); }
    @Override protected void onDestroy() { super.onDestroy(); bg.shutdown(); pics.shutdownNow(); }

    private boolean access() { return Build.VERSION.SDK_INT >= 30 ? Environment.isExternalStorageManager() : checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED; }
    private void askAccess() {
        if (Build.VERSION.SDK_INT < 30) { requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 9); return; }
        try { startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))); }
        catch (android.content.ActivityNotFoundException e) { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
    }
    @Override public void onRequestPermissionsResult(int r, String[] p, int[] g) { refresh(); }

    private void chip(String s, boolean on, boolean value) {
        TextView t = Ui.button(this, s, on, v -> { phone = value; getPreferences(0).edit().putBoolean("phone", phone).apply(); refresh(); });
        t.setTextSize(14); t.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.setMarginEnd(Ui.dp(this, 8)); chips.addView(t, p);
    }
    private void refresh() {
        chips.removeAllViews(); chip("Recent", !phone, false); chip("On this phone", phone, true);
        boolean ok = access(), ph = phone;
        banner.setVisibility(ph && !ok ? View.VISIBLE : View.GONE);
        bg.execute(() -> {
            List<Row> l = ph ? ok ? device() : new ArrayList<>() : recents();
            runOnUiThread(() -> { if (ph != phone || isDestroyed()) return; all.clear(); all.addAll(l); filter(); });
        });
    }
    private List<Row> recents() {
        List<Row> l = new ArrayList<>();
        for (Store.Item t : Store.recent(this)) {
            Row r = new Row(); r.id = t.id; r.name = t.name; r.size = t.size; r.time = t.time;
            if (t.id.startsWith("/")) { r.file = new File(t.id); if (access() && !r.file.exists()) continue; r.where = folder(r.file); }
            l.add(r);
        }
        return l;
    }
    private String folder(File f) { String p = f.getParent(), r = Environment.getExternalStorageDirectory().getPath(); return p == null ? "" : p.equals(r) ? "Phone storage" : p.startsWith(r + "/") ? p.substring(r.length() + 1) : p; }
    @SuppressWarnings("deprecation")
    private List<Row> device() {
        List<Row> l = new ArrayList<>(); String data = MediaStore.Files.FileColumns.DATA;
        try (Cursor c = getContentResolver().query(MediaStore.Files.getContentUri("external"), new String[]{data, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED},
                MediaStore.Files.FileColumns.MIME_TYPE + "='application/pdf' OR " + data + " LIKE '%.pdf'", null, null)) {
            while (c != null && c.moveToNext()) {
                if (c.getString(0) == null) continue;
                Row r = new Row(); r.file = new File(c.getString(0)); if (r.file.isDirectory() || !r.file.exists()) continue;
                r.id = r.file.getPath(); r.name = r.file.getName(); r.size = r.file.length(); r.time = r.file.lastModified(); r.where = folder(r.file); l.add(r);
            }
        } catch (RuntimeException e) { android.util.Log.w("litPDF", "list", e); }
        return l;
    }
    private void filter() {
        shown.clear();
        for (Row r : all) if (query.isEmpty() || r.name.toLowerCase(Locale.ROOT).contains(query) || r.where != null && r.where.toLowerCase(Locale.ROOT).contains(query)) shown.add(r);
        if (phone || sort != 0) shown.sort((a, b) -> sort == 1 ? a.name.compareToIgnoreCase(b.name) : sort == 2 ? Long.compare(b.size, a.size) : Long.compare(b.time, a.time));
        adapter.notifyDataSetChanged();
        empty.setVisibility(shown.isEmpty() && banner.getVisibility() == View.GONE ? View.VISIBLE : View.GONE);
        empty.setText(!query.isEmpty() ? "No file matches \"" + query + "\"" : phone ? "No PDFs found on this phone" : "PDFs you open will be listed here");
    }
    private void sortSheet() {
        String[] n = {"Newest first", "Name", "Largest first"};
        Ui.Sheet s = new Ui.Sheet(this, "Sort files", null);
        for (int i = 0; i < 3; i++) { int k = i; s.row(sort == i ? R.drawable.ic_check : R.drawable.ic_sort, n[i], null, () -> { sort = k; getPreferences(0).edit().putInt("sort", k).apply(); filter(); list.setSelection(0); }); }
        s.show();
    }

    // ------------------------------------------------------------ opening and file actions

    private void view(Row r) {
        Intent i = new Intent(this, ViewerActivity.class);
        if (r.file != null) i.putExtra("path", r.id); else i.setData(Uri.parse(r.id)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        startActivity(i);
    }
    @Override protected void onActivityResult(int q, int res, Intent d) {
        if (q != OPEN || res != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        try { getContentResolver().takePersistableUriPermission(u, d.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)); } catch (SecurityException ignored) { }
        Row r = new Row(); r.id = u.toString(); view(r);
    }
    private void actions(Row r) {
        Ui.Sheet s = new Ui.Sheet(this, r.name, Ui.size(r.size) + (r.where == null ? "" : "  ·  " + r.where));
        s.row(R.drawable.ic_share, "Share", null, () -> share(r));
        if (r.file != null && access()) {
            s.row(R.drawable.ic_edit, "Rename", null, () -> Ui.ask(this, "Rename", null, Ops.base(r.name), InputType.TYPE_CLASS_TEXT, "Rename", n -> { if (!n.trim().isEmpty()) move(r, new File(r.file.getParentFile(), Ops.clean(n) + ".pdf")); }));
            s.row(R.drawable.ic_folder, "Move to folder", null, () -> folders(r));
            s.row(R.drawable.ic_copy, "Duplicate", null, () -> { File t = free(r.file.getParentFile(), Ops.base(r.name) + " copy"); Ui.work(this, "Copying", j -> { Ops.copy(r.file, new FileOutputStream(t)); scan(t); return t; }, x -> refresh()); });
        }
        if (!phone) s.row(R.drawable.ic_close, "Remove from recent", "The file itself stays", () -> { Store.moved(this, r.id, null, null); refresh(); });
        if (r.file != null && access()) s.row(R.drawable.ic_trash, "Delete", null, () -> new Ui.Sheet(this, "Delete this file?", r.name + "\nIt cannot be brought back.").buttons("Delete", (Runnable) () -> {
            if (r.file.delete()) { scan(r.file); Store.moved(this, r.id, null, null); all.remove(r); filter(); } else Ui.toast(this, "Could not delete this file");
        }, "Keep it", null).show());
        s.show();
    }
    private void share(Row r) {
        Ui.work(this, "Preparing", j -> {
            File f = Ops.shared(this, Ops.base(r.name) + ".pdf");
            if (r.file != null) Ops.copy(r.file, new FileOutputStream(f));
            else try (java.io.InputStream in = getContentResolver().openInputStream(Uri.parse(r.id)); OutputStream o = new FileOutputStream(f)) { Doc.copy(in, o); }
            return f;
        }, f -> Ops.send(this, Collections.singletonList(f), "application/pdf"));
    }
    private void scan(File... f) { String[] p = new String[f.length]; for (int i = 0; i < p.length; i++) p[i] = f[i].getPath(); MediaScannerConnection.scanFile(this, p, null, null); }
    private static File free(File dir, String base) { File f = new File(dir, base + ".pdf"); for (int i = 2; f.exists(); i++) f = new File(dir, base + " " + i + ".pdf"); return f; }
    private void move(Row r, File to) {
        if (to.equals(r.file)) return;
        if (to.exists()) { Ui.toast(this, "A file with that name is already there"); return; }
        Ui.work(this, "Moving", j -> {
            if (!r.file.renameTo(to)) {   // another volume, such as an SD card
                try { Ops.copy(r.file, new FileOutputStream(to)); } catch (IOException e) { to.delete(); throw e; }
                if (to.length() != r.file.length()) { to.delete(); throw new IOException("Could not move this file"); }
                if (!r.file.delete()) throw new IOException("Copied, but the original could not be removed");
            }
            scan(r.file, to); return to;
        }, t -> { Store.moved(this, r.id, to.getPath(), to.getName()); r.file = to; r.id = to.getPath(); r.name = to.getName(); r.where = folder(to); filter(); });
    }
    private void folders(Row r) {
        Ui.work(this, "Looking for folders", j -> {
            TreeSet<String> s = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            File root = Environment.getExternalStorageDirectory();
            for (Row x : device()) s.add(x.file.getParent());
            for (String n : new String[]{Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_DOCUMENTS}) s.add(new File(root, n).getPath());
            File[] docs = new File(root, Environment.DIRECTORY_DOCUMENTS).listFiles(File::isDirectory);
            if (docs != null) for (File d : docs) s.add(d.getPath());
            s.remove(r.file.getParent());
            return s;
        }, s -> {
            Ui.Sheet q = new Ui.Sheet(this, "Move to folder", r.name);
            q.row(R.drawable.ic_check, "New folder", "Inside Documents", () -> Ui.ask(this, "New folder", null, "", InputType.TYPE_CLASS_TEXT, "Create and move", n -> {
                if (n.trim().isEmpty()) return;
                File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), Ops.clean(n));
                if (!d.isDirectory() && !d.mkdirs()) Ui.toast(this, "Could not create that folder"); else move(r, new File(d, r.name));
            }));
            for (String p : s) { File d = new File(p); q.row(R.drawable.ic_folder, d.getName(), folder(d), () -> { if (!d.isDirectory() && !d.mkdirs()) Ui.toast(this, "Could not open that folder"); else move(r, new File(d, r.name)); }); }
            q.show();
        });
    }

    // ------------------------------------------------------------ rows

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup p) {
            HomeActivity c = HomeActivity.this; LinearLayout l = (LinearLayout) v;
            if (l == null) {
                l = new LinearLayout(c); l.setGravity(Gravity.CENTER_VERTICAL); l.setPadding(Ui.dp(c, 16), Ui.dp(c, 8), Ui.dp(c, 6), Ui.dp(c, 8));
                ImageView im = new ImageView(c); im.setScaleType(ImageView.ScaleType.CENTER_CROP); im.setBackground(Ui.round(getColor(R.color.line), Ui.dp(c, 6))); im.setClipToOutline(true);
                l.addView(im, Ui.dp(c, 44), Ui.dp(c, 56));
                LinearLayout t = new LinearLayout(c); t.setOrientation(LinearLayout.VERTICAL); t.setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 6), 0);
                TextView n = Ui.text(c, "", 16, R.color.ink); n.setMaxLines(2); n.setEllipsize(TextUtils.TruncateAt.MIDDLE); n.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG); n.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
                TextView d = Ui.text(c, "", 13, R.color.soft); d.setSingleLine(); d.setEllipsize(TextUtils.TruncateAt.MIDDLE); d.setPadding(0, Ui.dp(c, 2), 0, 0);
                t.addView(n); t.addView(d); l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
                l.addView(Ui.icon(c, R.drawable.ic_more, "File actions", null));
                l.setBackground(Ui.press(c, null, 0));
            }
            Row r = shown.get(i); LinearLayout t = (LinearLayout) l.getChildAt(1);
            ((TextView) t.getChildAt(0)).setText(r.name);
            ((TextView) t.getChildAt(1)).setText(Ui.size(r.size) + "  ·  " + DateUtils.getRelativeTimeSpanString(r.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) + (r.where == null ? "" : "  ·  " + r.where));
            l.setOnClickListener(x -> view(r)); l.setOnLongClickListener(x -> { actions(r); return true; }); l.getChildAt(2).setOnClickListener(x -> actions(r));
            ImageView im = (ImageView) l.getChildAt(0); String k = r.id + ":" + r.size; im.setTag(k);
            Bitmap b = thumbs.get(k); im.setImageBitmap(b);
            if (b == null && !pics.isShutdown()) pics.execute(() -> {
                if (!k.equals(im.getTag())) return;
                Bitmap x = thumb(r, k); if (x == null) return;
                runOnUiThread(() -> { thumbs.put(k, x); if (k.equals(im.getTag())) im.setImageBitmap(x); });
            });
            return l;
        }
    }
    private Bitmap thumb(Row r, String key) {
        File dir = new File(getCacheDir(), "thumbs"); dir.mkdirs(); File f = new File(dir, Integer.toHexString(key.hashCode()) + key.length() + ".webp");
        if (f.exists()) return BitmapFactory.decodeFile(f.getPath());
        try (ParcelFileDescriptor fd = r.file != null ? ParcelFileDescriptor.open(r.file, ParcelFileDescriptor.MODE_READ_ONLY) : getContentResolver().openFileDescriptor(Uri.parse(r.id), "r")) {
            if (fd == null) return null;
            PdfRenderer q = new PdfRenderer(fd.dup());
            try (PdfRenderer.Page p = q.openPage(0)) {
                int w = Ui.dp(this, 44), h = Math.min(w * 3, Math.max(1, w * p.getHeight() / p.getWidth()));
                Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(0xffffffff); p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                try (OutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.WEBP, 80, o); }
                return b;
            } finally { q.close(); }
        } catch (Exception | OutOfMemoryError e) { return null; }
    }
}
