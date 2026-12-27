precision highp float;
in vec2 vUv;
uniform sampler2D uScene;
uniform vec2 uResolution;      // output pixels
uniform float uTime;
uniform float uExposure;       // 0.58
uniform float uSaturation;     // 0.94
uniform float uFisheye;        // 0.30
uniform float uVideoWidth;     // 640
uniform float uNoise;          // 0.018
uniform float uExplExposureBoost;
out vec4 fragColor;

vec2 fisheye(vec2 uv) {
    vec2 p = uv * 2.0 - 1.0;
    float asp = uResolution.x / uResolution.y;
    vec2 q = p * vec2(asp, 1.0);
    float r2 = dot(q, q) / (asp * asp + 1.0);      // 1 in the corners
    p *= (1.0 + uFisheye * r2) / (1.0 + uFisheye); // corners stay inside the frame
    return p * 0.5 + 0.5;
}
vec3 aces(vec3 x) { return clamp(x * (2.51 * x + 0.03) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0); }
float hash(vec2 p) {
    vec3 q = fract(vec3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
void main() {
    float h = floor(uVideoWidth * uResolution.y / uResolution.x);
    vec2 grid = vec2(uVideoWidth, h);
    vec2 cell = (floor(vUv * grid) + 0.5) / grid;
    vec2 uv = fisheye(mix(vUv, cell, 0.6));         // mild pixelation
    vec2 px = vec2(1.0 / uVideoWidth, 0.0);
    // horizontal softness of composite video; chroma is softer than luma
    vec3 c = texture(uScene, uv).rgb;
    vec3 l = texture(uScene, uv - px * 0.8).rgb;
    vec3 r = texture(uScene, uv + px * 0.8).rgb;
    vec3 soft = c * 0.56 + (l + r) * 0.22;
    vec3 wide = (texture(uScene, uv - px * 2.0).rgb + texture(uScene, uv + px * 2.0).rgb) * 0.5;
    float lum = dot(soft, vec3(0.2126, 0.7152, 0.0722));
    float wl = dot(wide, vec3(0.2126, 0.7152, 0.0722));
    vec3 col = mix(wide + vec3(lum - wl), soft, 0.45);
    // highlight bleed
    vec2 b = vec2(3.0 / uVideoWidth, 3.0 / h);
    vec3 glow = max(texture(uScene, uv + b).rgb - 1.4, 0.0) + max(texture(uScene, uv - b).rgb - 1.4, 0.0)
              + max(texture(uScene, uv + vec2(b.x, -b.y)).rgb - 1.4, 0.0) + max(texture(uScene, uv + vec2(-b.x, b.y)).rgb - 1.4, 0.0);
    col += glow * 0.07;
    col *= uExposure * (1.0 - 0.25 * uExplExposureBoost);
    col = pow(aces(col), vec3(1.0 / 2.2));
    float y = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(vec3(y), col, uSaturation);
    col = mix(col, col * col * (3.0 - 2.0 * col), 0.18); // keep contrast, not pale
    col = col * 0.965 + vec3(0.022, 0.024, 0.028);       // lifted analog black
    vec2 np = floor(vUv * grid) + fract(uTime * vec2(13.7, 7.3)) * 311.0;
    col += (hash(np) - 0.5) * uNoise * 2.0 * (1.1 - y);
    col += (hash(vec2(floor(vUv.y * h), floor(uTime * 30.0))) - 0.5) * uNoise * 0.5; // line noise
    fragColor = vec4(col, 1.0);
}
