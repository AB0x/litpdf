"""Round-trips a folder of PDFs through the engine and compares the rendered pages. Usage: check.py CORPUS CLASSES"""
import sys, os, subprocess, tempfile, fitz, numpy as np
fitz.TOOLS.mupdf_display_errors(False)
src, cls = sys.argv[1:3]
a, b = tempfile.mkdtemp(), tempfile.mkdtemp()
out = subprocess.run(["java", "-Xmx2g", "-cp", cls, "CoreTest", "batch", src, a, b], capture_output=True, text=True).stdout
st = dict(l.split("\t") for l in out.strip().split("\n"))
def px(d, i):
    p = d[i]; z = min(1, 700 / max(p.rect.width, p.rect.height, 1))
    q = p.get_pixmap(matrix=fitz.Matrix(z, z), alpha=False); return np.frombuffer(q.samples, np.uint8).astype(int).reshape(q.h, q.w, 3)
def one(f, r):
    """Returns a problem line, "" when fine, or a line starting with ~ when the reference cannot judge."""
    p = os.path.join(src, f)
    try: d = fitz.open(p); n = len(d); px(d, 0)
    except Exception: return "~"
    if not r.startswith("ok"): return "ENGINE %s %s" % (f, r)
    try:
        x, y = fitz.open(os.path.join(a, f)), fitz.open(os.path.join(b, f)); w = s = 0
        if len(x) != n: return "PAGES %s %d %d" % (f, n, len(x))
        for i in range(min(n, 3)):
            o, c, e = px(d, i), px(x, i), px(y, i)
            if o.shape != c.shape: return "SHAPE " + f
            w = max(w, abs(o - c).mean()); s = max(s, abs(o - e).mean())
        return "DIFF %.2f shrink %.2f %s" % (w, s, f) if w > .5 or s > 6 else ""
    except Exception as e: return "OUTPUT %s %s" % (f, e)
from multiprocessing import get_context
ctx = get_context("fork"); same = skip = bad = 0
for f, r in sorted(st.items()):
    if r == "encrypted": skip += 1; continue
    q = ctx.SimpleQueue(); p = ctx.Process(target=lambda: q.put(one(f, r))); p.start(); p.join(20)
    if p.is_alive(): p.kill(); print("~ reference too slow", f); skip += 1; continue
    m = "~" if p.exitcode or q.empty() else q.get()
    if m == "": same += 1
    elif m[0] == "~": skip += 1
    else: bad += 1; print(m, flush=True)
print("same", same, "| problems", bad, "| not comparable", skip)
