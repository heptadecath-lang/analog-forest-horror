package dev.analogforest

/** GLSL ES 3.00 sources for the fire/smoke FX: GPU bake, particles, heat haze. */
object FxShaders {
    const val BAKE_VS = """#version 300 es
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

    /** Raymarched noisy puff. R = key light, G = core thickness, B = detail, A = opacity. */
    const val BAKE_PUFF_FS = """#version 300 es
precision highp float;
uniform vec2 uOrigin;
uniform float uCell;
uniform float uSeed;
out vec4 o;
float hash(vec3 p) {
    p = fract(p * 0.3183099 + 0.1);
    p *= 17.0;
    return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
}
float noise(vec3 x) {
    vec3 i = floor(x); vec3 f = fract(x);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash(i), hash(i + vec3(1,0,0)), f.x),
                   mix(hash(i + vec3(0,1,0)), hash(i + vec3(1,1,0)), f.x), f.y),
               mix(mix(hash(i + vec3(0,0,1)), hash(i + vec3(1,0,1)), f.x),
                   mix(hash(i + vec3(0,1,1)), hash(i + vec3(1,1,1)), f.x), f.y), f.z);
}
float billow(vec3 p) {
    float s = 0.0, a = 0.55;
    for (int i = 0; i < 4; i++) {
        s += a * abs(noise(p) * 2.0 - 1.0);
        p = p * 2.13 + 7.7; a *= 0.52;
    }
    return s;
}
float density(vec3 p) {
    float r = length(p);
    float b = billow(p * 2.9 + uSeed * 19.3);
    return clamp((0.40 + b * 1.15 - r) * 3.2, 0.0, 1.0) * smoothstep(1.0, 0.86, r);
}
void main() {
    vec2 p = ((gl_FragCoord.xy - uOrigin) / uCell) * 2.0 - 1.0;
    vec3 L = normalize(vec3(0.25, 0.35, 1.0));
    float T = 1.0, key = 0.0, thick = 0.0, detail = 0.0, w = 0.0;
    for (int i = 0; i < 26; i++) {
        vec3 q = vec3(p, 1.0 - (float(i) + 0.5) * (2.0 / 26.0));
        float d = density(q);
        if (d <= 0.01) continue;
        float a = 1.0 - exp(-d * 0.45);
        float shadow = exp(-(density(q + L * 0.12) + density(q + L * 0.26)) * 1.3);
        key += T * a * shadow;
        detail += T * a * noise(q * 5.5 + uSeed * 7.1);
        thick += d;
        w += T * a;
        T *= 1.0 - a;
        if (T < 0.02) break;
    }
    float iw = 1.0 / max(w, 0.001);
    o = vec4(key * iw, clamp(thick / 11.0, 0.0, 1.0), detail * iw, 1.0 - T);
}
"""

    /** Tileable 4-channel value noise (periods 8/16/32/64 over the texture). */
    const val BAKE_NOISE_FS = """#version 300 es
precision highp float;
uniform float uCell;
out vec4 o;
float hash(vec2 p) {
    vec3 q = fract(vec3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
float noise(vec2 p, float per, float s) {
    vec2 i = floor(p); vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    vec2 a = mod(i, per) + s, b = mod(i + 1.0, per) + s;
    return mix(mix(hash(a), hash(vec2(b.x, a.y)), f.x),
               mix(hash(vec2(a.x, b.y)), hash(b), f.x), f.y);
}
float fbm(vec2 uv, float per, float s) {
    return noise(uv * per, per, s) * 0.62 + noise(uv * per * 2.0, per * 2.0, s + 5.0) * 0.26
         + noise(uv * per * 4.0, per * 4.0, s + 11.0) * 0.12;
}
void main() {
    vec2 uv = gl_FragCoord.xy / uCell;
    o = vec4(fbm(uv, 6.0, 1.0), fbm(uv, 8.0, 71.0), fbm(uv, 16.0, 143.0), fbm(uv, 32.0, 211.0));
}
"""

    /**
     * Instance: center(3) | sizeX,sizeY,rot,alpha | temp,age01,tint | seed,type.
     * type 0 puff (fire cooling into smoke), 1 dust, 2 flame tongue, 3 spark,
     * 4 debris, 5 glow.
     */
    const val PARTICLE_VS = """#version 300 es
layout(location=0) in vec2 aCorner;
layout(location=1) in vec3 aCenter;
layout(location=2) in vec4 aParams;
layout(location=3) in vec3 aData;
layout(location=4) in vec2 aMisc;
uniform mat4 uViewProj;
uniform vec3 uCamRight;
uniform vec3 uCamUp;
uniform vec3 uCamPos;
out vec2 vLocal;
out float vAlpha;
out vec3 vData;
out vec2 vMisc;
out vec3 vWorld;
void main() {
    int type = int(aMisc.y + 0.5);
    vec2 q = aCorner * aParams.xy;
    vec3 toCam = uCamPos - aCenter;
    float dist = length(toCam);
    vec3 right = uCamRight;
    vec3 up = uCamUp;
    vec3 center = aCenter;
    if (type == 2) {
        // world-up flame card, anchored at the bottom, pulled clear of the hull
        float h = length(toCam.xz);
        vec3 cyl = h > 0.01 ? vec3(toCam.z, 0.0, -toCam.x) / h : uCamRight;
        float top = smoothstep(0.75, 0.95, toCam.y / max(dist, 0.01));
        right = normalize(mix(cyl, uCamRight, top));
        up = normalize(mix(vec3(0.0, 1.0, 0.0), uCamUp, top));
        q.y += 0.5 * aParams.y;
        center += toCam / max(dist, 0.01) * min(aParams.x * 0.6, dist * 0.3);
    } else if (type != 1) {
        float c = cos(aParams.z), s = sin(aParams.z);
        if (type == 4) q = vec2(q.x * c - q.y * s, q.x * s + q.y * c);
    }
    vec3 world = center + right * q.x + up * q.y;
    float near = smoothstep(1.5, 6.0, dist);
    vLocal = aCorner + 0.5;
    vAlpha = aParams.w * near;
    vData = aData;
    vMisc = vec2(aMisc.x, aMisc.y);
    vWorld = world;
    gl_Position = uViewProj * vec4(world, 1.0);
    if (vAlpha <= 0.001) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
}
"""

    const val PARTICLE_FS = """#version 300 es
precision highp float;
in vec2 vLocal;
in float vAlpha;
in vec3 vData;   // temperature, age 0..1, tint
in vec2 vMisc;   // seed, type
in vec3 vWorld;
uniform mediump sampler2D uPuff;
uniform mediump sampler2D uNoise;
uniform float uTime;
uniform vec3 uLightPos;
uniform vec3 uLightColor;
uniform float uLightIntensity;
uniform float uLightRadius;
uniform float uGroundY;
out vec4 fragColor;

// HDR blackbody-like ramp, tuned for exposure 0.58 + ACES
vec3 fire(float t) {
    vec3 c = mix(vec3(0.0), vec3(0.55, 0.035, 0.0), smoothstep(0.12, 0.32, t));
    c = mix(c, vec3(2.4, 0.50, 0.03), smoothstep(0.32, 0.55, t));
    c = mix(c, vec3(6.0, 2.3, 0.22), smoothstep(0.55, 0.82, t));
    return mix(c, vec3(13.0, 9.5, 4.2), smoothstep(0.86, 1.15, t));
}
vec4 puff(vec2 uv, float idx) {
    vec2 cell = vec2(mod(idx, 4.0), floor(idx / 4.0));
    return texture(uPuff, (cell + clamp(uv, 0.01, 0.99)) * 0.25);
}
void main() {
    float seed = vMisc.x;
    int type = int(vMisc.y + 0.5);
    float temp = vData.x, age = vData.y, tint = vData.z;
    vec2 p = vLocal * 2.0 - 1.0;
    float a;
    vec3 col;
    float cover = 1.0; // 1 = over, 0 = additive

    if (type == 2) {
        float y = vLocal.y;
        float x = p.x;
        float s = seed * 7.31;
        float n1 = texture(uNoise, vec2(x * 0.16 + s, y * 0.34 - uTime * 0.55)).r;
        float n2 = texture(uNoise, vec2(x * 0.42 - s, y * 0.80 - uTime * 1.35)).g;
        float n3 = texture(uNoise, vec2(x * 0.55 + s, y * 1.10 - uTime * 2.10)).b;
        float xw = x + (n1 - 0.5) * 2.2 * y + (n2 - 0.5) * 0.5;
        float width = pow(max(1.0 - y, 0.0), 0.55) * (0.45 + 0.55 * smoothstep(0.0, 0.18, y));
        float shape = 1.0 - abs(xw) / max(width, 0.02);
        float f = shape + (n2 - 0.52) * 2.1 + (n3 - 0.5) * 1.1 - y * 0.45;
        a = smoothstep(0.02, 0.42, f) * smoothstep(1.0, 0.72, y) * smoothstep(0.0, 0.07, y)
            * (1.0 - smoothstep(0.82, 1.0, abs(x))) * vAlpha;
        float t = clamp(f * 0.42 + 0.52 - y * 0.40 + (n3 - 0.5) * 0.35, 0.0, 0.95) * temp;
        col = fire(t) * a;
        cover = 0.55;
    } else if (type == 0 || type == 1) {
        float idx = floor(fract(seed * 13.37) * 16.0);
        float ang = seed * 6.2831 + (seed - 0.5) * age * 1.6;
        float c = cos(ang), sn = sin(ang);
        vec2 nuv = vLocal * 0.55 + vec2(seed * 3.1, seed * 1.7 - uTime * 0.045);
        vec2 warp = texture(uNoise, nuv).rg - 0.5;
        vec2 uv = mat2(c, sn, -sn, c) * (vLocal - 0.5) + 0.5 + warp * 0.26;
        vec4 t = puff(uv, idx);
        float det = texture(uNoise, nuv * 2.3).b;
        float erode = age * age * 0.55;
        a = smoothstep(erode, erode + 0.55, t.a * (0.30 + det * 1.4)) * vAlpha;
        if (a < 0.006) discard;
        float topness = clamp(vLocal.y + (t.r - 0.5) * 0.6, 0.0, 1.0);
        vec3 albedo = type == 1 ? vec3(0.30, 0.22, 0.13) : vec3(tint) * vec3(1.02, 1.0, 0.97);
        vec3 lit = albedo * (0.45 + t.r * 1.5 + topness * 1.5) * (0.7 + det * 0.6);
        float d = length(vWorld - uLightPos) / max(uLightRadius, 0.1);
        lit += uLightColor * min(uLightIntensity / (1.0 + d * d * 4.0), 2.5)
               * (1.0 - topness * 0.7) * (type == 1 ? 0.10 : 0.035);
        // temperature structure: hot pockets between darker soot folds
        float hot = temp * (0.30 + t.g * 0.55 + det * 0.75) * (0.75 + t.r * 0.45);
        vec3 em = fire(hot);
        float soot = 1.0 - smoothstep(0.18, 0.55, hot);
        col = (lit * soot + em) * a;
    } else if (type == 3) {
        a = smoothstep(1.0, 0.2, length(p)) * vAlpha;
        col = vec3(7.0, 3.0, 0.7) * a * (1.0 - age * 0.6);
        cover = 0.0;
    } else if (type == 4) {
        float n = texture(uNoise, vLocal * 0.35 + seed).g;
        a = step(length(p), 0.45 + n * 0.75) * vAlpha;
        col = vec3(tint) * (0.6 + n) * a;
    } else {
        float n = texture(uNoise, vLocal * 0.5 + vec2(seed, -uTime * 0.6)).r;
        float r = length(p) + (n - 0.5) * 0.7;
        a = exp(-r * r * 4.5) * smoothstep(1.0, 0.7, length(p)) * vAlpha;
        col = mix(vec3(6.0, 2.6, 0.5), vec3(14.0, 11.0, 6.0), temp) * a;
        cover = 0.25;
    }
    float ground = smoothstep(uGroundY - 0.1, uGroundY + 0.7, vWorld.y);
    a *= ground; col *= ground;
    if (a < 0.006) discard;
    fragColor = vec4(col, a * cover);
}
"""

    const val HEAT_VS = """#version 300 es
layout(location=0) in vec2 aCorner;
uniform mat4 uViewProj;
uniform vec3 uCenter;
uniform vec3 uRight;
uniform vec2 uSize;
out vec2 vLocal;
out vec3 vWorld;
void main() {
    vec3 world = uCenter + uRight * aCorner.x * uSize.x + vec3(0.0, aCorner.y * uSize.y, 0.0);
    vLocal = aCorner * 2.0;
    vWorld = world;
    gl_Position = uViewProj * vec4(world, 1.0);
}
"""

    const val HEAT_FS = """#version 300 es
precision highp float;
in vec2 vLocal;
in vec3 vWorld;
uniform sampler2D uCopy;
uniform mediump sampler2D uNoise;
uniform vec2 uViewport;
uniform float uTime;
uniform float uAmp;   // UV offset at full mask
out vec4 fragColor;
void main() {
    // heat mask: widening plume, strongest in the lower-middle part
    float w = 0.62 + 0.38 * (vLocal.y * 0.5 + 0.5);
    float mask = smoothstep(1.0, 0.25, abs(vLocal.x) / w)
               * smoothstep(-1.0, -0.6, vLocal.y) * smoothstep(1.0, 0.1, vLocal.y);
    vec2 n = vec2(vWorld.x + vWorld.z, vWorld.y);
    vec2 a = texture(uNoise, n * 0.11 + vec2(0.07, -0.42) * uTime).rg;
    vec2 b = texture(uNoise, n * 0.29 + vec2(-0.13, -0.95) * uTime).gr;
    vec2 off = (a + b - 1.0) * uAmp * mask * vec2(1.0, 0.7);
    vec2 uv = gl_FragCoord.xy / uViewport;
    fragColor = vec4(texture(uCopy, uv + off).rgb, 1.0);
}
"""
}
