#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform sampler2D uTex;
//#lens
// CCD-style vertical smear: energy of very bright pixels per output column.
void main() {
  float e = 0.0;
  for (int i = 0; i < 32; i++) {
    vec3 c = texture(uTex, lensMap(vec2(vUv.x, (float(i) + 0.5) / 32.0))).rgb * 16.0;
    e += max(dot(c, vec3(0.333)) - 3.0, 0.0);
  }
  o = vec4(vec3(clamp(e / 32.0, 0.0, 1.0)), 1.0);
}
