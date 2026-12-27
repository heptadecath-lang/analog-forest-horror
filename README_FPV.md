# FPV drone simulator — branch `fpv-drone` (v1)

Photorealistic-ish FPV drone over a dirt road, reworking analog-forest-horror
(Kotlin, OpenGL ES 3.0, Redmi Note 12 Pro / Adreno 618, target 20–30+ FPS).
Team: APEX Core (drone camera, map, integration), Cosmo — Senior programmer
(explosion module, passes files to APEX, no direct repo access).

## Scene v1
- `assets/fpv/map.glb` — dirt road +Z 0→500 m, Poly Haven CC0 photo textures
  (brown_mud_dry road, withered_grass shoulders, aerial_grass_rock fields,
  leafy_grass canopy, pine_bark trunks/poles). No procedural albedo.
- Targets on the road (nose +Z, y=0.05): T-72B3M 1.64/120, BMP-2 3.20/200,
  BMP-3M 0.57/280, BMD-3 1.32/360, MT-LBM −1.34/440.
  Model nose is +X in glTF for T-72/BMP-2/BMP-3M/MT-LBM (verified by top-view
  renders), +Z for BMD-3; BMD-3 raw dims 7.02×6.49×13.91 m are normalized
  non-uniformly to 3.13 wide × 2.45 high × 6.10 long. Others are already meters.
- Explosion: Cosmo's `ExplosionSystem`/`ExplosionParams` (fuel fireball +
  ammo cook-off profiles, per-vehicle weights, CPU particles, instanced
  billboards, dynamic light into FS_LIT, shake/exposure hooks into post).
  Parameter basis: `docs/PARAMETERS.md`. Known v1 limits: no flipbook atlas
  (procedural soft billboards), no scorch decal draw, sustained fire is
  staggered-age burst, turret event is a debris burst marker.

## Camera / controls
- FPV: 95° FOV, fisheye 0.22, motor vibration, analog link noise/glitch
  growing with range, OSD (REC, timer, BAT %, RSSI, KM/H, ALT M, AUTO).
- Autopilot at start: flies road centre at 14 m, ~18 m/s, auto-triggers the
  T-72 FUEL_THEN_AMMO test explosion once at z≈70 (50 m before the tank),
  loops at z=475.
- Manual: left stick = throttle (up/down) + strafe/roll, right drag =
  yaw/pitch. First manual input disables autopilot. Altitude holds in v1.
- Quick tap on the right side = detonate nearest vehicle ahead.

## Assets route (binaries)
GLB binaries (~62 MB total) are not pushed as text. They ship as
`fpv_assets.zip` (paths `assets/fpv/...` inside): upload the zip to the repo
root, `.github/workflows/unpack-fpv-assets.yml` unpacks and commits them.
Until then the game still runs (GlbRender logs and returns null per model).

## Verified / not verified
Verified locally: Kotlin compiles (kotlinc 1.9.24 vs android-34), GLSL
validates (glslangValidator, incl. explosion shaders), unit tests pass,
engine GLB parser reads map + all 5 vehicles.
Not verified: on-device look/FPS, explosion frames at 0.1/0.5/1.5/4/10 s
(Cosmo's test ask — needs the Redmi), shadow quality at drone altitude.
Far plane 700 m / near 0.5 m (was 120/0.1) for the 500 m road.
