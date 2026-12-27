# Explosion reference parameter table — fpv-drone

Senior programmer (Cosmo) first patch. Stack: Kotlin + OpenGL ES 3.0, Android,
Redmi Note 12 Pro (Snapdragon 732G / Adreno 618 / 8 GB), 20–30+ FPS,
dynamic resolution 0.62–0.75, HDR RGBA16F scene FBO.
Base: analog-forest-horror main 7ae5460, branch fpv-drone.
Map surface: dry packed dirt road / grass fields. Vehicles spaced ~80 m,
so budget assumes ONE full explosion in frame at a time.

## Reference findings (internet study)

- A believable explosion is layered with staggered starts: flash first
  (~0.05–0.10 s), fire core/burst, sparks, debris, then smoke starting
  ~0.1–0.25 s later and outliving fire by ~2x or more. Bright layers end
  in tenths of a second; dust and smoke carry the tail.
  https://slotvfx.com/blog/explosions-in-layers/
- Keep fire on normal (alpha) blending so it keeps orange/red; only flash,
  sparks, embers and light are additive, otherwise additive fire piles into
  a white blob. https://slotvfx.com/blog/explosions-in-layers/
- Weight reads from gravity/drag differences per layer: sparks light and
  damped, debris heavy with full gravity, fire buoyant with strong drag
  (billows instead of flying), smoke gently buoyant.
- Fuel explosions: slow ignition, rolling turbulent fireball, thick heavy
  black smoke, long lifespan, strong upward buoyancy; a pale vapor burst
  can precede ignition. High-explosive detonations: brief small fireball,
  fast pressure wave, debris/dust dominant.
  https://www.madvfx.com/blogs/the-different-types-of-explosions-and-why-they-dont-all-behave-the-same
- Ammo cook-off in vehicle sims (Blastcore reference): burning wreck keeps
  cooking ammunition — flame jet / fountain of glowing rounds from the hull
  for tens of seconds with several secondary blasts inside it (fewer for an
  APC, more for a tank). We compress this for gameplay: 6–14 s.
  https://steamcommunity.com/sharedfiles/filedetails/?id=3784954744

## Phase timing (seconds from trigger)

| Layer | Fuel fireball | Ammo cook-off | Blend |
|---|---|---|---|
| Vapor/flash | 0.00–0.09 | per burst 0.00–0.06 | additive |
| Fire core | 0.00–0.45 | per burst 0.00–0.30 | alpha |
| Rolling fireball | 0.03–1.60 | small, per burst | alpha |
| Sparks/embers | 0.00–1.20 | fountain, whole cook-off | additive |
| Debris (ballistic) | 0.00–2.50 | per burst + turret event | alpha |
| Ground dust ring | 0.02–2.20 | per burst, smaller | alpha |
| Smoke column | 0.20–8.00+ | 0.10–14.00 | alpha |
| Sustained fuel fire | 0.80–20.00 (decay) | hatch flames during cook-off | alpha |
| Scorch decal | fades in 0.10–0.60, stays | same | alpha, ground quad |
| Dynamic light | peak 0.05, decay ~1.2 s | pulse per burst | shader uniform |
| Camera shake/exposure | impulse at 0, ~0.35 s | small impulse per burst | Game hooks |

Cook-off schedule: first secondary burst 0.8–2.5 s after trigger (or after
fireball when chained), then bursts every 0.4–1.8 s, count scaled by ammo
weight (tank up to ~8, APC ~4, MT-LBM 0–1). Turret debris event only for
T-72-class ammo weight >= 0.9, once, at a mid cook-off burst.

## Scale from hull dims (length x height x width, meters)

- Fireball max radius = hullWidth * (1.1 + 1.3 * fuelWeight)
- Fireball center height = hullHeight * 0.75
- Smoke column final radius = hullLength * 0.55, rise speed 2.2–3.5 m/s
- Debris launch speed 9–26 m/s (ammo bursts up to 34 m/s for sparks)
- Scorch radius = hullLength * 0.75, clamped to road width 6.4 m across
- Dust color: dry earth (0.62, 0.50, 0.36) linear-ish, amount x1.0 dirt /
  x0.45 grass (map-surface parameter)

## Per-vehicle weights (fuel / ammo)

| Vehicle | L x H x W (m) | Fuel | Ammo |
|---|---|---|---|
| T-72B3M | 9.82 x 2.75 x 3.62 | 0.85 | 1.00 |
| BMP-2 | 6.75 x 3.69* x 3.37 | 0.55 | 0.50 |
| BMP-3M | 7.42 x 3.37 x 3.13 | 0.60 | 0.65 |
| BMD-3 | 6.10 x 2.45 x 3.13 | 0.50 | 0.55 |
| MT-LBM | 6.61 x 1.97 x 3.10 | 0.70 | 0.20 |

*BMP-2 height is antenna-inflated; pass hull height from normalization.
Anchors (hull-local, nose -Z): fuel = rear hull (0, H*0.55, +L*0.30),
ammo = hull center under turret (0, H*0.70, -L*0.05).

## Particle budget (Adreno 618, one explosion)

Pool cap 2,048 billboards total, allocated once. Typical live counts:
flash 4, fire 220, smoke 320, sparks 260, dust 180, debris 90,
sustained fire 120. Overdraw is the cost driver at dynamic res 0.62–0.75:
smoke billboards are the largest; cap smoke size growth and fade alpha
with distance to camera. No per-frame allocation; instanced draw, one
draw call per blend group (additive, alpha), scorch separate.

## v2 correction (Harry's references, APEX Mesa render)

Harry: "The explosion must be photorealistic, like the camera."
References: (1) saturated orange-yellow fireball, white core, dense
tongued structure, turret flying as separate object; (2) FPV hit: bright
compact ball at hull, orange edges, smoke trail; (3) burning wreck: tall
flame tongues from hull/turret ring, thick black smoke, separate fire
seats, long-lived, reads from altitude.

v1 failure: pale yellow-white soft lump, grey flat smoke, almost no fire
by t=10. Cause: ~200 billboards at (2.6,1.05,0.28) alpha 0.85 stacking
into saturation + post grade (desat 0.70, ACES, gamma) whitening.

v2 changes:
- Fire count 220 -> 110, larger billboards, alpha 0.52, deeper base color.
- Shader heat ramp (white core -> yellow -> orange -> red -> dark rim),
  pre-saturated against the post grade; fbm noise erosion + upward scroll
  for tongued/billowing structure instead of soft discs.
- Smoke near-black (0.015–0.06), alpha 0.74, noise-shaded crevices.
- Sustained fire is now continuous emission (95/s * fuelWeight) from
  three hull fire seats, vertically stretched flame tongues; smoke column
  continuous 26/s. Staggered-age burst removed.
- Turret event: onTurretEvent callback with ballistic velocity/spin for
  the engine to animate the turret node as a separate object.
- Fireball radius scale up: width * (1.45 + 1.55 * fuelWeight).

## v3 correction (v2 Mesa render)

v2 still not photorealism: ball too big/pale, white-yellow trapezoid
35-40% screen width, straight billboard edges, flat smoke blob, no
cook-off flashes between bursts, sustained flame without tongues.
Turret mesh toss works (landed offset -5.5,-1.2,+9.0 m at t=10).

v3: real flipbook atlases (assets/tex/explosion_fire.png,
explosion_smoke.png; 2048x1024, 8x4x256px, baked saturated ramp /
shaded smoke, alpha preserved) + own BitmapFactory loader bypassing
the alpha=255 trap. Fireball radius back down to
width*(1.02+1.08*fuel), fire billboards smaller (max ~1.14*radius),
fire count 80. Cook-off hatch embers emit continuously between bursts.
