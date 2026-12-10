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
uniform float uTime;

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
  // 1.5 texel radius: soft penumbra edges without losing the shape of the shadow
  vec2 o = vec2(uShadowTexel * 1.5);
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
  // imported model (GLB): base colour factor times its base colour texture when it has one
  vec3 texCol = uHasTex > 0.5 ? texture(uAlbA, vUv).rgb : vec3(1.0);
  albedo = texCol * uBaseColor;
  rough = 0.6;
  N = Ng;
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
  vec3 V = normalize(uCam - vWorld);
  // UE5-style overcast: hemisphere gradient, not one flat sky colour.
  vec3 skyZen = vec3(0.30, 0.50, 0.86);   // clear blue overhead: the cool fill light
  vec3 skyHor = vec3(0.74, 0.82, 0.92);   // pale haze at the horizon
  vec3 skyCol = mix(skyHor, skyZen, clamp(N.y * 0.5 + 0.5, 0.0, 1.0));
  // cheap hemisphere AO: up-facing surfaces get full light, undersides and
  // contact areas (trench floor, under trees) are darkened.
#if defined(MODE_TRENCH) || defined(MODE_BARK)
  // contact darkening: trench walls and logs fall into their own shadow
  float ao = 0.50 + 0.50 * clamp(N.y * 0.5 + 0.5, 0.0, 1.0);
#else
  float ao = 0.70 + 0.30 * clamp(N.y * 0.5 + 0.5, 0.0, 1.0);
#endif
  vec3 col = albedo * uAmbient * skyCol;
  col += albedo * uSky * max(N.y, 0.0) * skyCol;
  col *= ao;
  // direct sun: warm key light from uSunDir, the sky above is the cool fill
  float ndl = max(dot(N, uSunDir), 0.0);
  float sh = sunShadow(vLS);
  col += albedo * uSunCol * ndl * sh;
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
  col += (puddle + 0.4 * metal) * frE * skyCol * uSky * 0.6;
  col += metal * albedo * uSky * 0.5 * skyCol;
#ifdef MODE_FOLIAGE
  // translucent leaves: sky light wraps through the foliage, greenish.
  float wrap = pow(clamp((N.y + 0.6) / 1.6, 0.0, 1.0), 2.0);
  col += albedo * wrap * 0.10 * vec3(0.50, 0.62, 0.38);
#endif
  outColor = vec4(col * uHdr, 1.0);
}
"""

    val VS_FULL = """
#version 300 es
out vec2 vUv;
void main(){
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  vUv = p;
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

    /** Camera model: soft lens, chromatic aberration, tonemap, grade, grain, vignette, glitch, OSD overlay. */
    val FS_POST = FS_HEAD + """
in vec2 vUv;
out vec4 o;
uniform sampler2D uScene;
uniform sampler2D uDepth;
uniform sampler2D uOverlay;
uniform mat4 uInvVP;
uniform vec3 uCam;
uniform vec2 uRes;
uniform float uAspect;
uniform float uTime;
uniform float uFog;
uniform float uInvHdr;
uniform float uExposure;
uniform float uGlitch;
uniform float uGlitchSeed;
uniform float uShake;
uniform float uBlink;
uniform float uFisheye;

float hash12(vec2 p){ vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }

// smooth value noise for the lens dirt mask (fixed to the glass, not the world)
float vnz(vec2 p){
  vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash12(i), hash12(i + vec2(1.0, 0.0)), f.x),
             mix(hash12(i + vec2(0.0, 1.0)), hash12(i + vec2(1.0, 1.0)), f.x), f.y);
}

// bloom tap: soft knee, only the brightest snow and sky pixels pass
vec3 bloomTap(vec3 c){
  vec3 v = c * uInvHdr;
  float l = dot(v, vec3(0.2126, 0.7152, 0.0722));
  return v * smoothstep(0.45, 1.0, l);
}

void main(){
  // lens barrel distortion (issue #14, Unrecord-style fisheye). uFisheye arrives as 0.14 from
  // ForestRenderer; it is scaled here so the distortion reads clearly. Corners stay on screen.
  float fk = uFisheye * 2.5;
  vec2 fc = vUv - 0.5;
  vec2 fa = vec2(fc.x * uAspect, fc.y);
  float rmax2 = 0.25 * (uAspect * uAspect + 1.0);
  vec2 uv = 0.5 + fc * (1.0 + fk * dot(fa, fa)) / (1.0 + fk * rmax2);
  vec2 pa = vec2((uv.x - 0.5) * uAspect, uv.y - 0.5);
  float r2 = dot(pa, pa);
  uv.x += uShake * (uv.y - 0.5) * 0.03;
  float gb = 0.0;
  if (uGlitch > 0.0) {
    float band = floor(uv.y * 14.0 + uGlitchSeed * 7.0);
    float bh = hash12(vec2(band, floor(uTime * 18.0)));
    if (bh > 0.72) {
      uv.x += (bh - 0.72) * 0.35 * uGlitch * (hash12(vec2(band, uGlitchSeed)) - 0.5) * 2.0;
      gb = 1.0;
    }
    uv.y += uGlitch * 0.004 * sin(uTime * 90.0);
  }
  vec2 dir = uv - 0.5;
  float ca = 0.0004 + 0.0035 * r2 * r2 + uGlitch * 0.006;   // bodycam: CA only at the rim
  vec2 px = 1.15 / uRes;
  vec3 s0 = texture(uScene, uv).rgb;
  vec3 sb = texture(uScene, uv + vec2(px.x, 0.0)).rgb + texture(uScene, uv - vec2(px.x, 0.0)).rgb
          + texture(uScene, uv + vec2(0.0, px.y)).rgb + texture(uScene, uv - vec2(0.0, px.y)).rgb;
  vec3 soft = s0 * 1.18 - sb * 0.04;   // light in-camera sharpening; more of it would amplify the grain
  float sr = max(texture(uScene, uv + dir * ca).r, 0.0);
  float sbl = texture(uScene, uv - dir * ca).b;
  vec3 sc = max(vec3(mix(soft.r, sr, 0.5), soft.g, mix(soft.b, sbl, 0.5)), vec3(0.0)) * uInvHdr;
  // cheap bloom, no extra pass: 4 taps on a near ring and 4 on a far ring, soft knee.
  // Only the brightest snow and sky bloom, so the dull day stays dull.
  vec2 nx = vec2(px.x * 6.0, 0.0);
  vec2 ny = vec2(0.0, px.y * 6.0);
  vec2 fx = vec2(px.x * 16.0, 0.0);
  vec2 fy = vec2(0.0, px.y * 16.0);
  vec3 bNear = bloomTap(texture(uScene, uv + nx).rgb) + bloomTap(texture(uScene, uv - nx).rgb)
             + bloomTap(texture(uScene, uv + ny).rgb) + bloomTap(texture(uScene, uv - ny).rgb);
  vec3 bFar = bloomTap(texture(uScene, uv + fx).rgb) + bloomTap(texture(uScene, uv - fx).rgb)
            + bloomTap(texture(uScene, uv + fy).rgb) + bloomTap(texture(uScene, uv - fy).rgb);
  vec3 bloomSum = bNear * 0.025 + bFar * 0.02;
  sc += bloomSum;
  // lens dirt: dust and smudges on the glass. They catch light, so bright sources
  // smear into the dirt, and the dirt itself dims the image a little.
  vec2 dq = vUv * vec2(uAspect * 4.0, 4.0);
  float dn = 0.6 * vnz(dq) + 0.4 * vnz(dq * 2.7 + 5.0);
  float dirt = smoothstep(0.55, 0.8, dn);
  sc += bloomSum * dirt * 1.6;
  sc *= 1.0 - dirt * 0.04;
  // halation: bright light bleeds warm orange into the halo around it (sensor and glass)
  sc += bloomSum * vec3(1.0, 0.45, 0.30) * 0.35;

  float d = texture(uDepth, uv).r;
  vec4 w = uInvVP * vec4(uv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
  float dist = length(w.xyz / w.w - uCam);
  if (d >= 0.99999) dist = 80.0;
  // depth of field: the screen centre is the focus, things much closer than it go soft.
  // Kept gentle (0.4): the held pistol and arms must stay readable.
  float dc = texture(uDepth, vec2(0.5)).r;
  vec4 wc = uInvVP * vec4(0.0, 0.0, dc * 2.0 - 1.0, 1.0);
  float focus = (dc >= 0.99999) ? 20.0 : clamp(length(wc.xyz / wc.w - uCam), 1.5, 25.0);
  float nearK = clamp((focus * 0.6 - dist) / (focus * 0.6), 0.0, 1.0);
  float coc = nearK * nearK * 0.4;
  if (coc > 0.02) {
    vec3 dacc = sc;
    for (int i = 0; i < 8; i++) {
      float an = float(i) * 0.7853982;
      vec2 off = vec2(cos(an) / uAspect, sin(an)) * coc * 0.012;
      dacc += texture(uScene, uv + off).rgb * uInvHdr;
    }
    sc = dacc / 9.0;
  }
  // subtle motion blur on fast turns, driven by the Bodycam rig shake amount
  float mbK = clamp(abs(uShake) * 0.30, 0.0, 0.30);
  sc = mix(sc, texture(uScene, uv + vec2(px.x * 2.0 * uShake, px.y * 1.0 * uShake)).rgb * uInvHdr, mbK);
  // radial blur: the periphery of the lens is softer than the centre, as on a cheap wide lens.
  // The sample runs towards the centre, so the edges smear radially and the centre stays sharp.
  float rr = sqrt(r2);
  float rk = smoothstep(0.30, 0.90, rr) * 0.6;
  vec3 rbl = sc;
  for (int i = 1; i <= 4; i++) {
    rbl += texture(uScene, uv - dir * (float(i) * 0.014)).rgb * uInvHdr;
  }
  sc = mix(sc, rbl / 5.0, rk);
  // depth fog: distant geometry fades into the horizon haze, not into black.
  // Thicker close to the ground (cold ground mist); uFog itself is the base density.
  float wy = w.y / w.w;
  float dens = uFog * (1.0 + 0.8 * exp(-0.6 * max(wy, 0.0)));
  float T = exp(-dens * dist);
  vec3 haze = vec3(0.74, 0.82, 0.92);   // same pale horizon as the sky below
  vec3 col = mix(haze, sc, T);
  // overcast sky: bright haze at the horizon, darker cold zenith above
  if (d >= 0.99999) col = mix(vec3(0.74, 0.82, 0.92), vec3(0.30, 0.50, 0.86), smoothstep(0.0, 0.75, uv.y));

  col *= uExposure;
  // exposure breathing: the auto-exposure of a body camera drifts about 1% (uExposure is unchanged)
  col *= 1.0 + 0.006 * sin(uTime * 2.3) + 0.004 * (hash12(vec2(floor(uTime * 6.0), 1.0)) - 0.5);
  col = (col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14);
  // UE5-like contrast: crush the blacks slightly, highlights stay unclipped
  col = clamp((col - 0.012) / 0.988, 0.0, 1.0);
  float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
  // muted colour: a little less saturation than the cold grade used to have
  col = mix(vec3(luma), col, 0.70);
  // warm grade, as in the Unrecord references: neutral-cool shadows, warm highlights, a slightly warm overall
  float hiT = smoothstep(0.35, 0.9, luma);
  col *= mix(vec3(0.95, 0.98, 1.00), vec3(1.08, 1.02, 0.90), hiT);
  col *= vec3(1.03, 1.00, 0.94);
  // filmic shoulder: highlights above 0.8 roll off softly instead of clipping flat
  vec3 hiK = max(col - 0.8, vec3(0.0));
  col = min(col, vec3(0.8)) + 0.2 * (1.0 - exp(-hiK / 0.2));
  col = pow(max(col, vec3(0.0)), vec3(1.0 / 2.2));

  float fr = floor(uTime * 24.0);
  vec2 gp = floor(gl_FragCoord.xy * 0.7);
  float n1 = hash12(gp + fr * 17.13);
  float n2 = hash12(gp * 1.31 + fr * 5.7 + 3.1);
  float gn = n1 + n2 - 1.0;
  // sensor noise: heavier in the dark (night-camera look), light in the lit areas (issue #8).
  float dark = 1.0 - smoothstep(0.03, 0.22, luma);
  col += gn * 0.05 * dark;
  col += (vec3(hash12(gp + fr * 3.3), hash12(gp + fr * 7.7), hash12(gp + fr * 9.1)) - 0.5) * 0.008 * dark;
  col += gn * 0.004;   // a whisper of sensor grain everywhere
  col += (hash12(gp * 0.73 + fr * 2.9) - 0.5) * vec3(0.002, -0.0015, 0.0025);   // faint chroma noise
  vec2 blk = floor(gl_FragCoord.xy / 16.0);
  col += (hash12(blk + floor(uTime * 8.0)) - 0.5) * 0.003 * dark;

  // lens vignette: stronger than before, the frame falls off towards the corners
  float vig = smoothstep(0.3, 1.05, sqrt(r2));
  col *= (1.0 - vig * 0.85) * mix(vec3(1.0), vec3(0.97, 0.98, 1.02), vig);
  // very faint lens dirt, fixed to the lens (uses pre-fisheye vUv)
  col *= 0.98 + 0.02 * hash12(floor(vUv * vec2(18.0, 10.0)) + floor(uTime * 0.5));

  if (uGlitch > 0.0) {
    col = mix(col, col.brg, 0.35 * uGlitch * gb);
    if (hash12(vec2(floor(uv.y * 240.0), floor(uTime * 30.0))) > 0.985) col += 0.15 * uGlitch;
  }

  vec4 ov = texture(uOverlay, vec2(vUv.x + 0.0006 * sin(uTime * 40.0), 1.0 - vUv.y));
  float ba = (ov.r > ov.g * 2.5 + 0.05) ? uBlink : 1.0;
  col = col * (1.0 - ov.a * ba) + ov.rgb * ba * (0.82 + 0.12 * gn);

  // circular lens mask: the picture is an oval inside the frame. Outside it the image is not cut to
  // black but dimmed to about a third, so the edge reads as a translucent lens rim.
  float ell = length(vec2((vUv.x - 0.5) * 1.9, (vUv.y - 0.5) * 2.0));
  float lens = 1.0 - smoothstep(0.96, 1.04, ell);
  col *= mix(0.35, 1.0, lens);

  o = vec4(clamp(col, 0.0, 1.0), 1.0);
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
