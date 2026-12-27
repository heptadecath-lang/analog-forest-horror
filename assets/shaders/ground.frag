in vec3 vWorld;
in vec2 vUv;
uniform sampler2D uBase;
uniform int uVehCount;
uniform vec4 uVeh[8];      // centre x, centre z, cos(yaw), sin(yaw)
uniform vec2 uVehHalf[8];  // half width, half length (m)
out vec4 fragColor;

float hash(vec2 p) {
    vec3 q = fract(vec3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
float vnoise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x),
               mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}

float boxDist(vec2 p, vec2 b) {
    vec2 q = abs(p) - b;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0);
}

void main() {
    // two rotated, differently scaled reads of one photo break up visible tiling
    mat2 rot = mat2(0.799, 0.602, -0.602, 0.799);
    // world-space noise only chooses between the two reads; the colour stays photographic
    float pick = smoothstep(0.25, 0.75, vnoise(vWorld.xz / 6.3) * 0.65 + vnoise(vWorld.xz / 17.0 + 5.0) * 0.35);
    vec3 albedo = toLinear(mix(texture(uBase, vUv).rgb, texture(uBase, rot * vUv * 0.57 + 0.51).rgb, pick));
    albedo *= 0.9 + 0.2 * vnoise(vWorld.xz / 41.0 + 11.0);
    float ao = 1.0;
    for (int i = 0; i < uVehCount; i++) {
        vec2 r = vWorld.xz - uVeh[i].xy;
        float c = uVeh[i].z, s = uVeh[i].w;
        vec2 p = vec2(c * r.x + s * r.y, -s * r.x + c * r.y); // vehicle space
        vec2 h = uVehHalf[i];
        float hull = boxDist(p, h * vec2(0.82, 0.90));
        float track = boxDist(vec2(abs(p.x) - h.x * 0.76, p.y), vec2(h.x * 0.19, h.y * 0.80));
        ao *= mix(0.38, 1.0, smoothstep(-0.35, 1.1, hull));
        ao *= mix(0.35, 1.0, smoothstep(0.0, 0.35, track));
        // churned, darker soil right next to the tracks
        albedo *= mix(0.78, 1.0, smoothstep(0.0, 0.6, track));
    }
    vec3 n = vec3(0.0, 1.0, 0.0);
    float sh = sunShadow(vWorld, n);
    vec3 col = albedo * (uSunColor * max(uSunDir.y, 0.0) * sh * ao + hemiAmbient(n) * ao);
    col += explosionLight(vWorld, n, albedo);
    fragColor = vec4(applyHaze(col, vWorld), 1.0);
}
