"""Drives the installed app on an emulator like a person would, saving screenshots, timings and output files."""
import subprocess, sys, re, time, os, xml.etree.ElementTree as ET
out = sys.argv[1]; log = open(f"{out}/log.txt", "w")
P = "com.litpdf.app"; D = "/sdcard/Documents"; step = 0
def sh(c, t=60): return subprocess.run(["adb"] + (["shell", c] if isinstance(c, str) else c), capture_output=True, text=True, errors="replace", timeout=t).stdout
def say(*a): print(*a, flush=True); print(*a, file=log, flush=True)
def nodes():
    for _ in range(4):
        sh("uiautomator dump /sdcard/ui.xml"); x = sh("cat /sdcard/ui.xml")
        try: return [n.attrib for n in ET.fromstring(x[x.index("<?xml"):] if "<?xml" in x else x).iter("node")]
        except Exception: time.sleep(1)
    return []
def where(t, exact=True, last=False):
    for n in (reversed(nodes()) if last else nodes()):
        for k in ("text", "content-desc"):
            if (n[k] == t) if exact else (t in n[k]):
                a, b, c, d = map(int, re.findall(r"\d+", n["bounds"])); return (a + c) // 2, (b + d) // 2
def tap(t, exact=True, wait=1.2, tries=3, long=False, last=False):
    for _ in range(tries):
        p = t if isinstance(t, tuple) else where(t, exact, last)
        if p: sh(f"input swipe {p[0]} {p[1]} {p[0]} {p[1]} 900" if long else f"input tap {p[0]} {p[1]}"); time.sleep(wait); return True
        time.sleep(1)
    say("MISSING", t, "| on screen:", [n["text"] or n["content-desc"] for n in nodes() if n["text"] or n["content-desc"]][:25]); return False
def shot(n):
    global step; step += 1
    with open(f"{out}/{step:02d}-{n}.png", "wb") as f: f.write(subprocess.run(["adb", "exec-out", "screencap -p"], capture_output=True).stdout)
def logcat(): return sh(["logcat", "-d", "-s", "litPDF:*", "AndroidRuntime:E", "libc:F"])
def open_(f, cold=True, wait=3):
    if cold: sh("input keyevent 3"); sh(f"am force-stop {P}"); time.sleep(1)
    sh(["logcat", "-c"]); sh(f"am start -W -n {P}/.ViewerActivity --es path '{D}/{f}'"); time.sleep(wait)
    return re.findall(r"litPDF *: (.*)", logcat())
def fingers(paths, steps=14):
    """Real multi-touch: each path is (x0, y0, x1, y1) in pixels."""
    global TOUCH
    if not TOUCH:
        for b in sh("getevent -p").split("add device")[1:]:
            m = re.search(r"0035 .*max (\d+)", b)
            if m and "0036" in b: TOUCH = (re.search(r"/dev/input/event\d+", b).group(), int(m.group(1)), int(re.search(r"0036 .*max (\d+)", b).group(1))); break
        w, h = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1]); TOUCH += (w, h); say("touch", TOUCH)
    d, mx, my, w, h = TOUCH; L = []; e = lambda a, b, c: L.append(f"sendevent {d} {a} {b} {c}")
    for s in range(steps + 1):
        for i, (a, b, c, k) in enumerate(paths):
            e(3, 47, i)
            if s == 0: e(3, 57, i + 10); e(3, 58, 50)
            e(3, 53, int((a + (c - a) * s / steps) * mx / w)); e(3, 54, int((b + (k - b) * s / steps) * my / h))
        if s == 0: e(1, 330, 1)
        e(0, 0, 0)
    for i in range(len(paths)): e(3, 47, i); e(3, 57, 4294967295)
    e(1, 330, 0); e(0, 0, 0); return "\n".join(L)
TOUCH = None
def gesture(*g):
    open("/tmp/g.sh", "w").write("\n".join(g)); sh(["push", "/tmp/g.sh", "/data/local/tmp/g.sh"]); say(sh("sh /data/local/tmp/g.sh")); time.sleep(2.5)
def back(n=1):
    for _ in range(n): sh("input keyevent 4"); time.sleep(.8)
def drag(a, b, c, d, ms=500): sh(f"input swipe {a} {b} {c} {d} {ms}"); time.sleep(1)
def test(name):
    def w(f):
        only = re.search(r"\[only (.*?)\]", os.environ.get("MSG", ""))
        if only and only.group(1) not in name: return
        say("==", name)
        try: f()
        except Exception as e: say("ERROR", name, repr(e))
        c = logcat()
        if "FATAL" in c or "Fatal signal" in c: say("CRASH", c[-3500:])
    return w

def push(f):
    want = os.path.getsize(f"samples/{f}")
    for k in range(5):
        r = subprocess.run(["adb", "push", f"samples/{f}", f"{D}/{f}"], capture_output=True, text=True)
        if sh(f"stat -c %s '{D}/{f}'").strip() == str(want): return
        say("push retry", f, r.stderr[-300:]); time.sleep(5)
for f in os.listdir("samples"): push(f)
sh(["push", "samples/stamp.jpg", "/sdcard/Pictures/stamp.jpg"])
say(sh(["install", "-r", "app/build/outputs/apk/release/app-release.apk"], 200)); say("APK", os.path.getsize("app/build/outputs/apk/release/app-release.apk"))
sh("settings put system pointer_location 0; content call --uri content://media --method scan_volume --arg external_primary")
sh("settings put global hide_error_dialogs 1"); tap("Wait", tries=1); time.sleep(20)

@test("home")
def _():
    sh(["logcat", "-c"]); say(sh(f"am start -W -n {P}/.HomeActivity")); shot("home-empty"); tap("On this phone"); shot("home-noaccess")
    sh(f"appops set {P} MANAGE_EXTERNAL_STORAGE allow"); sh(f"am force-stop {P}"); say(sh(f"am start -W -n {P}/.HomeActivity")); time.sleep(4); shot("home-list")
@test("speed")
def _():
    for f in ("Report 300 pages.pdf", "Photos.pdf", "Drawing A1.pdf"):
        for k in range(3): say("open", f, open_(f))
        shot("open-" + f.split()[0].split(".")[0])
    say(sh(f"cmd package compile -m speed -f {P}", 120)); say("compiled", open_("Report 300 pages.pdf"), open_("Report 300 pages.pdf"))
@test("reading")
def _():
    open_("Report 300 pages.pdf")
    sh(f"dumpsys gfxinfo {P} reset")
    for _ in range(6): sh("input swipe 540 1800 540 500 120"); time.sleep(.5)
    shot("scrolled"); g = sh(f"dumpsys gfxinfo {P}"); say(re.findall(r"(?:Janky frames|50th|90th|95th).*", g)[:4])
    say(re.findall(r"TOTAL PSS.*", sh(f"dumpsys meminfo {P}")))
    sh(["root"]); time.sleep(4); one = fingers([(300, 700, 300, 700)], 1); gesture(one, "sleep 0.06", one); shot("double-tap"); gesture(one, "sleep 0.06", one); shot("double-tap-back")
    gesture(fingers([(500, 1000, 200, 500), (600, 1100, 900, 1700)])); shot("pinch-in"); sh("input swipe 800 1200 300 900 300"); time.sleep(2); shot("zoom-pan"); gesture(fingers([(200, 500, 500, 1000), (900, 1700, 600, 1100)])); shot("pinch-out")
    open_("Report 300 pages.pdf"); tap((540, 1100)); shot("bars-hidden"); tap((540, 1100))
    tap("More"); shot("more"); tap("Go to page"); sh("input text 150"); tap("Go"); time.sleep(1); shot("page150")
@test("search and select")
def _():
    open_("Report 300 pages.pdf"); tap("Search"); sh("input text 'Section%s2'"); sh("input keyevent 66"); time.sleep(5); shot("search"); tap("Next"); tap("Next"); shot("search-next"); tap("Close search")
    tap("Select"); drag(140, 620, 800, 700); shot("selected"); tap("Highlight"); shot("select-highlight")
    tap("Done", wait=3); shot("save-sheet"); tap("Save as a new file", wait=3); shot("saf"); back(3)
@test("replace text")
def _():
    open_("Photos.pdf"); drag(150, 390, 420, 390, 900); tap("Select"); drag(120, 395, 520, 395); shot("replace-1"); tap("Replace"); shot("replace-2")
    sh("input keyevent --longpress 67"); sh("input keyevent 123"); sh("input text '%schecked'"); tap("Replace", wait=2, last=True); shot("replace-3")
@test("edit")
def _():
    open_("Photos.pdf"); tap("Edit"); tap("Pen"); drag(200, 1500, 900, 1650); tap("Thick"); drag(200, 1600, 900, 1500); shot("pen")
    tap("Highlight"); drag(120, 380, 520, 430); tap("Cover"); drag(300, 700, 700, 900); shot("cover")
    tap("Text"); tap((300, 1250), wait=2); sh("input text 'Approved%sby%sAlpha'"); shot("text-dialog"); tap("OK"); shot("text-placed"); drag(400, 1250, 500, 1330); shot("text-moved")
    tap("Undo"); shot("undone"); tap("Done", wait=4); shot("baked"); tap("Save to this file", wait=4); shot("saved"); sh(["pull", f"{D}/Photos.pdf", f"{out}/edited.pdf"])
@test("arabic")
def _():
    open_("Arabic.pdf"); tap("Select"); drag(960, 630, 640, 630); shot("ar-select"); tap("Replace", wait=2); shot("ar-dialog"); tap("Replace", wait=2, last=True); shot("ar-placed")
    tap("Done", wait=4); tap("Save to this file", wait=4); sh(["pull", f"{D}/Arabic.pdf", f"{out}/arabic.pdf"])
@test("arabic made here")
def _():
    sh(f"appops set {P} MANAGE_EXTERNAL_STORAGE allow")
    sh(f"am start -W -n {P}/.MakeActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.SUBJECT 'عربي' --es android.intent.extra.TEXT 'لوحة توزيع الكهرباء الرئيسية رقم 12 والتأريض'"); time.sleep(6); shot("ar2")
    tap("Select"); drag(960, 640, 300, 640); shot("ar2-select"); tap("Replace", wait=2); say([n["text"] for n in nodes() if n["class"].endswith("EditText")]); tap("Replace", wait=2, last=True); shot("ar2-placed")
    back(); tap("Discard"); tap("Search"); 
    sh(["pull", f"{D}/litPDF/عربي.pdf", f"{out}/ar2.pdf"])
@test("shrink")
def _():
    open_("Photos.pdf"); tap("Export"); shot("export"); tap("Make it smaller"); shot("shrink"); tap("Medium", wait=6); shot("shrink-result"); tap("Use it here", wait=3); shot("shrink-used"); tap("Save"); tap("Save to this file", wait=4); sh(["pull", f"{D}/Photos.pdf", f"{out}/shrunk.pdf"])
@test("flatten")
def _():
    for f, o in (("Photos.pdf", "flat"), ("Drawing A1.pdf", "flatA1")):
        open_(f); tap("Export"); tap("Turn pages into images"); shot("flatten"); t = time.time(); tap("150 dpi", wait=1)
        while not where("Use it here") and time.time() - t < 60: pass
        say(f, "seconds", round(time.time() - t, 1)); shot("flatten-result"); tap("Use it here", wait=3); tap("Save"); tap("Save to this file", wait=4); sh(["pull", f"{D}/{f}", f"{out}/{o}.pdf"])
@test("screenshot")
def _():
    open_("Drawing A1.pdf"); tap("Screenshot"); shot("shot-1"); drag(300, 1000, 700, 1300); time.sleep(2); shot("shot-2"); tap("Save to photos", wait=3); say(sh("ls -l /sdcard/Pictures/litPDF"))
    n = sh("ls /sdcard/Pictures/litPDF").strip().split("\n")[0]; sh(["pull", f"/sdcard/Pictures/litPDF/{n}", f"{out}/crop.png"])
    tap("Export"); tap("Save pages as pictures"); tap("This page, JPG", wait=6); say(sh("ls -l /sdcard/Pictures/litPDF"))
@test("pages")
def _():
    open_("Report 300 pages.pdf"); tap("More"); tap("Go to page"); sh("input text 1"); tap("Go"); tap("Pages", wait=3); shot("pages"); tap("2", long=True); tap("3"); shot("pages-chosen"); tap("Delete", wait=5); shot("pages-deleted")
    tap("Pages", wait=2); tap("1", long=True); tap("Rotate", wait=5); shot("pages-rotated"); back(); shot("unsaved"); tap("Save"); tap("Save to this file", wait=5); sh(["pull", f"{D}/Report 300 pages.pdf", f"{out}/pages.pdf"])
@test("locked and broken")
def _():
    open_("Locked.pdf"); shot("locked"); sh("input text test"); tap("Open", wait=3, last=True); shot("unlocked"); tap("Edit"); tap("Pen"); drag(200, 1500, 900, 1650); tap("Done", wait=4); shot("locked-edit")
    open_("Broken.pdf"); shot("broken")
@test("files")
def _():
    sh(f"am force-stop {P}"); sh(f"am start -W -n {P}/.HomeActivity"); time.sleep(3); shot("files"); tap("File actions"); shot("file-actions"); tap("Rename"); sh("input text X"); tap("Rename", wait=2, last=True); shot("rename"); tap("File actions"); tap("Move to folder", wait=2); shot("move"); back()
    tap("File actions"); tap("Duplicate", wait=2); tap("File actions"); tap("Share", wait=3); shot("share"); back(); tap("File actions"); tap("Delete"); shot("delete"); tap("Delete", wait=2, last=True); shot("deleted"); say(sh(f"ls -l {D}"))
@test("picture and dark")
def _():
    sh("cmd uimode night yes"); open_("Locked.pdf"); back(2); open_("Photos.pdf"); shot("dark"); tap("Edit"); tap("Picture", wait=4); shot("picker"); tap("Photo taken", False, wait=4, last=True); shot("picture"); tap("Done", wait=4); tap("Save to this file", wait=4); shot("picture-saved"); sh(["pull", f"{D}/Photos.pdf", f"{out}/picture.pdf"])
    sh("cmd uimode night no"); sh("settings put system user_rotation 1; settings put system accelerometer_rotation 0"); time.sleep(3); shot("landscape"); sh("settings put system user_rotation 0"); time.sleep(1)
@test("make from other apps")
def _():
    sh("logcat -c"); i = re.findall(r"_id=(\d+)", sh("content query --uri content://media/external/images/media --projection _id"))
    M = f"am start -W -n {P}/.MakeActivity"
    sh(f"{M} -a android.intent.action.SEND -t image/jpeg --eu android.intent.extra.STREAM content://media/external/images/media/{i[0]}"); time.sleep(5); shot("made-picture")
    sh(f"{M} -a android.intent.action.SEND -t text/plain --es android.intent.extra.SUBJECT 'Site notes' --es android.intent.extra.TEXT '" + "Check panel DB-1 and feeder sizes before Sunday. " * 80 + "'"); time.sleep(5); shot("made-text")
    sh(f"{M} -a android.intent.action.SEND -t application/vnd.openxmlformats-officedocument.spreadsheetml.sheet --eu android.intent.extra.STREAM content://media/external/images/media/{i[0]}"); time.sleep(2); shot("made-office"); back()
    say(sh(f"ls -l {D}/litPDF"))
@test("print to litPDF")
def _():
    sh(f"pm grant {P} android.permission.POST_NOTIFICATIONS")
    open_("Arabic.pdf"); tap("Export"); tap("Print", wait=6); shot("print-1"); say([(n["text"], n["content-desc"], n["resource-id"], n["bounds"]) for n in nodes() if n["text"] or n["content-desc"]])
    if not where("litPDF"):
        for t in ("Select a printer", "Save as PDF"):
            if where(t): tap(t, wait=2); break
        shot("print-2")
        if not where("litPDF"): tap("All printers", False, wait=4); shot("print-3")
        tap("litPDF", wait=4)
    shot("print-4"); tap("Print", False, wait=3, last=True); time.sleep(6); shot("print-5"); tap("OK", tries=1); time.sleep(4); say(sh(f"ls -l {D}/litPDF")); sh("cmd statusbar expand-notifications"); time.sleep(2); shot("print-note"); sh("cmd statusbar collapse")
@test("merge from Files")
def _():
    sh("am start -a android.intent.action.VIEW -t vnd.android.document/directory -d content://com.android.externalstorage.documents/document/primary%3ADocuments"); time.sleep(5); shot("files-app")
    tap("List view"); tap("Arabic.pdf", long=True); tap("Report 300 pages.pdf"); shot("files-chosen"); tap("Share", wait=4); shot("files-share"); tap("Make PDF", wait=8); shot("merged"); say(sh(f"ls -l {D}/litPDF"))
@test("home help")
def _():
    sh(f"am force-stop {P}"); sh(f"am start -W -n {P}/.HomeActivity"); time.sleep(2); tap("Make PDFs from other apps"); shot("help"); back(); tap("Recent"); shot("recent")
say("DONE")
