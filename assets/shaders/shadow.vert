layout(location = 0) in vec3 aPos;
layout(location = 2) in vec2 aUv;
uniform mat4 uShadowMat;
uniform mat4 uModel;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = uShadowMat * uModel * vec4(aPos, 1.0);
}
