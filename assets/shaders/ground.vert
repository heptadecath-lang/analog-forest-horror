layout(location = 0) in vec3 aPos;
layout(location = 2) in vec2 aUv;
uniform mat4 uViewProj;
out vec3 vWorld;
out vec2 vUv;
void main() {
    vWorld = aPos;
    vUv = aUv;
    gl_Position = uViewProj * vec4(aPos, 1.0);
}
