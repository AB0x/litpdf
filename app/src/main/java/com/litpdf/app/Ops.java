package com.litpdf.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import com.litpdf.core.Pdf;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** Everything that produces a new file. Results go to a temp file first and are checked before use. */
final class Ops {
    private interface Edit { void on(Pdf p) throws IOException; }

    private static File write(Context c, Doc d, Edit e, int dpi, Pdf.Codec codec, int pages, Ui.Job j) throws IOException {
        File f = Doc.temp(c, "out.pdf");
        try {
            for (int attempt = 0; ; attempt++) {
                Pdf p = d.parse(c, attempt == 1);
                try (OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16)) {
                    if (p.pages().size() != d.count) throw new IllegalStateException("Page count differs");
                    e.on(p);
                    p.save(o, dpi, codec == null ? null : p.images(null), codec, j);
                    break;
                } catch (IllegalStateException x) { if (attempt == 1) throw new IOException("This PDF is damaged and could not be changed"); }
            }
            Doc t = Doc.open(f, null);   // the system reader must accept the result before anything is replaced
            boolean ok = t.count == pages;
            t.close();
            if (!ok) throw new IOException("The result failed its check, so nothing was changed");
            return f;
        } catch (IOException | RuntimeException x) { f.delete(); throw x; }
    }

    /** Draws the added items into the page content for good. */
    static File bake(Context c, Doc d, List<El> els, Ui.Job j) throws IOException {
        TreeMap<Integer, List<El>> by = new TreeMap<>();
        for (El e : els) by.computeIfAbsent(e.page, k -> new ArrayList<>()).add(e);
        // Text goes through Android's own PDF writer: that embeds the font and shapes Arabic correctly.
        PdfDocument t = new PdfDocument();
        TreeMap<Integer, Integer> textPage = new TreeMap<>();
        TreeMap<Integer, float[]> size = new TreeMap<>();
        PdfRenderer r = d.another();
        try {
            for (int pg : by.keySet()) try (PdfRenderer.Page p = r.openPage(pg)) { size.put(pg, new float[]{p.getWidth(), p.getHeight()}); }
        } finally { r.close(); }
        File tf = Doc.temp(c, "text.pdf");
        try {
            for (int pg : by.keySet()) {
                PdfDocument.Page p = null;
                for (El e : by.get(pg)) if (e.type == El.TEXT) {
                    if (p == null) { float[] s = size.get(pg); p = t.startPage(new PdfDocument.PageInfo.Builder((int) s[0], (int) s[1], textPage.size() + 1).create()); }
                    e.draw(p.getCanvas(), false);
                }
                if (p != null) { t.finishPage(p); textPage.put(pg, textPage.size()); }
            }
            Pdf over = null;
            if (!textPage.isEmpty()) {
                try (OutputStream o = new FileOutputStream(tf)) { t.writeTo(o); }
                try (FileInputStream in = new FileInputStream(tf)) { over = new Pdf(in.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, tf.length())); }
            }
            final Pdf fo = over;
            return write(c, d, p -> {
                for (int pg : by.keySet()) {
                    double kx = p.pages().get(pg).w / size.get(pg)[0], ky = p.pages().get(pg).h / size.get(pg)[1];
                    List<Integer> gone = new ArrayList<>();
                    for (El e : by.get(pg)) if (e.erase != null && e.clean) for (int id : e.erase) gone.add(id);
                    if (!gone.isEmpty()) p.erase(pg, gone.stream().mapToInt(i -> i).toArray());   // the old words really leave the page
                    Pdf.Draw w = p.draw(pg);
                    for (El e : by.get(pg)) if (e.old != null && !e.clean) { double[] q = e.oldQuad(); for (int i = 0; i < 8; i++) q[i] *= (i & 1) == 0 ? kx : ky; w.quad(q, e.paper); }
                    for (El e : by.get(pg)) {
                        double x = e.x * kx, y = e.y * ky, ew = e.w * kx, eh = e.h * ky;
                        if (e.type == El.MARK || e.type == El.COVER) w.rect(x, y, ew, eh, e.color, e.type == El.MARK);
                        else if (e.type == El.INK) {
                            float[] q = new float[e.n];
                            for (int i = 0; i < e.n; i++) q[i] = (float) (e.pts[i] * ((i & 1) == 0 ? kx : ky));
                            w.ink(q, e.n, e.stroke * kx, e.color);
                        } else if (e.type == El.IMAGE) picture(w, e.image, x, y, ew, eh);
                    }
                    if (textPage.containsKey(pg)) w.overlay(fo, textPage.get(pg));
                    w.done();
                }
            }, 0, null, d.count, j);
        } finally { t.close(); tf.delete(); }
    }

    private static void picture(Pdf.Draw w, Bitmap b, double x, double y, double ew, double eh) {
        int bw = b.getWidth(), bh = b.getHeight();
        byte[] alpha = null; Bitmap solid = b;
        if (b.hasAlpha()) {
            alpha = new byte[bw * bh]; boolean any = false;
            int[] row = new int[bw];
            for (int i = 0; i < bh; i++) { b.getPixels(row, 0, bw, 0, i, bw, 1); for (int k = 0; k < bw; k++) { int a = row[k] >>> 24; alpha[i * bw + k] = (byte) a; any |= a != 255; } }
            if (!any) alpha = null;
            else { solid = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888); Canvas cv = new Canvas(solid); cv.drawColor(Color.WHITE); cv.drawBitmap(b, 0, 0, null); }
        }
        w.image(jpg(solid, 88), bw, bh, alpha, x, y, ew, eh);
    }
    private static byte[] jpg(Bitmap b, int q) { ByteArrayOutputStream o = new ByteArrayOutputStream(1 << 16); b.compress(Bitmap.CompressFormat.JPEG, q, o); return o.toByteArray(); }

    static File arrange(Context c, Doc d, int[] order, int[] turn, Ui.Job j) throws IOException {
        return write(c, d, p -> p.arrange(order, turn), 0, null, order.length, j);
    }

    /** Keeps text and lines as they are; pictures inside are re-encoded at the target resolution. */
    static File shrink(Context c, Doc d, int dpi, int quality, Ui.Job j) throws IOException { return write(c, d, p -> { }, dpi, codec(c, quality), d.count, j); }

    static Pdf.Codec codec(Context c, int quality) {
        return new Pdf.Codec() {
            @Override public byte[] jpeg(byte[] data, int w, int h) {
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(data, 0, data.length, o);
                    if (o.outWidth < 1) return null;
                    o.inJustDecodeBounds = false; o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, o.outWidth / w)));
                    Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                    if (b == null) return null;
                    if (b.getWidth() != w || b.getHeight() != h) { Bitmap s = Bitmap.createScaledBitmap(b, w, h, true); if (s != b) b.recycle(); b = s; }
                    byte[] r = jpg(b, quality); b.recycle();
                    return r;
                } catch (OutOfMemoryError e) { return null; }
            }
            @Override public byte[] encode(Pdf.Raster r) {
                Bitmap b = Bitmap.createBitmap(r.w, r.h, Bitmap.Config.ARGB_8888);
                int[] row = new int[r.w];
                for (int y = 0, p = 0; y < r.h; y++) {
                    for (int x = 0; x < r.w; x++) {
                        int a = r.px[p++] & 255;
                        row[x] = r.comps == 1 ? 0xff000000 | a * 0x10101 : 0xff000000 | a << 16 | (r.px[p++] & 255) << 8 | r.px[p++] & 255;
                    }
                    b.setPixels(row, 0, r.w, 0, y, r.w, 1);
                }
                byte[] j = jpg(b, quality); b.recycle();
                return j;
            }
            @Override public Pdf.Raster draw(byte[] pdf, int w, int h) {
                if ((long) w * h > 40_000_000L) return null;
                File f = Doc.temp(c, "one.pdf");
                try {
                    try (OutputStream o = new FileOutputStream(f)) { o.write(pdf); }
                    PdfRenderer q = new PdfRenderer(android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY));
                    Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(Color.WHITE);
                    try (PdfRenderer.Page p = q.openPage(0)) { p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT); } finally { q.close(); }
                    Pdf.Raster r = new Pdf.Raster(); r.w = w; r.h = h; r.comps = 3; r.px = new byte[w * h * 3];
                    int[] row = new int[w];
                    for (int y = 0, k = 0; y < h; y++) { b.getPixels(row, 0, w, 0, y, w, 1); for (int v : row) { r.px[k++] = (byte) (v >> 16); r.px[k++] = (byte) (v >> 8); r.px[k++] = (byte) v; } }
                    b.recycle();
                    return r;
                } catch (IOException | RuntimeException | OutOfMemoryError e) { android.util.Log.w("litPDF", "picture", e); return null; } finally { f.delete(); }
            }
        };
    }

    /** Rough size of the picture-only version: a few strips from a few pages are drawn and measured. */
    static long guessFlat(PdfRenderer r, int count, float[][] sizes, int dpi, int quality, boolean grey, java.util.function.BooleanSupplier stop) {
        double seen = 0, bytes = 0, all = 0;
        for (float[] s : sizes) all += area(s[0], s[1], dpi);
        int n = Math.min(4, count);
        for (int i = 0; i < n; i++) {
            int page = (int) ((i + .5) * count / n);
            try (PdfRenderer.Page p = r.openPage(page)) {
                float pw = p.getWidth(), ph = p.getHeight(), k = fit(pw, ph, dpi); int iw = Math.max(1, Math.round(pw * k)), ih = Math.max(1, Math.round(ph * k));
                int h = Math.min(ih, Math.max(16, 1_500_000 / iw)), strips = h == ih ? 1 : 3;
                Bitmap b = Bitmap.createBitmap(iw, h, Bitmap.Config.ARGB_8888);
                for (int t = 0; t < strips; t++) {
                    if (stop.getAsBoolean()) return -1;
                    b.eraseColor(Color.WHITE);
                    android.graphics.Matrix m = new android.graphics.Matrix(); m.setScale(iw / pw, ih / ph); m.postTranslate(0, -(strips == 1 ? 0 : (ih - h) * (t + .5f) / strips));
                    p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                    Bitmap o = b;
                    if (grey) { o = Bitmap.createBitmap(iw, h, Bitmap.Config.ARGB_8888); new Canvas(o).drawBitmap(b, 0, 0, greyPaint()); }
                    bytes += jpg(o, quality).length; seen += (double) iw * h;
                }
                b.recycle();
            } catch (RuntimeException | OutOfMemoryError e) { android.util.Log.w("litPDF", "estimate", e); }
        }
        return seen == 0 ? -1 : (long) (bytes / seen * all) + 400L * count + 500;
    }
    private static float fit(float pw, float ph, int dpi) { return (float) Math.min(dpi / 72f, Math.min(Math.sqrt(160e6 / (pw * (double) ph)), 16000 / pw)); }
    private static double area(float pw, float ph, int dpi) { double k = fit(pw, ph, dpi); return pw * k * ph * k; }
    private static Paint greyPaint() { Paint p = new Paint(); ColorMatrix m = new ColorMatrix(); m.setSaturation(0); p.setColorFilter(new ColorMatrixColorFilter(m)); return p; }

    /** Turns every page into a picture. Tall pages are done in strips so large drawings fit in memory. */
    static File flatten(Context c, Doc d, int dpi, int quality, boolean grey, Ui.Job j) throws IOException {
        File f = Doc.temp(c, "pictures.pdf");
        PdfRenderer r = d.another();
        Bitmap b = null, g = null;
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16)) {
            Pdf.ImageWriter w = new Pdf.ImageWriter(o);
            Paint gp = greyPaint();
            for (int i = 0; i < d.count; i++) {
                try (PdfRenderer.Page p = r.openPage(i)) {
                    float pw = p.getWidth(), ph = p.getHeight(), k = fit(pw, ph, dpi);
                    int iw = Math.max(1, Math.round(pw * k)), ih = Math.max(1, Math.round(ph * k));
                    int band = Math.min(ih, Math.max(64, 6_000_000 / iw));
                    w.page(pw, ph);
                    for (int y = 0; y < ih; y += band) {
                        if (!j.at(i * 1000 + (int) (1000L * y / ih), d.count * 1000)) throw new Pdf.Cancelled();
                        int h = Math.min(ih - y, band + 1);   // one shared row hides the seam
                        if (b == null || b.getWidth() != iw || b.getHeight() != h) { if (b != null) b.recycle(); b = Bitmap.createBitmap(iw, h, Bitmap.Config.ARGB_8888); }
                        b.eraseColor(Color.WHITE);
                        android.graphics.Matrix m = new android.graphics.Matrix();
                        m.setScale(iw / pw, ih / ph); m.postTranslate(0, -y);
                        p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        Bitmap out = b;
                        if (grey) {
                            if (g == null || g.getWidth() != iw || g.getHeight() != h) { if (g != null) g.recycle(); g = Bitmap.createBitmap(iw, h, Bitmap.Config.ARGB_8888); }
                            new Canvas(g).drawBitmap(b, 0, 0, gp); out = g;
                        }
                        double s = ph / (double) ih;
                        w.strip(jpg(out, quality), iw, h, 0, y * s, pw, h * s);
                    }
                    w.endPage();
                }
            }
            w.close();
        } catch (IOException | RuntimeException | OutOfMemoryError e) { f.delete(); throw e; }
        finally { r.close(); if (b != null) b.recycle(); if (g != null) g.recycle(); }
        return f;
    }

    /** Saves pages as picture files under Pictures/litPDF; returns how many. */
    static int pictures(Context c, Doc d, String base, int from, int to, int dpi, boolean png, Ui.Job j) throws IOException {
        PdfRenderer r = d.another();
        try {
            for (int i = from; i < to; i++) {
                if (!j.at(i - from, to - from)) throw new Pdf.Cancelled();
                Bitmap b;
                try (PdfRenderer.Page p = r.openPage(i)) {
                    float pw = p.getWidth(), ph = p.getHeight(), k = (float) Math.min(dpi / 72f, Math.sqrt(40e6 / (pw * (double) ph)));
                    b = Bitmap.createBitmap(Math.max(1, Math.round(pw * k)), Math.max(1, Math.round(ph * k)), Bitmap.Config.ARGB_8888);
                    b.eraseColor(Color.WHITE);
                    android.graphics.Matrix m = new android.graphics.Matrix(); m.setScale(b.getWidth() / pw, b.getHeight() / ph);
                    p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                }
                savePicture(c, b, base + " p" + (i + 1), png);
                b.recycle();
            }
        } finally { r.close(); }
        return to - from;
    }

    static Uri savePicture(Context c, Bitmap b, String name, boolean png) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name + (png ? ".png" : ".jpg"));
        v.put(MediaStore.Images.Media.MIME_TYPE, png ? "image/png" : "image/jpeg");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/litPDF");
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri u = c.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("Could not create the picture");
        try (OutputStream o = c.getContentResolver().openOutputStream(u)) { b.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 92, o); }
        v.clear(); v.put(MediaStore.Images.Media.IS_PENDING, 0);
        c.getContentResolver().update(u, v, null, null);
        return u;
    }

    /** Stores a finished PDF in Documents/litPDF, adds it to the recent list and returns its path. */
    @SuppressWarnings("deprecation")
    static String keep(Context c, File f, String base) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, base + ".pdf");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/litPDF");
        Uri table = MediaStore.Files.getContentUri("external"), u = c.getContentResolver().insert(table, v);
        if (u == null) throw new IOException("Could not create the file");
        try { copy(f, c.getContentResolver().openOutputStream(u, "wt")); } catch (IOException e) { c.getContentResolver().delete(u, null, null); throw e; }
        try (android.database.Cursor q = c.getContentResolver().query(u, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
            if (q == null || !q.moveToFirst() || q.getString(0) == null) throw new IOException("Saved, but the file could not be found again");
            String path = q.getString(0);
            Store.opened(c, path, new File(path).getName(), f.length(), 0);
            return path;
        }
    }

    static String clean(String name) {
        String n = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return n.isEmpty() || n.startsWith(".") ? "Document" + n : n;
    }
    static String base(String name) { return clean(name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf") ? name.substring(0, name.length() - 4) : name); }

    /** Puts a file in the share folder under a readable name. */
    static File shared(Context c, String name) {
        File dir = ShareProvider.dir(c); File[] old = dir.listFiles();
        long now = System.currentTimeMillis();
        if (old != null) for (File f : old) if (now - f.lastModified() > 6 * 3600_000L) f.delete();
        return new File(dir, clean(name));
    }
    static void copy(File from, OutputStream to) throws IOException { try (FileInputStream in = new FileInputStream(from); OutputStream o = to) { if (o == null) throw new IOException("Cannot write there"); Doc.copy(in, o); } }

    static void send(Activity a, List<File> files, String mime) {
        ArrayList<Uri> us = new ArrayList<>();
        for (File f : files) us.add(ShareProvider.uri(f));
        Intent i = new Intent(us.size() > 1 ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND).setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (us.size() > 1) i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, us); else i.putExtra(Intent.EXTRA_STREAM, us.get(0));
        ClipData cd = ClipData.newUri(a.getContentResolver(), "file", us.get(0));
        for (int k = 1; k < us.size(); k++) cd.addItem(new ClipData.Item(us.get(k)));
        i.setClipData(cd);
        a.startActivity(Intent.createChooser(i, null));
    }

    /** Replaces a file in one step, so a failure half way never leaves a broken PDF. */
    static void replace(File target, File with) throws IOException {
        File t = new File(target.getParentFile(), "." + target.getName() + ".tmp");
        try {
            copy(with, new FileOutputStream(t));
            if (t.length() != with.length() || !t.renameTo(target)) throw new IOException("Could not write to this folder. Use Save as.");
        } finally { t.delete(); }
    }
}
