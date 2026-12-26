package com.litpdf.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Reads what a page draws: where every picture sits and how large, and where every piece of text is.
 * Can also take chosen pieces of text out of the page. Positions are points from the top-left as displayed.
 */
public final class Content {
    /** A picture as placed on the page. */
    public static final class Pic {
        public int num; public double x, y, w, h; public int pw, ph;
        /** Pixels per printed inch. */ public double dpi;
    }
    /** One text drawing command. */
    static final class Run {
        double x, y, len, angle, size; String font; int color, id, from, to; double tx, unit; String op; boolean form, exact, hidden, vertical;
        double[] gx, ge; String[] gs;   // where each letter starts and ends along the line, and what it reads as
        double cos, sin;
    }
    /** A phrase on one line, ready to edit. */
    public static final class Line {
        /** Start of the baseline, length along it, letter height, clockwise angle in degrees. */
        public double x, y, len, size, angle; public String font = "", text = ""; public int color; public int[] ids;
        /** All letters were understood; when not, the unknown ones are left out of text. */ public boolean readable; public int unknown;
        /** The original can be taken out cleanly; when false it has to be covered. */ public boolean clean;
        /** The visible letters are part of a picture (scan with a text layer). */ public boolean hidden;
        /** Upright box around it: left, top, right, bottom. */ public double[] box;
    }

    public final List<Pic> pics = new ArrayList<>();
    final List<Run> runs = new ArrayList<>();
    private final Pdf doc; private final Pdf.Page page; private final boolean text; private final HashMap<Object, Font> fonts = new HashMap<>();
    private byte[] top; private int nextId; private int budget = 4_000_000;

    Content(Pdf doc, Pdf.Page p, boolean text) throws IOException {
        this.doc = doc; page = p; this.text = text;
        top = bytes(p);
        if (top == null) return;
        double[] m;
        switch (p.rotate) {   // page space to display space
            case 90: m = new double[]{0, 1, 1, 0, -p.y0, -p.x0}; break;
            case 180: m = new double[]{-1, 0, 0, 1, p.x1, -p.y0}; break;
            case 270: m = new double[]{0, -1, -1, 0, p.y1, p.x1}; break;
            default: m = new double[]{1, 0, 0, -1, -p.x0, p.y1};
        }
        State s = new State(); s.m = m;
        try { run(top, Pdf.dict(p.dict.get("Resources")), s, 0); } catch (RuntimeException e) { /* keep what was read so far */ }
    }

    static byte[] bytes(Pdf.Page p) throws IOException {
        Object c = Pdf.resolve(p.dict.get("Contents"));
        List<?> parts = c instanceof List ? (List<?>) c : Collections.singletonList(c);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (Object x : parts) { x = Pdf.resolve(x); if (x instanceof Pdf.Stream) { byte[] d = Pdf.decode((Pdf.Stream) x); if (d == null) return null; b.write(d); b.write(10); } }
        return b.toByteArray();
    }

    // ---------------------------------------------------------------- interpreter

    private static final class State implements Cloneable {
        double[] m; int color; Font font; double size, tc, tw, th = 1, tl, rise; int mode;
        State copy() { try { return (State) clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); } }
    }
    static double[] mul(double[] a, double[] b) {   // a applied first
        return new double[]{a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3], a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3], a[4] * b[0] + a[5] * b[2] + b[4], a[4] * b[1] + a[5] * b[3] + b[5]};
    }

    private void run(byte[] c, Pdf.Dict res, State s, int depth) throws IOException {
        if (res == null) res = new Pdf.Dict();
        ByteBuffer bb = ByteBuffer.wrap(c);
        ArrayList<State> stack = new ArrayList<>();
        ArrayList<Object> args = new ArrayList<>();
        double[] n = new double[8]; int nn = 0;
        double[] tm = {1, 0, 0, 1, 0, 0}, lm = tm;
        int p = 0, end = c.length, first = -1;
        while (p < end) {
            int k = c[p] & 255;
            if (k <= 32) { p++; continue; }
            if (k == '%') { while (p < end && c[p] != 10 && c[p] != 13) p++; continue; }
            if (first < 0) first = p;
            if (k >= '0' && k <= '9' || k == '-' || k == '.' || k == '+') {
                boolean neg = false; double v = 0, f = 0; int s0 = p;
                while (p < end) {
                    int q = c[p];
                    if (q == '-') neg = true; else if (q == '.') f = 1; else if (q >= '0' && q <= '9') { if (f > 0) { f /= 10; v += f * (q - '0'); } else v = v * 10 + q - '0'; } else if (q != '+') break;
                    p++;
                }
                if (p == s0) p++;
                if (nn == 8) { System.arraycopy(n, 1, n, 0, 7); nn = 7; }
                n[nn++] = neg ? -v : v;
                continue;
            }
            if (k == '/' || k == '(' || k == '<' || k == '[') {
                Pdf.Parser q = new Pdf.Parser(doc, bb, p);
                args.add(q.parse()); p = Math.max(p + 1, q.p);
                continue;
            }
            if (k == ')' || k == '>' || k == ']' || k == '{' || k == '}') { p++; continue; }
            int s0 = p; p++;
            while (p < end && !Pdf.Parser.delim(c[p] & 255)) p++;
            int len = p - s0, a = c[s0], b = len > 1 ? c[s0 + 1] : 0, d = len > 2 ? c[s0 + 2] : 0;
            if (--budget < 0) return;
            if (len == 1 && a == 'q') { if (stack.size() < 500) stack.add(s.copy()); }
            else if (len == 1 && a == 'Q') { if (!stack.isEmpty()) { State o = stack.remove(stack.size() - 1); s.m = o.m; s.color = o.color; s.font = o.font; s.size = o.size; s.tc = o.tc; s.tw = o.tw; s.th = o.th; s.tl = o.tl; s.rise = o.rise; s.mode = o.mode; } }
            else if (len == 2 && a == 'c' && b == 'm' && nn >= 6) s.m = mul(tail(n, nn), s.m);
            else if (len == 2 && a == 'D' && b == 'o' && !args.isEmpty()) xobject(args.get(args.size() - 1), res, s, depth);
            else if (len == 2 && a == 'B' && b == 'I') p = inline(c, bb, p);
            else if (text) {
                if (a == 'T' && len == 2) switch (b) {
                    case 'f': if (!args.isEmpty() && nn > 0) { s.font = font(res, args.get(args.size() - 1)); s.size = n[nn - 1]; } break;
                    case 'm': if (nn >= 6) tm = lm = tail(n, nn); break;
                    case 'd': case 'D': if (nn >= 2) { if (b == 'D') s.tl = -n[nn - 1]; tm = lm = mul(new double[]{1, 0, 0, 1, n[nn - 2], n[nn - 1]}, lm); } break;
                    case '*': tm = lm = mul(new double[]{1, 0, 0, 1, 0, -s.tl}, lm); break;
                    case 'c': if (nn > 0) s.tc = n[nn - 1]; break;
                    case 'w': if (nn > 0) s.tw = n[nn - 1]; break;
                    case 'z': if (nn > 0) s.th = n[nn - 1] / 100; break;
                    case 'L': if (nn > 0) s.tl = n[nn - 1]; break;
                    case 's': if (nn > 0) s.rise = n[nn - 1]; break;
                    case 'r': if (nn > 0) s.mode = (int) n[nn - 1]; break;
                    case 'j': case 'J': if (!args.isEmpty()) tm = show(args.get(args.size() - 1), s, tm, first, p, "", depth); break;
                    default:
                }
                else if (len == 2 && a == 'B' && b == 'T') tm = lm = new double[]{1, 0, 0, 1, 0, 0};
                else if (len == 1 && (a == '\'' || a == '"')) {
                    String pre = "T* ";
                    if (a == '"' && nn >= 2) { s.tw = n[nn - 2]; s.tc = n[nn - 1]; pre = Pdf.real(s.tw) + " Tw " + Pdf.real(s.tc) + " Tc T* "; }
                    tm = lm = mul(new double[]{1, 0, 0, 1, 0, -s.tl}, lm);
                    if (!args.isEmpty()) tm = show(args.get(args.size() - 1), s, tm, first, p, pre, depth);
                }
                else if (len == 2 && a == 'r' && b == 'g' && nn >= 3) s.color = rgb(n[nn - 3], n[nn - 2], n[nn - 1]);
                else if (len == 1 && a == 'g' && nn >= 1) s.color = rgb(n[nn - 1], n[nn - 1], n[nn - 1]);
                else if (len == 1 && a == 'k' && nn >= 4) s.color = cmyk(n, nn);
                else if (len == 2 && a == 'c' && b == 's') s.color = 0;
                else if (a == 's' && b == 'c' && (len == 2 || len == 3 && d == 'n')) s.color = nn >= 4 ? cmyk(n, nn) : nn == 3 ? rgb(n[0], n[1], n[2]) : nn == 1 && args.isEmpty() ? rgb(n[0], n[0], n[0]) : s.color;
            }
            args.clear(); nn = 0; first = -1;
        }
    }
    private static double[] tail(double[] n, int nn) { return Arrays.copyOfRange(n, nn - 6, nn); }
    private static int rgb(double r, double g, double b) { return c8(r) << 16 | c8(g) << 8 | c8(b); }
    private static int cmyk(double[] n, int nn) { double k = 1 - n[nn - 1]; return rgb((1 - n[nn - 4]) * k, (1 - n[nn - 3]) * k, (1 - n[nn - 2]) * k); }
    private static int c8(double v) { return (int) Math.round(Math.max(0, Math.min(1, v)) * 255); }

    private int inline(byte[] c, ByteBuffer bb, int p) {
        for (int i = p; i + 3 < c.length; i++) if (c[i] == 'I' && c[i + 1] == 'D' && c[i - 1] <= 32 && c[i + 2] <= 32) {
            for (int j = i + 3; j + 1 < c.length; j++) if (c[j] == 'E' && c[j + 1] == 'I' && (c[j - 1] == 10 || c[j - 1] == 13 || c[j - 1] == 32) && (j + 2 >= c.length || c[j + 2] == 10 || c[j + 2] == 13 || c[j + 2] == 32)) return j + 2;
            return c.length;
        }
        return p;
    }

    private void xobject(Object name, Pdf.Dict res, State s, int depth) throws IOException {
        Pdf.Dict xs = Pdf.dict(res.get("XObject"));
        Object ref = xs == null || !(name instanceof Pdf.Name) ? null : xs.get(((Pdf.Name) name).s), o = Pdf.resolve(ref);
        if (!(o instanceof Pdf.Stream)) return;
        Pdf.Stream x = (Pdf.Stream) o;
        if (Pdf.is(x.dict.get("Subtype"), "Image")) {
            Pic q = new Pic(); double[] m = s.m;
            q.num = ref instanceof Pdf.Ref ? ((Pdf.Ref) ref).num : -1;
            q.pw = Pdf.num(x.dict.get("Width")); q.ph = Pdf.num(x.dict.get("Height"));
            double[] xs4 = {m[4], m[4] + m[0], m[4] + m[2], m[4] + m[0] + m[2]}, ys = {m[5], m[5] + m[1], m[5] + m[3], m[5] + m[1] + m[3]};
            Arrays.sort(xs4); Arrays.sort(ys);
            q.x = xs4[0]; q.y = ys[0]; q.w = xs4[3] - xs4[0]; q.h = ys[3] - ys[0];
            double wi = Math.hypot(m[0], m[1]) / 72, hi = Math.hypot(m[2], m[3]) / 72;
            if (wi > 1e-6 && hi > 1e-6 && q.pw > 0 && q.ph > 0) { q.dpi = Math.min(q.pw / wi, q.ph / hi); pics.add(q); }
        } else if (Pdf.is(x.dict.get("Subtype"), "Form") && depth < 12) {
            byte[] c = Pdf.decode(x);
            if (c == null) return;
            State t = s.copy();
            Object mt = Pdf.resolve(x.dict.get("Matrix"));
            if (mt instanceof List && ((List<?>) mt).size() == 6) { double[] f = new double[6]; for (int i = 0; i < 6; i++) { Object v = Pdf.resolve(((List<?>) mt).get(i)); f[i] = v instanceof Number ? ((Number) v).doubleValue() : 0; } t.m = mul(f, t.m); }
            Pdf.Dict r = Pdf.dict(x.dict.get("Resources"));
            run(c, r == null ? res : r, t, depth + 1);
        }
    }

    // ---------------------------------------------------------------- text

    private double[] show(Object arg, State s, double[] tm, int from, int to, String pre, int depth) {
        Font f = s.font;
        if (f == null) return tm;
        Run r = new Run();
        List<?> parts = arg instanceof List ? (List<?>) arg : Collections.singletonList(arg);
        double x = 0; ArrayList<Double> gx = new ArrayList<>(), ge = new ArrayList<>(); ArrayList<String> gs = new ArrayList<>();
        r.exact = !f.guess;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (Object o : parts) {
            if (o instanceof Number) x -= ((Number) o).doubleValue() / 1000 * s.size * s.th;
            else if (o instanceof Pdf.Str) {
                byte[] b = ((Pdf.Str) o).b; int step = f.wide ? 2 : 1;
                for (int i = 0; i + step <= b.length; i += step) {
                    int code = f.wide ? (b[i] & 255) << 8 | b[i + 1] & 255 : b[i] & 255;
                    gx.add(x); gs.add(f.read(code));
                    double w = f.width(code) * s.size;
                    double e = x + w * s.th; ge.add(e); lo = Math.min(lo, Math.min(x, e)); hi = Math.max(hi, Math.max(x, e));   // some files write right to left
                    x += (w + s.tc + (!f.wide && code == 32 ? s.tw : 0)) * s.th;
                    if (f.unsure(code)) r.exact = false;
                }
            }
        }
        double[] after = mul(new double[]{1, 0, 0, 1, x, 0}, tm);
        if (gx.isEmpty()) return after;
        double[] m = mul(new double[]{1, 0, 0, 1, 0, s.rise}, mul(tm, s.m));
        double sx = Math.hypot(m[0], m[1]), sy = Math.hypot(m[2], m[3]);
        int sign = s.size * s.th < 0 ? -1 : 1;
        r.angle = Math.toDegrees(Math.atan2(m[1] * sign, m[0] * sign)); r.size = Math.abs(s.size) * sy * f.scale;
        r.cos = Math.cos(Math.toRadians(r.angle)); r.sin = Math.sin(Math.toRadians(r.angle));
        double zero = sign > 0 ? lo : hi;
        r.x = m[4] + zero * m[0]; r.y = m[5] + zero * m[1];
        r.len = (hi - lo) * sx; r.color = s.color; r.font = f.name; r.hidden = s.mode == 3; r.vertical = f.vertical;
        r.gx = new double[gx.size()]; r.ge = new double[r.gx.length];
        for (int i = 0; i < r.gx.length; i++) { double u = (gx.get(i) - zero) * sign * sx, v = (ge.get(i) - zero) * sign * sx; r.gx[i] = Math.min(u, v); r.ge[i] = Math.max(u, v); }
        r.gs = gs.toArray(new String[0]);
        r.from = from; r.to = to; r.tx = x; r.unit = s.size * s.th; r.op = pre; r.form = depth > 0;
        r.id = nextId++;
        runs.add(r);
        return after;
    }

    /** The phrase under a point, or null. slack is how far off the finger may be. */
    public Line lineAt(double px, double py, double slack) {
        Run hit = null; double best = Double.MAX_VALUE;
        for (Run r : runs) {
            if (r.size < .5 || blank(r) || r.vertical) continue;
            double dx = px - r.x, dy = py - r.y, u = dx * r.cos + dy * r.sin, v = -dx * r.sin + dy * r.cos;   // along and below the baseline
            double off = Math.max(Math.max(-u, u - r.len), Math.max(-v - r.size * .85, v - r.size * .25));
            if (off <= slack && off < best) { best = off; hit = r; }
        }
        if (hit == null) return null;
        // Neighbours on the same baseline join when the gap is smaller than a wide space.
        List<Run> l = new ArrayList<>(); l.add(hit);
        double a = 0, b = hit.len; boolean grew = true;
        List<Run> near = new ArrayList<>();
        for (Run r : runs) if (r != hit && Math.abs(Math.IEEEremainder(r.angle - hit.angle, 360)) < 1 && Math.abs(off(hit, r)) < hit.size * .3 && r.size > hit.size * .6 && r.size < hit.size * 1.6) near.add(r);
        while (grew) {
            grew = false;
            for (int i = near.size() - 1; i >= 0; i--) {
                Run r = near.get(i); double u = along(hit, r), e = u + r.len;
                if (u <= b + hit.size * .75 && e >= a - hit.size * .75) { l.add(r); near.remove(i); a = Math.min(a, u); b = Math.max(b, e); grew = true; }
            }
        }
        Line o = new Line();
        o.x = hit.x + a * hit.cos; o.y = hit.y + a * hit.sin; o.len = b - a; o.size = hit.size; o.angle = hit.angle; o.font = hit.font; o.color = hit.color;
        o.ids = new int[l.size()]; o.clean = true;
        for (int i = 0; i < l.size(); i++) { Run r = l.get(i); o.ids[i] = r.id; if (r.form || !r.exact) o.clean = false; if (r.hidden) o.hidden = true; }
        double t = o.size * .92, d = o.size * .24;
        double[] xs = {o.x + t * hit.sin, o.x - d * hit.sin, o.x + o.len * hit.cos + t * hit.sin, o.x + o.len * hit.cos - d * hit.sin}, ys = {o.y - t * hit.cos, o.y + d * hit.cos, o.y + o.len * hit.sin - t * hit.cos, o.y + o.len * hit.sin + d * hit.cos};
        Arrays.sort(xs); Arrays.sort(ys);
        o.box = new double[]{xs[0], ys[0], xs[3], ys[3]};
        read(o, hit, l);
        return o;
    }
    private static boolean blank(Run r) { for (String g : r.gs) if (g == null || !g.trim().isEmpty()) return false; return true; }
    private static double along(Run h, Run r) { return (r.x - h.x) * h.cos + (r.y - h.y) * h.sin; }
    private static double off(Run h, Run r) { return -(r.x - h.x) * h.sin + (r.y - h.y) * h.cos; }

    /** Letters are sorted by where they sit, then right-to-left stretches are turned into reading order. */
    private static void read(Line o, Run h, List<Run> l) {
        List<Object[]> g = new ArrayList<>();
        o.readable = true;
        for (Run r : l) { double u = along(h, r); for (int i = 0; i < r.gx.length; i++) g.add(new Object[]{u + r.gx[i], u + r.ge[i], r.gs[i]}); }
        g.sort((p, q) -> Double.compare((Double) p[0], (Double) q[0]));
        List<String> v = new ArrayList<>(); double last = Double.NaN; int rtl = 0, ltr = 0;
        Object[] was = null;
        for (Object[] x : g) {
            String s = (String) x[2];
            if (was != null && s != null && s.equals(was[2]) && (Double) x[0] - (Double) was[0] < o.size * .12) continue;   // drawn twice to look bold
            was = x;
            if (s == null || s.equals("\uFFFD")) { o.readable = false; o.unknown++; last = Math.max(Double.isNaN(last) ? -1e9 : last, (Double) x[1]); continue; }
            if (!Double.isNaN(last) && (Double) x[0] - last > o.size * .17 && !s.trim().isEmpty() && !v.isEmpty() && !v.get(v.size() - 1).trim().isEmpty()) v.add(" ");
            last = Math.max(Double.isNaN(last) ? -1e9 : last, (Double) x[1]);
            if (s.isEmpty()) continue;
            char c = s.charAt(0);
            if (c >= 0xFB1D && c <= 0xFEFC) s = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC);
            if (rtl(s.charAt(0))) rtl++; else if (Character.isLetter(s.charAt(0))) ltr++;
            v.add(s);
        }
        if (rtl > 0) {
            boolean base = rtl >= ltr;
            if (base) Collections.reverse(v);
            for (int i = 0; i < v.size(); ) {   // runs that go against the line's direction
                if (base ? !strong(v.get(i)) : !rtl(v.get(i).charAt(0))) { i++; continue; }
                int j = i, e = i + 1;
                while (j < v.size() && (base ? !rtl(v.get(j).charAt(0)) : !strong(v.get(j)))) { if (base ? strong(v.get(j)) : rtl(v.get(j).charAt(0))) e = j + 1; j++; }
                Collections.reverse(v.subList(i, e)); i = e;
            }
        }
        StringBuilder b = new StringBuilder(); for (String s : v) b.append(s);
        o.text = b.toString().replaceAll("[\\x00-\\x1f]", " ").replaceAll("\\s+", " ").trim();
    }
    static boolean rtl(char c) { return c >= 0x590 && c <= 0x8FF && !(c >= 0x660 && c <= 0x669) || c >= 0xFB1D && c <= 0xFDFF || c >= 0xFE70 && c <= 0xFEFC; }
    private static boolean strong(String s) { char c = s.charAt(0); return !rtl(c) && Character.isLetterOrDigit(c); }

    /** Content with the given text commands removed; the rest keeps its exact place. */
    byte[] without(HashSet<Integer> ids) {
        List<Run> l = new ArrayList<>();
        for (Run r : runs) if (ids.contains(r.id) && !r.form && r.exact) l.add(r);
        if (l.isEmpty()) return null;
        l.sort((a, b) -> a.from - b.from);
        ByteArrayOutputStream o = new ByteArrayOutputStream(top.length); int p = 0;
        for (Run r : l) {
            o.write(top, p, r.from - p);
            byte[] t = (r.op + "[" + (r.unit == 0 ? "0" : Pdf.real(-r.tx * 1000 / r.unit)) + "] TJ").getBytes(StandardCharsets.ISO_8859_1);
            o.write(t, 0, t.length); p = r.to;
        }
        o.write(top, p, top.length - p);
        return o.toByteArray();
    }

    // ---------------------------------------------------------------- fonts

    private Font font(Pdf.Dict res, Object name) {
        Pdf.Dict fs = Pdf.dict(res.get("Font"));
        Object ref = fs == null || !(name instanceof Pdf.Name) ? null : fs.get(((Pdf.Name) name).s);
        Pdf.Dict d = Pdf.dict(ref);
        if (d == null) return null;
        Object key = ref instanceof Pdf.Ref ? ref : d;
        Font f = fonts.get(key);
        if (f == null) { f = new Font(d); fonts.put(key, f); }
        return f;
    }

    private static final class Font {
        String name = ""; boolean wide, guess, vertical; double scale = 1, unit = .001, dw = 1000;
        double[] w; int first; final Map<Integer, Double> cid = new HashMap<>(); final Map<Integer, String> uni = new HashMap<>(); String[] enc; boolean std;

        Font(Pdf.Dict d) {
            Object bf = Pdf.resolve(d.get("BaseFont"));
            name = bf instanceof Pdf.Name ? ((Pdf.Name) bf).s : "";
            if (name.length() > 7 && name.charAt(6) == '+') name = name.substring(7);
            wide = Pdf.is(d.get("Subtype"), "Type0");
            try { Object t = Pdf.resolve(d.get("ToUnicode")); if (t instanceof Pdf.Stream) cmap(Pdf.decode((Pdf.Stream) t)); } catch (IOException | RuntimeException ignored) { }
            if (wide) {
                Object e = Pdf.resolve(d.get("Encoding"));
                String n = e instanceof Pdf.Name ? ((Pdf.Name) e).s : "?";
                if (!n.startsWith("Identity")) guess = true;
                vertical = n.endsWith("-V");
                Object df = Pdf.resolve(d.get("DescendantFonts"));
                Pdf.Dict c = df instanceof List && !((List<?>) df).isEmpty() ? Pdf.dict(((List<?>) df).get(0)) : null;
                if (c == null) { guess = true; return; }
                if (c.containsKey("DW")) dw = Pdf.num(c.get("DW"));
                Object ws = Pdf.resolve(c.get("W"));
                if (ws instanceof List) {
                    List<?> l = (List<?>) ws;
                    for (int i = 0; i + 1 < l.size(); ) {
                        int a = Pdf.num(l.get(i)); Object b = Pdf.resolve(l.get(i + 1));
                        if (b instanceof List) { int k = a; for (Object x : (List<?>) b) cid.put(k++, dbl(x)); i += 2; }
                        else { if (i + 2 >= l.size()) break; int z = Math.min(Pdf.num(b), a + 70000); double v = dbl(l.get(i + 2)); for (int k = a; k <= z; k++) cid.put(k, v); i += 3; }
                    }
                }
                return;
            }
            Object ws = Pdf.resolve(d.get("Widths")); first = Pdf.num(d.get("FirstChar"));
            Pdf.Dict fd = Pdf.dict(d.get("FontDescriptor"));
            dw = fd == null ? 0 : Pdf.num(fd.get("MissingWidth"));
            if (ws instanceof List) { w = new double[((List<?>) ws).size()]; for (int i = 0; i < w.length; i++) w[i] = dbl(((List<?>) ws).get(i)); }
            else {
                std = true; w = new double[95]; first = 32;
                boolean bold = name.contains("Bold");
                String t = name.startsWith("Times") ? AFM[bold ? 3 : 2] : AFM[bold ? 1 : 0];
                for (int i = 0; i < 95; i++) w[i] = name.startsWith("Courier") ? 600 : Integer.parseInt(t.substring(i * 3, i * 3 + 3), 16);
                if (!name.startsWith("Courier") && !name.startsWith("Helvetica") && !name.startsWith("Arial") && (!name.startsWith("Times") || name.contains("Italic"))) guess = true;
            }
            if (Pdf.is(d.get("Subtype"), "Type3")) {
                Object m = Pdf.resolve(d.get("FontMatrix")); double[] bb = Pdf.rect(d.get("FontBBox"));
                if (m instanceof List && ((List<?>) m).size() == 6) { unit = Math.abs(dbl(((List<?>) m).get(0))); if (bb != null && bb[3] > 0) scale = Math.min(4, Math.max(.05, bb[3] * Math.abs(dbl(((List<?>) m).get(3))) / .8)); }
            }
            encoding(Pdf.resolve(d.get("Encoding")), name.contains("Symbol") || name.contains("Dingbats") || name.contains("Wingdings"));
        }
        private static double dbl(Object o) { o = Pdf.resolve(o); return o instanceof Number ? ((Number) o).doubleValue() : 0; }
        double width(int c) {
            if (wide) { Double v = cid.get(c); return (v == null ? dw : v) * unit; }
            return (c >= first && c - first < w.length ? w[c - first] : std ? 556 : dw) * unit;
        }
        boolean unsure(int c) { return std && c > 126; }

        String read(int c) {
            String s = uni.get(c);
            if (s != null) return s;
            if (wide) return null;
            return enc[c];
        }
        private void encoding(Object e, boolean symbol) {
            enc = new String[256];
            if (!symbol || e != null) {
                boolean mac = e instanceof Pdf.Name && ((Pdf.Name) e).s.startsWith("Mac");
                for (int i = 32; i < 256; i++) {
                    if (mac && i > 126) continue;
                    enc[i] = new String(new byte[]{(byte) i}, java.nio.charset.Charset.forName("windows-1252"));
                    if (enc[i].equals("\uFFFD")) enc[i] = null;
                }
            }
            if (!(e instanceof Pdf.Dict)) return;
            Object df = Pdf.resolve(((Pdf.Dict) e).get("Differences")); int k = 0;
            if (df instanceof List) for (Object o : (List<?>) df) {
                o = Pdf.resolve(o);
                if (o instanceof Number) k = ((Number) o).intValue();
                else if (o instanceof Pdf.Name && k >= 0 && k < 256) enc[k++] = glyph(((Pdf.Name) o).s);
            }
        }
        private static String glyph(String n) {
            if (n.length() == 1) return n;
            try {
                if (n.matches("uni[0-9A-Fa-f]{4}")) return String.valueOf((char) Integer.parseInt(n.substring(3), 16));
                if (n.matches("u[0-9A-Fa-f]{4,5}")) return new String(Character.toChars(Integer.parseInt(n.substring(1), 16)));
            } catch (IllegalArgumentException ignored) { }
            return NAMES.get(n);
        }
        private static final Map<String, String> NAMES = new HashMap<>();
        static {
            String t = "space  |exclam !|quotedbl \"|numbersign #|dollar $|percent %|ampersand &|quotesingle '|quoteright \u2019|quoteleft \u2018|parenleft (|parenright )|asterisk *|plus +|comma ,|hyphen -|minus \u2212|period .|slash /|zero 0|one 1|two 2|three 3|four 4|five 5|six 6|seven 7|eight 8|nine 9|colon :|semicolon ;|less <|equal =|greater >|question ?|at @|bracketleft [|backslash \\|bracketright ]|asciicircum ^|underscore _|grave `|braceleft {|bar \u007c|braceright }|asciitilde ~|bullet \u2022|endash \u2013|emdash \u2014|quotedblleft \u201c|quotedblright \u201d|fi fi|fl fl|ff ff|ffi ffi|ffl ffl|degree \u00b0|plusminus \u00b1|multiply \u00d7|divide \u00f7|mu \u00b5|Omega \u03a9|Delta \u0394|phi \u03c6|copyright \u00a9|registered \u00ae|trademark \u2122|ellipsis \u2026|periodcentered \u00b7|section \u00a7|nbspace  |eacute \u00e9|egrave \u00e8|agrave \u00e0|ccedilla \u00e7|udieresis \u00fc|odieresis \u00f6|adieresis \u00e4|germandbls \u00df|twosuperior \u00b2|threesuperior \u00b3|onehalf \u00bd|onequarter \u00bc|dotlessi \u0131";
            for (String s : t.split("\\|(?=[A-Za-z])")) { int i = s.indexOf(' '); if (i > 0) NAMES.put(s.substring(0, i), s.substring(i + 1).isEmpty() ? " " : s.substring(i + 1)); }
        }

        /** ToUnicode table: bfchar and bfrange sections. */
        private void cmap(byte[] b) throws IOException {
            if (b == null) return;
            Pdf.Parser p = new Pdf.Parser(null, ByteBuffer.wrap(b), 0);
            List<Object> l = new ArrayList<>();
            while (true) {
                p.skip(); int c = p.at(p.p);
                if (c < 0) break;
                if (c == '<' || c == '[' || c == '/' || c == '(') { l.add(p.parse()); continue; }
                int s = p.p; while (!Pdf.Parser.delim(p.at(p.p))) p.p++;
                if (p.p == s) { p.p++; continue; }
                String w = p.str(s, p.p);
                if (w.startsWith("begin")) l.clear();
                else if (w.equals("endbfchar")) { for (int i = 0; i + 1 < l.size(); i += 2) if (l.get(i) instanceof Pdf.Str && l.get(i + 1) instanceof Pdf.Str) uni.put(code(l.get(i)), utf(l.get(i + 1), 0)); }
                else if (w.equals("endbfrange")) for (int i = 0; i + 2 < l.size(); i += 3) {
                    if (!(l.get(i) instanceof Pdf.Str) || !(l.get(i + 1) instanceof Pdf.Str)) continue;
                    int a = code(l.get(i)), z = Math.min(code(l.get(i + 1)), a + 65535); Object v = l.get(i + 2);
                    for (int k = a; k <= z; k++) {
                        if (v instanceof Pdf.Str) uni.put(k, utf(v, k - a));
                        else if (v instanceof List && k - a < ((List<?>) v).size() && ((List<?>) v).get(k - a) instanceof Pdf.Str) uni.put(k, utf(((List<?>) v).get(k - a), 0));
                    }
                }
            }
        }
        private static int code(Object o) { int v = 0; for (byte b : ((Pdf.Str) o).b) v = v << 8 | b & 255; return v; }
        private static String utf(Object o, int add) {
            byte[] b = ((Pdf.Str) o).b.clone();
            if (b.length == 1) return String.valueOf((char) ((b[0] & 255) + add));
            String s = new String(b, StandardCharsets.UTF_16BE);
            if (add == 0 || s.isEmpty()) return s;
            return s.substring(0, s.length() - 1) + (char) (s.charAt(s.length() - 1) + add);
        }
        /** Widths of the standard fonts for characters 32 to 126. */
        private static final String[] AFM = {
            "11611616322C22C37929B0BF14D14D18524811614D11611622C22C22C22C22C22C22C22C22C22C11611624824824822C3F729B29B2D22D229B26330A2D21161F429B22C3412D230A29B30A2D229B2632D229B3B029B29B2631161161161D522C14D22C22C1F422C22C11622C22C0DE0DE1F40DE34122C22C22C22C14D1F411622C1F42D21F41F41F414E10414E248",
            "11614D1DA22C22C3792D20EE14D14D18524811614D11611622C22C22C22C22C22C22C22C22C22C14D14D2482482482633CF2D22D22D22D229B26330A2D211622C2D22633412D230A29B30A2D229B2632D229B3B029B29B26314D11614D24822C14D22C26322C26322C14D26326311611622C11637926326326326318522C14D26322C30A22C22C1F4185118185248",
            "0FA14D1981F41F434130A0B414D14D1F42340FA14D0FA1161F41F41F41F41F41F41F41F41F41F41161162342342341BC3992D229B29B2D226322C2D22D214D1852D22633792D22D222C2D229B22C2632D22D23B02D22D226314D11614D1D51F414D1BC1F41BC1F41BC14D1F41F41161161F411630A1F41F41F41F414D1851161F41F42D21F41F41BC1E00C81E021D",
            "0FA14D22B1F41F43E834111614D14D1F423A0FA14D0FA1161F41F41F41F41F41F41F41F41F41F414D14D23A23A23A1F43A22D229B2D22D229B26330A30A1851F430A29B3B02D230A26330A2D222C29B2D22D23E82D22D229B14D11614D2451F414D1F422C1BC22C1BC14D1F422C11614D22C11634122C1F422C22C1BC18514D22C1F42D21F41F41BC18A0DC18A208"};
    }
}
