import com.litpdf.core.Pdf;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import javax.imageio.*;
import javax.imageio.stream.*;

/** Desktop driver for the PDF engine; run by test/check.py. */
public class CoreTest {
    static Pdf open(String f) throws IOException { try (FileChannel c = FileChannel.open(Paths.get(f))) { return new Pdf(c.map(FileChannel.MapMode.READ_ONLY, 0, c.size())); } }
    static byte[] jpg(BufferedImage i, float q) throws IOException {
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next(); ImageWriteParam p = w.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); p.setCompressionQuality(q);
        ByteArrayOutputStream o = new ByteArrayOutputStream(); w.setOutput(new MemoryCacheImageOutputStream(o)); w.write(null, new IIOImage(i, null, null), p); w.dispose(); return o.toByteArray();
    }
    static final Pdf.Codec CODEC = new Pdf.Codec() {
        public byte[] jpeg(byte[] j, int nw, int nh) {
            try {
                BufferedImage s = ImageIO.read(new ByteArrayInputStream(j)); if (s == null) return null;
                BufferedImage d = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB); Graphics2D g = d.createGraphics();
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR); g.drawImage(s, 0, 0, nw, nh, null);
                return jpg(d, .7f);
            } catch (IOException e) { return null; }
        }
        public Pdf.Raster draw(byte[] pdf, int w, int h) { return null; }
        public byte[] encode(Pdf.Raster r) {
            BufferedImage d = new BufferedImage(r.w, r.h, BufferedImage.TYPE_INT_RGB);
            for (int i = 0; i < r.w * r.h; i++) { int a = r.px[i * r.comps] & 255, b = r.comps == 1 ? a : r.px[i * 3 + 1] & 255, c = r.comps == 1 ? a : r.px[i * 3 + 2] & 255; d.setRGB(i % r.w, i / r.w, a << 16 | b << 8 | c); }
            try { return jpg(d, .7f); } catch (IOException e) { return null; }
        }
    };
    public static void main(String[] a) throws Exception {
        if (a[0].equals("batch")) {   // batch inDir outDir
            for (File f : new File(a[1]).listFiles((d, n) -> n.endsWith(".pdf"))) {
                String r;
                try {
                    Pdf p = open(f.getPath());
                    try (OutputStream o = new BufferedOutputStream(new FileOutputStream(a[2] + "/" + f.getName()))) { p.save(o, null); }
                    p = open(f.getPath());
                    try (OutputStream o = new BufferedOutputStream(new FileOutputStream(a[3] + "/" + f.getName()))) { p.save(o, 100, p.images(null), CODEC, null); }
                    r = "ok " + p.pages().size();
                } catch (Pdf.EncryptedException e) { r = "encrypted"; } catch (Throwable e) { r = "FAIL " + e + " @ " + (e.getStackTrace().length > 0 ? e.getStackTrace()[0] : ""); new File(a[2] + "/" + f.getName()).delete(); }
                System.out.println(f.getName() + "\t" + r);
            }
            return;
        }
        if (a[0].equals("lines")) {   // lines dir points.tsv outDir: for each file, page, x, y: read the phrase there, then erase it
            java.util.Map<String, java.util.List<String[]>> by = new java.util.TreeMap<>();
            for (String l : Files.readAllLines(Paths.get(a[2]))) { String[] f = l.split("\t"); by.computeIfAbsent(f[0], k -> new java.util.ArrayList<>()).add(f); }
            for (String f : by.keySet()) try {
                Pdf q = open(a[1] + "/" + f);
                for (String[] t : by.get(f)) {
                    com.litpdf.core.Content.Line l = q.content(Integer.parseInt(t[1]), true).lineAt(Double.parseDouble(t[2]), Double.parseDouble(t[3]), 1);
                    if (l == null) { System.out.println(f + "\t" + t[1] + "\tNONE"); continue; }
                    System.out.println(f + "\t" + t[1] + "\t" + l.text.replace('\t', ' ') + "\t" + (l.clean ? 1 : 0) + "\t" + (l.readable ? 1 : 0) + "\t" + l.box[0] + "," + l.box[1] + "," + l.box[2] + "," + l.box[3] + "\t" + l.size + "\t" + l.angle + "\t" + l.font);
                    if (l.clean) { q.erase(Integer.parseInt(t[1]), l.ids); try (OutputStream o = new BufferedOutputStream(new FileOutputStream(a[3] + "/" + f))) { q.save(o, null); } }
                }
            } catch (Throwable e) { System.out.println(f + "\t0\tFAIL " + e); }
            return;
        }
        if (a[0].equals("info")) { Pdf q = open(a[1]); java.util.List<Pdf.Image> l = q.images(null); long s = 0; for (Pdf.Image i : l) { System.out.printf("%dx%d %.0f dpi %d -> %d%n", i.w, i.h, i.dpi, i.bytes, q.shrunk(i, 100, CODEC)); s += q.shrunk(i, 100, CODEC); } System.out.println("estimate " + (q.rest(l, null) + s)); return; }
        Pdf p = open(a[1]);
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(a[2]))) {
            switch (a[0]) {
                case "edit": {
                    byte[] j = Files.readAllBytes(Paths.get(a[3])); BufferedImage im = ImageIO.read(new File(a[3]));
                    byte[] al = new byte[im.getWidth() * im.getHeight()]; java.util.Arrays.fill(al, (byte) 128);
                    for (int i = 0; i < p.pages().size(); i++) p.draw(i).rect(20, 30, 60, 20, 0xff0000, false).rect(100, 30, 60, 20, 0xffff00, true)
                        .image(j, im.getWidth(), im.getHeight(), null, 20, 60, 60, 40).image(j, im.getWidth(), im.getHeight(), al, 100, 60, 60, 40)
                        .ink(new float[]{20, 120, 60, 120, 60, 140}, 6, 4, 0x0000ff).overlay(open(a[4]), 0).done();
                    p.save(o, null); break;
                }
                case "merge": { java.util.List<Pdf> l = new java.util.ArrayList<>(); for (int i = 3; i < a.length; i++) l.add(open(a[i])); p.append(l); p.save(o, null); break; }
                case "arrange": { p.arrange(new int[]{2, 0}, new int[]{90, 0}); p.save(o, null); break; }
                case "images": {
                    Pdf.ImageWriter w = new Pdf.ImageWriter(o); byte[] j = Files.readAllBytes(Paths.get(a[3])); BufferedImage im = ImageIO.read(new File(a[3]));
                    for (int i = 0; i < 3; i++) { w.page(200, 300); w.strip(j, im.getWidth(), im.getHeight(), 0, 0, 200, 150); w.strip(j, im.getWidth(), im.getHeight(), 0, 150, 200, 150); w.endPage(); }
                    w.close(); break;
                }
            }
        }
    }
}
