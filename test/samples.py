"""Makes the PDFs used by device.py."""
import sys, os, random, io, subprocess, numpy as np
from PIL import Image
from reportlab.pdfgen import canvas
from reportlab.lib.utils import ImageReader
out = sys.argv[1]; os.makedirs(out, exist_ok=True); random.seed(1)
W = "panel cable breaker load earthing feeder schedule current voltage design lighting circuit transformer drawing".split()
c = canvas.Canvas(f"{out}/Report 300 pages.pdf", pagesize=(595, 842))
for p in range(300):
    c.setFont("Helvetica-Bold", 20); c.drawString(60, 770, f"Section {p + 1}: Electrical design report"); c.setFont("Helvetica", 11)
    for l in range(40): c.drawString(60, 735 - l * 16, " ".join(random.choice(W) for _ in range(12)))
    c.showPage()
c.save()
c = canvas.Canvas(f"{out}/Drawing A1.pdf", pagesize=(2384, 1684))
for i in range(60000):
    x, y = random.random() * 2300 + 40, random.random() * 1600 + 40; c.setLineWidth(.3); c.setStrokeColorRGB(random.random() * .6, random.random() * .6, .5); c.line(x, y, x + random.random() * 40 - 20, y + random.random() * 40 - 20)
for i in range(2500): c.setFont("Helvetica", 5); c.drawString(random.random() * 2250 + 40, random.random() * 1600 + 40, f"DB-{i} 3x25mm2")
c.showPage(); c.save()
def photo(w, h, s):
    r = np.random.default_rng(s); a = Image.fromarray(r.integers(0, 255, (h // 60, w // 60, 3), np.uint8)).resize((w, h), Image.BICUBIC)
    return Image.fromarray(np.clip(np.asarray(a).astype(int) + r.normal(0, 9, (h, w, 3)), 0, 255).astype(np.uint8))
c = canvas.Canvas(f"{out}/Photos.pdf", pagesize=(595, 842))
for i in range(4):
    b = io.BytesIO(); photo(3000, 2200, i).save(b, "JPEG", quality=93); c.setFont("Helvetica", 16); c.drawString(60, 780, f"Site photo {i + 1}"); c.drawImage(ImageReader(b), 60, 400, 475, 348); c.showPage()
c.save()
subprocess.run(["qpdf", "--encrypt", "test", "own", "256", "--", f"{out}/Photos.pdf", f"{out}/Locked.pdf"], check=True)
photo(900, 600, 9).save(f"{out}/stamp.jpg")
open(f"{out}/Broken.pdf", "wb").write(b"%PDF-1.4 nothing here")

import fitz
d = fitz.open(); g = d.new_page(width=595, height=842); d[0].insert_htmlbox(fitz.Rect(60, 60, 535, 200), '<p dir="rtl" style="font-size:26px">لوحة توزيع الكهرباء</p>'); d[0].insert_text((60, 300), "English line", fontsize=20); d.save(f"{out}/Arabic.pdf")

c = canvas.Canvas(f"{out}/Gallery.pdf", pagesize=(595, 842))   # six sharp photos printed small
for i in range(6):
    b = io.BytesIO(); photo(1200, 900, 20 + i).save(b, "JPEG", quality=92); c.drawImage(ImageReader(b), 40 + (i % 2) * 270, 560 - (i // 2) * 200, 240, 180)
c.save()
d = fitz.open()   # formats Android's picture reader does not know: CMYK, JPEG 2000, fax
im = photo(1500, 1100, 40)
b = io.BytesIO(); im.convert("CMYK").save(b, "JPEG", quality=95); g = d.new_page(width=595, height=842); g.insert_image(fitz.Rect(60, 60, 300, 236), stream=b.getvalue())
b = io.BytesIO(); im.save(b, "JPEG2000", quality_mode="rates", quality_layers=[4]); g.insert_image(fitz.Rect(60, 280, 300, 456), stream=b.getvalue())
b = io.BytesIO(); im.resize((2400, 1760)).convert("1").save(b, "TIFF", compression="group4"); g.insert_image(fitz.Rect(60, 500, 300, 676), stream=b.getvalue())
d.save(f"{out}/Odd.pdf")
c = canvas.Canvas(f"{out}/Schedule.pdf", pagesize=(842, 595))   # a panel schedule: cells, lines, side text
c.setFont("Times-Bold", 18); c.drawString(60, 540, "PANEL SCHEDULE DB-01")
for r in range(12):
    for k, t in enumerate([f"C{r + 1}", "Lighting circuit", "20A", f"{1200 + r * 50}", "3x4 mm2"]):
        x = 60 + [0, 50, 230, 310, 400][k]; c.rect(x, 490 - r * 28, [50, 180, 80, 90, 120][k], 28); c.setFont("Helvetica", 11); c.setFillColorRGB(*((.8, .1, .1) if k == 2 else (0, 0, 0))); c.drawString(x + 8, 500 - r * 28, t); c.setFillColorRGB(0, 0, 0)
c.saveState(); c.translate(700, 200); c.rotate(90); c.setFont("Helvetica", 16); c.drawString(0, 0, "RISER SHAFT A"); c.restoreState(); c.save()
