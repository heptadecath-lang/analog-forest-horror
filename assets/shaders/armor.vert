layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
uniform mat4 uViewProj;
uniform mat4 uModel;   // rotation, translation, uniform scale only
out vec3 vWorld;
out vec3 vNormal;
out vec2 vUv;
out float vHeight;     // metres above the vehicle's ground origin
uniform float uOriginY;
void main() {
    vec4 w = uModel * vec4(aPos, 1.0);
    vWorld = w.xyz;
    vNormal = mat3(uModel) * aNormal;
    vUv = aUv;
    vHeight = w.y - uOriginY;
    gl_Position = uViewProj * w;
}
