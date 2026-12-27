precision mediump float;
in vec2 vUv;
uniform sampler2D uBase;
uniform float uAlphaCutoff;
void main() {
    if (uAlphaCutoff > 0.0 && texture(uBase, vUv).a < uAlphaCutoff) discard;
}
