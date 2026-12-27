in vec3 vWorld;
in vec3 vNormal;
in vec2 vUv;
in float vHeight;
uniform sampler2D uBase;
uniform sampler2D uNormalTex;
uniform sampler2D uMrTex;
uniform sampler2D uGroundTex;     // the road photo texture, used as the dust colour
uniform vec4 uBaseFactor;
uniform float uRoughness;         // factor, or multiplier when uHasMr = 1
uniform float uMetallic;
uniform float uHasNormal;
uniform float uHasMr;
uniform float uAlphaCutoff;       // 0 = opaque
uniform float uDust;              // 0..1 per material
uniform float uSpecular;          // KHR_materials_specular factor
out vec4 fragColor;

// cotangent frame from derivatives: works with or without TANGENT in the GLB
vec3 bumped(vec3 n) {
    vec3 t = texture(uNormalTex, vUv).xyz * 2.0 - 1.0;
    vec3 dp1 = dFdx(vWorld), dp2 = dFdy(vWorld);
    vec2 du1 = dFdx(vUv), du2 = dFdy(vUv);
    vec3 p2 = cross(dp2, n), p1 = cross(n, dp1);
    vec3 T = p2 * du1.x + p1 * du2.x;
    vec3 B = p2 * du1.y + p1 * du2.y;
    float m = max(dot(T, T), dot(B, B));
    if (m < 1e-20) return n;
    float k = inversesqrt(m);
    // glTF: +Y of the normal map points to decreasing v
    return normalize(T * k * t.x - B * k * t.y + n * t.z);
}

void main() {
    vec4 base = texture(uBase, vUv) * uBaseFactor;
    if (base.a < uAlphaCutoff) discard;
    vec3 albedo = toLinear(base.rgb);
    vec3 ng = normalize(vNormal);
    if (!gl_FrontFacing) ng = -ng;
    vec3 n = uHasNormal > 0.5 ? bumped(ng) : ng;

    float rough = uRoughness, metal = uMetallic;
    if (uHasMr > 0.5) {
        vec3 mr = texture(uMrTex, vUv).rgb;
        rough *= mr.g;
        metal *= mr.b;
    }

    // dust: heavy on running gear, fading upward, a thin film on flat decks
    vec3 dustCol = toLinear(textureLod(uGroundTex, vUv * 1.7, 4.0).rgb) * 1.15;
    float low = 1.0 - smoothstep(0.35, 1.45, vHeight);
    float flatTop = smoothstep(0.75, 0.98, ng.y) * 0.22;
    float breakup = clamp(0.55 + 1.8 * (0.25 - dot(albedo, vec3(0.333))), 0.35, 1.0); // gathers in dark recesses
    float dust = clamp((low * 0.85 + flatTop) * uDust * breakup, 0.0, 0.8);
    albedo = mix(albedo, dustCol, dust);
    rough = mix(rough, 0.95, dust);
    metal *= 1.0 - dust;
    rough = clamp(rough, 0.38, 1.0); // painted steel never acts as a mirror

    vec3 V = normalize(uCamPos - vWorld);
    vec3 L = uSunDir;
    vec3 H = normalize(V + L);
    float ndl = max(dot(n, L), 0.0);
    float ndv = max(dot(n, V), 0.001);
    float ndh = max(dot(n, H), 0.0);
    float vdh = max(dot(V, H), 0.0);

    // specular anti-aliasing: stops crawling sparkles at 30-80 m
    vec3 dn = fwidth(n);
    float a2 = rough * rough * rough * rough + min(dot(dn, dn) * 0.5, 0.18);
    float d = ndh * ndh * (a2 - 1.0) + 1.0;
    float D = a2 / (3.14159 * d * d);
    float k = sqrt(a2) * 0.5;
    float Vis = 0.25 / ((ndl * (1.0 - k) + k) * (ndv * (1.0 - k) + k));
    vec3 F0 = mix(vec3(0.04 * uSpecular), albedo, metal);
    vec3 F = F0 + (1.0 - F0) * pow(1.0 - vdh, 5.0) * uSpecular;

    // self occlusion of the lower hull by ground and tracks
    float ao = mix(0.58, 1.0, smoothstep(0.0, 1.3, vHeight + max(ng.y, 0.0)));
    float sh = sunShadow(vWorld, ng);
    vec3 diffuse = albedo * (1.0 - metal);
    vec3 col = (diffuse + min(D * Vis, 12.0) * F) * uSunColor * ndl * sh;
    col += diffuse * hemiAmbient(n) * ao;
    // sky reflection at grazing angles separates turret and deck from the road
    vec3 R = reflect(-V, n);
    vec3 env = sampleHdri(R, 4.0 + rough * 5.0); // HDRI reflection, mip = roughness
    vec3 Fr = F0 + (max(vec3(1.0 - rough), F0) - F0) * pow(1.0 - ndv, 5.0);
    col += env * Fr * ao * uSpecular;
    col += explosionLight(vWorld, n, diffuse + 0.02);
    fragColor = vec4(applyHaze(col, vWorld), 1.0);
}
