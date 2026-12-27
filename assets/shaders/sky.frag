in vec2 vUv;
uniform mat4 uInvViewProj;
uniform vec3 uZenith;
out vec4 fragColor;
void main() {
    vec4 f = uInvViewProj * vec4(vUv * 2.0 - 1.0, 1.0, 1.0);
    vec3 dir = normalize(f.xyz / f.w - uCamPos);
    float h = max(dir.y, 0.0);
    vec3 col = mix(uHazeColor, uZenith, pow(smoothstep(0.0, 0.55, h), 0.7));
    col += uHazeColor * 0.55 * exp(-h * 14.0); // blown-out horizon band
    float s = max(dot(dir, uSunDir), 0.0);
    col += uSunColor * (pow(s, 8.0) * 0.12 + pow(s, 900.0) * 3.0);
    // meet the fogged ground exactly at the horizon
    col = mix(uHazeColor, col, smoothstep(-0.01, 0.025, dir.y));
    fragColor = vec4(col, 1.0);
}
