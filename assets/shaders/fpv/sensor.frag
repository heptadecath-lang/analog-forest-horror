#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform sampler2D uTex;      // composite, linear radiance * uHdr
uniform sampler2D uHalo;     // blurred bright / 16
uniform sampler2D uColumn;   // vertical smear energy
uniform sampler2D uAe;
uniform float uInvHdr;
uniform vec2 uTexel;         // one output (analog) pixel in uv
uniform float uTime;
uniform float uGlare;        // 0..1 from view/sun angle
uniform vec2 uSunUv;         // sun in output uv
uniform float uSunOn;        // 1 on screen, fades to 0 outside
uniform vec2 uMotion;        // camera motion blur, uv
uniform float uJello;        // 0..1 motor vibration
uniform float uThrottle;
uniform float uBlast;        // explosion exposure hit 0..1
uniform float uPropSeed;
//#lens
float h21(vec2 p) { vec3 q = fract(vec3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
float vn(vec2 p) {
  vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(h21(i), h21(i + vec2(1, 0)), f.x), mix(h21(i + vec2(0, 1)), h21(i + vec2(1, 1)), f.x), f.y);
}
vec3 tap(vec2 uv) { return texture(uTex, uv).rgb * uInvHdr; }

// one two-blade prop seen edge-on; hub just outside the frame
float blade(vec2 q, vec2 hub, float dir, float ang, float len, float thick) {
  vec2 d = (q - hub) * vec2(uAspect, 1.0);
  d.x *= dir;
  float c = cos(ang), s = sin(ang);
  vec2 l = vec2(c * d.x + s * d.y, -s * d.x + c * d.y);
  float t = l.x / len;
  if (t < 0.0 || t > 1.0) return 0.0;
  float w = thick * (0.35 + 0.65 * sin(3.14159 * min(t * 0.9 + 0.06, 1.0)));
  return 1.0 - smoothstep(w * 0.55, w * 1.35, abs(l.y - 0.012 * sin(t * 2.6)));
}

void main() {
  vec2 q = vUv;
  // rolling-shutter jello from motor vibration
  vec2 j = vec2(sin(q.y * 37.0 + uTime * 173.0), 0.6 * sin(q.y * 23.0 + uTime * 131.0)) * 0.0022 * uJello;
  vec2 uv = lensMap(q + j);
  vec2 p = (q - 0.5) * vec2(uAspect, 1.0);
  float r = length(p) / length(vec2(uAspect, 1.0) * 0.5);

  // optics: soft towards the rim, slight chromatic fringe, motion smear
  vec2 rad = uTexel * mix(0.55, 3.4, smoothstep(0.3, 1.0, r));
  vec3 col = tap(uv) * 0.28;
  col += (tap(uv + rad * vec2(1.0, 0.6)) + tap(uv + rad * vec2(-0.6, 1.0))
        + tap(uv + rad * vec2(-1.0, -0.6)) + tap(uv + rad * vec2(0.6, -1.0))) * 0.12;
  col += (tap(uv + uMotion) + tap(uv - uMotion)) * 0.12;
  vec2 ca = (uv - 0.5) * 0.006 * r * r;
  col.r = mix(col.r, tap(uv + ca).r, 0.5);
  col.b = mix(col.b, tap(uv - ca).b, 0.5);

  vec4 ae = texture(uAe, vec2(0.5));
  float expo = (ae.r + ae.g / 255.0) * 2.0 * (1.0 - 0.45 * uBlast);
  float g = uGlare * mix(0.25, 1.0, ae.b);   // occluded sun still lights the haze a bit
  vec3 halo = texture(uHalo, uv).rgb * 16.0;
  col = (col + halo * (0.10 + 0.22 * g)) * expo;

  // flare: veil (not compensated by auto exposure), tight halo, ring, ghosts
  vec2 sd = (q - uSunUv) * vec2(uAspect, 1.0);
  float sr = length(sd);
  vec3 warm = vec3(1.0, 0.91, 0.78);
  float prox = exp(-sr * sr * 1.3) * uSunOn;
  col += warm * g * (0.07 + 0.30 * prox);
  float on = uSunOn * ae.b;
  col += warm * on * (1.6 * exp(-sr * sr * 45.0) + 0.45 * exp(-sr * 4.5));
  col += vec3(1.0, 0.55, 0.35) * on * 0.10 * exp(-pow((sr - 0.34) * 16.0, 2.0));
  vec2 axis = uSunUv - 0.5;
  for (int i = 0; i < 3; i++) {
    float k = i == 0 ? -0.38 : (i == 1 ? -0.95 : 0.42);
    float sz = i == 0 ? 0.045 : (i == 1 ? 0.11 : 0.025);
    float gd = length((q - 0.5 - axis * k) * vec2(uAspect, 1.0));
    vec3 tint = i == 1 ? vec3(0.35, 0.8, 0.55) : vec3(0.9, 0.55, 0.9);
    col += tint * on * 0.07 * (1.0 - smoothstep(sz * 0.7, sz, gd));
  }
  // vertical CCD smear
  float smear = texture(uColumn, vec2(q.x, 0.5)).r;
  col += warm * smear * 1.3;

  // glass in front of the lens: smudges and dust, visible when light hits them
  vec2 gp = q * vec2(uAspect, 1.0);
  float smudge = smoothstep(0.52, 0.85, 0.65 * vn(gp * 4.0 + 2.0) + 0.35 * vn(gp * 13.0));
  vec2 cell = gp * 9.0;
  vec2 off = vec2(h21(floor(cell)), h21(floor(cell) + 7.3)) * 0.6 + 0.2;
  float speck = step(0.86, h21(floor(cell) + 3.1)) * (1.0 - smoothstep(0.05, 0.22, length(fract(cell) - off)));
  float lit = g * (0.25 + prox) + dot(halo, vec3(0.05));
  col += warm * (smudge * 0.30 + speck * 0.55) * lit;
  col *= 1.0 - speck * 0.16 - smudge * 0.025;

  // camera response: soft shoulder that still clips to white, lifted blacks, washed colour
  col = clamp(col * (1.0 + col / 5.0) / (1.0 + col), 0.0, 1.0);
  col = pow(col, vec3(1.0 / 2.2));
  float l = dot(col, vec3(0.299, 0.587, 0.114));
  col = mix(vec3(l), col, 0.76);
  col = mix(col, vec3(dot(col, vec3(0.333))), g * 0.30);
  col = mix(col, vec3(0.72), g * 0.10);                       // contrast collapse
  col = col * 0.90 + vec3(0.070, 0.074, 0.082);               // blacks are never black
  col *= mix(vec3(1.0, 1.01, 0.99), vec3(0.98, 0.995, 1.025), l);

  // airframe: props at both sides
  float blur = 0.55 + 0.35 * uThrottle;
  for (int i = 0; i < 2; i++) {
    float dir = i == 0 ? 1.0 : -1.0;
    vec2 hub = vec2(i == 0 ? -0.025 : 1.025, 0.575);
    float n1 = h21(vec2(uPropSeed, float(i) * 3.7)) - 0.5;
    float n2 = h21(vec2(uPropSeed + 5.0, float(i) * 9.1)) - 0.5;
    float len = uAspect * 0.31;
    float a = blade(q, hub, dir, n1 * 0.16, len, 0.024) * (0.92 - 0.30 * blur);
    float b = blade(q, hub, dir, 0.05 + n2 * 0.24, len * 0.93, 0.017) * 0.45;
    float c = blade(q, hub, dir, -0.07 + n1 * 0.10, len * 0.97, 0.050) * 0.20 * blur;
    float m = max(max(a, b), c);
    col = mix(col, vec3(0.085, 0.085, 0.095) + warm * g * 0.20, m);
    vec2 md = (q - vec2(i == 0 ? 0.0 : 1.0, 0.555)) * vec2(uAspect, 1.0);
    float motor = 1.0 - smoothstep(0.0, 0.012, length(max(abs(md) - vec2(0.020, 0.050), 0.0)) - 0.014);
    col = mix(col, vec3(0.10) + vec3(0.14) * smoothstep(-0.04, 0.05, md.y), motor);
  }
  // nose of the drone, bottom centre, slightly out of focus
  vec2 n = (q - vec2(0.5, 0.0)) * vec2(uAspect, 1.0);
  float top = 0.245;
  float hw = mix(0.150, 0.052, clamp(n.y / top, 0.0, 1.0));
  float sdf = n.y < top - hw ? abs(n.x) - hw : length(vec2(n.x, n.y - (top - hw))) - hw;
  float nose = 1.0 - smoothstep(-0.006, 0.007, sdf);
  float nx = clamp(n.x / hw, -1.0, 1.0);
  float side = clamp((uSunUv.x - 0.5) * 2.0, -1.0, 1.0);
  float lam = clamp(sqrt(1.0 - nx * nx) * 0.75 + nx * side * 0.35, 0.0, 1.0);
  vec3 body = mix(vec3(0.17, 0.18, 0.19), vec3(0.70, 0.71, 0.72), lam);
  body *= 1.0 - 0.72 * (1.0 - smoothstep(0.008, 0.012, abs(n.y - 0.115 + 0.02 * nx * nx)));
  body *= 1.0 - 0.45 * (1.0 - smoothstep(0.003, 0.006, abs(n.y - 0.180 + 0.012 * nx * nx)));
  body *= 0.93 + 0.14 * vn(gp * 60.0);
  body = mix(body, warm, g * 0.22);
  col = mix(col, body, nose);
  o = vec4(clamp(col, 0.0, 1.0), 1.0);
}
