package dev.analogforest

object Shaders {

    private const val FS_HEAD = "#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\nprecision highp sampler2DShadow;\n"

    /** Used for lit passes and, unchanged, for the shadow pass so wind sway matches. */
    val VS_SCENE = """
#version 300 es
precision highp float;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNor;
layout(location=2) in vec2 aUv;
#ifdef INSTANCED
layout(location=3) in vec4 aInst;
layout(location=4) in vec2 aInst2;
#endif
uniform mat4 uVP;
uniform mat4 uModel;   // per-object transform (turret toss); identity for baked world geometry
uniform mat4 uLightVP;
uniform float uTime;
uniform float uSway;
out vec3 vWorld;
out vec3 vNor;
out vec2 vUv;
out float vSeed;
out vec4 vLS;
void main(){
  vec3 p = aPos;
  vec3 n = aNor;
  float seed = 0.0;
#ifdef INSTANCED
  float sc = aInst2.x;
  seed = aInst2.y;
  p *= sc;
  float hg = max(p.y, 0.0);
  float ph = uTime * 0.7 + seed * 20.0 + aInst.x * 0.05;
  p.x += sin(ph) * uSway * hg * 0.012 + sin(uTime * 2.3 + seed * 50.0 + p.y) * uSway * hg * 0.003;
  p.z += cos(ph * 0.83) * uSway * hg * 0.010;
  float c = cos(aInst.w);
  float s = sin(aInst.w);
  p = vec3(c * p.x + s * p.z, p.y, -s * p.x + c * p.z);
  n = vec3(c * n.x + s * n.z, n.y, -s * n.x + c * n.z);
  p += aInst.xyz;
#endif
  p = (uModel * vec4(p, 1.0)).xyz;
  n = normalize(mat3(uModel) * n);
  vWorld = p;
  vNor = n;
  vUv = aUv;
  vSeed = seed;
  // receiver position in sun space, pushed a few cm along the normal against acne
  vLS = uLightVP * vec4(p + n * 0.04, 1.0);
  gl_Position = uVP * vec4(p, 1.0);
}
"""

    /** Shadow pass: depth only. Leaves are alpha-tested so foliage casts broken shadows. */
    val FS_SHADOW = FS_HEAD + """
in vec2 vUv;
uniform sampler2D uAlbA;
out vec4 o;
void main(){
#ifdef MODE_FOLIAGE
  if (texture(uAlbA, vUv).a < 0.5) discard;
#endif
  o = vec4(0.0);
}
"""

    val FS_DEPTH = FS_HEAD + """
in vec2 vUv;
uniform sampler2D uAlpha;
uniform int uUseAlpha;
out vec4 o;
void main(){
  if (uUseAlpha == 1 && texture(uAlpha, vUv).a < 0.5) discard;
  o = vec4(0.0);
}
"""

    val FS_LIT = FS_HEAD + """
in vec3 vWorld;
in vec3 vNor;
in vec2 vUv;
in float vSeed;
in vec4 vLS;
layout(location=0) out vec4 outColor;
uniform sampler2DShadow uShadow;
uniform float uShadowTexel;   // 1 / shadow map size

uniform sampler2D uAlbA;
uniform sampler2D uNorA;
uniform sampler2D uAlbB;
uniform sampler2D uNorB;
uniform sampler2D uAlbC;
uniform sampler2D uNorC;
uniform float uSecond;
uniform vec3 uCam;
uniform float uAmbient;
uniform float uHdr;
uniform vec2 uTexScale;
uniform float uKind;     // trench material: 0 earth, 1 wood, 2 dark interior, 3 canvas
uniform float uSky;      // sky fill light
uniform vec3 uSunDir;    // unit vector TOWARDS the sun
uniform vec3 uSunCol;    // direct sun colour and intensity (warm, ~5500 K)
uniform float uWet;      // how wet everything is, 0..1
uniform vec3 uBaseColor; // imported GLB model: base colour factor
uniform float uHasTex;   // 1 when the model's base colour texture is bound on unit 0
uniform float uHasNor;   // 1 when a tangent-space normal map is bound on unit 1 (uNorA)
uniform float uHasMR;    // 1 when a metallic-roughness texture is bound on unit 2 (uAlbB, G=rough B=metal)
uniform float uRough;    // material roughnessFactor
uniform float uMetal;    // material metallicFactor
uniform float uContactAO; // 1 for vehicles: darken fragments near the ground they stand on
uniform float uTime;
// Explosion dynamic light for FS_LIT (paste into the lit shader).
// Uniforms fed from ExplosionSystem after update():
//   uniform vec3  uExplLightPos;       // explosion.lightPos
//   uniform vec3  uExplLightColor;     // explosion.lightColor (phase temp)
//   uniform float uExplLightIntensity; // explosion.lightIntensity (HDR)
//   uniform float uExplLightRadius;    // explosion.lightRadius (meters)
// No shadow map for this light in v1: distance falloff + NdotL only.
// Smoke darkening under the column is faked by the scorch/dust layer;
// real smoke shadowing needs a density pass — out of Adreno budget v1.
uniform vec3 uExplLightPos;
uniform vec3 uExplLightColor;
uniform float uExplLightIntensity;
uniform float uExplLightRadius;

vec3 explosionLight(vec3 worldPos, vec3 normal, vec3 albedo) {
    vec3 toLight = uExplLightPos - worldPos;
    float d = length(toLight);
    vec3 L = toLight / max(d, 0.001);
    float att = uExplLightIntensity /
        (1.0 + (d / uExplLightRadius) * (d / uExplLightRadius));
    float ndl = max(dot(normal, L), 0.0);
    // wrap term so ground/vehicle sides facing away still catch firelight
    float wrap = clamp((dot(normal, L) + 0.55) / 1.55, 0.0, 1.0);
    return albedo * uExplLightColor * att * (ndl * 0.75 + wrap * 0.45);
}

const float PI = 3.14159265;

float hash21(vec2 p){ p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float vnoise(vec2 p){
  vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash21(i), hash21(i + vec2(1.0, 0.0)), f.x),
             mix(hash21(i + vec2(0.0, 1.0)), hash21(i + vec2(1.0, 1.0)), f.x), f.y);
}
float pathZ(float x){ return 18.0 * sin(x * 0.03) + 8.0 * sin(x * 0.07 + 1.3); }
float pathD(vec2 p){
  float s = 18.0 * 0.03 * cos(p.x * 0.03) + 8.0 * 0.07 * cos(p.x * 0.07 + 1.3);
  return abs(p.y - pathZ(p.x)) / sqrt(1.0 + s * s);
}

vec3 perturb(vec3 N, vec3 p, vec2 uv, vec3 tn){
  uv.y = -uv.y;
  vec3 dp1 = dFdx(p);
  vec3 dp2 = dFdy(p);
  vec2 duv1 = dFdx(uv);
  vec2 duv2 = dFdy(uv);
  vec3 dp2perp = cross(dp2, N);
  vec3 dp1perp = cross(N, dp1);
  vec3 T = dp2perp * duv1.x + dp1perp * duv2.x;
  vec3 B = dp2perp * duv1.y + dp1perp * duv2.y;
  float invmax = inversesqrt(max(max(dot(T, T), dot(B, B)), 1e-12));
  return normalize(mat3(T * invmax, B * invmax, N) * tn);
}

// sun visibility: 4 taps on a 2x2 bilinear hardware-compare footprint (about 55% fewer
// texture reads than the old 3x3 loop), fully lit outside the shadow map
float sunShadow(vec4 ls){
  vec3 sp = ls.xyz / ls.w * 0.5 + 0.5;
  if (sp.x < 0.0 || sp.x > 1.0 || sp.y < 0.0 || sp.y > 1.0 || sp.z > 1.0) return 1.0;
  // 1.8 texel radius (~13 cm at 55 m half-extent): soft penumbra, shadow shape kept
  vec2 o = vec2(uShadowTexel * 1.8);
  float z = sp.z - 0.0004;
  float sum = texture(uShadow, vec3(sp.xy + vec2(-o.x, -o.y), z));
  sum += texture(uShadow, vec3(sp.xy + vec2( o.x, -o.y), z));
  sum += texture(uShadow, vec3(sp.xy + vec2(-o.x,  o.y), z));
  sum += texture(uShadow, vec3(sp.xy + vec2( o.x,  o.y), z));
  return sum * 0.25;
}

void main(){
  vec3 Ng = normalize(vNor);
  vec3 albedo;
  float rough;
  vec3 N;
  float snowAmt = 0.0;   // 0..1, how much snow is on this surface (glint / bounce)
  float metal = 0.0;    // 0 dielectric .. 1 bare metal
  float puddle = 0.0;   // standing water: mirror-smooth, flat, reflects the faint sky
#if defined(MODE_TERRAIN)
  vec2 wxz = vWorld.xz;
  float d = pathD(wxz) + (vnoise(wxz * 0.6) - 0.5) * 1.4 + (vnoise(wxz * 2.5) - 0.5) * 0.5;
  float pm = 1.0 - smoothstep(1.3, 2.7, d);
  vec2 g1 = wxz * uTexScale.x;
  vec2 g2 = wxz * uTexScale.x * 0.37 + vec2(0.37, 0.11);
  float nm = smoothstep(0.35, 0.65, vnoise(wxz * 0.05));
  vec4 a = mix(texture(uAlbA, g1), texture(uAlbA, g2), nm);
  vec3 tn = mix(texture(uNorA, g1).xyz, texture(uNorA, g2).xyz, nm) * 2.0 - 1.0;
  if (pm > 0.001) {
    vec2 p1 = wxz * uTexScale.y;
    vec4 b = texture(uAlbB, p1);
    vec3 tb = texture(uNorB, p1).xyz * 2.0 - 1.0;
    a = mix(a, b, pm);
    tn = mix(tn, tb, pm);
  }
  if (uSecond > 0.5) {
    // wild grass in patches away from the trail, blended into the leaf litter
    float gm = smoothstep(0.46, 0.64, vnoise(wxz * 0.11 + vec2(5.3, 1.7))) * (1.0 - pm);
    if (gm > 0.001) {
      vec2 g3 = wxz * uTexScale.x * 0.9 + vec2(0.21, 0.67);
      vec4 gg = texture(uAlbC, g3);
      a = mix(a, vec4(gg.rgb * 0.75, gg.a), gm);
      tn = mix(tn, texture(uNorC, g3).xyz * 2.0 - 1.0, gm);
    }
  }
  // wet ground after the rain: darker, glossier, puddles in the hollows of the trail and the leaf litter
  float pud = smoothstep(0.60, 0.68, vnoise(wxz * 0.55 + 4.0) * 0.7 + vnoise(wxz * 2.3) * 0.3) * mix(0.35, 1.0, pm) * uWet;
  a.rgb *= (1.0 - 0.3 * uWet) * (1.0 - 0.5 * pud);
  a.a = mix(a.a * (1.0 - 0.35 * uWet), 0.04, pud);
  tn = mix(tn, vec3(0.0, 0.0, 1.0), pud);
  puddle = pud;
  albedo = a.rgb;
  rough = a.a;
  N = perturb(Ng, vWorld, g1, tn);
  // snow cover: thick on flat ground, thinner and trampled on the trail
  float snowM = clamp(N.y, 0.0, 1.0) * (0.72 + 0.28 * vnoise(wxz * 0.35 + 7.0));
  snowM *= 1.0 - pm * 0.25;
  albedo = mix(albedo, vec3(0.62, 0.65, 0.70), snowM * 0.75);
  snowAmt = snowM;
  // snow in shadow goes cold blue, lit snow stays neutral
  albedo = mix(albedo, albedo * vec3(0.90, 0.95, 1.08), snowM * 0.5);
  rough = mix(rough, 0.95, snowM);
#elif defined(MODE_BARK)
  vec4 a = texture(uAlbA, vUv);
  vec3 tn = texture(uNorA, vUv).xyz * 2.0 - 1.0;
  albedo = a.rgb;
  rough = a.a;
  N = perturb(Ng, vWorld, vUv, tn);
  // crevices (low normal-map Z) stay darker than the ridges
  albedo *= 0.70 + 0.30 * clamp(tn.z, 0.0, 1.0);
  // snow caught on the trunk
  float bs = clamp(N.y, 0.0, 1.0) * 0.35;
  albedo = mix(albedo, vec3(0.62, 0.65, 0.70), bs);
  snowAmt = bs;
#elif defined(MODE_TRENCH)
  // uAlbA/uNorA: earth for the parapets and bunker roof, bark for logs and planks. UVs are in metres.
  vec2 uv = vUv * uTexScale.x;
  vec4 a = texture(uAlbA, uv);
  vec3 tn = texture(uNorA, uv).xyz * 2.0 - 1.0;
  albedo = a.rgb;
  rough = a.a;
  N = perturb(Ng, vWorld, uv, tn);
  if (uKind > 2.5) {
    // canvas tent: shader colour, no albedo texture
    albedo = vec3(0.38, 0.36, 0.29) * (0.85 + 0.3 * vnoise(vWorld.xz * 2.0 + vWorld.y));
    rough = 0.9;
  } else if (uKind > 1.5) {
    // dark bunker interior: almost no light, only a spill from the doorway
    // (doorway south wall: z = pathZ(-30) + 14.85, x = -30)
    float bzS = pathZ(-30.0) + 14.85;
    float door = (1.0 - smoothstep(0.0, 2.5, abs(vWorld.z - bzS))) * (1.0 - smoothstep(0.0, 1.6, abs(vWorld.x + 30.0)));
    albedo *= 0.16 + 0.45 * door;
    rough = 0.95;
  } else if (uKind > 0.5) {
    // logs and planks stay darker than the earth around them
    albedo *= 0.75;
    rough = max(rough, 0.8);
  } else {
    // earth: damp variation and vertical streaks so the parapet is not flat
    albedo *= 0.8 + 0.4 * vnoise(vWorld.xz * 1.7 + 3.0);
    albedo *= 0.9 + 0.2 * vnoise(vec2(vWorld.x * 3.0, vWorld.y * 0.6));
  }
  float ts = clamp(N.y, 0.0, 1.0) * (0.7 + 0.3 * vnoise(vWorld.xz * 0.5));
  if (uKind > 1.5 && uKind < 2.5) ts = 0.0;   // no snow inside the dark bunker
  albedo = mix(albedo, vec3(0.62, 0.65, 0.70), ts * 0.65);
  snowAmt = ts;
  rough = mix(rough, 0.95, ts);
#elif defined(MODE_MODEL)
  // imported model (GLB): base colour factor times its base colour texture when it has one.
  // Normal map (unit 1) through the same derivative TBN as bark/terrain: panel lines,
  // ERA blocks, road ruts and grass relief catch the sun instead of reading flat.
  vec3 texCol = uHasTex > 0.5 ? texture(uAlbA, vUv).rgb : vec3(1.0);
  albedo = texCol * uBaseColor;
  rough = uRough;
  metal = uMetal;
  if (uHasMR > 0.5) {
    vec3 mr = texture(uAlbB, vUv).rgb;   // linear data, no sRGB decode
    rough *= mr.g;
    metal *= mr.b;
  }
  // Sketchfab armour ships roughness ~0.92 (near-matte); painted metal in sun
  // still throws a broad sheen, so pull the top end down, keep the ordering.
  rough = clamp(rough * 0.82, 0.32, 0.96);
  N = Ng;
  if (uHasNor > 0.5) {
    vec3 tn = texture(uNorA, vUv).xyz * 2.0 - 1.0;
    N = perturb(Ng, vWorld, vUv, tn);
    // crevices of the normal map (panel gaps, rut bottoms) sit in their own shade
    albedo *= 0.78 + 0.22 * clamp(tn.z, 0.0, 1.0);
  }
#else
  vec4 lf = texture(uAlbA, vUv);
  if (lf.a < 0.5) discard;
  float v = 0.55 + 0.9 * hash21(vec2(vSeed * 91.7, floor(vWorld.y * 0.7)));
  albedo = lf.rgb * v;
  rough = 0.55;
  N = Ng;
  // snow settled on the top of the foliage
  float fs = clamp(N.y, 0.0, 1.0) * (0.55 + 0.45 * vnoise(vWorld.xz * 0.8 + vWorld.y));
  albedo = mix(albedo, vec3(0.62, 0.65, 0.70), fs * 0.75);
  snowAmt = fs;
  rough = 0.95;
#endif
  // photo textures are sRGB; lighting/post work in linear. Without this decode
  // albedo was treated as linear and the post gamma washed the scene out.
  albedo = pow(max(albedo, vec3(0.0)), vec3(2.2));
  vec3 V = normalize(uCam - vWorld);
  // Clear-day light rig (FPV refs): one strong warm sun, blue sky fill from
  // above, warm dirt/grass bounce from below. Sun:sky ratio ~4:1, so cast
  // shadows read dark blue-grey against sunlit ground instead of flat grey.
  vec3 skyZen = vec3(0.20, 0.38, 0.78);   // clear blue overhead
  vec3 skyHor = vec3(0.62, 0.72, 0.86);   // pale haze at the horizon
  vec3 gndCol = vec3(0.36, 0.32, 0.21);   // bounce off dry dirt and grass
  float hemiT = clamp(N.y * 0.5 + 0.5, 0.0, 1.0);
  vec3 hemi = mix(gndCol, mix(skyHor, skyZen, hemiT), hemiT);
  vec3 skyCol = mix(skyHor, skyZen, hemiT);
  // cheap hemisphere AO: up-facing surfaces get full light, undersides and
  // contact areas (trench floor, under trees) are darkened.
#if defined(MODE_TRENCH) || defined(MODE_BARK)
  float ao = 0.50 + 0.50 * hemiT;
#else
  float ao = 0.68 + 0.32 * hemiT;
#endif
#ifdef MODE_MODEL
  // contact darkening: hull bottom, tracks and wheels sink into the ground
  // shadow instead of floating on a bright road (uContactAO=1 for vehicles)
  ao *= mix(1.0, mix(0.42, 1.0, smoothstep(0.0, 1.5, vWorld.y)), uContactAO);
#endif
  vec3 diffuse = albedo * (1.0 - metal);
  vec3 col = diffuse * hemi * uAmbient * ao;
  // direct sun: warm key light; shadowed pixels keep only the hemisphere fill
  float ndl = max(dot(N, uSunDir), 0.0);
  float sh = sunShadow(vLS);
  col += diffuse * uSunCol * ndl * sh;
  // sun specular (GGX): painted armour, glass and wet dirt throw a highlight;
  // without it every surface was matte and the scene read as clay
  {
    float ndv = max(dot(N, V), 0.001);
    vec3 H = normalize(uSunDir + V);
    float ndh = max(dot(N, H), 0.0);
    float a = rough * rough;
    float a2 = a * a;
    float den = ndh * ndh * (a2 - 1.0) + 1.0;
    float D = a2 / (PI * den * den);
    float k = a * 0.5;
    float G = (ndl / (ndl * (1.0 - k) + k + 0.001)) * (ndv / (ndv * (1.0 - k) + k + 0.001));
    vec3 F0 = mix(vec3(0.04), albedo, metal);
    vec3 F = F0 + (1.0 - F0) * pow(1.0 - max(dot(H, V), 0.0), 5.0);
    vec3 spec = uSunCol * (D * G * F / max(4.0 * ndv * ndl, 0.001)) * ndl * sh;
    col += min(spec, vec3(3.0));
    // sky reflection: fresnel-weighted environment sheen, kills the clay look
    // on hull sides facing the camera; rough surfaces barely reflect
    vec3 Rr = reflect(-V, N);
    vec3 envCol = mix(gndCol, mix(skyHor, skyZen, clamp(Rr.y, 0.0, 1.0)), clamp(Rr.y * 0.5 + 0.5, 0.0, 1.0));
    vec3 Fe = F0 + (max(vec3(1.0 - rough), F0) - F0) * pow(1.0 - ndv, 5.0);
    col += Fe * envCol * uSky * min((1.0 - rough) * (1.0 - rough) * 1.6, 1.0) * ao;
  }
  // explosion light (Cosmo v3): phase-temperature point light, wrap term,
  // no shadow map (budget) — ground and hull sides catch the firelight
  if (uExplLightIntensity > 0.001) col += explosionLight(vWorld, N, diffuse);
  // snow in the cast shadow goes cold blue: the blue sky fills it, the lit snow stays neutral white
  col += albedo * snowAmt * (1.0 - sh) * max(N.y, 0.0) * vec3(0.30, 0.42, 0.62) * 0.10;
  // cold bounce from the snow below: vertical surfaces pick up light
  // reflected off the snow.
  col += albedo * snowAmt * 0.06 * vec3(0.55, 0.58, 0.62) * (1.0 - abs(N.y));
  // snow glint at grazing angles: sparkle from the snow crystals.
  vec3 R = reflect(-V, N);
  float glint = pow(max(dot(R, vec3(0.0, 1.0, 0.0)), 0.0), 24.0) * snowAmt;
  col += glint * 0.10 * vec3(0.90, 0.95, 1.0) * (0.5 + 0.5 * vnoise(vWorld.xz * 7.0));
  // sun glint on snow: each snow crystal is a tiny mirror; the rare few that line up with the sun flash.
  vec3 sunD = uSunDir;
  float facing = max(dot(R, sunD), 0.0);
  float crystal = hash21(floor(vWorld.xz * 140.0) + floor(vWorld.y * 40.0));
  float flash = step(0.93, crystal) * pow(facing, 40.0);
  col += flash * snowAmt * vec3(1.0, 0.98, 0.92) * 0.7;
  // broad cold sheen on snow at grazing view angles.
  float nvE = max(dot(N, V), 0.0);
  col += vec3(0.55, 0.60, 0.68) * pow(1.0 - nvE, 3.0) * 0.05 * (0.3 + snowAmt);
  // faint sky mirrored in puddles and metal, strongest at grazing angles
  float frE = 0.02 + 0.98 * pow(1.0 - nvE, 5.0);
  col += puddle * frE * skyCol * uSky * 0.8;
#ifdef MODE_FOLIAGE
  // translucent leaves: sky light wraps through the foliage, greenish.
  float wrap = pow(clamp((N.y + 0.6) / 1.6, 0.0, 1.0), 2.0);
  col += albedo * wrap * 0.10 * vec3(0.50, 0.62, 0.38);
#endif
  outColor = vec4(col * uHdr, 1.0);
}
"""

    /** Falling snow: point sprites in a box around the camera, drifting with the wind. */
    val VS_SNOW = """
#version 300 es
precision highp float;
layout(location=0) in vec4 aSeed;
uniform mat4 uVP;
uniform vec3 uCam;
uniform float uTime;
uniform float uPx;
out float vA;
void main(){
  vec3 base = (aSeed.xyz - 0.5) * 36.0;
  float fall = mod(aSeed.w * 37.0 + uTime * (0.9 + aSeed.x * 0.7), 18.0);
  vec3 p = vec3(base.x + sin(uTime * 0.5 + aSeed.w * 40.0) * 1.5,
                9.0 - fall,
                base.z + cos(uTime * 0.4 + aSeed.y * 31.0) * 1.5);
  p += 36.0 * floor((uCam - p) / 36.0 + 0.5);
  p.y = uCam.y + 9.0 - fall;
  vec4 cp = uVP * vec4(p, 1.0);
  float d = length(p - uCam);
  vA = smoothstep(30.0, 12.0, d) * smoothstep(1.5, 4.0, d);
  gl_Position = cp;
  gl_PointSize = clamp(uPx / max(cp.w, 0.1), 1.5, 4.5);
}
"""

    val FS_SNOW = FS_HEAD + """
in float vA;
uniform float uHdr;
out vec4 o;
void main(){
  float f = smoothstep(0.5, 0.0, length(gl_PointCoord - 0.5));
  f *= f;
  o = vec4(vec3(0.90, 0.92, 0.95) * uHdr, f * vA * 0.85);
}
"""
}
