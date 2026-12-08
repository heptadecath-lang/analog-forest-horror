package dev.analogforest

object Shaders {
    /** Side (texels) of the flashlight shadow map. The GLSL below hard-codes 1.0 / 1024.0 (ShadersTest keeps both in sync). */
    const val SHADOW_SIZE = 1024
    /** The muzzle flash light gets its own small depth map, rendered once at the moment of the shot (GLSL: 1.0 / 512.0). */
    const val FLASH_SHADOW_SIZE = 512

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
uniform float uTime;
uniform float uSway;
out vec3 vWorld;
out vec3 vNor;
out vec2 vUv;
out float vSeed;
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
  gl_Position = uVP * vec4(p, 1.0);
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
layout(location=0) out vec4 outColor;

uniform sampler2D uAlbA;
uniform sampler2D uNorA;
uniform sampler2D uAlbB;
uniform sampler2D uNorB;
uniform sampler2D uAlbC;
uniform sampler2D uNorC;
uniform float uSecond;
uniform sampler2DShadow uShadow;
uniform sampler2D uShadowRaw;
uniform float uShadowK;
uniform mat4 uLightVP;
uniform vec3 uCam;
uniform vec3 uLightPos;
uniform vec3 uLightDir;
uniform vec3 uLightCol;
uniform float uCosOuter;
uniform float uCosInner;
uniform float uAmbient;
uniform float uHdr;
uniform vec2 uTexScale;
uniform float uMold;
uniform float uFloorY;
uniform float uKind;     // building material: 0 concrete, 1 plaster, 2 wood, 3 metal, 4 floor, 5 glass
uniform vec2 uBldO;      // building origin in world XZ
uniform vec2 uBldEx;     // building local x axis in world XZ
uniform vec2 uBldEz;     // building local z axis in world XZ
uniform float uMoon;     // moonlight strength coming through the openings
uniform float uWet;      // how wet everything is after the rain, 0..1
uniform vec3 uFlashPos;  // muzzle flash of the gunshot scene (world)
uniform vec3 uFlashCol;  // its radiance, zero when there is no flash

// Openings of the house in its own frame (x, height, z): front door, 2 front windows, back window, collapse, west window, east door.
const vec3 WIN[7] = vec3[7](vec3(0.0, 1.1, -3.5), vec3(-2.95, 1.5, -3.5), vec3(2.95, 1.5, -3.5), vec3(1.6, 1.5, 3.5),
                            vec3(-3.25, 2.0, 3.5), vec3(-5.0, 1.5, 0.0), vec3(5.0, 1.1, 1.85));
const float WINK[7] = float[7](0.6, 1.0, 0.25, 1.0, 1.6, 0.8, 0.5);

const float PI = 3.14159265;

// Real flashlight profile: flat-topped hotspot falling to a dim edge, then a sharp rim at the outer angle (11 deg).
float beamProfile(float cosA){
  float a = acos(clamp(cosA, -1.0, 1.0));
  float ao = acos(uCosOuter);
  float ah = acos(uCosInner);
  float rim = 1.0 - smoothstep(ao - 0.012, ao, a);
  float hot = exp(-pow(a / ah, 2.4));
  return rim * (0.12 + 0.88 * hot);
}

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

// Thin meandering cracks: contour lines of warped value noise, a main crack plus finer branches.
float crackLine(vec2 p){
  vec2 w = p + vec2(vnoise(p * 1.7), vnoise(p * 1.7 + 9.1)) * 0.9;
  float n1 = vnoise(w * 0.9);
  float n2 = vnoise(w * 2.1 + 3.7);
  float c1 = 1.0 - smoothstep(0.0, 0.02, abs(n1 - 0.5));
  float c2 = 1.0 - smoothstep(0.0, 0.011, abs(n2 - 0.5));
  float mask = smoothstep(0.35, 0.62, vnoise(p * 0.35 + 17.0));
  return clamp(c1 + 0.55 * c2, 0.0, 1.0) * mask;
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

float D_GGX(float NdH, float a){ float a2 = a * a; float d = NdH * NdH * (a2 - 1.0) + 1.0; return a2 / (PI * d * d + 1e-6); }
float V_Smith(float NdV, float NdL, float a){
  float k = a * 0.5;
  float gv = NdV * (1.0 - k) + k;
  float gl = NdL * (1.0 - k) + k;
  return 0.25 / (gv * gl + 1e-4);
}

const float LN = 0.25;
const float LF = 60.0;
float linZ(float d){ float z = d * 2.0 - 1.0; return 2.0 * LN * LF / (LF + LN - z * (LF - LN)); }

// Soft shadows like a real torch: blocker search (raw depth), penumbra from the 4.5 cm lamp head and the
// receiver-blocker gap, then a fixed 12-tap hardware-PCF disc. No per-pixel rotation, so no noise.
float shadowAt(vec3 wp, vec3 N){
  vec4 lp = uLightVP * vec4(wp + N * 0.035, 1.0);
  vec3 pc = lp.xyz / lp.w * 0.5 + 0.5;
  if (pc.z >= 1.0) return 1.0;
  float ts = 1.0 / 1024.0;
  float ref = pc.z - 0.0007;
  float zr = linZ(pc.z);
  float bsum = 0.0;
  float bcnt = 0.0;
  for (int i = 0; i < 8; i++) {
    float fi = float(i);
    float th = fi * 2.39996323;
    vec2 o = vec2(cos(th), sin(th)) * sqrt((fi + 0.5) / 8.0) * 4.0 * ts;
    float d = texture(uShadowRaw, pc.xy + o).r;
    if (d < ref) { bsum += linZ(d); bcnt += 1.0; }
  }
  if (bcnt < 0.5) return 1.0;
  float zb = bsum / bcnt;
  float pen = max(zr - zb, 0.0) * 0.06 / zb;
  float rad = clamp(pen / (uShadowK * zr), 1.0, 4.0);
  float s = 0.0;
  for (int i = 0; i < 12; i++) {
    float fi = float(i);
    float th = fi * 2.39996323;
    vec2 o = vec2(cos(th), sin(th)) * sqrt((fi + 0.5) / 12.0) * rad * ts;
    s += texture(uShadow, vec3(pc.xy + o, ref));
  }
  return s / 12.0;
}

uniform sampler2DShadow uFlashSh;   // depth map of the muzzle flash light, rendered once when the shot is fired
uniform mat4 uFlashVP;
// 0 = the muzzle flash cannot see this point (wall in between, or outside the map), 1 = it can
float flashVis(vec3 wp, vec3 N){
  vec4 lp = uFlashVP * vec4(wp + N * 0.04, 1.0);
  if (lp.w <= 0.0) return 0.0;
  vec3 pc = lp.xyz / lp.w * 0.5 + 0.5;
  if (pc.x < 0.0 || pc.x > 1.0 || pc.y < 0.0 || pc.y > 1.0 || pc.z > 1.0) return 0.0;
  float t = 1.0 / 512.0;
  float ref = pc.z - 0.0008;
  return 0.25 * (texture(uFlashSh, vec3(pc.xy + vec2(t, t), ref)) + texture(uFlashSh, vec3(pc.xy + vec2(-t, t), ref))
               + texture(uFlashSh, vec3(pc.xy + vec2(t, -t), ref)) + texture(uFlashSh, vec3(pc.xy - vec2(t, t), ref)));
}

void main(){
  vec3 Ng = normalize(vNor);
  vec3 albedo;
  float rough;
  vec3 N;
  float metal = 0.0;    // 0 dielectric .. 1 bare metal
  float f0 = 0.04;      // reflectance at normal incidence of dielectrics (glass is higher)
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
#elif defined(MODE_BUILDING)
  // uAlbA/uNorA: material, uAlbB/uNorB: mold (tinted below), uAlbC/uNorC: second plaster layer. UVs are in metres.
  vec2 uv = vUv * uTexScale.x;
  // anti-tiling: a second sample at another scale, blended by low-frequency noise
  vec2 uv2 = vUv * (uTexScale.x * 0.57) + vec2(0.37, 0.83);
  float tt = smoothstep(0.30, 0.70, vnoise(vWorld.xz * 0.23 + vec2(vWorld.y * 0.31, 0.0)));
  vec4 a = mix(texture(uAlbA, uv), texture(uAlbA, uv2), tt);
  vec3 tn = mix(texture(uNorA, uv).xyz, texture(uNorA, uv2).xyz, tt) * 2.0 - 1.0;
  float hgt = vWorld.y - uFloorY;
  if (uSecond > 0.5) {
    float pm = smoothstep(0.40, 0.62, vnoise(vWorld.xz * 0.45 + vec2(vWorld.y * 0.2 + 7.0, 3.0)));
    vec2 cuv = vUv * (uTexScale.x * 1.07) + vec2(0.13, 0.41);
    a = mix(a, texture(uAlbC, cuv), pm);
    tn = mix(tn, texture(uNorC, cuv).xyz * 2.0 - 1.0, pm);
  }
  float mn = vnoise(vWorld.xz * 0.9 + vec2(vWorld.y * 0.7, 3.1)) * 0.7 + vnoise(vWorld.xz * 3.7 - vWorld.y * 2.1) * 0.3;
  float m = uMold * smoothstep(0.42, 0.68, mn + (1.0 - smoothstep(0.0, 1.6, hgt)) * 0.35 - smoothstep(2.0, 3.5, hgt) * 0.25);
  if (m > 0.001) {
    vec2 muv = vUv * uTexScale.y;
    vec4 b = texture(uAlbB, muv);
    vec3 tm = texture(uNorB, muv).xyz * 2.0 - 1.0;
    float ml = dot(b.rgb, vec3(0.30, 0.59, 0.11));
    vec3 mc = vec3(0.30, 0.42, 0.20) * ml * 0.8 + vec3(0.003, 0.005, 0.002);
    a = vec4(mix(a.rgb, mc, m * 0.85), mix(a.a, b.a, m));
    tn = mix(tn, tm, m * 0.6);
  }
  // water streaks running down from the roofline and dirt in the splash zone
  float along = vWorld.x + vWorld.z;
  float streak = vnoise(vec2(along * 2.3, vWorld.y * 0.16 + 1.7)) * 0.65 + vnoise(vec2(along * 8.0, vWorld.y * 0.35)) * 0.35;
  float stain = smoothstep(0.50, 0.82, streak) * smoothstep(0.6, 2.6, hgt);
  float grime = mix(0.55, 1.0, smoothstep(0.0, 0.9, hgt));
  a.rgb *= (1.0 - 0.5 * stain) * grime;
  vec2 dq = vWorld.xz - uBldO;
  vec2 bl = vec2(dot(dq, uBldEx), dot(dq, uBldEz));   // building frame, metres
  if (uKind > 5.5) {
    // cobweb: 5 radial spokes over the quarter disc and sagging, broken rings between them; everything else is cut out
    float wrad = length(vUv);
    float wt = atan(vUv.y, vUv.x) / 0.31416;
    float spoke = abs(wt - floor(wt + 0.5)) * wrad * 0.31416;
    float wr = wrad * 7.0 * (1.0 + 0.10 * sin(wt * 3.14159));
    float ring = min(fract(wr), 1.0 - fract(wr)) / 7.0;
    bool strand = spoke < 0.005 || (ring < 0.004 && vnoise(vUv * 9.0) > 0.3);
    if (wrad > 1.0 || !strand) discard;
  }
  if (uKind < 1.5 || (uKind > 3.5 && uKind < 4.5)) {
    // cracks in plaster, concrete and the floor
    float crk = crackLine(vUv);
    a.rgb *= 1.0 - 0.78 * crk;
    tn = vec3(tn.xy * (1.0 + 1.4 * crk), tn.z * (1.0 - 0.5 * crk));
  }
  if (uKind < 1.5) {
    // rust running down the walls from the pipes and the roofline
    float rs = smoothstep(0.78, 0.92, vnoise(vec2(along * 3.1 + 11.0, vWorld.y * 0.12))) * smoothstep(0.5, 2.4, hgt);
    a.rgb = mix(a.rgb, vec3(0.17, 0.07, 0.028) * (0.6 + 0.8 * vnoise(vUv * 30.0)), rs * 0.6);
    float damp = uWet * (1.0 - smoothstep(0.0, 0.9, hgt));   // rising damp at the base of the walls
    a.rgb *= 1.0 - 0.3 * damp;
    a.a *= 1.0 - 0.3 * damp;
  }
  if (uKind > 2.5 && uKind < 3.5) {
    // rusty metal: blotchy orange-brown oxide over the bare steel
    float rn = vnoise(vUv * 3.0) * 0.6 + vnoise(vUv * 11.0) * 0.4;
    float rust = smoothstep(0.42, 0.7, rn);
    a.rgb = mix(a.rgb, vec3(0.21, 0.08, 0.026) * (0.6 + 0.8 * vnoise(vUv * 40.0)), rust * 0.55);
    a.a = mix(a.a, 0.85, rust);
    metal = clamp(0.9 * (1.0 - rust) + 0.05, 0.0, 1.0);   // bare steel is a mirror-ish metal, rust is a dull dielectric
  }
  if (uKind > 1.5 && uKind < 2.5) {
    // scratches in the wood: long thin pale lines
    vec2 sp = vec2(vUv.x * 47.0 + vUv.y * 3.0, vUv.y * 1.7 - vUv.x * 2.1);
    float sc = smoothstep(0.90, 0.99, vnoise(sp)) * smoothstep(0.35, 0.65, vnoise(vUv * 2.0 + 4.0));
    a.rgb += sc * 0.07;
    tn.xy += (vec2(vnoise(sp + 3.0), vnoise(sp + 7.0)) - 0.5) * sc * 0.8;
    a.a = max(a.a, 0.82);   // wood stays matte
  }
  if (uKind > 3.5 && uKind < 4.5) {
    // dust on the floor: thicker in the corners and patchy, wiped clean by a trail of footprints from the door
    float dn = vnoise(vUv * 1.3) * 0.6 + vnoise(vUv * 6.0) * 0.4;
    float dust = smoothstep(0.25, 0.75, dn) * 0.55;
    float eg = min(5.0 - abs(bl.x), 3.5 - abs(bl.y));
    dust = clamp(dust + (1.0 - smoothstep(0.0, 0.6, eg)) * 0.35, 0.0, 1.0);
    float fp = 0.0;
    float zz = bl.y + 3.2;
    if (zz > 0.0 && zz < 4.4 && abs(bl.x) < 0.6) {
      float fid = floor(zz / 0.62);
      float fcz = (fid + 0.5) * 0.62;
      float fsd = (mod(fid, 2.0) < 0.5) ? -1.0 : 1.0;
      vec2 fq = vec2((bl.x - fsd * 0.11 - (vnoise(vec2(fid, 1.0)) - 0.5) * 0.12) / (0.062 + 0.012 * smoothstep(-0.1, 0.1, zz - fcz)), (zz - fcz) / 0.15);
      fp = 1.0 - smoothstep(0.55, 1.0, dot(fq, fq));
    }
    dust *= 1.0 - fp;
    a.rgb = mix(a.rgb, vec3(0.20, 0.19, 0.17), dust * 0.6);
    a.rgb *= 1.0 - 0.35 * fp;
    a.a = mix(a.a, 0.97, dust);
    tn.xy *= 1.0 - 0.45 * dust;
    // rain blown in through the collapse and the back window: damp floor everywhere, puddles near the openings
    float rz = clamp(smoothstep(5.5, 1.2, distance(bl, vec2(-3.3, 2.4))) + smoothstep(2.6, 0.5, distance(bl, vec2(1.6, 3.0))), 0.0, 1.0);
    float pn = vnoise(bl * 0.9 + 3.0) * 0.65 + vnoise(bl * 3.1) * 0.35;
    float pd = smoothstep(0.48, 0.56, pn) * rz * uWet;
    float wt = max(pd, 0.3 * uWet * (1.0 - dust * 0.5));
    a.rgb *= 1.0 - 0.4 * wt;
    a.a = mix(a.a * (1.0 - 0.45 * wt), 0.04, pd);
    tn = mix(tn, vec3(0.0, 0.0, 1.0), pd);
    puddle = pd;
  }
  tn.xy *= 1.5;   // stronger relief so cracks and flaking read in the grazing flashlight
  albedo = a.rgb;
  rough = a.a;
  if (uKind > 4.5 && uKind < 5.5) {
    // broken glass: near-black, very smooth, every shard tilted a little differently so they glint one by one
    albedo = vec3(0.03, 0.045, 0.04);
    rough = 0.04;
    f0 = 0.09;
    tn = vec3(0.0, 0.0, 1.0);
  }
  if (uKind > 5.5) {
    albedo = vec3(0.45, 0.44, 0.42);
    rough = 0.7;
    tn = vec3(0.0, 0.0, 1.0);
  }
  N = perturb(Ng, vWorld, uv, tn);
  if (uKind > 4.5 && uKind < 5.5) {
    vec2 gc = floor(vWorld.xz * 45.0 + vWorld.y * 20.0);
    N = normalize(N + (vec3(hash21(gc), hash21(gc + 7.3), hash21(gc + 13.1)) - 0.5) * 0.35);
  }
#elif defined(MODE_BARK)
  vec4 a = texture(uAlbA, vUv);
  vec3 tn = texture(uNorA, vUv).xyz * 2.0 - 1.0;
  albedo = a.rgb;
  rough = a.a;
  N = perturb(Ng, vWorld, vUv, tn);
#else
  vec4 lf = texture(uAlbA, vUv);
  if (lf.a < 0.5) discard;
  float v = 0.55 + 0.9 * hash21(vec2(vSeed * 91.7, floor(vWorld.y * 0.7)));
  albedo = lf.rgb * v;
  rough = 0.55;
  N = Ng;
#endif
  vec3 V = normalize(uCam - vWorld);
#if defined(MODE_BUILDING)
  if (uKind > 5.5 && dot(N, V) < 0.0) N = -N;   // webs are lit from both sides
#endif
  vec3 Ld = vWorld - uLightPos;
  float r = length(Ld);
  vec3 Ldir = Ld / r;
  vec3 L = -Ldir;
  float cosA = dot(Ldir, uLightDir);
  float cone = beamProfile(cosA);
  vec3 col = albedo * uAmbient * (0.6 + 0.4 * N.y) * vec3(0.55, 0.72, 1.0);
#if defined(MODE_BUILDING)
  {
    // cold moonlight falling through the broken windows: soft blue patches, no black void away from the beam
    vec3 p3 = vec3(bl.x, hgt, bl.y);
    vec3 n3 = vec3(dot(N.xz, uBldEx), N.y, dot(N.xz, uBldEz));
    float moon = 0.0;
    for (int i = 0; i < 7; i++) {
      vec3 v = WIN[i] - p3;
      float d2 = max(dot(v, v), 0.04);
      moon += max(dot(n3, v * inversesqrt(d2)), 0.0) * WINK[i] / (1.0 + d2 * 0.35);
    }
    col += albedo * moon * uMoon * vec3(0.55, 0.72, 1.0);
  }
#endif
  if (cone > 0.0 && uLightCol.r > 0.0) {
    float sh = shadowAt(vWorld, Ng);
#if defined(MODE_FOLIAGE)
    float NdL = clamp((dot(N, L) + 0.4) / 1.4, 0.0, 1.0);
#else
    float NdL = max(dot(N, L), 0.0);
#endif
    vec3 H = normalize(L + V);
    float NdV = max(dot(N, V), 1e-3);
    float NdH = max(dot(N, H), 0.0);
    float VdH = max(dot(V, H), 0.0);
    float al = max(rough * rough, 0.03);
    vec3 F0 = mix(vec3(f0), albedo, metal);
    vec3 F = F0 + (vec3(1.0) - F0) * pow(1.0 - VdH, 5.0);
    vec3 spec = D_GGX(NdH, al) * V_Smith(NdV, NdL, al) * F;
    vec3 diff = albedo / PI * (vec3(1.0) - F) * (1.0 - metal);
    vec3 rad = uLightCol * cone * sh / (r * r + 0.2);
    col += (diff + spec) * rad * NdL;
  }
#if defined(MODE_BUILDING)
  if (uFlashCol.r > 0.0) {
    // the muzzle flash lights the room for a moment; its shadow map was rendered once at the shot (flashVis)
    vec3 Fd = uFlashPos - vWorld;
    float fr = max(length(Fd), 1e-3);
    vec3 FL = Fd / fr;
    float FN = max(dot(N, FL), 0.0);
    vec3 FH = normalize(FL + V);
    float fal = max(rough * rough, 0.03);
    vec3 fF0 = mix(vec3(f0), albedo, metal);
    vec3 fspec = D_GGX(max(dot(N, FH), 0.0), fal) * V_Smith(max(dot(N, V), 1e-3), FN, fal) * (fF0 + (vec3(1.0) - fF0) * pow(1.0 - max(dot(V, FH), 0.0), 5.0));
    col += (albedo / PI * (1.0 - metal) + fspec) * uFlashCol * (FN / (fr * fr + 0.4)) * flashVis(vWorld, N);
  }
#endif
  // faint sky mirrored in puddles and metal, strongest at grazing angles
  float nvE = max(dot(N, V), 0.0);
  float frE = 0.02 + 0.98 * pow(1.0 - nvE, 5.0);
  col += (puddle + 0.4 * metal) * frE * vec3(0.55, 0.72, 1.0) * uMoon * 0.6;
  col += metal * albedo * uMoon * 0.5 * vec3(0.55, 0.72, 1.0);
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

    val VS_DUST = """
#version 300 es
precision highp float;
precision highp sampler2DShadow;
layout(location=0) in vec4 aSeed;
uniform mat4 uVP;
uniform mat4 uLightVP;
uniform vec3 uCam;
uniform vec3 uLightPos;
uniform vec3 uLightDir;
uniform float uCosOuter;
uniform float uCosInner;
uniform float uTime;
uniform float uPx;
uniform sampler2DShadow uShadow;
out float vI;
void main(){
  vec3 p = (aSeed.xyz - 0.5) * 18.0;
  p += vec3(0.4 * sin(uTime * 0.21 + aSeed.w * 37.0) + uTime * 0.05,
            0.3 * sin(uTime * 0.17 + aSeed.x * 53.0) - uTime * 0.02,
            0.4 * cos(uTime * 0.19 + aSeed.z * 41.0));
  p += 18.0 * floor((uCam - p) / 18.0 + 0.5);
  vec3 Ld = p - uLightPos;
  float r = length(Ld);
  float cosA = dot(Ld / r, uLightDir);
  float cone = smoothstep(uCosOuter, uCosInner, cosA);
  vec4 lp = uLightVP * vec4(p, 1.0);
  vec3 pc = lp.xyz / lp.w * 0.5 + 0.5;
  float sh = texture(uShadow, vec3(pc.xy, pc.z - 0.002));
  float tw = 0.5 + 0.5 * sin(uTime * (1.5 + aSeed.w * 3.0) + aSeed.y * 80.0);
  vI = cone * sh * (0.35 + 0.65 * tw) / (r * r + 1.0) * 0.3;
  vec4 cp = uVP * vec4(p, 1.0);
  gl_Position = cp;
  gl_PointSize = clamp(uPx / max(cp.w, 0.1), 2.0, 5.0);
  if (r > 30.0 || cone <= 0.0) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
}
"""

    val FS_DUST = FS_HEAD + """
in float vI;
uniform vec3 uLightCol;
uniform float uHdr;
out vec4 o;
void main(){
  float f = smoothstep(0.5, 0.0, length(gl_PointCoord - 0.5));
  f *= f;
  o = vec4(uLightCol * vI * f * uHdr, 1.0);
}
"""

    /** Raymarched in-scattering of the flashlight cone through fog, with shadowing. Rendered at 1/3 res. */
    val FS_VOL = FS_HEAD + """
in vec2 vUv;
out vec4 o;
uniform sampler2D uDepth;
uniform sampler2DShadow uShadow;
uniform mat4 uInvVP;
uniform mat4 uLightVP;
uniform vec3 uCam;
uniform vec3 uLightPos;
uniform vec3 uLightDir;
uniform vec3 uLightCol;
uniform float uCosOuter;
uniform float uCosInner;
uniform float uTime;
uniform float uFog;
uniform float uHdr;
uniform float uFrame;
uniform float uScat;

// Real flashlight profile: flat-topped hotspot falling to a dim edge, then a sharp rim at the outer angle (11 deg).
float beamProfile(float cosA){
  float a = acos(clamp(cosA, -1.0, 1.0));
  float ao = acos(uCosOuter);
  float ah = acos(uCosInner);
  float rim = 1.0 - smoothstep(ao - 0.012, ao, a);
  float hot = exp(-pow(a / ah, 2.4));
  return rim * (0.12 + 0.88 * hot);
}

float hash13(vec3 p){ p = fract(p * 0.1031); p += dot(p, p.zyx + 31.32); return fract((p.x + p.y) * p.z); }
float vn3(vec3 p){
  vec3 i = floor(p); vec3 f = fract(p); f = f * f * (3.0 - 2.0 * f);
  float a = mix(mix(hash13(i), hash13(i + vec3(1.0, 0.0, 0.0)), f.x), mix(hash13(i + vec3(0.0, 1.0, 0.0)), hash13(i + vec3(1.0, 1.0, 0.0)), f.x), f.y);
  float b = mix(mix(hash13(i + vec3(0.0, 0.0, 1.0)), hash13(i + vec3(1.0, 0.0, 1.0)), f.x), mix(hash13(i + vec3(0.0, 1.0, 1.0)), hash13(i + vec3(1.0, 1.0, 1.0)), f.x), f.y);
  return mix(a, b, f.z);
}
float ign(vec2 p){ return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715)))); }

void main(){
  if (uLightCol.r <= 0.0001) { o = vec4(0.0); return; }
  float depth = texture(uDepth, vUv).r;
  vec4 w = uInvVP * vec4(vUv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
  vec3 P = w.xyz / w.w;
  vec3 rd = P - uCam;
  float dist = length(rd);
  rd /= dist;
  if (depth >= 0.99999) dist = 60.0;
  dist = min(dist, 44.0);
  const int STEPS = 36;
  // static dither (no per-frame change): a still beam, smoothed by the blur in FS_POST
  float jit = 0.25 + 0.5 * ign(gl_FragCoord.xy);
  float dt = dist / float(STEPS);
  vec3 acc = vec3(0.0);
  float T = 1.0;
  for (int i = 0; i < STEPS; i++) {
    float t = (float(i) + jit) * dt;
    vec3 p = uCam + rd * t;
    float dens = uFog;  // uniform: no blotches inside the beam
    vec3 Ld = p - uLightPos;
    float r = length(Ld);
    vec3 Lw = Ld / r;
    float cone = beamProfile(dot(Lw, uLightDir));
    if (cone > 0.0) {
      vec4 lp = uLightVP * vec4(p, 1.0);
      vec3 pc = lp.xyz / lp.w * 0.5 + 0.5;
      float ts = 1.0 / 1024.0;
      float sh = 0.25 * (texture(uShadow, vec3(pc.xy + vec2(ts, ts), pc.z - 0.001)) + texture(uShadow, vec3(pc.xy + vec2(-ts, ts), pc.z - 0.001))
                       + texture(uShadow, vec3(pc.xy + vec2(ts, -ts), pc.z - 0.001)) + texture(uShadow, vec3(pc.xy - vec2(ts, ts), pc.z - 0.001)));
      float cosT = dot(Lw, -rd);
      float g = 0.45;
      float ph = (1.0 - g * g) / (12.566 * pow(1.0 + g * g - 2.0 * g * cosT, 1.5));
      acc += T * dens * uLightCol * (cone * sh / (r * r + 2.5)) * ph * dt * uScat;
    }
    T *= exp(-dens * dt);
  }
  o = vec4(acc * uHdr, 1.0);
}
"""

    /** Camera model: soft lens, chromatic aberration, tonemap, grade, grain, vignette, glitch, OSD overlay. */
    val FS_POST = FS_HEAD + """
in vec2 vUv;
out vec4 o;
uniform sampler2D uScene;
uniform sampler2D uDepth;
uniform sampler2D uVol;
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
uniform float uFlash;   // gunshot flash, 0..1
uniform float uBlur;    // gunshot / stun defocus, 0..1

float hash12(vec2 p){ vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }

void main(){
  vec2 uv = vUv;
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
  float ca = 0.0007 + 0.0075 * r2 + uGlitch * 0.006;
  vec2 px = 1.15 / uRes;
  vec3 s0 = texture(uScene, uv).rgb;
  vec3 sb = texture(uScene, uv + vec2(px.x, 0.0)).rgb + texture(uScene, uv - vec2(px.x, 0.0)).rgb
          + texture(uScene, uv + vec2(0.0, px.y)).rgb + texture(uScene, uv - vec2(0.0, px.y)).rgb;
  vec3 soft = s0 * 0.4 + sb * 0.15;
  float sr = texture(uScene, uv + dir * ca).r;
  float sbl = texture(uScene, uv - dir * ca).b;
  vec3 sc = vec3(mix(soft.r, sr, 0.6), soft.g, mix(soft.b, sbl, 0.6)) * uInvHdr;

  float d = texture(uDepth, uv).r;
  vec4 w = uInvVP * vec4(uv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
  float dist = length(w.xyz / w.w - uCam);
  if (d >= 0.99999) dist = 80.0;
  // depth of field: the flashlight spot (screen centre) is the focus, things much closer than it go soft
  float dc = texture(uDepth, vec2(0.5)).r;
  vec4 wc = uInvVP * vec4(0.0, 0.0, dc * 2.0 - 1.0, 1.0);
  float focus = (dc >= 0.99999) ? 20.0 : clamp(length(wc.xyz / wc.w - uCam), 1.5, 25.0);
  float nearK = clamp((focus * 0.6 - dist) / (focus * 0.6), 0.0, 1.0);
  float coc = nearK * nearK;
  if (coc > 0.02) {
    vec3 dacc = sc;
    for (int i = 0; i < 8; i++) {
      float an = float(i) * 0.7853982;
      vec2 off = vec2(cos(an) / uAspect, sin(an)) * coc * 0.012;
      dacc += texture(uScene, uv + off).rgb * uInvHdr;
    }
    sc = dacc / 9.0;
  }
  if (uBlur > 0.01) {
    // concussion: the whole picture goes soft (disc blur), not only what is close
    vec3 bacc = sc;
    for (int i = 0; i < 12; i++) {
      float fi = float(i);
      float an = fi * 2.39996323;
      float rr = sqrt((fi + 0.5) / 12.0);
      vec2 off = vec2(cos(an) / uAspect, sin(an)) * rr * uBlur * 0.035;
      bacc += texture(uScene, uv + off).rgb * uInvHdr;
    }
    sc = mix(sc, bacc / 13.0, clamp(uBlur * 1.4, 0.0, 1.0));
  }
  float T = exp(-uFog * dist);
  vec2 vt = 1.5 / vec2(textureSize(uVol, 0));
  vec3 vol = (texture(uVol, uv).rgb * 0.4 + (texture(uVol, uv + vec2(vt.x, 0.0)).rgb + texture(uVol, uv - vec2(vt.x, 0.0)).rgb
             + texture(uVol, uv + vec2(0.0, vt.y)).rgb + texture(uVol, uv - vec2(0.0, vt.y)).rgb) * 0.15) * uInvHdr;
  vec3 col = sc * T + vol;

  col += vec3(1.0, 0.9, 0.7) * uFlash * 0.18;
  col *= uExposure * (1.0 + uFlash * 0.5);
  col = (col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14);
  float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
  col = mix(vec3(luma), col, 0.78);
  col *= mix(vec3(0.92, 1.0, 1.08), vec3(1.06, 1.0, 0.92), smoothstep(0.0, 0.5, luma));
  col = pow(max(col, vec3(0.0)), vec3(1.0 / 2.2));

  float fr = floor(uTime * 24.0);
  vec2 gp = floor(gl_FragCoord.xy * 0.7);
  float n1 = hash12(gp + fr * 17.13);
  float n2 = hash12(gp * 1.31 + fr * 5.7 + 3.1);
  float gn = n1 + n2 - 1.0;
  // camera noise lives in the shadows only; lit areas stay clean (issue #8)
  float dark = 1.0 - smoothstep(0.03, 0.22, luma);
  col += gn * 0.11 * dark;
  col += (vec3(hash12(gp + fr * 3.3), hash12(gp + fr * 7.7), hash12(gp + fr * 9.1)) - 0.5) * 0.02 * dark;
  col += gn * 0.014;   // fine film grain over lit areas too, barely visible
  vec2 blk = floor(gl_FragCoord.xy / 16.0);
  col += (hash12(blk + floor(uTime * 8.0)) - 0.5) * 0.012 * dark;

  col *= 1.0 - smoothstep(0.25, 1.15, sqrt(r2) * 1.35) * 0.85;

  if (uGlitch > 0.0) {
    col = mix(col, col.brg, 0.35 * uGlitch * gb);
    if (hash12(vec2(floor(uv.y * 240.0), floor(uTime * 30.0))) > 0.985) col += 0.15 * uGlitch;
  }

  vec4 ov = texture(uOverlay, vec2(vUv.x + 0.0006 * sin(uTime * 40.0), 1.0 - vUv.y));
  float ba = (ov.r > ov.g * 2.5 + 0.05) ? uBlink : 1.0;
  col = col * (1.0 - ov.a * ba) + ov.rgb * ba * (0.82 + 0.12 * gn);

  o = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""

    // ------------------------------------------------------------------------------------------------------------
    // Gunshot effects (plaster chips, dust clouds, motes, muzzle flash, blood decals). One vertex / fragment pair,
    // the mode is picked with #define: MODE_SHARD, MODE_CLOUD, MODE_MOTE, MODE_FLASH, MODE_DECAL.
    // ------------------------------------------------------------------------------------------------------------

    val VS_FX = """
#version 300 es
precision highp float;
layout(location=0) in vec2 aQ;      // quad corner, -0.5..0.5 (triangle strip)
layout(location=1) in vec4 aA;      // pos.xyz, size
layout(location=2) in vec4 aB;      // shard: quaternion | cloud, mote, flash: angle, alpha, cell, seed
layout(location=3) in vec4 aC;      // shard: cell, seed
uniform mat4 uVP;
uniform vec3 uCam;
uniform vec3 uCamRight;
uniform vec3 uCamUp;
uniform vec3 uDC;                   // decal centre
uniform vec3 uDR;                   // decal right axis (unit)
uniform vec3 uDU;                   // decal up axis (unit)
uniform vec3 uDN;                   // decal normal (unit, towards the room)
uniform vec2 uDS;                   // decal size in metres
out vec3 vWorld;
out vec2 vUv;
out vec3 vN;
out vec3 vT;
out vec3 vB;
out vec4 vP;
vec3 qrot(vec4 q, vec3 v){ return v + 2.0 * cross(q.xyz, cross(q.xyz, v) + q.w * v); }
void main(){
  vec2 q = aQ;
  vUv = vec2(q.x + 0.5, 0.5 - q.y);   // the top row of the image is v = 0
  vec3 p;
#if defined(MODE_SHARD)
  vec3 ex = qrot(aB, vec3(1.0, 0.0, 0.0));
  vec3 ey = qrot(aB, vec3(0.0, 1.0, 0.0));
  vec3 ez = qrot(aB, vec3(0.0, 0.0, 1.0));
  p = aA.xyz + (ex * q.x + ey * q.y) * aA.w;
  vN = ez; vT = ex; vB = ey;
  vP = vec4(aC.x, aC.y, 0.0, 0.0);
#elif defined(MODE_DECAL)
  p = uDC + uDR * (q.x * uDS.x) + uDU * (q.y * uDS.y);
  vN = uDN; vT = uDR; vB = uDU;
  vP = vec4(0.0);
#else
  float c = cos(aB.x);
  float s = sin(aB.x);
  vec2 r = vec2(c * q.x - s * q.y, s * q.x + c * q.y);
  p = aA.xyz + (uCamRight * r.x + uCamUp * r.y) * aA.w;
  vP = aB;
  vN = normalize(uCam - aA.xyz);
  vT = uCamRight; vB = uCamUp;
#endif
  vWorld = p;
  gl_Position = uVP * vec4(p, 1.0);
}
"""

    val FS_FX = FS_HEAD + """
in vec3 vWorld;
in vec2 vUv;
in vec3 vN;
in vec3 vT;
in vec3 vB;
in vec4 vP;
layout(location=0) out vec4 outColor;
uniform sampler2D uTex;
uniform sampler2D uNor;
uniform vec3 uCam;
uniform vec3 uLightPos;
uniform vec3 uLightDir;
uniform vec3 uLightCol;
uniform float uCosOuter;
uniform float uCosInner;
uniform float uHdr;
uniform float uMoon;
uniform vec3 uFlashPos;
uniform vec3 uFlashCol;
uniform float uGrid;                // atlas cells per row (shards, clouds)
uniform float uTime;
uniform float uAge;                 // seconds since the shot
uniform float uGrow;                // decals: 0..1 pop-in
uniform float uRough;
uniform float uSpec;
uniform float uTint;                // decals: darkening / drying of the blood
uniform vec2 uTexel;                // decals: texel size for the bump gradient
uniform float uDrip;                // 1 = procedural run of blood (no texture)
uniform float uDripLen;
uniform float uDripW;
uniform float uDripDelay;
uniform float uDripSeed;
const float PI = 3.14159265;
uniform sampler2DShadow uFlashSh;   // depth map of the muzzle flash light, rendered once when the shot is fired
uniform mat4 uFlashVP;
// 0 = the muzzle flash cannot see this point (wall in between, or outside the map), 1 = it can
float flashVis(vec3 wp, vec3 N){
  vec4 lp = uFlashVP * vec4(wp + N * 0.04, 1.0);
  if (lp.w <= 0.0) return 0.0;
  vec3 pc = lp.xyz / lp.w * 0.5 + 0.5;
  if (pc.x < 0.0 || pc.x > 1.0 || pc.y < 0.0 || pc.y > 1.0 || pc.z > 1.0) return 0.0;
  float t = 1.0 / 512.0;
  float ref = pc.z - 0.0008;
  return 0.25 * (texture(uFlashSh, vec3(pc.xy + vec2(t, t), ref)) + texture(uFlashSh, vec3(pc.xy + vec2(-t, t), ref))
               + texture(uFlashSh, vec3(pc.xy + vec2(t, -t), ref)) + texture(uFlashSh, vec3(pc.xy - vec2(t, t), ref)));
}

float hash21(vec2 p){ p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float vnoise(vec2 p){
  vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash21(i), hash21(i + vec2(1.0, 0.0)), f.x),
             mix(hash21(i + vec2(0.0, 1.0)), hash21(i + vec2(1.0, 1.0)), f.x), f.y);
}
float beamProfile(float cosA){
  float a = acos(clamp(cosA, -1.0, 1.0));
  float ao = acos(uCosOuter);
  float ah = acos(uCosInner);
  float rim = 1.0 - smoothstep(ao - 0.012, ao, a);
  float hot = exp(-pow(a / ah, 2.4));
  return rim * (0.12 + 0.88 * hot);
}
float D_GGX(float NdH, float a){ float a2 = a * a; float d = NdH * NdH * (a2 - 1.0) + 1.0; return a2 / (PI * d * d + 1e-6); }

// flashlight + muzzle flash + faint moonlight on a surface point
vec3 shade(vec3 albedo, vec3 N, vec3 wp, float rough, float specK){
  vec3 V = normalize(uCam - wp);
  vec3 col = albedo * uMoon * 0.45 * (0.6 + 0.4 * N.y) * vec3(0.55, 0.72, 1.0);
  float al = max(rough * rough, 0.03);
  vec3 Ld = wp - uLightPos;
  float r = length(Ld);
  vec3 L = -Ld / r;
  float cone = beamProfile(dot(Ld / r, uLightDir));
  if (cone > 0.0 && uLightCol.r > 0.0) {
    float NdL = max(dot(N, L), 0.0);
    vec3 H = normalize(L + V);
    float spec = D_GGX(max(dot(N, H), 0.0), al) * 0.25 / max(max(dot(N, V), 0.05) * NdL + 0.02, 0.05) * 0.04 * specK;
    col += (albedo / PI + vec3(spec)) * uLightCol * cone * NdL / (r * r + 0.2);
  }
  vec3 Fd = uFlashPos - wp;
  float fr = length(Fd);
  vec3 FL = Fd / fr;
  float FN = max(dot(N, FL), 0.0);
  vec3 FH = normalize(FL + V);
  float fspec = D_GGX(max(dot(N, FH), 0.0), al) * 0.25 / max(max(dot(N, V), 0.05) * FN + 0.02, 0.05) * 0.04 * specK;
  if (uFlashCol.r > 0.0) col += (albedo / PI + vec3(fspec)) * uFlashCol * (FN / (fr * fr + 0.4)) * flashVis(wp, N);
  return col;
}

// light that dust hanging in the air scatters towards the camera (no surface normal)
vec3 scatter(vec3 albedo, vec3 wp){
  vec3 col = albedo * uMoon * 0.5 * vec3(0.55, 0.72, 1.0);
  vec3 Ld = wp - uLightPos;
  float r = length(Ld);
  float cone = beamProfile(dot(Ld / r, uLightDir));
  col += albedo * uLightCol * cone * 0.55 / (r * r + 0.8);
  vec3 Fd = uFlashPos - wp;
  float fr = length(Fd);
  if (uFlashCol.r > 0.0) col += albedo * uFlashCol * (0.5 / (fr * fr + 0.8)) * flashVis(wp, vec3(0.0));
  return col;
}

vec2 cellUv(float cell, float n, vec2 uv){
  vec2 c = vec2(mod(cell, n), floor(cell / n));
  return (c + uv * 0.94 + 0.03) / n;
}

void main(){
#if defined(MODE_SHARD)
  vec2 uv = cellUv(vP.x, uGrid, vUv);
  vec4 t = texture(uTex, uv);
  if (t.a < 0.4) discard;
  vec3 tn = texture(uNor, uv).xyz * 2.0 - 1.0;
  vec3 N = normalize(mat3(vT, vB, vN) * tn);
  if (dot(vN, normalize(uCam - vWorld)) < 0.0) N = -N;
  float v = 0.8 + 0.4 * hash21(vec2(vP.y * 91.7, vP.x));
  vec3 col = shade(t.rgb * v, N, vWorld, 0.85, 0.0);
  outColor = vec4(col * uHdr, 1.0);
#elif defined(MODE_CLOUD)
  vec4 t = texture(uTex, cellUv(vP.z, uGrid, vUv));
  float near = smoothstep(0.25, 1.1, length(uCam - vWorld));
  float a = t.a * vP.y * near;
  if (a < 0.002) discard;
  outColor = vec4(scatter(t.rgb, vWorld) * uHdr, a);
#elif defined(MODE_MOTE)
  float d = length(vUv - 0.5) * 2.0;
  float f = exp(-d * d * 4.0) * step(d, 1.0);
  float near = smoothstep(0.2, 0.9, length(uCam - vWorld));
  float tw = 0.6 + 0.4 * sin(uTime * (2.0 + vP.w * 9.0) + vP.w * 80.0);
  vec3 col = scatter(vec3(0.85, 0.8, 0.7), vWorld) * f * vP.y * tw * near * 0.8;
  outColor = vec4(col * uHdr, 1.0);
#elif defined(MODE_FLASH)
  vec2 uv = vec2((vP.z + vUv.x * 0.96 + 0.02) / 4.0, vUv.y);
  vec4 t = texture(uTex, uv);
  float near = smoothstep(0.3, 1.0, length(uCam - vWorld));
  vec3 col = t.rgb * t.a * vec3(1.0, 0.86, 0.6) * vP.y * 5.0 * near;
  outColor = vec4(col * uHdr, 1.0);
#else
  // decals on the wall: bullet hole, blood, runs
  float grow = clamp(uGrow, 0.0, 1.0);
  vec3 alb;
  float a;
  vec3 N = normalize(vN);
  float rough = uRough;
  if (uDrip > 0.5) {
    float yv = vUv.y * uDripLen;
    float x = (vUv.x - 0.5) * uDripW + (vnoise(vec2(yv * 14.0, uDripSeed * 7.3)) - 0.5) * uDripW * 0.5;
    float t = max(uAge - uDripDelay, 0.0);
    float cur = uDripLen * (1.0 - exp(-t * 0.28));
    float head = yv - cur;
    float hw = uDripW * 0.5;
    float line = smoothstep(hw, hw * 0.45, abs(x)) * (1.0 - smoothstep(0.0, 0.01, head)) * smoothstep(0.0, 0.02, yv);
    float bulb = smoothstep(hw * 1.7, hw * 0.6, length(vec2(x, head + hw))) * step(0.001, cur);
    a = clamp(line + bulb, 0.0, 1.0) * grow;
    alb = vec3(0.20, 0.008, 0.006);
    N = normalize(N + vT * (x / hw) * 0.25 * a);
    rough = 0.12;
  } else {
    vec2 uv = vUv;
    vec4 t = texture(uTex, uv);
    float ax = texture(uTex, uv + vec2(uTexel.x * 2.0, 0.0)).a - texture(uTex, uv - vec2(uTexel.x * 2.0, 0.0)).a;
    float ay = texture(uTex, uv + vec2(0.0, uTexel.y * 2.0)).a - texture(uTex, uv - vec2(0.0, uTexel.y * 2.0)).a;
    N = normalize(N - vT * ax * 1.2 + vB * ay * 1.2);
    alb = t.rgb * uTint;
    a = t.a * grow;
  }
  if (a < 0.01) discard;
  vec3 col = shade(alb, N, vWorld, rough, uSpec);
  outColor = vec4(col * uHdr, a);
#endif
}
"""
}
