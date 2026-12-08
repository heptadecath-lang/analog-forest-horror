#!/usr/bin/env python3
"""Downloads CC0 PBR textures (1k JPG) from Poly Haven into app/src/main/assets/tex/.
Missing files are fine: the game falls back to procedural textures for any set that fails."""
import json, os, sys, urllib.request

API = "https://api.polyhaven.com"
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "tex")
UA = {"User-Agent": "analog-forest-horror/0.1 (github.com/heptadecath-lang/analog-forest-horror)"}

# role -> (preferred ids, keywords for fallback search)
ROLES = {
    "ground": (["forest_leaves_02", "forest_leaves_01", "leaves_forest_ground", "forest_ground_04"], ["forest", "leaves", "leaf"]),
    "path":   (["brown_mud_leaves_01", "dirt_path", "forest_ground_04", "mud_forest"], ["mud", "dirt", "trail", "soil"]),
    "bark":   (["bark_brown_02", "bark_willow", "bark_brown_01"], ["bark"]),
}
MAPS = {"Diffuse": "diff", "nor_gl": "nor", "Rough": "rough"}


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
        return r.read()


def main():
    os.makedirs(OUT, exist_ok=True)
    try:
        listing = json.loads(get(f"{API}/assets?t=textures"))
    except Exception as e:
        print("cannot list Poly Haven assets:", e)
        return 0
    credits = ["# Texture credits (all CC0, https://polyhaven.com)\n"]
    used = set()
    for role, (pref, kws) in ROLES.items():
        cands = [i for i in pref if i in listing] + sorted(i for i in listing if any(k in i for k in kws))
        for aid in cands:
            if aid in used:
                continue
            try:
                files = json.loads(get(f"{API}/files/{aid}"))
                urls = {}
                for key, suffix in MAPS.items():
                    urls[suffix] = files[key]["1k"]["jpg"]["url"]
                data = {s: get(u) for s, u in urls.items()}
            except Exception as e:
                print(f"{role}: {aid} unusable ({e})")
                continue
            for s, b in data.items():
                with open(os.path.join(OUT, f"{role}_{s}.jpg"), "wb") as f:
                    f.write(b)
            try:
                info = json.loads(get(f"{API}/info/{aid}"))
                authors = ", ".join((info.get("authors") or {}).keys()) or "Poly Haven"
            except Exception:
                authors = "Poly Haven"
            credits.append(f"- {role}: `{aid}` by {authors} (https://polyhaven.com/a/{aid})\n")
            print(f"{role}: {aid}")
            used.add(aid)
            break
        else:
            print(f"{role}: no texture downloaded, procedural fallback will be used")
    with open(os.path.join(OUT, "CREDITS.md"), "w") as f:
        f.writelines(credits)
    return 0


if __name__ == "__main__":
    sys.exit(main())
