#!/usr/bin/env python3
"""Downloads CC0 PBR textures (1k JPG) from Poly Haven into app/src/main/assets/tex/.

Forest roles: ground, path, bark, grass (used by ForestRenderer).
Building roles: concrete, floor, plaster, plaster2, wood, metal, mold (abandoned building).
For each role the script tries preferred asset ids first, then searches the Poly Haven
listing (id, tags, categories) by keyword, most downloaded first. A role that cannot be
downloaded is skipped; the game then uses a procedural fallback texture for it."""
import json, os, sys, urllib.request

API = "https://api.polyhaven.com"
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "tex")
UA = {"User-Agent": "analog-forest-horror/0.3 (github.com/heptadecath-lang/analog-forest-horror)"}

# role -> (preferred ids, keywords, excluded words)
ROLES = {
    # forest (listed first so they win shared candidates such as forest_leaves_*)
    "ground":   (["forest_leaves_02", "forest_leaves_04", "forrest_ground_01", "brown_mud_leaves_01", "forest_ground_04"],
                 ["forest", "leaves", "ground"], ["tile", "brick", "paving", "wood_floor"]),
    "path":     (["brown_mud_02", "dirt_floor", "rocky_trail", "brown_mud", "aerial_mud_1", "muddy_ground"],
                 ["mud", "dirt", "trail", "soil"], ["tile", "brick", "paving"]),
    "bark":     (["bark_brown_02", "bark_brown_01", "pine_bark", "bark_willow_02", "tree_bark_03"],
                 ["bark"], ["tile"]),
    # patches of wild grass blended into the forest floor by the terrain shader
    "grass":    (["grass_path_2", "grass_path_3", "aerial_grass_rock", "forrest_ground_03", "grass_medium_01", "rocky_terrain_02"],
                 ["grass", "meadow", "lawn"], ["tile", "brick", "paving", "wall", "wood"]),
    # slab, front step and rubble: cracked cast concrete
    "concrete": (["cracked_concrete", "concrete_layers", "concrete_floor_worn_001", "concrete_floor_02", "dirty_concrete",
                  "concrete_wall_003", "rough_concrete"],
                 ["concrete", "cement"], ["tile", "brick", "paving"]),
    # interior floor: worn, stained concrete. A different asset from the slab so the floor and the rubble do not look alike.
    "floor":    (["concrete_floor_worn_001", "concrete_floor_02", "concrete_floor_painted", "dirty_concrete", "concrete_floor_01",
                  "concrete_layers", "rough_concrete"],
                 ["concrete", "floor", "cement"], ["tile", "brick", "paving", "wall", "wood"]),
    # walls, main layer: brick under chipped plaster. Smooth painted plaster looked like a flat grey box, so it is last.
    "plaster":  (["damaged_plaster", "plastered_wall", "concrete_wall_008", "yellow_plaster_02", "peeling_painted_plaster",
                  "red_plaster_weathered", "plaster_grey_04", "painted_plaster_wall", "beige_wall_001", "beige_wall_002"],
                 ["plaster", "stucco", "peeling", "painted wall", "beige_wall"], ["brick", "tile", "stone", "wood"]),
    # walls, second layer: blended over the first in the shader to break up tiling and vary the damage
    "plaster2": (["plastered_wall", "concrete_wall_008", "yellow_plaster_02", "plaster_grey_04", "red_plaster_weathered",
                  "beige_wall_001", "concrete_layers"],
                 ["plaster", "stucco", "cracked", "concrete"], ["brick", "tile", "stone", "wood", "floor"]),
    "wood":     (["wood_floor_deck", "wood_planks_dirt", "old_planks_02", "wood_plank_wall", "dark_wood", "planks_brown_10",
                  "wood_planks_grey", "wood_table_001"],
                 ["plank", "wood"], ["tile", "bark", "cork", "wood_floor_tiles"]),
    "metal":    (["rusty_metal_02", "rusty_metal", "rust_coarse_01", "corrugated_iron", "metal_plate", "green_metal_rust"],
                 ["rust", "corrugated", "metal"], ["tile", "gold", "copper"]),
    # mold is blended over walls and floor, so it must have no structure of its own. The shader keeps only its
    # luminance and tints it green-black, so any dark organic ground photo works.
    "mold":     (["mud_forest", "moss_ground", "mossy_ground", "brown_mud_leaves_01"],
                 ["mold", "mould", "moss", "algae", "lichen", "grime"], ["rock_wall", "tile", "brick", "wood", "plank", "stone_wall"]),
}
MAPS = {"Diffuse": "diff", "nor_gl": "nor", "Rough": "rough"}


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
        return r.read()


def candidates(listing, pref, kws, excl):
    out = [i for i in pref if i in listing]
    def text(i):
        meta = listing[i] if isinstance(listing[i], dict) else {}
        return " ".join([i] + [str(t) for t in meta.get("tags", [])] + [str(c) for c in meta.get("categories", [])]).lower()
    def pop(i):
        meta = listing[i] if isinstance(listing[i], dict) else {}
        return -int(meta.get("download_count", 0) or 0)
    found = [i for i in listing if i not in out and any(k in text(i) for k in kws) and not any(e in i.lower() for e in excl)]
    out += sorted(found, key=pop)
    return out


def main():
    os.makedirs(OUT, exist_ok=True)
    try:
        listing = json.loads(get(f"{API}/assets?t=textures"))
    except Exception as e:
        print("cannot list Poly Haven assets:", e)
        return 0
    credits = ["# Texture credits (all CC0, https://polyhaven.com)\n"]
    used = set()
    for role, (pref, kws, excl) in ROLES.items():
        cands = candidates(listing, pref, kws, excl)
        print(f"{role}: {len(cands)} candidates: {cands[:8]}")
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
            print(f"{role}: USING {aid}")
            used.add(aid)
            break
        else:
            print(f"{role}: no texture downloaded, procedural fallback will be used")
    with open(os.path.join(OUT, "CREDITS.md"), "w") as f:
        f.writelines(credits)
    return 0


if __name__ == "__main__":
    sys.exit(main())
