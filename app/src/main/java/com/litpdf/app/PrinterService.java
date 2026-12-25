package com.litpdf.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PrintAttributes;
import android.print.PrinterCapabilitiesInfo;
import android.print.PrinterId;
import android.print.PrinterInfo;
import android.printservice.PrintJob;
import android.printservice.PrintService;
import android.printservice.PrinterDiscoverySession;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.List;

/** A printer that writes the document to Documents/litPDF instead of paper. */
public final class PrinterService extends PrintService {
    @Override protected PrinterDiscoverySession onCreatePrinterDiscoverySession() {
        return new PrinterDiscoverySession() {
            private PrinterInfo printer() {
                PrinterId id = generatePrinterId("litpdf");
                PrinterCapabilitiesInfo.Builder c = new PrinterCapabilitiesInfo.Builder(id);
                PrintAttributes.MediaSize[] ms = {PrintAttributes.MediaSize.ISO_A4, PrintAttributes.MediaSize.ISO_A3, PrintAttributes.MediaSize.ISO_A2, PrintAttributes.MediaSize.ISO_A1, PrintAttributes.MediaSize.ISO_A0, PrintAttributes.MediaSize.ISO_A5, PrintAttributes.MediaSize.NA_LETTER, PrintAttributes.MediaSize.NA_LEGAL, PrintAttributes.MediaSize.NA_TABLOID};
                for (PrintAttributes.MediaSize m : ms) c.addMediaSize(m, m == PrintAttributes.MediaSize.ISO_A4);
                c.addResolution(new PrintAttributes.Resolution("300", "300 dpi", 300, 300), true);
                c.setColorModes(PrintAttributes.COLOR_MODE_COLOR | PrintAttributes.COLOR_MODE_MONOCHROME, PrintAttributes.COLOR_MODE_COLOR);
                c.setMinMargins(PrintAttributes.Margins.NO_MARGINS);
                return new PrinterInfo.Builder(id, "litPDF", PrinterInfo.STATUS_IDLE).setDescription("Save as a PDF file").setIconResourceId(R.mipmap.ic_launcher).setCapabilities(c.build()).build();
            }
            @Override public void onStartPrinterDiscovery(List<PrinterId> priority) { addPrinters(Collections.singletonList(printer())); }
            @Override public void onStopPrinterDiscovery() { }
            @Override public void onValidatePrinters(List<PrinterId> ids) { addPrinters(Collections.singletonList(printer())); }
            @Override public void onStartPrinterStateTracking(PrinterId id) { addPrinters(Collections.singletonList(printer())); }
            @Override public void onStopPrinterStateTracking(PrinterId id) { }
            @Override public void onDestroy() { }
        };
    }
    @Override protected void onRequestCancelPrintJob(PrintJob job) { job.cancel(); }

    @Override protected void onPrintJobQueued(PrintJob job) {
        if (!job.start()) return;
        ParcelFileDescriptor in = job.getDocument().getData();
        String label = String.valueOf(job.getDocument().getInfo().getName());
        String name = label.isEmpty() || label.equals("null") ? String.valueOf(job.getInfo().getLabel()) : label;
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String path = null; File t = Doc.temp(this, "print.pdf");
            if (in != null) try (ParcelFileDescriptor p = in; InputStream i = new FileInputStream(p.getFileDescriptor()); OutputStream o = new FileOutputStream(t)) {
                Doc.copy(i, o);
                String n = name.replaceAll("\\.(docx?|xlsx?|pptx?|txt|html?)$", "");
                path = Ops.keep(this, t, Ops.base(n.length() > 80 ? n.substring(0, 80) : n));
            } catch (Exception e) { Log.w("litPDF", "print", e); }
            t.delete();
            final String saved = path;
            main.post(() -> {
                if (saved == null) { job.fail("litPDF could not save this file"); return; }
                job.complete();
                done(saved);
            });
        }).start();
    }
    private void done(String path) {
        String n = new File(path).getName();
        Ui.toast(this, "Saved " + n + " in Documents/litPDF");
        NotificationManager m = getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("made", "New PDFs", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(this, path.hashCode(), new Intent(this, ViewerActivity.class).putExtra("path", path).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        m.notify(path.hashCode(), new Notification.Builder(this, "made").setSmallIcon(R.drawable.ic_file).setContentTitle("PDF ready").setContentText(n).setContentIntent(open).setAutoCancel(true).build());
    }
}
