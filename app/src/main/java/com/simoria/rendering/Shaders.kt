package com.simoria.rendering

/**
 * GLSL ES 3.00 sources for the sunlit tabletop diorama.
 * All materials are generated in code — no external shader assets.
 */
object Shaders {

    val SCENE_VERTEX = """
#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec3 vNormal;
out vec4 vColor;
out vec3 vWorldPos;
out vec3 vLocalPos;
out vec3 vLocalNormal;

void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vWorldPos = world.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vColor = aColor;
    vLocalPos = aPos;
    vLocalNormal = aNormal;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
""".trimIndent()

    val SCENE_FRAGMENT = """
#version 300 es
precision highp float;

in vec3 vNormal;
in vec4 vColor;
in vec3 vWorldPos;
in vec3 vLocalPos;
in vec3 vLocalNormal;

uniform vec3 uLightDir;
uniform vec3 uLightColor;
uniform float uAmbient;
uniform vec3 uSkyTint;
uniform vec3 uEmissive;
uniform float uEmissiveBoost;
uniform float uAlpha;
uniform float uTime;
uniform float uVoxelTerrain;

uniform sampler2D uShadowMap;
uniform mat4 uLightVP;
uniform float uShadowStrength;
uniform float uShadowTexel;
uniform float uHasShadow;

out vec4 fragColor;

float shadowTap(vec3 proj, float bias) {
    float depth = texture(uShadowMap, proj.xy).r;
    return proj.z - bias > depth ? 0.0 : 1.0;
}

float voxHash(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

void main() {
    vec3 n = normalize(vNormal);

    // --- Micro-voxel detail (terrain pass only) -------------------------
    // Greedy-merged terrain quads span many 1-block micro-voxels; rebuild
    // the individual voxel look here: per-voxel brightness variation plus
    // subtle dark seams at voxel edges. Fades out when a voxel shrinks below
    // ~1 pixel so distant views stay stable and shimmer-free.
    vec3 albedo = vColor.rgb;
    if (uVoxelTerrain > 0.5) {
        vec3 ln = normalize(vLocalNormal);
        vec3 cell = floor(vLocalPos - ln * 0.02);
        float vh = voxHash(cell + 17.0);
        vec3 f = fract(vLocalPos);
        vec3 e = min(f, 1.0 - f);
        vec3 an = abs(ln);
        float edgeDist = min(
            an.x > 0.5 ? 1.0 : e.x,
            min(an.y > 0.5 ? 1.0 : e.y, an.z > 0.5 ? 1.0 : e.z)
        );
        float aa = max(fwidth(vLocalPos.x), max(fwidth(vLocalPos.y), fwidth(vLocalPos.z)));
        float detail = clamp(1.15 - aa * 1.2, 0.0, 1.0);
        float seamLine = 1.0 - smoothstep(0.0, 0.10, edgeDist);
        float vary = mix(1.0, 0.93 + 0.14 * vh, detail);
        float seam = mix(1.0, 0.82, seamLine * detail);
        albedo *= vary * seam;
    }

    vec3 l = normalize(uLightDir);
    float ndl = max(dot(n, l), 0.0);
    // Soft wrap lighting — bright, sunlit, never a harsh lambert cut
    float wrap = ndl * 0.68 + 0.32;

    // --- Crisp directional shadow map (PCF 3x3, slope-scaled bias) -----
    float shadow = 1.0;
    if (uHasShadow > 0.5) {
        vec4 sc = uLightVP * vec4(vWorldPos, 1.0);
        vec3 proj = sc.xyz / sc.w * 0.5 + 0.5;
        if (proj.x > 0.002 && proj.x < 0.998 && proj.y > 0.002 && proj.y < 0.998 &&
            proj.z < 0.999) {
            float bias = 0.0016 + 0.0040 * (1.0 - ndl);
            float sum = 0.0;
            for (int ix = -1; ix <= 1; ix++) {
                for (int iy = -1; iy <= 1; iy++) {
                    vec3 o = vec3(float(ix), float(iy), 0.0) * uShadowTexel * 0.85;
                    sum += shadowTap(proj + o, bias);
                }
            }
            shadow = mix(1.0, sum / 9.0, uShadowStrength);
        }
    }

    // --- Sunlit lighting: bright sky fill + strong warm sun --------------
    vec3 skyFill = uSkyTint * 0.56 + vec3(0.12, 0.13, 0.15);
    vec3 ambientLight = skyFill * uAmbient;
    vec3 sunLight = uLightColor * (0.32 + 0.68 * wrap) * shadow;
    vec3 lit = albedo * (ambientLight + sunLight);
    lit += albedo * max(n.y, 0.0) * 0.05;

    // Breathing emissive (campfires)
    float breathe = 0.82 + 0.18 * sin(uTime * 2.1);
    vec3 emissive = uEmissive * (uEmissiveBoost * breathe);

    vec3 color = lit + emissive;
    float alpha = clamp(vColor.a * uAlpha, 0.0, 1.0);
    fragColor = vec4(color, alpha);
}
""".trimIndent()

    /**
     * Dedicated mobile-friendly water pass:
     *  - no shadow-map PCF loop, no voxel-detail hash, no discard/branching
     *  - mediump fragment math (world-space coords are small and stable)
     *  - one texture lookup into the precomputed downscaled terrain field
     *    (R = basin depth, G = shore proximity) for bright shallow shoreline
     *    and deeper blue basins — precomputed once per seed, not per frame
     *  - animated ripple at render rate so a slower 15–30 Hz sim tick still
     *    reads as continuously flowing water
     * Vertex stays highp: local voxel positions reach ~2000 units.
     */
    val WATER_VERTEX = """
#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;

uniform mat4 uMvp;
uniform mat4 uModel;
uniform vec2 uInvWorldSize;

out vec3 vWorldPos;
out vec3 vNormal;
out vec4 vColor;
out vec2 vFieldUv;

void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vWorldPos = world.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vColor = aColor;
    vFieldUv = aPos.xz * uInvWorldSize;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
""".trimIndent()

    val WATER_FRAGMENT = """
#version 300 es
precision mediump float;

in vec3 vWorldPos;
in vec3 vNormal;
in vec4 vColor;
in vec2 vFieldUv;

uniform vec3 uLightDir;
uniform vec3 uLightColor;
uniform float uAmbient;
uniform vec3 uSkyTint;
uniform float uTime;
uniform float uAlpha;
uniform float uFieldOn;
uniform sampler2D uWaterField;

out vec4 fragColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 l = normalize(uLightDir);
    float ndl = max(dot(n, l), 0.0);
    float wrap = ndl * 0.68 + 0.32;

    // Precomputed downscaled field: R = basin depth, G = shore proximity.
    vec3 field = texture(uWaterField, vFieldUv).rgb * uFieldOn;
    float depth = field.r;
    float shore = field.g;

    // Bright sunlit tabletop water: turquoise near shores, rich blue deeper.
    vec3 deepColor = vColor.rgb;
    vec3 shallowColor = vec3(0.30, 0.72, 0.94);
    vec3 albedo = mix(deepColor, shallowColor, shore * 0.62);
    albedo *= mix(1.0, 0.86, depth);

    vec3 skyFill = uSkyTint * 0.56 + vec3(0.12, 0.13, 0.15);
    vec3 ambientLight = skyFill * uAmbient;
    vec3 sunLight = uLightColor * (0.32 + 0.68 * wrap);
    vec3 lit = albedo * (ambientLight + sunLight);

    // Shader-driven flow ripple (visual interpolation between slow sim ticks)
    float w1 = sin(vWorldPos.x * 21.0 + vWorldPos.z * 17.0 + uTime * 2.1);
    float w2 = cos(vWorldPos.z * 24.0 - vWorldPos.x * 19.0 - uTime * 1.7);
    float shimmer = (w1 + w2) * 0.5;
    lit += vec3(0.05, 0.13, 0.18) * shimmer;
    lit += uLightColor * (pow(max(shimmer, 0.0), 8.0) * 0.28);
    lit += vec3(0.02, 0.08, 0.10) * 0.25;

    fragColor = vec4(lit, clamp(vColor.a * uAlpha, 0.0, 1.0));
}
""".trimIndent()

    /** Depth-only pass used to render the directional shadow map. */
    val SHADOW_VERTEX = """
#version 300 es
layout(location = 0) in vec3 aPos;
uniform mat4 uMvp;
void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
}
""".trimIndent()

    val SHADOW_FRAGMENT = """
#version 300 es
precision mediump float;
void main() {
}
""".trimIndent()

    val CAMERA_VERTEX = """
#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
""".trimIndent()

    val CAMERA_FRAGMENT = """
#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vUv;
uniform samplerExternalOES uCameraTex;
out vec4 fragColor;
void main() {
    vec4 c = texture(uCameraTex, vUv);
    // Force opaque — external OES alpha is not meaningful and can wash the feed.
    fragColor = vec4(c.rgb, 1.0);
}
""".trimIndent()

    /**
     * Fullscreen sky: reconstructs a world-space view ray from NDC and shades
     * a bright day-cycle gradient with sun glow + night stars. NON-AR only.
     */
    val SKY_VERTEX = """
#version 300 es
layout(location = 0) in vec2 aPos;
uniform mat4 uInvViewProj;
out vec3 vRayDir;
void main() {
    vec4 near = uInvViewProj * vec4(aPos, -1.0, 1.0);
    vec4 far  = uInvViewProj * vec4(aPos,  1.0, 1.0);
    near /= near.w;
    far  /= far.w;
    vRayDir = far.xyz - near.xyz;
    gl_Position = vec4(aPos, 0.9999, 1.0);
}
""".trimIndent()

    val SKY_FRAGMENT = """
#version 300 es
precision mediump float;
in vec3 vRayDir;
uniform vec3 uSkyTint;
uniform vec3 uLightDir;
uniform vec3 uLightColor;
uniform float uAmbient;
uniform float uTime;
out vec4 fragColor;

float hash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

void main() {
    vec3 rd = normalize(vRayDir);
    float h = clamp(rd.y * 0.5 + 0.5, 0.0, 1.0);

    vec3 zenith  = uSkyTint * vec3(0.34, 0.60, 1.05);
    vec3 horizon = mix(uSkyTint, vec3(1.0, 0.98, 0.92), 0.35) + vec3(0.04, 0.03, 0.02);
    vec3 col = mix(horizon, zenith, smoothstep(0.02, 0.62, h));

    // Ground-side haze so the lower hemisphere is not a hard cut
    if (rd.y < 0.0) {
        vec3 ground = uSkyTint * vec3(0.55, 0.65, 0.75);
        col = mix(col, ground, smoothstep(0.0, -0.35, rd.y));
    }

    // Sun / moon glow along the day-cycle light direction
    vec3 sunDir = normalize(uLightDir);
    float sun = max(dot(rd, sunDir), 0.0);
    col += uLightColor * pow(sun, 32.0) * 0.65;
    col += uLightColor * pow(sun, 6.0) * 0.14;

    // Sparse stars once the sky is dim
    float night = 1.0 - smoothstep(0.18, 0.52, uAmbient);
    if (night > 0.02 && rd.y > 0.02) {
        vec3 cell = floor(rd * 90.0);
        float s = hash13(cell);
        float twinkle = 0.55 + 0.45 * sin(uTime * 1.7 + s * 40.0);
        float star = smoothstep(0.992, 1.0, s) * night * smoothstep(0.02, 0.3, rd.y);
        col += vec3(0.85, 0.9, 1.0) * star * twinkle;
    }

    fragColor = vec4(col, 1.0);
}
""".trimIndent()

    val RETICLE_VERTEX = """
#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;
uniform mat4 uMvp;
uniform mat4 uModel;
out vec4 vColor;
void main() {
    vColor = aColor;
    gl_Position = uMvp * uModel * vec4(aPos, 1.0);
}
""".trimIndent()

    val RETICLE_FRAGMENT = """
#version 300 es
precision mediump float;
in vec4 vColor;
uniform float uTime;
uniform float uAlpha;
out vec4 fragColor;
void main() {
    float pulse = 0.75 + 0.25 * sin(uTime * 2.4);
    fragColor = vec4(vColor.rgb * pulse, vColor.a * uAlpha);
}
""".trimIndent()
}
