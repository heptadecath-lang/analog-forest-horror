# MAP — просёлочная дорога (FPV drone simulator, v1)

`map.glb` — 11,476,828 B, 23,998 tris, 305 nodes/meshes, 6 materials,
10 embedded images. Built by `build_map.py` (Blender 5.3.0, Cycles
previews `preview_high.png` / `preview_low.png`).

## Layout (meters, Y up, origin at road start)

- Road runs **+Z, 0 → 500 m**, gentle lateral wander
  `centerX(z) = 2·sin(0.008·z)`. Dirt road 6.4 m wide with wheel ruts
  at x = ±0.85 m (depth −0.13 m) and a +0.06 m crown.
- Shoulders to ±5.6 m with a shallow ditch (−0.20 m), fields to
  ±120 m with gentle undulation. Total footprint 240 × 500 m.
- Landmarks: power poles every 50 m on the left (x = centerX−7.5,
  7.5 m tall, crossarms), 46 trees both sides (x = ±11..48 m),
  dirt crossroad at z = 300 m, 3 haystacks right side z ≈ 205–222 m.

## Vehicle spots (glTF coords, y = 0, yaw along +Z road direction)

| Vehicle | x | z |
|---|---|---|
| T-72B3M | 1.64 | 120 |
| BMP-2 | 3.20 | 200 |
| BMP-3M | 0.57 | 280 |
| BMD-3 | 1.32 | 360 |
| MT-LBM | −1.34 | 440 |

x already includes road wander at that z. Ground height at spots ≈ 0
(road crown/ruts ±0.13 m — place hulls at y = 0.05 to avoid clipping).

## Textures — all real CC0 photo scans, Poly Haven

Downloaded 2k diffuse + nor_gl (+rough, unused in GLB) from
`dl.polyhaven.org`; embedded in GLB as 2048 diffuse / 1024 normal JPEG.
Originals in `tex_src/`, GLB versions in `tex_glb/`. License: CC0.

| Material | Poly Haven asset | UV tile |
|---|---|---|
| road | `brown_mud_dry` | 6.4 m |
| shoulder / haystacks | `withered_grass` (tinted 0.62,0.58,0.48) | 3.0 m |
| field | `aerial_grass_rock` (tinted 0.75,0.85,0.6) | 28 m |
| canopy | `leafy_grass` (tinted 0.55,0.7,0.45) | per-blob |
| trunks | `pine_bark` | 3 m vertical |
| poles | `pine_bark` (tinted 0.45,0.38,0.32) | 3 m vertical |

No procedural/noise albedo anywhere. `gravel_road` and `grass_ground`
were also downloaded to `tex_src/` but not used (road read too smooth).

## Loading in engine

Proposed asset path `assets/fpv/map.glb` (repo-root `assets/` is packed
into the APK). Load with existing `GlbRender.load(ctx, "fpv/map.glb")
{ identity matrix }` — geometry is already world-space meters, Y up.
Caveats for integration (APEX side):
- Engine far plane is 120 m and shadow box ±34 m — raise far plane
  for 500 m road / drone altitude; fog 0.0035 will hide the far end.
- `MODE_MODEL` shader uses base-colour texture only: embedded normal
  maps are ignored by the current engine (they are in the GLB for a
  future shader upgrade; they cost ~2.6 MB of the file).
- 305 nodes → `GlbConvert` chunks by material/image, so draw calls
  stay small, but merging static geometry per material before export
  would be cleaner in v2.
- Trees are trunk + photo-textured canopy blobs — readable from drone
  altitude, stylized up close. Shoulders still read as pale stripes.
  Both are v1 simplifications Harry asked for ("простенькую"); upgrade
  path: alpha-card foliage from real photos, shoulder blend strip.

## Verified / not verified

Verified: GLB parses (tris/materials/images above), Cycles renders
from ~42 m and ~7 m checked visually — road/ruts/poles/trees read,
photo textures, no grey placeholders.
Not verified: on-device look, FPS on Adreno 618, engine integration
(far plane, MODE_MODEL normals), vehicle placement in engine.
