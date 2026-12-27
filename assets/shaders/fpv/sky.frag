#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform mat4 uInvVP;
uniform vec3 uCam;
uniform vec3 uSunDir;
uniform float uHdr;
float h21(vec2 p) { vec3 q = fract(vec3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
float vn(vec2 p) {
  vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(h21(i), h21(i + vec2(1, 0)), f.x), mix(h21(i + vec2(0, 1)), h21(i + vec2(1, 1)), f.x), f.y);
}
void main() {
  vec4 w = uInvVP * vec4(vUv * 2.0 - 1.0, 1.0, 1.0);
  vec3 ray = normalize(w.xyz / w.w - uCam);
  float up = max(ray.y, 0.0);
  // blown-out milky horizon, pale blue higher up
  vec3 col = mix(vec3(0.30, 0.55, 1.05), vec3(2.3, 2.45, 2.65), exp(-up * 7.5));
  if (ray.y > 0.02) {
    vec2 cp = ray.xz / (ray.y + 0.12);
    float n = 0.55 * vn(cp * 1.3) + 0.30 * vn(cp * 3.1 + 7.0) + 0.15 * vn(cp * 7.9 + 3.0);
    col = mix(col, vec3(1.9, 1.92, 1.98), smoothstep(0.54, 0.80, n) * 0.7 * smoothstep(0.02, 0.2, ray.y));
  }
  float s = max(dot(ray, uSunDir), 0.0);
  col += vec3(1.0, 0.93, 0.80) * (0.55 * pow(s, 6.0) + 2.2 * pow(s, 60.0) + 14.0 * smoothstep(0.99955, 0.99985, s));
  o = vec4(col * uHdr, 1.0);
}
