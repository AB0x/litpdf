"""Picks a line of text in each PDF, reads and erases it with the engine, and checks both against MuPDF. Usage: lines.py CORPUS CLASSES"""
import sys, os, subprocess, tempfile, random, unicodedata, pymupdf as fitz, collections
fitz.TOOLS.mupdf_display_errors(False); fitz.TOOLS.mupdf_display_warnings(False)
src, cls = sys.argv[1:3]; random.seed(4); out = tempfile.mkdtemp()
from multiprocessing import get_context
ctx = get_context("fork")
def guard(fn, *a):
    q = ctx.SimpleQueue(); p = ctx.Process(target=lambda: q.put(fn(*a))); p.start(); p.join(12)
    if p.is_alive(): p.kill(); return None
    return None if q.empty() else q.get()
def pick(f):
    try:
        d = fitz.open(os.path.join(src, f)); pg = random.randrange(min(len(d), 5)); p = d[pg]; L = []
        for b in p.get_text("dict")["blocks"]:
            for l in b.get("lines", []):
                for s in l["spans"]:
                    if len(s["text"].strip()) > 2 and s["size"] > 3: L.append((l, s))
        if not L: return None
        l, s = random.choice(L); r = fitz.Rect(s["bbox"]); c = fitz.Point((r.x0 + r.x1) / 2, (r.y0 + r.y1) / 2) * p.rotation_matrix
        return f, pg, c.x, c.y, "".join(x["text"] for x in l["spans"])
    except Exception: return None
norm = lambda s: "".join(c for c in unicodedata.normalize("NFKC", s) if not c.isspace())
def after(f, pg, box):
    def words(p):
        q = fitz.open(p)[pg]; return [(fitz.Rect(w[:4]) * q.rotation_matrix, w[4]) for w in q.get_text("words")]
    a, b = words(os.path.join(src, f)), words(os.path.join(out, f)); B = fitz.Rect(*box)
    inside = lambda r: (r & B).get_area() > .5 * r.get_area() if not r.is_empty else False
    left = sum(1 for r, w in b if inside(r))
    key = lambda l: collections.Counter((round(r.x0), round(r.y0), w) for r, w in l if not (r & (B + (-3, -3, 3, 3))).get_area() > 0)
    x, y = key(a), key(b); moved = sum(((x - y) + (y - x)).values()); return left, moved, len(a)
pts = [r for r in (guard(pick, f) for f in sorted(os.listdir(src)) if f.endswith(".pdf")) if r]
open("/tmp/pts.tsv", "w").write("\n".join("\t".join(map(str, p[:4])) for p in pts))
o = subprocess.run(["java", "-Xmx2g", "-cp", cls, "CoreTest", "lines", src, "/tmp/pts.tsv", out], capture_output=True, text=True).stdout
want = {p[0]: p for p in pts}; n = collections.Counter()
for l in o.strip().split("\n"):
    f, pg, *r = l.split("\t"); n["asked"] += 1
    if r[0] == "NONE" or r[0].startswith("FAIL"): n["not found"] += 1; print("-", f, r[0], repr(want[f][4][:40])); continue
    text, clean, readable, box = r[0], r[1] == "1", r[2] == "1", list(map(float, r[3].split(",")))
    n["found"] += 1; a, b = norm(text), norm(want[f][4])
    if readable:
        n["readable"] += 1; ok = a in b or b in a or sorted(a) == sorted(b); n["text agrees"] += ok
        if not ok: print("T", f, repr(text[:50]), "|", repr(want[f][4][:50]))
    if clean:
        v = guard(after, f, int(pg), box); 
        if v is None: continue
        n["erased"] += 1
        if v[0]: n["left behind"] += 1; print("L", f, v, r[4:])
        if v[1]: n["others moved"] += 1; print("M", f, v, r[4:])
print(dict(n))
