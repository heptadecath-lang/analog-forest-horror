#!/usr/bin/env python3
"""Collects CC0 candidates from OpenGameArt and renders contact sheets so they can be reviewed (CI only)."""
import io, os, re, sys, urllib.request, urllib.parse
from PIL import Image
UA = {"User-Agent": "Mozilla/5.0 analog-forest-horror"}
OGA = "https://opengameart.org"
PAGES = ["/content/blood-splat", "/node/52811", "/content/animations-blood-splatter-1",
         "/content/muzzle-flash-particle-sheet", "/content/gun-muzzle-flash-effects-fire-and-ion-and-melee",
         "/content/smoke-puff", "/content/smoke-particle-assets", "/content/smoke-vapor-particles", "/content/dust-animation"]
SEARCHES = ["bullet hole", "bullet casing", "shell casing", "blood drip", "blood pool", "plaster debris", "rubble debris", "dust particle", "smoke texture", "muzzle flash"]
OUT = sys.argv[1]
os.makedirs(OUT, exist_ok=True)

def get(u, binary=False):
    with urllib.request.urlopen(urllib.request.Request(u, headers=UA), timeout=60) as r:
        d = r.read()
    return d if binary else d.decode("utf-8", "replace")

nodes = list(PAGES)
for q in SEARCHES:
    try:
        h = get(f"{OGA}/art-search-advanced?keys={urllib.parse.quote_plus(q)}&field_art_licenses_tid%5B%5D=4")
        links = []
        for m in re.finditer(r'href="(/content/[a-z0-9-]+)"', h):
            if m.group(1) not in links and m.group(1) not in ("/content/faq", "/content/irc-web-chat-rules"):
                links.append(m.group(1))
        nodes += links[:5]
    except Exception as e:
        print("search fail", q, e)
seen = set(); man = []
for n in nodes:
    if n in seen: continue
    seen.add(n)
    try:
        h = get(OGA + n)
    except Exception as e:
        man.append(f"{n} FAIL {e}"); continue
    lic = re.search(r"License\(s\):(.{0,200}?)(Collections|Favorites|Copyright)", h, re.S)
    lic = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", lic.group(1))).strip() if lic else "?"
    title = re.sub(r"\s+", " ", (re.search(r"<title>(.*?)</title>", h, re.S) or [0, "?"])[1]).strip()
    files = []
    for m in re.finditer(r'href="(https://opengameart\.org/sites/default/files/[^"]+)"', h):
        u = m.group(1)
        if "/styles/" in u or "license_images" in u or "archive" in u or "preview" in u.lower(): continue
        if u not in files: files.append(u)
    man.append(f"{n} | {title} | license: {lic} | files: {[f.split('/')[-1] for f in files]}")
    if "CC0" not in lic or "CC-BY" in lic or "GPL" in lic: continue
    imgs = []
    for u in files:
        if not re.search(r"\.(png|jpg|jpeg)$", u, re.I): continue
        try:
            d = get(u, True)
            if len(d) > 9_000_000: continue
            im = Image.open(io.BytesIO(d)); im.load()
            imgs.append((u.split("/")[-1], im))
        except Exception as e:
            man.append(f"   skip {u}: {e}")
        if len(imgs) >= 6: break
    if not imgs: continue
    T = 220
    sheet = Image.new("RGB", (T * len(imgs), T + 14), (110, 110, 110))
    for i, (name, im) in enumerate(imgs):
        man.append(f"   {name}: {im.size} {im.mode}")
        im = im.convert("RGBA"); im.thumbnail((T, T))
        sheet.paste(im, (i * T, 14), im)
    slug = n.strip("/").replace("/", "_")
    sheet.save(os.path.join(OUT, f"sheet_{slug}.png"))
open(os.path.join(OUT, "manifest.txt"), "w").write("\n".join(man))
