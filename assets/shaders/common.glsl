precision highp float;
precision highp sampler2D;
precision highp sampler2DShadow;

uniform vec3 uSunDir;        // towards the sun, normalized
uniform vec3 uSunColor;      // linear HDR
uniform vec3 uSkyAmb;        // hemisphere, up
uniform vec3 uGroundAmb;     // hemisphere, down (bounce)
uniform vec3 uHazeColor;     // same colour the sky has at the horizon
uniform float uHazeDensity;  // 1/m
uniform vec3 uCamPos;
uniform mat4 uShadowMat;
uniform sampler2DShadow uShadowMap;
uniform float uShadowTexel;  // 1 / shadow map size
// names match explosion_light.glsl
uniform vec3 uExplLightPos;
uniform vec3 uExplLightColor;
uniform float uExplLightIntensity;
uniform float uExplLightRadius;

vec3 toLinear(vec3 c) { return pow(c, vec3(2.2)); }

float sunShadow(vec3 wp, vec3 n) {
    // normal offset instead of a large depth bias: no acne, no floating tracks
    vec4 p = uShadowMat * vec4(wp + n * 0.06, 1.0);
    vec3 q = p.xyz / p.w * 0.5 + 0.5;
    if (q.x <= 0.0 || q.x >= 1.0 || q.y <= 0.0 || q.y >= 1.0 || q.z >= 1.0) return 1.0;
    float t = uShadowTexel * 1.25;
    float z = q.z - 0.0006;
    // 5 hardware-filtered taps = soft 2x2 PCF each
    float s = texture(uShadowMap, vec3(q.xy, z)) * 2.0;
    s += texture(uShadowMap, vec3(q.xy + vec2( t,  t * 0.4), z));
    s += texture(uShadowMap, vec3(q.xy + vec2(-t, -t * 0.4), z));
    s += texture(uShadowMap, vec3(q.xy + vec2(-t * 0.4,  t), z));
    s += texture(uShadowMap, vec3(q.xy + vec2( t * 0.4, -t), z));
    return s / 6.0;
}

vec3 hemiAmbient(vec3 n) { return mix(uGroundAmb, uSkyAmb, n.y * 0.5 + 0.5); }

vec3 explosionLight(vec3 worldPos, vec3 normal, vec3 albedo) {
    vec3 toLight = uExplLightPos - worldPos;
    float d = length(toLight);
    vec3 L = toLight / max(d, 0.001);
    float r = max(uExplLightRadius, 0.001);
    float att = uExplLightIntensity / (1.0 + (d / r) * (d / r));
    float ndl = max(dot(normal, L), 0.0);
    float wrap = clamp((dot(normal, L) + 0.55) / 1.55, 0.0, 1.0);
    return albedo * uExplLightColor * att * (ndl * 0.75 + wrap * 0.45);
}

vec3 applyHaze(vec3 col, vec3 wp) {
    vec3 v = wp - uCamPos;
    float d = length(v);
    float low = exp(-max(wp.y, 0.0) / 25.0); // denser near the ground
    float f = 1.0 - exp(-max(d - 12.0, 0.0) * uHazeDensity * low);
    float sunGlow = pow(max(dot(v / max(d, 0.001), uSunDir), 0.0), 6.0);
    return mix(col, uHazeColor * (1.0 + 0.25 * sunGlow), f);
}
