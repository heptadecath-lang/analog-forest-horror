#!/usr/bin/env python3
"""Builds the assets/effects/ library from real CC0 sources (run in CI, needs internet).

Sources (CC0 licence is verified on each OpenGameArt page before download):
  OpenGameArt: blood splats/sprays/splash sheet, muzzle flash sheets, smoke puffs, bullet hole decal, fog.
  Poly Haven : damaged_plaster and plastered_wall (real photos) -> chipped plaster texture, debris and flake cut-outs.
Derived files only crop, recolour, rescale or cut out the real pixels; nothing is generated procedurally.
Usage: fetch_effects.py OUTDIR"""
import html, io, json, os, random, re, sys, urllib.parse, urllib.request
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

OUT = sys.argv[1]
UA = {"User-Agent": "Mozilla/5.0 analog-forest-horror"}
OGA = "https://opengameart.org"
credits = []


def get(u):
    with urllib.request.urlopen(urllib.request.Request(u, headers=UA), timeout=90) as r:
        return r.read()


def oga(node, fname):
    h = get(OGA + node).decode("utf-8", "replace")
    txt = re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", h)).replace("\xa0", " "))
    lic = re.search(r"License\(s\):\s*(\S+)", txt)
    if not lic or lic.group(1) != "CC0":
        raise SystemExit(f"{node}: licence is not CC0 ({lic.group(1) if lic else '?'}), refusing")
    au = re.search(r"Author:\s*(.{0,40}?)\s+(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday)", txt)
    author = au.group(1).strip() if au else "unknown"
    title = re.search(r"<title>(.*?)</title>", h, re.S).group(1).split("|")[0].strip()
    for m in re.finditer(r'href="(https://opengameart\.org/sites/default/files/[^"]+)"', h):
        if urllib.parse.unquote(m.group(1)).endswith("/" + fname):
            note = f"- {title} by {author}, {OGA}{node} (CC0), file `{fname}`"
            if note not in credits:
                credits.append(note)
            return Image.open(io.BytesIO(get(m.group(1)))).convert("RGBA")
    raise SystemExit(f"{node}: {fname} not found")


def save(im, rel):
    p = os.path.join(OUT, rel)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    if rel.endswith(".jpg"):
        im.convert("RGB").save(p, quality=92)
    else:
        im.save(p, optimize=True)
    print(rel, im.size, os.path.getsize(p))


def tint(im, rgb, gain=1.0, alpha=1.0):
    a = np.asarray(im.convert("RGBA")).astype(np.float32)
    lum = a[..., :3].mean(axis=2, keepdims=True) / 255.0
    out = np.clip(lum * np.array(rgb, np.float32) * gain, 0, 255)
    res = np.concatenate([out, a[..., 3:4] * alpha], axis=2)
    return Image.fromarray(res.astype(np.uint8), "RGBA")


# ---------------- blood ----------------
save(oga("/content/blood-splat", "blood_splat.png"), "blood/blood_splatter_01.png")
save(oga("/node/52811", "blood_0.png"), "blood/blood_spray_01.png")
sh = oga("/content/animations-blood-splatter-1", "SHARE BLOOD 1.png")
a = np.asarray(sh).copy()
red = a[..., 0].astype(int) > a[..., 1].astype(int) * 1.25   # keep the red sprites, drop the green variant
a[..., 3] = np.where(red, a[..., 3], 0)
v = a[..., 0].astype(np.float32) / 255.0                     # the source is bright orange: remap to dark blood red
a[..., 0] = (24 + v * 118).astype(np.uint8); a[..., 1] = (v * 7).astype(np.uint8); a[..., 2] = (v * 7).astype(np.uint8)
save(Image.fromarray(a, "RGBA"), "blood/blood_splash_sheet.png")

# ---------------- muzzle flash ----------------
mf = oga("/content/muzzle-flash-particle-sheet", "muzzleFlash0.png").convert("RGB")
arr = np.asarray(mf)
al = arr.max(axis=2)
sheet = np.dstack([arr, al]).astype(np.uint8)
save(Image.fromarray(sheet, "RGBA"), "muzzle/muzzle_flash_sheet.png")
save(Image.fromarray(sheet, "RGBA").crop((0, 0, 128, 128)), "muzzle/muzzle_flash.png")
save(oga("/content/gun-muzzle-flash-effects-fire-and-ion-and-melee", "muzzlesmk2_collage_all_clean.png"), "muzzle/muzzle_flash_collage.png")

# ---------------- smoke ----------------
for i, f in enumerate(["smoke1.png", "smoke2.png", "smoke3.png", "smoke4.png"], 1):
    save(oga("/content/smoke-vapor-particles", f), f"smoke/gun_smoke_{i:02d}.png")

# ---------------- bullet hole ----------------
save(oga("/content/bullet-decal", "bullet_hole_0.png"), "bullet/bullet_hole_01.png")

# ---------------- dust (recoloured smoke / fog) ----------------
warm = (214, 198, 172)
for i, f in enumerate(["smoke1.png", "smoke2.png", "smoke3.png"], 1):
    save(tint(oga("/content/smoke-vapor-particles", f), warm, 1.1, 0.85), f"dust/dust_cloud_{i:02d}.png")
puff = oga("/content/smoke-vapor-particles", "smoke4.png")
save(tint(puff.resize((64, 64), Image.LANCZOS), warm, 1.1, 1.0), "dust/dust_particle.png")
save(tint(oga("/content/thick-fog", "fog01.png"), warm, 1.0, 0.7), "dust/dust_haze.png")

# ---------------- plaster (Poly Haven photos) ----------------
API = "https://api.polyhaven.com"


def ph(aid, kind):
    files = json.loads(get(f"{API}/files/{aid}"))
    return Image.open(io.BytesIO(get(files[kind]["1k"]["jpg"]["url"]))).convert("RGB")


def credit_ph(aid):
    try:
        au = ", ".join((json.loads(get(f"{API}/info/{aid}")).get("authors") or {}).keys()) or "Poly Haven"
    except Exception:
        au = "Poly Haven"
    credits.append(f"- {aid} by {au}, https://polyhaven.com/a/{aid} (CC0)")


dif = ph("damaged_plaster", "Diffuse"); nor = ph("damaged_plaster", "nor_gl"); rgh = ph("damaged_plaster", "Rough")
credit_ph("damaged_plaster")
save(dif, "plaster/plaster_chipped_diffuse.jpg")
save(nor, "plaster/plaster_chipped_normal.jpg")
save(rgh, "plaster/plaster_chipped_roughness.jpg")


def chunks(src, nrm, grid, cell, rmin, rmax, seed):
    """Cuts irregular pieces out of the real photo (and its normal map) into an atlas."""
    rnd = random.Random(seed)
    W, H = src.size
    atlas = Image.new("RGBA", (grid * cell, grid * cell), (0, 0, 0, 0))
    atlas_n = Image.new("RGBA", (grid * cell, grid * cell), (128, 128, 255, 0))
    SS = 4
    for gy in range(grid):
        for gx in range(grid):
            r = rnd.uniform(rmin, rmax)
            ar = rnd.uniform(0.6, 1.0)
            ang0 = rnd.uniform(0, 6.283)
            n = rnd.randint(6, 9)
            pts = []
            angs = sorted(rnd.uniform(0, 6.283) for _ in range(n))
            for t in angs:
                rr = r * rnd.uniform(0.62, 1.0)
                x = np.cos(t) * rr; y = np.sin(t) * rr * ar
                c, s = np.cos(ang0), np.sin(ang0)
                pts.append((x * c - y * s, x * s + y * c))
            size = int(r * 2.4)
            m = Image.new("L", (size * SS, size * SS), 0)
            ImageDraw.Draw(m).polygon([((px + size / 2) * SS, (py + size / 2) * SS) for px, py in pts], fill=255)
            m = m.resize((size, size), Image.LANCZOS)
            edge = m.filter(ImageFilter.GaussianBlur(max(1.5, r * 0.10)))
            shade = (0.62 + 0.38 * np.clip(np.asarray(edge, np.float32) / 255.0 * 1.6, 0, 1))[..., None]
            sx = rnd.randint(0, W - size); sy = rnd.randint(0, H - size)
            piece = np.asarray(src.crop((sx, sy, sx + size, sy + size)), np.float32) * shade
            pn = nrm.crop((sx, sy, sx + size, sy + size)).convert("RGBA")
            pc = Image.fromarray(np.clip(piece, 0, 255).astype(np.uint8), "RGB").convert("RGBA")
            pc.putalpha(m); pn.putalpha(m)
            ox = gx * cell + (cell - size) // 2; oy = gy * cell + (cell - size) // 2
            atlas.alpha_composite(pc, (ox, oy)); atlas_n.alpha_composite(pn, (ox, oy))
    return atlas, atlas_n


a, an = chunks(dif, nor, 4, 256, 50, 105, 7)
save(a, "plaster/plaster_debris.png"); save(an, "plaster/plaster_debris_normal.png")
a, an = chunks(dif, nor, 8, 64, 9, 26, 11)
save(a, "plaster/plaster_flakes.png"); save(an, "plaster/plaster_flakes_normal.png")

with open(os.path.join(OUT, "CREDITS.md"), "w") as f:
    f.write("# Effect asset credits\n\nAll sources are CC0. Derived files only crop, recolour, rescale or cut out the real pixels.\n\n")
    f.write("\n".join(credits) + "\n")
print("\n".join(credits))
