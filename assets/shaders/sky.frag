in vec2 vUv;
uniform mat4 uInvViewProj;
uniform vec3 uZenith;
out vec4 fragColor;
void main() {
    vec4 f = uInvViewProj * vec4(vUv * 2.0 - 1.0, 1.0, 1.0);
    vec3 dir = normalize(f.xyz / f.w - uCamPos);
    float h = max(dir.y, 0.0);
    vec3 col = sampleHdri(dir, 0.0); // real Poly Haven sky, sun disc included
    col += uHazeColor * 0.35 * exp(-h * 14.0); // blown-out horizon band
    // meet the fogged ground exactly at the horizon
    col = mix(uHazeColor, col, smoothstep(-0.01, 0.025, dir.y));
    fragColor = vec4(col, 1.0);
}
