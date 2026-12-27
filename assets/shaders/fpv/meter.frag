#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform sampler2D uBright;
uniform sampler2D uPrev;
uniform sampler2D uComposite;
uniform vec2 uSunSrc;     // sun position in source (rectilinear) uv
uniform float uDt;
uniform float uReset;
void main() {
  float sum = 0.0, wsum = 0.0;
  for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
    vec2 q = (vec2(x, y) + 0.5) / 8.0;
    float w = 1.0 - 0.6 * length(q - vec2(0.5, 0.45));
    sum += (texture(uBright, q).a * 12.0 - 8.0) * w;
    wsum += w;
  }
  float target = clamp(0.56 * pow(0.6 / exp2(sum / wsum), 0.95), 0.18, 1.15);
  float vis = 1.0;
  if (all(greaterThan(uSunSrc, vec2(0.0))) && all(lessThan(uSunSrc, vec2(1.0)))) {
    vis = 0.0;
    for (int i = 0; i < 5; i++) {
      float a = float(i) * 1.2566;
      vis += texture(uComposite, uSunSrc + vec2(cos(a), sin(a)) * 0.008).a * 0.2;
    }
  }
  vec4 p = texture(uPrev, vec2(0.5));
  float prev = (p.r + p.g / 255.0) * 2.0;
  // closes fast, opens slowly
  float e = mix(prev, target, 1.0 - exp(-uDt / (target < prev ? 0.28 : 0.85)));
  float v = mix(p.b, vis, 1.0 - exp(-uDt / 0.08));
  if (uReset > 0.5) { e = target; v = vis; }
  float n = clamp(e / 2.0, 0.0, 1.0) * 255.0;
  o = vec4(floor(n) / 255.0, fract(n), v, 1.0);
}
