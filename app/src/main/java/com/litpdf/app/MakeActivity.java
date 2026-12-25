package com.litpdf.app;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;

import com.litpdf.core.Pdf;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Share menu target: turns what another app sends into a PDF in Documents/litPDF and opens it. */
public final class MakeActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent i = getIntent(); String type = String.valueOf(i.getType());
        List<Uri> us = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) { List<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) us.addAll(l); }
        else { Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM); if (u != null) us.add(u); }
        us.removeIf(u -> u == null || !"content".equals(u.getScheme()));
        CharSequence text = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String subject = i.getStringExtra(Intent.EXTRA_SUBJECT);
        if (type.contains("officedocument") || type.startsWith("application/ms") || type.startsWith("application/vnd.ms")) { if (us.isEmpty()) nothing(); else office(us.get(0), type); return; }
        if (us.isEmpty() && text != null) {
            String t = text.toString().trim();
            if (t.matches("https?://\\S+")) { guide("This is only a link", "To keep the page itself, open the browser's menu, choose Print (or Share, then Print), and pick litPDF as the printer."); return; }
            make(subject == null || subject.isEmpty() ? "Text" : subject, j -> text(t));
        } else if (us.isEmpty()) nothing();
        else if (type.startsWith("text/")) { Uri u = us.get(0); make(null, j -> { try (InputStream in = getContentResolver().openInputStream(u)) { ByteArrayOutputStream o = new ByteArrayOutputStream(); Doc.copy(in, o); return text(new String(o.toByteArray(), StandardCharsets.UTF_8)); } }, u); }
        else if (type.equals("application/pdf")) make("Merged", j -> merge(us));
        else make(us.size() > 1 ? "Pictures" : null, j -> pictures(us, j), us.get(0));
    }
    private void nothing() { Ui.toast(this, "That app did not send anything litPDF can use"); finish(); }

    private void make(String name, Ui.Work<File> w, Uri... named) {
        Ui.work(this, "Making a PDF", j -> {
            try {
                File f = w.run(j);
                String n = name;
                if (n == null) { n = Doc.name(this, named[0]); int dot = n.lastIndexOf('.'); if (dot > 0) n = n.substring(0, dot); }
                n = n.replaceAll("\\s+", " "); if (n.length() > 80) n = n.substring(0, 80);
                try { return Ops.keep(this, f, Ops.base(n)); } finally { f.delete(); }
            } catch (Exception | OutOfMemoryError e) { runOnUiThread(this::finish); throw e instanceof Exception ? (Exception) e : new IOException("Not enough memory for that"); }
        }, path -> { startActivity(new Intent(this, ViewerActivity.class).putExtra("path", path)); Ui.toast(this, "Saved in Documents/litPDF"); finish(); }).setOnDismissListener(d -> { if (!isFinishing()) getWindow().getDecorView().postDelayed(this::finish, 1500); });
    }

    // ------------------------------------------------------------ converters

    private File pictures(List<Uri> us, Ui.Job j) throws IOException {
        File f = Doc.temp(this, "make.pdf");
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16)) {
            Pdf.ImageWriter w = new Pdf.ImageWriter(o);
            for (int i = 0; i < us.size(); i++) {
                if (!j.at(i, us.size())) throw new Pdf.Cancelled();
                Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), us.get(i)), (d, info, src) -> {
                    d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int a = info.getSize().getWidth(), h = info.getSize().getHeight(), m = Math.max(a, h); long area = (long) a * h;
                    double k = area > 16_000_000L ? Math.sqrt(16e6 / area) : 1;   // 16 megapixels is about 400 dpi on A4
                    if (k < 1) d.setTargetSize(Math.max(1, (int) (a * k)), Math.max(1, (int) (h * k)));
                });
                if (b.hasAlpha()) { Bitmap s = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888); Canvas c = new Canvas(s); c.drawColor(Color.WHITE); c.drawBitmap(b, 0, 0, null); b.recycle(); b = s; }
                double pw = b.getWidth() > b.getHeight() ? 842 : 595, ph = pw * b.getHeight() / b.getWidth();   // A4 wide, height follows the picture
                ByteArrayOutputStream jpg = new ByteArrayOutputStream(1 << 18); b.compress(Bitmap.CompressFormat.JPEG, 90, jpg);
                w.page(pw, ph); w.strip(jpg.toByteArray(), b.getWidth(), b.getHeight(), 0, 0, pw, ph); w.endPage();
                b.recycle();
            }
            w.close();
        }
        return f;
    }
    private File text(String t) throws IOException {
        if (t.length() > 3_000_000) throw new IOException("That text is too long");
        File f = Doc.temp(this, "make.pdf");
        TextPaint p = new TextPaint(TextPaint.ANTI_ALIAS_FLAG | TextPaint.LINEAR_TEXT_FLAG | TextPaint.SUBPIXEL_TEXT_FLAG); p.setTextSize(11.5f); p.setColor(0xff111111);
        int m = 50, w = 595 - 2 * m, room = 842 - 2 * m;
        StaticLayout l = StaticLayout.Builder.obtain(t, 0, t.length(), p, w).setLineSpacing(0, 1.25f).setAlignment(Layout.Alignment.ALIGN_NORMAL).setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).build();
        PdfDocument d = new PdfDocument();
        try (OutputStream o = new FileOutputStream(f)) {
            for (int line = 0, page = 1; line < l.getLineCount(); page++) {
                int top = l.getLineTop(line), end = line + 1;
                while (end < l.getLineCount() && l.getLineBottom(end) - top <= room) end++;
                PdfDocument.Page g = d.startPage(new PdfDocument.PageInfo.Builder(595, 842, page).create());
                Canvas c = g.getCanvas(); c.translate(m, m - top); c.clipRect(-m, top, w + m, l.getLineBottom(end - 1)); l.draw(c);
                d.finishPage(g); line = end;
            }
            d.writeTo(o);
        } finally { d.close(); }
        return f;
    }
    private File merge(List<Uri> us) throws IOException {
        List<Pdf> l = new ArrayList<>();
        for (Uri u : us) {
            Doc d;
            try { d = Doc.open(this, u, null); } catch (SecurityException e) { throw new IOException("One of these PDFs has a password. Open and save it without one first."); }
            try { l.add(d.parse(this, false)); } finally { d.close(); }
        }
        File f = Doc.temp(this, "make.pdf");
        Pdf first = l.get(0);
        if (l.size() > 1) first.append(l.subList(1, l.size()));
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16)) { first.save(o, null); }
        Doc.open(f, null).close();   // must open before it is offered
        return f;
    }

    // ------------------------------------------------------------ guidance

    private void office(Uri u, String type) {
        String app = type.contains("excel") || type.contains("sheet") ? "Excel" : type.contains("powerpoint") || type.contains("presentation") ? "PowerPoint" : "Word";
        Ui.Sheet s = new Ui.Sheet(this, "Print it to litPDF", "Only " + app + " knows the exact layout of this file, so let it do the drawing:\n\n1. Open the file in " + app + " or Google's version\n2. In its menu choose Print\n3. Pick litPDF as the printer and press the print button\n\nThe PDF appears in Documents/litPDF.");
        s.buttons("Close", (Runnable) this::finish, "Open the file", (Runnable) () -> Ui.work(this, "Opening", j -> {
            File f = Ops.shared(this, Doc.name(this, u)); try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(f)) { Doc.copy(in, o); } return f;
        }, f -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(ShareProvider.uri(f), type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); } catch (ActivityNotFoundException e) { Ui.toast(this, "No app on this phone opens this file"); }
            finish();
        }));
        s.d.setOnCancelListener(x -> finish());
        s.show();
    }
    private void guide(String title, String t) { Ui.Sheet s = new Ui.Sheet(this, title, t).buttons("Close", (Runnable) this::finish); s.d.setOnCancelListener(x -> finish()); s.show(); }

    /** Explains the two routes, from the home screen. */
    static void help(Activity a) {
        Ui.Sheet s = new Ui.Sheet(a, "Make PDFs from other apps", "Excel, Word, web pages, email: choose Print in that app and pick litPDF as the printer. The layout stays exact.\n\nPictures, text, several PDFs: choose Share, then Make PDF. Several PDFs become one file.\n\nEverything is saved in Documents/litPDF.");
        s.row(R.drawable.ic_print, "Printing settings", "If litPDF is not in the printer list, turn it on here", () -> { try { a.startActivity(new Intent(Settings.ACTION_PRINT_SETTINGS)); } catch (ActivityNotFoundException e) { Ui.toast(a, "Look for Printing in the phone's settings"); } });
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            s.row(R.drawable.ic_check, "Tell me when a print is ready", "Tap the notification to open the new PDF", () -> a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 10));
        s.buttons("Close", null).show();
    }
}
