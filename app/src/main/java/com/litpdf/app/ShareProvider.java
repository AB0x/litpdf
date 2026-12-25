package com.litpdf.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Lends files from the private share folder to the app the user picks. Read only. */
public final class ShareProvider extends ContentProvider {
    static File dir(Context c) { File d = new File(c.getCacheDir(), "share"); d.mkdirs(); return d; }
    static Uri uri(File f) { return new Uri.Builder().scheme("content").authority("com.litpdf.app.share").appendPath(f.getName()).build(); }

    private File file(Uri u) throws FileNotFoundException {
        String n = u.getLastPathSegment();
        File d = dir(getContext()), f = new File(d, n == null ? "" : n);
        try { if (!f.getCanonicalFile().getParentFile().equals(d.getCanonicalFile()) || !f.isFile()) throw new FileNotFoundException(); }
        catch (FileNotFoundException e) { throw e; } catch (IOException e) { throw new FileNotFoundException(); }
        return f;
    }
    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public String getType(Uri u) {
        String n = String.valueOf(u.getLastPathSegment());
        return n.endsWith(".png") ? "image/png" : n.endsWith(".jpg") ? "image/jpeg" : n.endsWith(".pdf") ? "application/pdf"
                : java.util.Objects.requireNonNullElse(android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(n.lastIndexOf('.') + 1)), "application/octet-stream");
    }
    @Override public Cursor query(Uri u, String[] proj, String s, String[] a, String o) {
        File f;
        try { f = file(u); } catch (FileNotFoundException e) { return null; }
        if (proj == null) proj = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        Object[] row = new Object[proj.length];
        for (int i = 0; i < proj.length; i++) row[i] = OpenableColumns.DISPLAY_NAME.equals(proj[i]) ? f.getName() : OpenableColumns.SIZE.equals(proj[i]) ? f.length() : null;
        MatrixCursor c = new MatrixCursor(proj, 1); c.addRow(row);
        return c;
    }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
