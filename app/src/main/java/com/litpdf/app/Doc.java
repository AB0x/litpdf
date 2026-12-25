package com.litpdf.app;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.pdf.LoadParams;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.system.Os;
import android.system.OsConstants;

import com.litpdf.core.Pdf;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** An open PDF. Page rendering uses the PDF engine built into Android, so the app ships none. */
final class Doc {
    static final Handler IO;   // every call into the shared renderer runs here
    static { HandlerThread t = new HandlerThread("pdf", android.os.Process.THREAD_PRIORITY_DISPLAY); t.start(); IO = new Handler(t.getLooper()); }

    final PdfRenderer r; final int count; final float w0, h0; final long size;
    private final ParcelFileDescriptor fd; private final File file; private final String password;
    private boolean closed;

    private Doc(File f, ParcelFileDescriptor fd, String password) throws IOException {
        this.fd = fd; file = f; this.password = password; size = fd.getStatSize();
        r = renderer(fd.dup(), password);
        count = r.getPageCount();
        if (count == 0) { close(); throw new IOException("This PDF has no pages"); }
        PdfRenderer.Page p = r.openPage(0);
        w0 = p.getWidth(); h0 = p.getHeight();
        p.close();
    }

    private static PdfRenderer renderer(ParcelFileDescriptor fd, String password) throws IOException {
        if (password != null && Build.VERSION.SDK_INT >= 35) return new PdfRenderer(fd, new LoadParams.Builder().setPassword(password).build());
        return new PdfRenderer(fd);
    }

    /** Throws SecurityException when a password is needed. */
    static Doc open(File f, String password) throws IOException {
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        try { return new Doc(f, fd, password); } catch (IOException | RuntimeException e) { fd.close(); throw e; }
    }
    static Doc open(Context c, Uri u, String password) throws IOException {
        if ("file".equals(u.getScheme())) return open(new File(u.getPath()), password);
        ParcelFileDescriptor fd = null;
        try {
            fd = c.getContentResolver().openFileDescriptor(u, "r");
            if (fd != null) {
                Os.lseek(fd.getFileDescriptor(), 0, OsConstants.SEEK_SET);
                if (fd.getStatSize() > 0) return new Doc(null, fd, password);
            }
        } catch (android.system.ErrnoException e) {
            // a pipe from a cloud app: copied below
        } catch (IOException | RuntimeException e) { if (fd != null) fd.close(); throw e; }
        if (fd != null) fd.close();
        File f = temp(c, "stream.pdf");
        try (InputStream in = c.getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(f)) { copy(in, o); }
        return open(f, password);
    }

    static File temp(Context c, String name) {
        File d = new File(c.getCacheDir(), "work"); d.mkdirs();
        return new File(d, System.nanoTime() + "-" + name);
    }
    static void copy(InputStream in, OutputStream o) throws IOException {
        if (in == null) throw new IOException("Cannot read this file");
        byte[] b = new byte[1 << 17];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
    }
    static String name(Context c, Uri u) {
        String n = null;
        if ("content".equals(u.getScheme())) {
            try (Cursor q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (q != null && q.moveToFirst()) n = q.getString(0);
            } catch (RuntimeException ignored) { }
        }
        if (n == null) n = u.getLastPathSegment();
        return n == null ? "Document.pdf" : n.substring(n.lastIndexOf('/') + 1);
    }

    void copyTo(OutputStream o) throws IOException {
        try (FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
            FileChannel ch = in.getChannel(); byte[] b = new byte[1 << 17];
            for (long p = 0; p < size; ) { int n = ch.read(ByteBuffer.wrap(b), p); if (n <= 0) break; o.write(b, 0, n); p += n; }
        }
    }

    /** A second renderer for background work, so the screen stays responsive. */
    PdfRenderer another() throws IOException {
        return renderer(file != null ? ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) : fd.dup(), password);
    }

    /** Opens the file in our own reader for editing. */
    Pdf parse(Context c, boolean scan) throws IOException {
        try (ParcelFileDescriptor d = fd.dup(); FileInputStream in = new FileInputStream(d.getFileDescriptor())) {
            return new Pdf(in.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, size), scan);
        } catch (Pdf.EncryptedException e) {
            if (Build.VERSION.SDK_INT < 35) throw new IOException("This PDF is protected. Changing it needs Android 15.");
            File f = temp(c, "open.pdf");
            try (ParcelFileDescriptor o = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE)) {
                PdfRenderer x = another();
                try { x.write(o, true); } finally { x.close(); }
            }
            try (FileInputStream in = new FileInputStream(f)) { return new Pdf(in.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, f.length()), scan); }
        }
    }

    /** A page as one screen-wide picture, with its size in points. */
    static final class Picture { Bitmap b; int page, forWidth; float w, h; }
    static Picture picture(PdfRenderer r, int page, int vw) {
        try (PdfRenderer.Page p = r.openPage(page)) {
            Picture o = new Picture(); o.page = page; o.forWidth = vw; o.w = p.getWidth(); o.h = p.getHeight();
            double fh = vw * (double) o.h / o.w, s = PdfView.baseScale(vw, fh);
            o.b = Bitmap.createBitmap(Math.max(1, (int) Math.round(vw * s)), Math.max(1, (int) Math.round(fh * s)), Bitmap.Config.ARGB_8888);
            o.b.eraseColor(0xffffffff);
            p.render(o.b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            o.b.prepareToDraw();
            return o;
        } catch (RuntimeException | OutOfMemoryError e) { android.util.Log.w("litPDF", "page " + page, e); return null; }
    }
    /** The first page to show, drawn while the screen is still being laid out. */
    Picture early;

    /** Draws a page into part of a bitmap. scale is pixels per point; x, y is where its corner lands. */
    static void draw(PdfRenderer r, int page, Bitmap b, float scaleX, float scaleY, float x, float y, Rect clip, boolean print) {
        try (PdfRenderer.Page p = r.openPage(page)) {
            Matrix m = new Matrix();
            m.setScale(scaleX, scaleY); m.postTranslate(x, y);
            p.render(b, clip, m, print ? PdfRenderer.Page.RENDER_MODE_FOR_PRINT : PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        }
    }

    /** Safe to call from any thread; waits its turn behind running renders. */
    void close() {
        IO.post(() -> {
            if (closed) return;
            closed = true;
            try { if (r != null) r.close(); } catch (RuntimeException ignored) { }
            try { fd.close(); } catch (IOException ignored) { }
        });
    }
    boolean isClosed() { return closed; }
}
