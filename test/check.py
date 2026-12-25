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
bad = same = enc = 0; so = sn = 0
for f, r in sorted(st.items()):
    if r == "encrypted": enc += 1; continue
    p = os.path.join(src, f)
    try: d = fitz.open(p); n = len(d); px(d, 0)
    except Exception as e:
        print("  (reference cannot read)", f, r[:60]); continue
    if not r.startswith("ok"): print("ENGINE", f, r); bad += 1; continue
    try:
        x, y = fitz.open(os.path.join(a, f)), fitz.open(os.path.join(b, f))
        if len(x) != n: print("PAGES", f, n, len(x)); bad += 1; continue
        w = s = 0
        for i in range(min(n, 4)):
            o, c, e = px(d, i), px(x, i), px(y, i)
            if o.shape != c.shape: w = 999; break
            w = max(w, abs(o - c).mean()); s = max(s, abs(o - e).mean())
        if w > .5 or s > 6: print("DIFF %.2f shrink %.2f" % (w, s), f); bad += 1
        else: same += 1
        so += os.path.getsize(p); sn += os.path.getsize(os.path.join(b, f))
    except Exception as e: print("OUTPUT", f, e); bad += 1
print("same", same, "bad", bad, "encrypted", enc, "| size %.1f -> %.1f MB" % (so / 1e6, sn / 1e6))
