package com.litpdf.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Small PDF reader/writer: opens a (memory mapped) file, lets pages be edited, reordered or dropped,
 * and writes a compact copy. No Android classes, so it runs and is tested on a plain JVM.
 */
public final class Pdf {

    // ---------------------------------------------------------------- object model

    public static final class Ref {
        final Pdf doc; final int num;
        Ref(Pdf d, int n) { doc = d; num = n; }
        @Override public boolean equals(Object o) { return o instanceof Ref && ((Ref) o).num == num && ((Ref) o).doc == doc; }
        @Override public int hashCode() { return num * 31 + System.identityHashCode(doc); }
    }

    public static final class Name {
        final String s;
        Name(String s) { this.s = s; }
        @Override public boolean equals(Object o) { return o instanceof Name && ((Name) o).s.equals(s); }
        @Override public int hashCode() { return s.hashCode(); }
        @Override public String toString() { return s; }
    }

    static final class Str { final byte[] b; Str(byte[] b) { this.b = b; } }

    public static final class Dict extends LinkedHashMap<String, Object> {
        Dict() { super(8); }
        Dict(Dict d) { super(d); }
        Dict with(String k, Object v) { put(k, v); return this; }
    }

    public static final class Stream {
        public final Dict dict;
        byte[] data;              // new data, or
        ByteBuffer src; int off, len;  // a slice of the source file
        Stream(Dict d, byte[] data) { dict = d; this.data = data; }
        Stream(Dict d, ByteBuffer s, int off, int len) { dict = d; src = s; this.off = off; this.len = len; }
        public int size() { return data != null ? data.length : len; }
        public byte[] raw() {
            if (data != null) return data;
            byte[] b = new byte[len];
            ByteBuffer d = src.duplicate(); d.position(off); d.get(b);
            return b;
        }
        InputStream open() {
            if (data != null) return new java.io.ByteArrayInputStream(data);
            final ByteBuffer d = src.duplicate(); d.position(off); d.limit(off + len);
            return new InputStream() {
                @Override public int read() { return d.hasRemaining() ? d.get() & 255 : -1; }
                @Override public int read(byte[] b, int o, int n) {
                    if (n == 0) return 0;
                    int k = Math.min(n, d.remaining()); if (k <= 0) return -1; d.get(b, o, k); return k;
                }
            };
        }
    }

    /** Thrown when the file is password protected; the caller must decrypt it first. */
    public static final class EncryptedException extends IOException { EncryptedException() { super("Encrypted PDF"); } }

    // ---------------------------------------------------------------- lexer / parser

    static final class Parser {
        final ByteBuffer b; final int end; int p; final Pdf doc; int depth;
        Parser(Pdf doc, ByteBuffer b, int p) { this.doc = doc; this.b = b; this.p = p; end = b.limit(); }

        int at(int i) { return i >= 0 && i < end ? b.get(i) & 255 : -1; }
        static boolean ws(int c) { return c == 32 || c == 10 || c == 13 || c == 9 || c == 12 || c == 0; }
        static boolean delim(int c) { return c < 0 || ws(c) || c == '/' || c == '<' || c == '>' || c == '[' || c == ']' || c == '(' || c == ')' || c == '%' || c == '{' || c == '}'; }
        static boolean digit(int c) { return c >= '0' && c <= '9'; }

        void skip() {
            for (;;) {
                int c = at(p);
                if (c == '%') { while (p < end && at(p) != 10 && at(p) != 13) p++; }
                else if (c >= 0 && ws(c)) p++;
                else return;
            }
        }
        boolean word(String w) {
            skip();
            for (int i = 0; i < w.length(); i++) if (at(p + i) != w.charAt(i)) return false;
            p += w.length();
            return true;
        }
        /** Unsigned integer at the cursor, or -1 (cursor restored). */
        long uint() {
            skip();
            int s = p; long v = 0;
            while (digit(at(p)) && p - s < 18) v = v * 10 + at(p++) - '0';
            return p == s ? -1 : v;
        }
        Object parse() throws IOException {
            skip();
            int c = at(p);
            if (c < 0) throw new IOException("Unexpected end");
            if (c == '/') { p++; return new Name(name()); }
            if (c == '(') return literal();
            if (c == '<') return at(p + 1) == '<' ? dict() : hex();
            if (c == '[') {
                p++;
                if (++depth > 400) throw new IOException("Too deep");
                ArrayList<Object> a = new ArrayList<>();
                for (;;) {
                    skip();
                    int k = at(p);
                    if (k == ']') { p++; break; }
                    if (k < 0) throw new IOException("Open array");
                    if (k == '>' ) break;
                    a.add(parse());
                }
                depth--;
                return a;
            }
            if (digit(c) || c == '-' || c == '+' || c == '.') return number();
            int s = p;
            while (!delim(at(p))) p++;
            if (p == s) { p++; return null; }
            String w = str(s, p);
            if (w.equals("true")) return Boolean.TRUE;
            if (w.equals("false")) return Boolean.FALSE;
            if (w.equals("null")) return null;
            if (w.startsWith("endobj") || w.startsWith("endstream")) throw new IOException("Broken object");
            return null;
        }
        String str(int s, int e) {
            char[] ch = new char[e - s];
            for (int i = s; i < e; i++) ch[i - s] = (char) at(i);
            return new String(ch);
        }
        String name() { int s = p; while (!delim(at(p))) p++; return str(s, p); }

        Object number() {
            int s = p; boolean real = false;
            if (at(p) == '-' || at(p) == '+') p++;
            while (digit(at(p)) || at(p) == '.' || at(p) == '-') { if (at(p) == '.') real = true; p++; }
            if (p == s) { p++; return 0L; }
            int e = p;
            while (!delim(at(p))) p++;   // junk such as 1.0f
            String t = str(s, e);
            if (!real) {
                long v;
                try { v = Long.parseLong(t.startsWith("+") ? t.substring(1) : t); } catch (Exception x) { v = 0; }
                if (v >= 0 && digit(at(s))) {
                    int keep = p; long g = uint();
                    if (g >= 0 && p > keep) {
                        skip();
                        if (at(p) == 'R' && delim(at(p + 1))) { p++; return v < Integer.MAX_VALUE ? new Ref(doc, (int) v) : null; }
                    }
                    p = keep;
                }
                return v;
            }
            try { return Double.parseDouble(t); } catch (Exception x) {
                int m = t.indexOf('-', 1);   // "0.-12" style garbage
                try { return Double.parseDouble(m > 0 ? t.substring(0, m) : "0"); } catch (Exception y) { return 0L; }
            }
        }
        Object literal() {
            p++;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int nest = 1;
            while (p < end) {
                int c = at(p++);
                if (c == '\\') {
                    c = at(p++);
                    switch (c) {
                        case 'n': o.write(10); break; case 'r': o.write(13); break; case 't': o.write(9); break;
                        case 'b': o.write(8); break; case 'f': o.write(12); break;
                        case 13: if (at(p) == 10) p++; break;
                        case 10: break;
                        default:
                            if (c >= '0' && c <= '7') {
                                int v = c - '0';
                                for (int i = 0; i < 2 && at(p) >= '0' && at(p) <= '7'; i++) v = v * 8 + at(p++) - '0';
                                o.write(v);
                            } else o.write(c);
                    }
                    continue;
                }
                if (c == '(') nest++;
                if (c == ')' && --nest == 0) break;
                o.write(c);
            }
            return new Str(o.toByteArray());
        }
        Object hex() {
            p++;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int hi = -1;
            while (p < end) {
                int c = at(p++);
                if (c == '>') break;
                int v = Character.digit(c, 16);
                if (v < 0) continue;
                if (hi < 0) hi = v; else { o.write(hi << 4 | v); hi = -1; }
            }
            if (hi >= 0) o.write(hi << 4);
            return new Str(o.toByteArray());
        }
        Dict dict() throws IOException {
            p += 2;
            if (++depth > 400) throw new IOException("Too deep");
            Dict d = new Dict();
            for (;;) {
                skip();
                int c = at(p);
                if (c == '>') { p += at(p + 1) == '>' ? 2 : 1; break; }
                if (c < 0) throw new IOException("Open dictionary");
                if (c != '/') { int before = p; parse(); if (p == before) p++; continue; }
                p++;
                String k = name();
                skip();
                if (at(p) == '>' && at(p + 1) == '>') { p += 2; break; }
                Object v = parse();
                if (v != null) d.put(k, v);
            }
            depth--;
            return d;
        }
        /** Object body at the cursor; picks up stream data when there is some. */
        Object body() throws IOException {
            Object o = parse();
            if (!(o instanceof Dict)) return o;
            int keep = p;
            if (!word("stream")) { p = keep; return o; }
            if (at(p) == 13) p++;
            if (at(p) == 10) p++;
            int start = p, len = -1;
            Object l = doc.resolve(((Dict) o).get("Length"));
            if (l instanceof Number) {
                long v = ((Number) l).longValue();
                if (v >= 0 && start + v <= end) {
                    p = (int) (start + v);
                    if (word("endstream")) len = (int) v;
                }
            }
            if (len < 0) {
                int e = find(b, "endstream", start, end);
                if (e < 0) e = find(b, "endobj", start, end);
                if (e < 0) e = end;
                if (e > start && at(e - 1) == 10) e--;
                if (e > start && at(e - 1) == 13) e--;
                len = e - start;
            }
            return new Stream((Dict) o, b, start, len);
        }
    }

    static int find(ByteBuffer b, String s, int from, int to) {
        byte[] n = s.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = from, e = to - n.length; i <= e; i++) {
            if (b.get(i) != n[0]) continue;
            for (int j = 1; j < n.length; j++) if (b.get(i + j) != n[j]) continue outer;
            return i;
        }
        return -1;
    }

    // ---------------------------------------------------------------- document

    private final ByteBuffer buf;
    private byte[] kind = new byte[1024];   // 0 unknown, 1 offset, 2 in object stream, 3 free
    private int[] where = new int[1024];
    private int[] index = new int[1024];
    private int top = 1;
    private Dict trailer = new Dict();
    private boolean rebuilt;
    private final Map<Integer, Object> changed = new HashMap<>();
    private final HashSet<Integer> dropped = new HashSet<>();
    private final Map<Integer, Object> cache = new LinkedHashMap<Integer, Object>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Integer, Object> e) { return size() > 1500; }
    };
    private static final class Packed { ByteBuffer b; int[] num, off; }
    private final Map<Integer, Packed> packs = new LinkedHashMap<Integer, Packed>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Integer, Packed> e) { return size() > 12; }
    };
    private final HashSet<Integer> loading = new HashSet<>();
    private List<Page> pages;

    public Pdf(ByteBuffer b) throws IOException { this(b, false); }

    /** With scan, the file's own index is ignored and every object is searched for (for damaged files). */
    public Pdf(ByteBuffer b, boolean scan) throws IOException {
        buf = b;
        try {
            if (scan) throw new IOException("Scan");
            int tail = Math.max(0, b.limit() - 2048), s = -1;
            for (int i = find(b, "startxref", tail, b.limit()); i >= 0; i = find(b, "startxref", i + 1, b.limit())) s = i;
            if (s < 0) throw new IOException("No startxref");
            Parser p = new Parser(this, b, s + 9);
            readXref(p.uint());
            if (trailer.containsKey("Encrypt")) throw new EncryptedException();
            if (!(resolve(trailer.get("Root")) instanceof Dict) || pages().isEmpty()) throw new IOException("No pages");
        } catch (EncryptedException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            rebuild();
            if (trailer.containsKey("Encrypt")) throw new EncryptedException();
            if (pages().isEmpty()) throw new IOException("No pages found in this PDF");
        }
    }

    private void entry(int n, int k, long w, int i) {
        if (n < 0 || n > 20_000_000) return;
        if (n >= kind.length) {
            int c = Math.max(n + 1, kind.length * 2);
            kind = Arrays.copyOf(kind, c); where = Arrays.copyOf(where, c); index = Arrays.copyOf(index, c);
        }
        if (n >= top) top = n + 1;
        kind[n] = (byte) k; where[n] = (int) w; index[n] = i;
    }
    private void entryIfNew(int n, int k, long w, int i) { if (n >= 0 && (n >= kind.length || kind[n] == 0)) entry(n, k, w, i); }

    private void readXref(long at) throws IOException {
        HashSet<Long> seen = new HashSet<>();
        ArrayDeque<Long> todo = new ArrayDeque<>();
        todo.add(at);
        while (!todo.isEmpty()) {
            long off = todo.poll();
            if (off < 0 || off >= buf.limit() || !seen.add(off)) { if (seen.size() <= 1 && !seen.contains(off)) throw new IOException("Bad xref"); continue; }
            Parser p = new Parser(this, buf, (int) off);
            Dict d;
            if (p.word("xref")) {
                for (;;) {
                    p.skip();
                    if (!Parser.digit(p.at(p.p))) break;
                    long first = p.uint(), n = p.uint();
                    if (n < 0) throw new IOException("Bad xref");
                    for (long i = 0; i < n; i++) {
                        long o = p.uint(); long g = p.uint();
                        p.skip();
                        int t = p.at(p.p++);
                        if (o < 0 || g < 0 || (t != 'n' && t != 'f')) throw new IOException("Bad xref entry");
                        entryIfNew((int) (first + i), t == 'n' && o > 0 ? 1 : 3, o, 0);
                    }
                }
                if (!p.word("trailer")) throw new IOException("No trailer");
                Object t = p.parse();
                if (!(t instanceof Dict)) throw new IOException("Bad trailer");
                d = (Dict) t;
                Object x = d.get("XRefStm");
                if (x instanceof Long) todo.addFirst((Long) x);
            } else {
                if (p.uint() < 0 || p.uint() < 0 || !p.word("obj")) throw new IOException("Bad xref stream");
                Object o = p.body();
                if (!(o instanceof Stream)) throw new IOException("Bad xref stream");
                Stream s = (Stream) o;
                d = s.dict;
                xrefStream(s);
            }
            for (Map.Entry<String, Object> e : d.entrySet()) if (!trailer.containsKey(e.getKey())) trailer.put(e.getKey(), e.getValue());
            Object prev = d.get("Prev");
            if (prev instanceof Number) todo.addLast(((Number) prev).longValue());
        }
    }

    private void xrefStream(Stream s) throws IOException {
        List<?> w = (List<?>) s.dict.get("W");
        int a = num(w.get(0)), b = num(w.get(1)), c = num(w.get(2));
        byte[] d = decode(s);
        if (d == null) throw new IOException("Unsupported xref filter");
        Object ix = s.dict.get("Index");
        List<Object> idx = new ArrayList<>();
        if (ix instanceof List) idx.addAll((List<?>) ix); else { idx.add(0L); idx.add(s.dict.get("Size")); }
        int p = 0;
        for (int k = 0; k + 1 < idx.size(); k += 2) {
            int first = num(idx.get(k)), n = num(idx.get(k + 1));
            for (int i = 0; i < n && p + a + b + c <= d.length; i++) {
                long t = a == 0 ? 1 : be(d, p, a), x = be(d, p + a, b), y = be(d, p + a + b, c);
                p += a + b + c;
                entryIfNew(first + i, t == 1 ? 1 : t == 2 ? 2 : 3, x, (int) y);
            }
        }
    }
    private static long be(byte[] d, int p, int n) { long v = 0; for (int i = 0; i < n; i++) v = v << 8 | d[p + i] & 255; return v; }

    /** Damaged file: find every "n g obj" by scanning. */
    private void rebuild() throws IOException {
        if (rebuilt) throw new IOException("Damaged PDF");
        rebuilt = true;
        Arrays.fill(kind, (byte) 0); top = 1; cache.clear(); packs.clear(); loading.clear(); pages = null; changed.clear();
        trailer = new Dict();
        int n = buf.limit();
        List<Integer> objStreams = new ArrayList<>();
        Dict lastXref = null;
        for (int i = find(buf, "obj", 0, n); i >= 0; i = find(buf, "obj", i + 3, n)) {
            int q = i - 1;
            while (q >= 0 && Parser.ws(buf.get(q))) q--;
            int e = q; while (q >= 0 && Parser.digit(buf.get(q))) q--;
            if (e == q) continue;
            int m = q; while (q >= 0 && Parser.ws(buf.get(q))) q--;
            if (m == q) continue;
            int f = q; while (q >= 0 && Parser.digit(buf.get(q))) q--;
            if (f == q) continue;
            long num = new Parser(this, buf, q + 1).uint();
            if (num <= 0 || num > 20_000_000) continue;
            entry((int) num, 1, q + 1, 0);
            Parser p = new Parser(this, buf, i + 3);
            p.skip();
            if (p.at(p.p) == '<' && p.at(p.p + 1) == '<') {
                try {
                    Dict d = p.dict();
                    Object t = d.get("Type");
                    if (t instanceof Name) {
                        String s = ((Name) t).s;
                        if (s.equals("ObjStm")) objStreams.add((int) num);
                        else if (s.equals("XRef")) lastXref = d;
                        else if (s.equals("Catalog")) trailer.put("Root", new Ref(this, (int) num));
                    }
                } catch (IOException ignored) { }
            }
        }
        for (int i = find(buf, "trailer", 0, n); i >= 0; i = find(buf, "trailer", i + 7, n)) {
            try {
                Object t = new Parser(this, buf, i + 7).parse();
                if (t instanceof Dict) for (Map.Entry<String, Object> x : ((Dict) t).entrySet()) trailer.put(x.getKey(), x.getValue());
            } catch (IOException ignored) { }
        }
        if (lastXref != null) for (String k : new String[]{"Root", "Info", "ID", "Encrypt"}) if (lastXref.containsKey(k)) trailer.put(k, lastXref.get(k));
        if (trailer.containsKey("Encrypt")) return;
        for (int s : objStreams) {
            try {
                Packed pk = pack(s);
                for (int i = 0; i < pk.num.length; i++) entryIfNew(pk.num[i], 2, s, i);
            } catch (IOException | RuntimeException ignored) { }
        }
        if (!(resolve(trailer.get("Root")) instanceof Dict)) {
            for (int i = 1; i < top; i++) {
                Object o = load(i);
                if (o instanceof Dict && is(((Dict) o).get("Type"), "Catalog")) trailer.put("Root", new Ref(this, i));
            }
        }
        if (!(resolve(trailer.get("Root")) instanceof Dict)) throw new IOException("This file is not a readable PDF");
    }

    private Packed pack(int n) throws IOException {
        Packed k = packs.get(n);
        if (k != null) return k;
        Object o = load(n);
        if (!(o instanceof Stream)) throw new IOException("Missing object stream");
        Stream s = (Stream) o;
        byte[] d = decode(s);
        if (d == null) throw new IOException("Unsupported object stream");
        k = new Packed();
        k.b = ByteBuffer.wrap(d);
        int cnt = num(resolve(s.dict.get("N"))), first = num(resolve(s.dict.get("First")));
        k.num = new int[cnt]; k.off = new int[cnt];
        Parser p = new Parser(this, k.b, 0);
        for (int i = 0; i < cnt; i++) { k.num[i] = (int) p.uint(); k.off[i] = first + (int) p.uint(); }
        packs.put(n, k);
        return k;
    }

    Object load(int n) {
        if (changed.containsKey(n)) return changed.get(n);
        if (n <= 0 || n >= top || kind[n] == 0 || kind[n] == 3) return null;
        Object c = cache.get(n);
        if (c != null) return c;
        if (!loading.add(n)) return null;
        try {
            Object o;
            if (kind[n] == 1) {
                Parser p = new Parser(this, buf, where[n]);
                if (p.uint() != n || p.uint() < 0 || !p.word("obj")) throw new IllegalStateException("Object " + n + " is not where the index says");
                o = p.body();
            } else {
                Packed k = pack(where[n]);
                int i = index[n];
                if (i < 0 || i >= k.num.length || k.num[i] != n) { i = -1; for (int j = 0; j < k.num.length; j++) if (k.num[j] == n) i = j; }
                if (i < 0) return null;
                o = new Parser(this, k.b, k.off[i]).parse();
            }
            if (o instanceof Ref) o = resolve(o);
            if (o != null) cache.put(n, o);
            return o;
        } catch (IOException e) {
            return null;
        } finally { loading.remove(n); }
    }

    static Object resolve(Object o) {
        for (int i = 0; o instanceof Ref && i < 32; i++) o = ((Ref) o).doc.load(((Ref) o).num);
        return o instanceof Ref ? null : o;
    }
    static Dict dict(Object o) { o = resolve(o); return o instanceof Dict ? (Dict) o : o instanceof Stream ? ((Stream) o).dict : null; }
    static int num(Object o) { o = resolve(o); return o instanceof Number ? ((Number) o).intValue() : 0; }
    static boolean is(Object o, String n) { o = resolve(o); return o instanceof Name && ((Name) o).s.equals(n); }

    Ref add(Object o) { int n = top; entry(n, 3, 0, 0); changed.put(n, o); return new Ref(this, n); }

    // ---------------------------------------------------------------- stream decoding (Flate and plain only)

    private static List<String> filters(Dict d) {
        List<String> r = new ArrayList<>();
        Object f = resolve(d.containsKey("Filter") ? d.get("Filter") : d.get("F"));
        if (f instanceof Name) r.add(((Name) f).s);
        if (f instanceof List) for (Object x : (List<?>) f) { x = resolve(x); if (x instanceof Name) r.add(((Name) x).s); }
        return r;
    }
    private static Dict parms(Dict d) {
        Object p = resolve(d.get("DecodeParms"));
        if (p instanceof List) p = ((List<?>) p).isEmpty() ? null : resolve(((List<?>) p).get(0));
        return p instanceof Dict ? (Dict) p : new Dict();
    }

    /** Reads decoded bytes; undoes PNG/TIFF row prediction on the fly so huge images never sit in memory. */
    private static final class Unpredict extends InputStream {
        final InputStream in; final int pred, bpp, row; byte[] cur, prev; int pos;
        Unpredict(InputStream in, Dict p) {
            this.in = in;
            pred = num(p.get("Predictor"));
            int colors = Math.max(1, num(p.get("Colors"))), bpc = p.containsKey("BitsPerComponent") ? num(p.get("BitsPerComponent")) : 8;
            int cols = p.containsKey("Columns") ? num(p.get("Columns")) : 1;
            bpp = Math.max(1, colors * bpc / 8);
            row = (int) (((long) colors * bpc * cols + 7) / 8);
            cur = new byte[row]; prev = new byte[row]; pos = row;
        }
        boolean next() throws IOException {
            byte[] t = prev; prev = cur; cur = t;
            int f = 0;
            if (pred >= 10) { f = in.read(); if (f < 0) return false; }
            int n = 0;
            while (n < row) { int k = in.read(cur, n, row - n); if (k < 0) break; n += k; }
            if (n == 0) return false;
            Arrays.fill(cur, n, row, (byte) 0);
            if (pred == 2) f = 1;
            byte[] c = cur, u = prev;
            switch (f) {
                case 1: for (int i = bpp; i < row; i++) c[i] += c[i - bpp]; break;
                case 2: for (int i = 0; i < row; i++) c[i] += u[i]; break;
                case 3: for (int i = 0; i < row; i++) c[i] += (byte) (((i >= bpp ? c[i - bpp] & 255 : 0) + (u[i] & 255)) >> 1); break;
                case 4:
                    for (int i = 0; i < row; i++) {
                        int a = i >= bpp ? c[i - bpp] & 255 : 0, b = u[i] & 255, d = i >= bpp ? u[i - bpp] & 255 : 0;
                        int q = a + b - d, x = Math.abs(q - a), y = Math.abs(q - b), z = Math.abs(q - d);
                        c[i] += (byte) (x <= y && x <= z ? a : y <= z ? b : d);
                    }
                    break;
                default:
            }
            pos = 0;
            return true;
        }
        @Override public int read() throws IOException { return pos >= row && !next() ? -1 : cur[pos++] & 255; }
        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (n == 0) return 0;
            if (pos >= row && !next()) return -1;
            int k = Math.min(n, row - pos);
            System.arraycopy(cur, pos, b, o, k); pos += k;
            return k;
        }
    }

    /** Undoes text encodings (ASCII85, hex) that some programs wrap around binary data; they add 25% or more. */
    private static Stream peel(Stream s) {
        try {
            List<String> f = filters(s.dict);
            byte[] d = null; int n = 0;
            while (n < f.size()) {
                String k = f.get(n);
                boolean a85 = k.equals("ASCII85Decode") || k.equals("A85");
                if (!a85 && !k.equals("ASCIIHexDecode") && !k.equals("AHx")) break;
                byte[] in = d == null ? s.raw() : d;
                ByteArrayOutputStream o = new ByteArrayOutputStream(in.length);
                long v = 0; int c = 0;
                for (byte b : in) {
                    int x = b & 255;
                    if (Parser.ws(x)) continue;
                    if (x == '~' || x == '>' && !a85) break;
                    if (a85) {
                        if (x == 'z' && c == 0) { o.write(0); o.write(0); o.write(0); o.write(0); continue; }
                        if (x < '!' || x > 'u') return s;
                        v = v * 85 + x - '!';
                        if (++c == 5) { for (int i = 24; i >= 0; i -= 8) o.write((int) (v >> i)); v = 0; c = 0; }
                    } else {
                        int h = Character.digit(x, 16); if (h < 0) return s;
                        v = v * 16 + h;
                        if (++c == 2) { o.write((int) v); v = 0; c = 0; }
                    }
                }
                if (c > 0) {
                    if (a85) { for (int i = c; i < 5; i++) v = v * 85 + 84; for (int i = 0; i < c - 1; i++) o.write((int) (v >> (24 - 8 * i))); }
                    else o.write((int) v << 4);
                }
                d = o.toByteArray(); n++;
            }
            if (d == null) return s;
            Dict nd = new Dict(s.dict); nd.remove("Length"); nd.remove("Filter");
            Object p = resolve(nd.remove("DecodeParms"));
            List<Object> rest = new ArrayList<>(), ps = new ArrayList<>();
            for (int i = n; i < f.size(); i++) { rest.add(new Name(f.get(i))); ps.add(p instanceof List && i < ((List<?>) p).size() ? ((List<?>) p).get(i) : null); }
            if (rest.size() == 1) { nd.put("Filter", rest.get(0)); if (ps.get(0) != null) nd.put("DecodeParms", ps.get(0)); }
            else if (!rest.isEmpty()) { nd.put("Filter", rest); if (p instanceof List) nd.put("DecodeParms", ps); }
            return new Stream(nd, d);
        } catch (RuntimeException e) { return s; }
    }

    /** Decoded data, or null when the filter is one we do not read. */
    static InputStream decoded(Stream s) {
        s = peel(s);
        List<String> f = filters(s.dict);
        if (f.isEmpty()) return s.open();
        if (f.size() > 1 || !(f.get(0).equals("FlateDecode") || f.get(0).equals("Fl"))) return null;
        final InputStream z = new InflaterInputStream(s.open(), new Inflater(), 16384);
        InputStream safe = new InputStream() {   // a truncated stream ends early instead of failing
            boolean dead;
            @Override public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) < 0 ? -1 : b[0] & 255; }
            @Override public int read(byte[] b, int o, int n) {
                if (dead) return -1;
                try { int k = z.read(b, o, n); if (k < 0) dead = true; return k; } catch (IOException e) { dead = true; return -1; }
            }
        };
        Dict p = parms(s.dict);
        return num(p.get("Predictor")) > 1 ? new Unpredict(safe, p) : safe;
    }
    static byte[] decode(Stream s) throws IOException {
        InputStream in = decoded(s);
        if (in == null) return null;
        ByteArrayOutputStream o = new ByteArrayOutputStream(Math.max(64, s.size() * 3));
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b, 0, b.length)) >= 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }
    static byte[] deflate(byte[] d) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(d.length / 2 + 64);
        Deflater df = new Deflater(6);
        try (DeflaterOutputStream z = new DeflaterOutputStream(o, df, 16384)) { z.write(d); } catch (IOException e) { throw new IllegalStateException(e); }
        df.end();
        return o.toByteArray();
    }
    private static Stream flate(Dict d, byte[] data) { return new Stream(d.with("Filter", new Name("FlateDecode")), deflate(data)); }

    // ---------------------------------------------------------------- pages

    public final class Page {
        final int num; Dict dict;
        double x0, y0, x1, y1; public int rotate;
        /** Size in points as displayed (after rotation). */
        public double w, h;
        Page(int num, Dict d) {
            this.num = num; dict = d;
            double[] m = rect(d.get("MediaBox")), c = rect(d.get("CropBox"));
            if (m == null) m = new double[]{0, 0, 612, 792};
            if (c != null) {
                double[] i = {Math.max(m[0], c[0]), Math.max(m[1], c[1]), Math.min(m[2], c[2]), Math.min(m[3], c[3])};
                if (i[2] > i[0] && i[3] > i[1]) m = i;
            }
            x0 = m[0]; y0 = m[1]; x1 = m[2]; y1 = m[3];
            rotate = ((Pdf.num(d.get("Rotate")) % 360) + 360) % 360 / 90 * 90;
            boolean side = rotate % 180 != 0;
            w = side ? y1 - y0 : x1 - x0; h = side ? x1 - x0 : y1 - y0;
        }
    }
    static double[] rect(Object o) {
        o = resolve(o);
        if (!(o instanceof List) || ((List<?>) o).size() < 4) return null;
        double[] r = new double[4];
        for (int i = 0; i < 4; i++) { Object v = resolve(((List<?>) o).get(i)); if (!(v instanceof Number)) return null; r[i] = ((Number) v).doubleValue(); }
        double[] n = {Math.min(r[0], r[2]), Math.min(r[1], r[3]), Math.max(r[0], r[2]), Math.max(r[1], r[3])};
        return n[2] - n[0] > 0 && n[3] - n[1] > 0 ? n : null;
    }

    private static final String[] INHERITED = {"Resources", "MediaBox", "CropBox", "Rotate"};

    public List<Page> pages() {
        if (pages != null) return pages;
        List<Page> out = new ArrayList<>();
        Dict root = dict(trailer.get("Root"));
        if (root != null) walk(root.get("Pages"), new Dict(), out, new HashSet<>(), 0);
        return pages = out;
    }
    private void walk(Object node, Dict inherit, List<Page> out, HashSet<Integer> seen, int depth) {
        Dict d = dict(node);
        if (d == null || depth > 200) return;
        int n = node instanceof Ref ? ((Ref) node).num : -1;
        Dict in = new Dict(inherit);
        for (String k : INHERITED) if (d.containsKey(k)) in.put(k, d.get(k));
        Object kids = resolve(d.get("Kids"));
        if (kids instanceof List && !is(d.get("Type"), "Page")) {
            if (n >= 0 && !seen.add(n)) return;
            for (Object k : (List<?>) kids) walk(k, in, out, seen, depth + 1);
            return;
        }
        Dict full = new Dict(d);
        full.putAll(in);
        if (n < 0 || !seen.add(n)) n = add(full).num;
        out.add(new Page(n, full));
    }

    /** Keeps only the listed pages (0-based) in that order, adding extra clockwise rotation to each. */
    public void arrange(int[] order, int[] turn) {
        List<Page> all = pages();
        Dict tree = new Dict();
        Ref tr = add(tree);
        List<Object> kids = new ArrayList<>();
        List<Page> now = new ArrayList<>();
        HashSet<Integer> used = new HashSet<>();
        for (int i = 0; i < order.length; i++) {
            Page p = all.get(order[i]);
            Dict d = new Dict(p.dict);
            int n = p.num;
            if (!used.add(n)) n = add(d).num;
            int r = (p.rotate + (turn == null ? 0 : turn[i]) + 360) % 360;
            if (r == 0) d.remove("Rotate"); else d.put("Rotate", (long) r);
            d.put("Parent", tr);
            changed.put(n, d);
            kids.add(new Ref(this, n));
            now.add(new Page(n, d));
        }
        tree.with("Type", new Name("Pages")).with("Kids", kids).with("Count", (long) kids.size());
        Dict root = new Dict(dict(trailer.get("Root")));
        root.put("Pages", tr);
        boolean lost = false;
        for (Page p : all) if (!used.contains(p.num)) {
            lost = true;
            dropped.add(p.num);   // links to removed pages become null, so nothing of them is written
            Object a = resolve(p.dict.get("Annots"));
            if (a instanceof List) for (Object x : (List<?>) a) if (x instanceof Ref) dropped.add(((Ref) x).num);
        }
        if (lost) {
            root.remove("StructTreeRoot"); root.remove("MarkInfo"); root.remove("PageLabels");
            Dict form = dict(root.get("AcroForm"));
            if (form != null) {
                Dict f = new Dict(form); Object fs = resolve(f.get("Fields"));
                List<Object> keep = new ArrayList<>();
                if (fs instanceof List) for (Object x : (List<?>) fs) if (!(x instanceof Ref) || !dropped.contains(((Ref) x).num)) keep.add(x);
                f.put("Fields", keep);
                if (keep.isEmpty()) root.remove("AcroForm"); else root.put("AcroForm", f);
            }
        }
        trailer.put("Root", add(root));
        pages = now;
    }

    /** Adds every page of the other files after this one's. */
    public void append(List<Pdf> others) {
        arrange(all(pages().size()), null);
        Dict root = dict(trailer.get("Root"));
        Object tr = root.get("Pages");
        Dict tree = dict(tr);
        List<Object> kids = new ArrayList<>((List<?>) tree.get("Kids"));
        for (Pdf o : others) {
            o.arrange(all(o.pages().size()), null);   // detaches its pages from their old tree
            for (Page p : o.pages) { p.dict.put("Parent", tr); kids.add(new Ref(o, p.num)); }
        }
        tree.put("Kids", kids); tree.put("Count", (long) kids.size());
    }
    private static int[] all(int n) { int[] a = new int[n]; for (int i = 0; i < n; i++) a[i] = i; return a; }

    // ---------------------------------------------------------------- reading and removing content

    /** What a page draws. With text false only pictures are collected, which is quicker. */
    public Content content(int page, boolean text) throws IOException { return new Content(this, pages().get(page), text); }

    /** Takes text commands (ids from Content) out of a page. */
    public void erase(int page, int[] ids) throws IOException {
        Page p = pages().get(page);
        HashSet<Integer> h = new HashSet<>(); for (int i : ids) h.add(i);
        byte[] b = new Content(this, p, true).without(h);
        if (b == null) return;
        Dict d = new Dict(p.dict);
        d.put("Contents", add(flate(new Dict(), b)));
        p.dict = d; changed.put(p.num, d);
    }

    // ---------------------------------------------------------------- drawing on a page

    /** Adds content on top of a page. Coordinates are points from the top-left corner as displayed. */
    public final class Draw {
        private final Page pg; private final Dict res, xobj, gs; private final StringBuilder s = new StringBuilder();
        private int seq;
        Draw(Page p) {
            pg = p;
            Dict r = dict(p.dict.get("Resources"));
            res = r == null ? new Dict() : new Dict(r);
            xobj = sub("XObject"); gs = sub("ExtGState");
            s.append("\nQ\nq\n");
            double[] m;
            switch (p.rotate) {
                case 90: m = new double[]{0, 1, 1, 0, p.x0, p.y0}; break;
                case 180: m = new double[]{-1, 0, 0, 1, p.x1, p.y0}; break;
                case 270: m = new double[]{0, -1, -1, 0, p.x1, p.y1}; break;
                default: m = new double[]{1, 0, 0, -1, p.x0, p.y1};
            }
            op("cm", m);
        }
        private Dict sub(String k) { Dict d = dict(res.get(k)); d = d == null ? new Dict() : new Dict(d); res.put(k, d); return d; }
        private String fresh(Dict d) { String n; do n = "Lit" + seq++; while (d.containsKey(n)); return n; }
        private void op(String o, double... v) { for (double x : v) s.append(real(x)).append(' '); s.append(o).append('\n'); }
        private void color(int rgb, String o) { op(o, (rgb >> 16 & 255) / 255.0, (rgb >> 8 & 255) / 255.0, (rgb & 255) / 255.0); }

        public Draw rect(double x, double y, double w, double h, int rgb, boolean highlight) {
            s.append("q\n");
            if (highlight) {
                String n = fresh(gs);
                gs.put(n, new Dict().with("Type", new Name("ExtGState")).with("BM", new Name("Multiply")));
                s.append('/').append(n).append(" gs\n");
            }
            color(rgb, "rg"); op("re", x, y, w, h); s.append("f\nQ\n");
            return this;
        }
        /** Filled four-sided shape: x,y of each corner in turn. */
        public Draw quad(double[] q, int rgb) {
            s.append("q\n"); color(rgb, "rg"); op("m", q[0], q[1]); for (int i = 2; i < 8; i += 2) op("l", q[i], q[i + 1]); s.append("f\nQ\n");
            return this;
        }
        /** Freehand line through x,y pairs, smoothed the same way the screen draws it. */
        public Draw ink(float[] p, int count, double width, int rgb) {
            if (count < 2) return this;
            s.append("q 1 J 1 j\n"); color(rgb, "RG"); op("w", width);
            double cx = p[0], cy = p[1];
            op("m", cx, cy);
            if (count < 4) op("l", cx + .01, cy);
            for (int i = 2; i + 1 < count; i += 2) {
                double qx = p[i - 2], qy = p[i - 1], ex = (qx + p[i]) / 2, ey = (qy + p[i + 1]) / 2;
                op("c", cx + (qx - cx) * 2 / 3, cy + (qy - cy) * 2 / 3, ex + (qx - ex) * 2 / 3, ey + (qy - ey) * 2 / 3, ex, ey);
                cx = ex; cy = ey;
            }
            if (count >= 4) op("l", p[count - 2], p[count - 1]);
            s.append("S Q\n");
            return this;
        }
        /** JPEG picture; alpha (one byte per pixel) is optional. */
        public Draw image(byte[] jpeg, int pw, int ph, byte[] alpha, double x, double y, double w, double h) {
            Dict d = new Dict().with("Type", new Name("XObject")).with("Subtype", new Name("Image")).with("Width", (long) pw).with("Height", (long) ph)
                    .with("ColorSpace", new Name("DeviceRGB")).with("BitsPerComponent", 8L).with("Filter", new Name("DCTDecode"));
            if (alpha != null) d.put("SMask", add(flate(new Dict().with("Type", new Name("XObject")).with("Subtype", new Name("Image"))
                    .with("Width", (long) pw).with("Height", (long) ph).with("ColorSpace", new Name("DeviceGray")).with("BitsPerComponent", 8L), alpha)));
            String n = fresh(xobj);
            xobj.put(n, add(new Stream(d, jpeg)));
            s.append("q\n"); op("cm", w, 0, 0, -h, x, y + h);
            s.append('/').append(n).append(" Do Q\n");
            return this;
        }
        /** Stretches a page of another PDF over this whole page. */
        public Draw overlay(Pdf other, int index) throws IOException {
            Page o = other.pages().get(index);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            Object c = resolve(o.dict.get("Contents"));
            List<?> parts = c instanceof List ? (List<?>) c : java.util.Collections.singletonList(c);
            for (Object x : parts) { x = resolve(x); if (x instanceof Stream) { byte[] d = decode((Stream) x); if (d != null) { b.write(d); b.write(10); } } }
            List<Object> box = new ArrayList<>(Arrays.asList(o.x0, o.y0, o.x1, o.y1));
            Dict d = new Dict().with("Type", new Name("XObject")).with("Subtype", new Name("Form")).with("BBox", box);
            if (o.dict.get("Resources") != null) d.put("Resources", o.dict.get("Resources"));
            String n = fresh(xobj);
            xobj.put(n, add(flate(d, b.toByteArray())));
            double sx = pg.w / o.w, sy = pg.h / o.h;
            s.append("q\n"); op("cm", sx, 0, 0, -sy, -o.x0 * sx, pg.h + o.y0 * sy);
            s.append('/').append(n).append(" Do Q\n");
            return this;
        }
        public void done() {
            s.append("Q\n");
            List<Object> c = new ArrayList<>();
            c.add(add(new Stream(new Dict(), "q\n".getBytes(StandardCharsets.ISO_8859_1))));
            Object old = p(pg.dict.get("Contents"));
            if (old instanceof List) c.addAll((List<?>) old); else if (pg.dict.get("Contents") != null) c.add(pg.dict.get("Contents"));
            c.add(add(flate(new Dict(), s.toString().getBytes(StandardCharsets.ISO_8859_1))));
            Dict d = new Dict(pg.dict);
            d.put("Contents", c); d.put("Resources", res);
            pg.dict = d;
            changed.put(pg.num, d);
        }
        private Object p(Object o) { return resolve(o); }
    }
    public Draw draw(int page) { return new Draw(pages().get(page)); }

    static String real(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        if (Double.isNaN(v) || Double.isInfinite(v)) return "0";
        BigDecimal d = new BigDecimal(v).setScale(Math.abs(v) < 1 ? 7 : 5, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros();
        return d.signum() == 0 ? "0" : d.toPlainString();
    }

    // ---------------------------------------------------------------- pictures inside the file

    /** Decoded, already downscaled pixels: comps is 1 (grey) or 3 (RGB). */
    public static final class Raster { public int w, h, comps; public byte[] px; }

    /** What a JPEG picture's colour space allows: 1 grey, 3 RGB, 0 anything else (left alone). */
    private static int comps(Object cs) {
        cs = resolve(cs);
        if (is(cs, "DeviceGray") || is(cs, "G")) return 1;
        if (is(cs, "DeviceRGB") || is(cs, "RGB")) return 3;
        if (cs instanceof List && !((List<?>) cs).isEmpty()) {
            List<?> l = (List<?>) cs;
            if (is(l.get(0), "CalGray")) return 1;
            if (is(l.get(0), "CalRGB")) return 3;
            if (is(l.get(0), "ICCBased") && l.size() > 1) { Dict d = dict(l.get(1)); int n = d == null ? 0 : num(d.get("N")); return n == 1 || n == 3 ? n : 0; }
        }
        return 0;
    }

    public interface Codec {
        /** Re-encode a JPEG file at the given size; null when it cannot be read. */
        byte[] jpeg(byte[] jpeg, int toW, int toH);
        /** Encode raw pixels as JPEG. */
        byte[] encode(Raster r);
        /** Draws a one-page PDF at the given pixel size, for picture formats only a full PDF engine reads; null if it cannot. */
        Raster draw(byte[] pdf, int w, int h);
    }

    /** A picture stored in the file. */
    public static final class Image {
        final int num; Stream s; boolean mask;
        public int w, h; public long bytes;
        /** Pixels per printed inch where it is shown largest; 0 when it is not placed directly on a page. */ public double dpi;
        Image(int n) { num = n; }
    }

    /** Every picture used by the pages, largest first. */
    public List<Image> images(Progress pr) throws IOException {
        Map<Integer, Image> m = new LinkedHashMap<>();
        Map<Integer, Double> inches = imageInches();
        int done = 0;
        for (Page p : pages()) {
            if (pr != null && !pr.at(done++, pages().size())) throw new Cancelled();
            Map<Integer, Double> here = new HashMap<>();
            collect(dict(p.dict.get("Resources")), 1, here, 0, new HashSet<>());
            if (here.isEmpty()) continue;
            Content c;
            try { c = new Content(this, p, false); } catch (IOException | RuntimeException e) { continue; }
            for (Content.Pic q : c.pics) {
                if (q.num < 0) continue;
                Image i = m.get(q.num);
                if (i == null) { i = image(q.num); if (i == null) continue; m.put(q.num, i); }
                if (i.dpi == 0 || q.dpi < i.dpi) i.dpi = q.dpi;
            }
        }
        for (Map.Entry<Integer, Double> e : inches.entrySet()) if (!m.containsKey(e.getKey())) {
            Image i = image(e.getKey());   // used in a pattern, or on a page we could not follow: assume it fills the page
            if (i != null) { i.dpi = Math.max(i.w, i.h) / e.getValue(); m.put(e.getKey(), i); }
        }
        for (Image i : new ArrayList<>(m.values())) {   // transparency masks follow the picture they belong to
            Object sm = i.s.dict.get("SMask");
            if (!(sm instanceof Ref)) continue;
            Image k = image(((Ref) sm).num);
            if (k != null) { k.mask = true; k.dpi = i.dpi * k.w / i.w; m.put(k.num, k); }
        }
        List<Image> l = new ArrayList<>(m.values());
        l.sort((x, y) -> Long.compare(y.bytes, x.bytes));
        return l;
    }
    private Image image(int n) {
        Object o = load(n);
        if (!(o instanceof Stream)) return null;
        Image i = new Image(n); i.s = (Stream) o; i.w = num(i.s.dict.get("Width")); i.h = num(i.s.dict.get("Height")); i.bytes = i.s.size();
        return i.w > 0 && i.h > 0 ? i : null;
    }

    /** New size in bytes of one picture at the target resolution (its old size if it cannot get smaller). */
    public long shrunk(Image i, int dpi, Codec codec) { Stream n = shrinkImage(peel(i.s), scale(i, dpi), i.mask, codec); return n == null ? i.bytes : n.size(); }
    /** Pixels a picture keeps at the target resolution. */
    public static double pixels(Image i, int dpi) { double k = scale(i, dpi); return i.w * k * i.h * k; }
    private static double scale(Image i, int dpi) { return i.dpi <= dpi * 1.05 ? 1 : dpi / i.dpi; }

    private static Raster shrinkRaw(Stream s, int tw, int th) throws IOException {
        Dict d = s.dict;
        int w = num(d.get("Width")), h = num(d.get("Height"));
        if (w < 1 || h < 1 || num(d.get("BitsPerComponent")) != 8) return null;
        byte[] pal = null; int n = comps(d.get("ColorSpace")), out = n;
        Object cs = resolve(d.get("ColorSpace"));
        if (n == 0 && cs instanceof List && ((List<?>) cs).size() == 4 && (is(((List<?>) cs).get(0), "Indexed") || is(((List<?>) cs).get(0), "I"))) {
            int bn = comps(((List<?>) cs).get(1));
            Object t = resolve(((List<?>) cs).get(3));
            byte[] tab = t instanceof Str ? ((Str) t).b : t instanceof Stream ? decode((Stream) t) : null;
            if (bn == 0 || tab == null) return null;
            pal = Arrays.copyOf(tab, 256 * bn); n = 1; out = bn;
        }
        if (n == 0) return null;
        InputStream in = decoded(s);
        if (in == null) return null;
        Raster r = new Raster();
        r.w = tw; r.h = th; r.comps = out;
        if ((long) r.w * r.h * out > 120_000_000L) return null;
        r.px = new byte[r.w * r.h * out];
        byte[] row = new byte[w * n];
        int[] sum = new int[r.w * out], cnt = new int[r.w], to = new int[w];
        for (int x = 0; x < w; x++) to[x] = (int) ((long) x * r.w / w);
        int cy = 0, rows = 0;
        for (int y = 0; y <= h; y++) {
            int ty = y == h ? -1 : (int) ((long) y * r.h / h);
            if (ty != cy) {
                for (int x = 0; x < r.w; x++) for (int c = 0; c < out; c++) {
                    int a = Math.max(1, cnt[x]);
                    r.px[(cy * r.w + x) * out + c] = (byte) ((sum[x * out + c] + a / 2) / a);
                }
                Arrays.fill(sum, 0); Arrays.fill(cnt, 0);
                cy = ty;
            }
            if (y == h) break;
            int got = 0;
            while (got < row.length) { int m = in.read(row, got, row.length - got); if (m < 0) break; got += m; }
            if (got < row.length) { if (got == 0 && ++rows > h / 2) return null; Arrays.fill(row, got, row.length, (byte) 0); }
            for (int x = 0; x < w; x++) {
                int t = to[x]; cnt[t]++;
                if (pal != null) { int q = (row[x] & 255) * out; for (int c = 0; c < out; c++) sum[t * out + c] += pal[q + c] & 255; }
                else for (int c = 0; c < out; c++) sum[t * out + c] += row[x * n + c] & 255;
            }
        }
        return r;
    }

    private Stream shrinkImage(Stream s, double k, boolean mask, Codec codec) {
        try {
            Dict d = s.dict;
            int w = num(d.get("Width")), h = num(d.get("Height"));
            if (w < 1 || h < 1 || Boolean.TRUE.equals(resolve(d.get("ImageMask"))) || d.containsKey("Matte") || resolve(d.get("Mask")) instanceof List || s.size() < 2048) return null;
            Dict sm = dict(d.get("SMask"));
            if (sm != null && sm.containsKey("Matte")) return null;
            int tw = Math.max(1, (int) Math.round(w * k)), th = Math.max(1, (int) Math.round(h * k));
            List<String> f = filters(d);
            Dict nd = new Dict(d);
            for (String x : new String[]{"DecodeParms", "Length", "Decode", "Intent"}) nd.remove(x);
            byte[] data = null; Raster r = null;
            boolean dct = f.size() == 1 && (f.get(0).equals("DCTDecode") || f.get(0).equals("DCT")), plain = !d.containsKey("Decode");
            if (dct && !mask && plain && comps(d.get("ColorSpace")) != 0) data = codec.jpeg(s.raw(), tw, th);
            else if (!dct && plain) r = shrinkRaw(s, tw, th);
            if (data == null && r == null) r = codec.draw(alone(d, s), tw, th);   // CMYK, JPEG 2000, fax, 16-bit and the rest
            if (data == null && r == null) return null;
            if (mask) {
                if (r.comps == 3) { byte[] g = new byte[r.w * r.h]; for (int i = 0; i < g.length; i++) g[i] = r.px[i * 3]; r.px = g; }
                data = deflate(r.px);
                nd.put("ColorSpace", new Name("DeviceGray")); nd.put("Filter", new Name("FlateDecode"));
            } else {
                if (data == null) data = codec.encode(r);
                nd.put("ColorSpace", new Name("DeviceRGB")); nd.put("Filter", new Name("DCTDecode"));
            }
            if (data == null || data.length > s.size() * 0.95) return null;
            nd.put("Width", (long) tw); nd.put("Height", (long) th); nd.put("BitsPerComponent", 8L);
            return new Stream(nd, data);
        } catch (IOException | RuntimeException e) { return null; }
    }

    private Pdf() { buf = ByteBuffer.allocate(0); }
    /** A tiny PDF holding just this picture, filling its page. */
    private static byte[] alone(Dict d, Stream s) throws IOException {
        Pdf p = new Pdf();
        Dict i = new Dict(d); i.remove("SMask"); i.remove("Mask"); i.remove("Length");
        Stream c = new Stream(i, s.data); c.src = s.src; c.off = s.off; c.len = s.len;
        Dict tree = new Dict(); Ref tr = p.add(tree);
        Dict pg = new Dict().with("Type", new Name("Page")).with("Parent", tr).with("MediaBox", new ArrayList<Object>(Arrays.asList(0L, 0L, 100L, 100L)))
                .with("Resources", new Dict().with("XObject", new Dict().with("I", p.add(c)))).with("Contents", p.add(new Stream(new Dict(), "100 0 0 100 0 0 cm /I Do".getBytes(StandardCharsets.ISO_8859_1))));
        tree.with("Type", new Name("Pages")).with("Count", 1L).with("Kids", new ArrayList<Object>(Arrays.asList(p.add(pg))));
        p.trailer.put("Root", p.add(new Dict().with("Type", new Name("Catalog")).with("Pages", tr)));
        ByteArrayOutputStream o = new ByteArrayOutputStream(s.size() + 2000);
        p.save(o, null);
        return o.toByteArray();
    }

    /** Longest side, in inches, of the biggest page each picture is used on. */
    private Map<Integer, Double> imageInches() {
        Map<Integer, Double> m = new HashMap<>();
        for (Page p : pages()) collect(dict(p.dict.get("Resources")), Math.max(p.w, p.h) / 72, m, 0, new HashSet<>());
        return m;
    }
    private void collect(Dict res, double inches, Map<Integer, Double> m, int depth, HashSet<Integer> seen) {
        Dict x = res == null || depth > 4 ? null : dict(res.get("XObject"));
        if (x == null) return;
        for (Object o : x.values()) {
            Dict d = dict(o);
            if (d == null || !(o instanceof Ref) || !seen.add(((Ref) o).num)) continue;
            if (is(d.get("Subtype"), "Image")) {
                bigger(m, ((Ref) o).num, inches);
                if (d.get("SMask") instanceof Ref) bigger(m, ((Ref) d.get("SMask")).num, inches);
            } else if (is(d.get("Subtype"), "Form")) collect(dict(d.get("Resources")), inches, m, depth + 1, seen);
        }
    }
    private static void bigger(Map<Integer, Double> m, int n, double v) { Double o = m.get(n); if (o == null || o < v) m.put(n, v); }

    // ---------------------------------------------------------------- writer

    public interface Progress { /** Return false to cancel. */ boolean at(int done, int total); }
    public static final class Cancelled extends IOException { public Cancelled() { super("Cancelled"); } }

    static final class Out extends OutputStream {
        final OutputStream o; long n;
        Out(OutputStream o) { this.o = o; }
        @Override public void write(int b) throws IOException { o.write(b); n++; }
        @Override public void write(byte[] b, int f, int l) throws IOException { o.write(b, f, l); n += l; }
        void s(String t) throws IOException { write(t.getBytes(StandardCharsets.ISO_8859_1)); }
    }

    private final class Writer {
        final Out out; final Map<Ref, Integer> ids = new HashMap<>(); final ArrayDeque<Ref> queue = new ArrayDeque<>();
        int next = 1; long[] pos = new long[1024]; int[] slot = new int[1024];
        ByteArrayOutputStream pack = new ByteArrayOutputStream(); StringBuilder head = new StringBuilder(); List<Integer> packed = new ArrayList<>();
        Writer(OutputStream o) { out = new Out(o); }

        int alloc() { if (next >= pos.length) { pos = Arrays.copyOf(pos, next * 2); slot = Arrays.copyOf(slot, next * 2); } return next++; }
        int id(Ref r) { Integer i = ids.get(r); if (i == null) { i = alloc(); ids.put(r, i); queue.add(r); } return i; }

        void put(Object o, ByteArrayOutputStream b) {
            if (o instanceof Ref) {
                Ref r = (Ref) o;
                if (r.doc.dropped.contains(r.num) || (r.num >= r.doc.top) || (r.doc.kind[r.num] == 0 || r.doc.kind[r.num] == 3) && !r.doc.changed.containsKey(r.num)) text(b, "null");
                else text(b, id(r) + " 0 R");
            } else if (o instanceof Name) text(b, "/" + ((Name) o).s);
            else if (o instanceof Dict) {
                text(b, "<<");
                for (Map.Entry<String, Object> e : ((Dict) o).entrySet()) { text(b, "/" + e.getKey() + " "); put(e.getValue(), b); }
                text(b, ">>");
            } else if (o instanceof List) {
                b.write('[');
                boolean f = true;
                for (Object x : (List<?>) o) { if (!f) b.write(' '); f = false; put(x, b); }
                b.write(']');
            } else if (o instanceof Str) {
                byte[] s = ((Str) o).b;
                b.write('(');
                for (byte c : s) {
                    if (c == '(' || c == ')' || c == '\\') { b.write('\\'); b.write(c); }
                    else if (c == 13) text(b, "\\r");
                    else b.write(c);
                }
                b.write(')');
            } else if (o instanceof Double) text(b, real((Double) o));
            else text(b, String.valueOf(o));
        }
        void text(ByteArrayOutputStream b, String s) { for (int i = 0; i < s.length(); i++) b.write(s.charAt(i)); }

        void stream(int id, Stream s) throws IOException {
            pos[id] = out.n;
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            Dict d = new Dict(s.dict);
            d.put("Length", (long) s.size());
            text(b, id + " 0 obj\n"); put(d, b); text(b, "\nstream\n");
            b.writeTo(out);
            if (s.data != null) out.write(s.data);
            else { InputStream in = s.open(); byte[] t = new byte[65536]; for (int n; (n = in.read(t, 0, t.length)) > 0; ) out.write(t, 0, n); }
            out.s("\nendstream\nendobj\n");
        }
        void flush() throws IOException {
            if (packed.isEmpty()) return;
            int id = alloc();
            byte[] h = head.toString().getBytes(StandardCharsets.ISO_8859_1);
            ByteArrayOutputStream all = new ByteArrayOutputStream(h.length + pack.size());
            all.write(h); pack.writeTo(all);
            stream(id, flate(new Dict().with("Type", new Name("ObjStm")).with("N", (long) packed.size()).with("First", (long) h.length), all.toByteArray()));
            for (int i = 0; i < packed.size(); i++) { pos[packed.get(i)] = -id; slot[packed.get(i)] = i; }
            packed.clear(); pack.reset(); head.setLength(0);
        }
    }

    public void save(OutputStream os, Progress pr) throws IOException { save(os, 0, null, null, pr); }

    /** Size of everything except the given pictures, once written compactly. */
    public long rest(List<Image> images, Progress pr) throws IOException {
        long[] n = {0};
        save(new OutputStream() {
            @Override public void write(int b) { n[0]++; }
            @Override public void write(byte[] b, int o, int l) { n[0] += l; }
        }, 0, images, null, pr);
        return n[0];
    }

    /**
     * Writes the document. When images is given the file is compacted: with a codec those pictures are
     * reduced to the target dots per inch, without one they are left out (used to measure the rest).
     */
    public void save(OutputStream os, int dpi, List<Image> images, Codec codec, Progress pr) throws IOException {
        boolean compact = images != null;
        Map<Integer, Image> pics = new HashMap<>();
        if (compact) for (Image i : images) pics.put(i.num, i);
        Writer w = new Writer(os);
        w.out.s("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n");
        Dict t = new Dict();
        t.put("Root", trailer.get("Root"));
        if (dict(trailer.get("Info")) != null) t.put("Info", trailer.get("Info"));
        ByteArrayOutputStream tb = new ByteArrayOutputStream();
        w.put(t, tb);   // numbers Root and Info, fills the queue
        int done = 0;
        while (!w.queue.isEmpty()) {
            Ref r = w.queue.poll();
            int id = w.ids.get(r);
            Object o = r.doc.load(r.num);
            if (pr != null && (++done & 15) == 0 && !pr.at(done, done + w.queue.size())) throw new Cancelled();
            if (o instanceof Stream) {
                Stream s = (Stream) o;
                if (compact) {
                    Image im = r.doc == this ? pics.get(r.num) : null;
                    if (im != null && codec == null) { s = new Stream(s.dict, new byte[0]); }
                    else {
                        if (!s.dict.containsKey("F")) s = peel(s);
                        if (im != null) { Stream n = shrinkImage(s, scale(im, dpi), im.mask, codec); if (n != null) s = n; }
                        else if (filters(s.dict).isEmpty() && s.size() > 128 && !s.dict.containsKey("F")) { Dict d = new Dict(s.dict); d.remove("DecodeParms"); s = flate(d, s.raw()); }
                    }
                }
                w.stream(id, s);
            } else {
                if (compact && o instanceof Dict && (((Dict) o).containsKey("PieceInfo") || ((Dict) o).containsKey("Thumb"))) {
                    Dict d = new Dict((Dict) o); d.remove("PieceInfo"); d.remove("Thumb"); o = d;   // editor leftovers
                }
                w.head.append(id).append(' ').append(w.pack.size()).append(' ');
                w.put(o, w.pack); w.pack.write('\n');
                w.packed.add(id);
                if (w.packed.size() >= 200 || w.pack.size() > 1 << 18) w.flush();
            }
        }
        w.flush();
        int id = w.alloc(), size = w.next;
        long at = w.out.n;
        w.pos[id] = at;
        byte[] x = new byte[size * 7];
        x[6] = (byte) 255; x[5] = (byte) 255;
        for (int i = 1; i < size; i++) {
            long p = w.pos[i]; int q = i * 7;
            x[q] = (byte) (p < 0 ? 2 : 1);
            long v = Math.abs(p);
            for (int k = 0; k < 4; k++) x[q + 1 + k] = (byte) (v >> (24 - 8 * k));
            int s = p < 0 ? w.slot[i] : 0;
            x[q + 5] = (byte) (s >> 8); x[q + 6] = (byte) s;
        }
        t.with("Type", new Name("XRef")).with("Size", (long) size).with("W", new ArrayList<Object>(Arrays.asList(1L, 4L, 2L)));
        Object ident = resolve(trailer.get("ID"));
        if (ident instanceof List && ((List<?>) ident).size() == 2 && resolve(((List<?>) ident).get(0)) instanceof Str) {
            byte[] n = new byte[16]; new java.util.Random(at * 31 + size).nextBytes(n);
            t.put("ID", new ArrayList<>(Arrays.asList(resolve(((List<?>) ident).get(0)), new Str(n))));
        }
        w.stream(id, flate(t, x));
        w.out.s("startxref\n" + at + "\n%%EOF\n");
        w.out.o.flush();
    }

    // ---------------------------------------------------------------- picture-only PDF

    /** Writes a PDF whose pages are JPEG strips. Pages go straight to disk, so length does not matter. */
    public static final class ImageWriter {
        private final Out out; private final List<Long> pos = new ArrayList<>(); private final List<Integer> kids = new ArrayList<>();
        private StringBuilder body, res; private double pw, ph; private int strips;
        public ImageWriter(OutputStream o) throws IOException { out = new Out(o); out.s("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n"); pos.add(0L); pos.add(0L); }
        private int obj() throws IOException { pos.add(out.n); int n = pos.size(); out.s(n + " 0 obj\n"); return n; }
        public void page(double w, double h) { pw = w; ph = h; body = new StringBuilder(); res = new StringBuilder(); strips = 0; }
        /** One JPEG placed at x, y (points from the top-left). */
        public void strip(byte[] jpeg, int w, int h, double x, double y, double sw, double sh) throws IOException {
            int n = obj();
            out.s("<</Type/XObject/Subtype/Image/Width " + w + "/Height " + h + "/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length " + jpeg.length + ">>\nstream\n");
            out.write(jpeg); out.s("\nendstream\nendobj\n");
            res.append("/I").append(strips).append(' ').append(n).append(" 0 R");
            body.append("q ").append(real(sw)).append(" 0 0 ").append(real(sh)).append(' ').append(real(x)).append(' ').append(real(ph - y - sh)).append(" cm /I").append(strips).append(" Do Q\n");
            strips++;
        }
        public void endPage() throws IOException {
            int c = obj();
            out.s("<</Length " + body.length() + ">>\nstream\n" + body + "endstream\nendobj\n");
            kids.add(obj());
            out.s("<</Type/Page/Parent 2 0 R/MediaBox[0 0 " + real(pw) + " " + real(ph) + "]/Resources<</XObject<<" + res + ">>>>/Contents " + c + " 0 R>>\nendobj\n");
        }
        public void close() throws IOException {
            pos.set(0, out.n); out.s("1 0 obj\n<</Type/Catalog/Pages 2 0 R>>\nendobj\n");
            pos.set(1, out.n);
            StringBuilder k = new StringBuilder();
            for (int i : kids) k.append(i).append(" 0 R ");
            out.s("2 0 obj\n<</Type/Pages/Count " + kids.size() + "/Kids[" + k + "]>>\nendobj\n");
            long x = out.n;
            out.s("xref\n0 " + (pos.size() + 1) + "\n0000000000 65535 f \n");
            for (long p : pos) out.s(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", p));
            out.s("trailer\n<</Size " + (pos.size() + 1) + "/Root 1 0 R>>\nstartxref\n" + x + "\n%%EOF\n");
            out.o.flush();
        }
    }
}
