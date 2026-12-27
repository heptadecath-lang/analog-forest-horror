#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform sampler2D uTex;
uniform float uInvHdr;
uniform vec2 uTexel;
void main() {
  vec3 c = vec3(0.0);
  for (int i = 0; i < 4; i++) {
    vec2 off = vec2(float(i & 1), float(i >> 1)) * 2.0 - 1.0;
    c += texture(uTex, vUv + off * uTexel).rgb;
  }
  c *= 0.25 * uInvHdr;
  float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
  // rgb: bright part / 16, alpha: log2 luminance for metering
  o = vec4(c * smoothstep(1.2, 2.8, l) / 16.0, clamp((log2(max(l, 0.004)) + 8.0) / 12.0, 0.0, 1.0));
}
