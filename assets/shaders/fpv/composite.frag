#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
out vec4 o;
uniform sampler2D uScene;
uniform sampler2D uDepth;
uniform mat4 uInvVP;
uniform vec3 uCam;
uniform float uFog;
uniform float uHdr;
void main() {
  vec3 c = texture(uScene, vUv).rgb;
  float d = texture(uDepth, vUv).r;
  float sky = step(0.99999, d);
  if (sky < 0.5) {
    vec4 w = uInvVP * vec4(vec3(vUv, d) * 2.0 - 1.0, 1.0);
    float dist = length(w.xyz / w.w - uCam);
    c = mix(vec3(1.55, 1.68, 1.85) * uHdr, c, exp(-uFog * dist));
  }
  o = vec4(c, sky);
}
