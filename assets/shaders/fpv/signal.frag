#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform sampler2D uTex;      // sensor image at analog resolution
uniform vec2 uRes;
uniform float uTime;
uniform float uNoise;        // snow level 0..1
uniform float uSync;         // sync loss burst 0..1
uniform float uSeed;
float h21(vec2 p) { vec3 q = fract(vec3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
const vec3 Y = vec3(0.299, 0.587, 0.114);
void main() {
  float fr = mod(floor(uTime * 30.0), 997.0);
  vec2 uv = vUv;
  float line = floor(uv.y * uRes.y);
  float px = 1.0 / uRes.x;
  uv.x += (h21(vec2(line, fr)) - 0.5) * px * (0.5 + 3.5 * uNoise * uNoise);
  float tear = 0.0;
  if (uSync > 0.0) {
    float edge = fract(uSeed * 3.7 + uTime * 0.9);
    float below = 1.0 - smoothstep(edge - 0.01, edge + 0.01, uv.y);
    tear = below * step(0.3, uSync);
    uv.x += uSync * (below * (0.05 * (uSeed - 0.5) + 0.04 * (edge - uv.y))
          + 0.018 * sin(uv.y * 55.0 + uTime * 41.0) * h21(vec2(floor(line / 9.0), fr)));
    if (uSync > 0.7) uv.y = fract(uv.y + (uSync - 0.7) * 0.9);   // vertical hold lost
  }
  // composite video: sharp-ish luma with ringing, smeared and shifted chroma
  vec3 c0 = texture(uTex, uv).rgb;
  vec3 cl = texture(uTex, uv - vec2(px * 1.5, 0.0)).rgb;
  vec3 cr = texture(uTex, uv + vec2(px * 1.5, 0.0)).rgb;
  vec3 cc = (texture(uTex, uv - vec2(px * 4.0, 0.0)).rgb + cl + c0) / 3.0;
  float y = dot(c0, Y) * 1.30 - (dot(cl, Y) + dot(cr, Y)) * 0.15;
  vec3 col = vec3(y) + (cc - vec3(dot(cc, Y))) * (1.0 - 0.6 * uSync);

  float bar = exp(-pow((fract(vUv.y + uTime * 0.11) - 0.5) * 9.0, 2.0));
  col *= 1.0 - bar * (0.035 + 0.13 * uNoise);
  float n = h21(vec2(floor(gl_FragCoord.x / 2.0), line) + fr * vec2(13.1, 7.7)) - 0.5;
  col += n * (0.035 + 0.22 * uNoise * uNoise + 0.07 * bar * uNoise + 0.35 * uSync);
  // dropouts: short bright or dark dashes on random lines
  float dl = h21(vec2(line, fr + 41.0));
  if (dl > 1.0 - 0.012 * uNoise * uNoise - 0.05 * uSync) {
    float x0 = h21(vec2(line, fr + 5.0));
    float len = 0.02 + 0.18 * h21(vec2(line, fr + 9.0));
    float inDash = step(x0, vUv.x) * step(vUv.x, x0 + len);
    col = mix(col, vec3(step(0.3, h21(vec2(line, fr + 2.0)))), inDash * 0.7);
  }
  col = mix(col, vec3(dot(col, Y)) * 0.85 + 0.08, max(uSync * 0.6, tear * 0.3));
  o = vec4(clamp(col, 0.0, 1.0), 1.0);
}
