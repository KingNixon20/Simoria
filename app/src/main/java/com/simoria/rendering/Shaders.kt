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
/** 1 = freeze the campfire breathe (clouds); 0 = pulse (default). */
uniform float uEmitSteady;
uniform float uAlpha;
uniform float uTime;
uniform float uVoxelTerrain;
uniform float uWoodGrain;
uniform float uWoodScale;
uniform float uUseWoodTex;
uniform sampler2D uWoodTex;

uniform sampler2D uShadowMap;
uniform mat4 uLightVP;
uniform float uShadowStrength;
uniform float uShadowTexel;
uniform float uShadowTaps;
uniform float uHasShadow;

uniform vec3 uCamPos;
uniform vec3 uFogColor;
uniform float uFogDensity;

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
        // One vec3 derivative group instead of three scalar fwidth calls.
        vec3 fw = fwidth(vLocalPos);
        float aa = max(fw.x, max(fw.y, fw.z));
        float detail = clamp(1.15 - aa * 1.2, 0.0, 1.0);
        // Distant / sub-pixel voxels: vary and seam both collapse to 1, so
        // skip the hash, fract and edge work entirely (the common case for
        // anything past the near field).
        if (detail > 0.01) {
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
            float seamLine = 1.0 - smoothstep(0.0, 0.10, edgeDist);
            float vary = mix(1.0, 0.93 + 0.14 * vh, detail);
            float seam = mix(1.0, 0.82, seamLine * detail);
            albedo *= vary * seam;
        }
    }

    // --- Antique wood grain (table pass only) ----------------------------
    if (uWoodGrain > 0.5) {
        vec3 q = vLocalPos;
        vec3 an = abs(normalize(vLocalNormal));
        float along;
        float across;
        if (an.y > 0.5) { along = q.x; across = q.z; }
        else if (an.x > 0.5) { along = q.z; across = q.y; }
        else { along = q.x; across = q.y; }
        float normAcross = across * uWoodScale;
        float normAlong = along * uWoodScale;
        float warp = sin(normAcross * 34.0 + sin(normAlong * 9.0) * 1.8);
        float grain = 0.5 + 0.5 * sin(normAlong * 120.0 + warp * 3.0 + normAcross * 17.0);
        float ring = smoothstep(0.22, 0.85, grain);
        float plank;
        if (an.y > 0.5) {
            float p = fract(normAcross * 13.0);
            plank = smoothstep(0.0, 0.055, min(p, 1.0 - p));
        } else {
            float p = fract(normAcross * 8.0);
            plank = 0.55 + 0.45 * smoothstep(0.0, 0.06, min(p, 1.0 - p));
        }
        if (uUseWoodTex > 0.5) {
            // Triplanar HD wood scan (CC0 ambientCG Wood066): grain runs
            // along the long axis on the tabletop and vertically on legs/rims.
            vec2 wuv;
            if (an.y > 0.5) wuv = q.xz * uWoodScale;
            else if (an.x > 0.5) wuv = vec2(q.y, q.z) * uWoodScale;
            else wuv = vec2(q.y, q.x) * uWoodScale;
            wuv *= 2.4;
            vec3 tex = texture(uWoodTex, wuv).rgb;
            // Keep the piece-to-piece antique tinting from the vertex colours
            // (lighter cap lip, darker molding) while using the scanned grain.
            vec3 rel = clamp(albedo / vec3(0.35, 0.225, 0.13), 0.48, 1.42);
            albedo = tex * rel * 1.32;
            // Subtle plank seams still break up the top surface.
            albedo *= mix(0.80, 1.0, plank);
        } else {
            albedo *= (0.82 + 0.26 * ring) * mix(0.62, 1.0, plank);
        }
    }

    vec3 l = normalize(uLightDir);
    float ndl = max(dot(n, l), 0.0);
    // Tighter wrap than the old 0.68/0.32: backfaces keep only a sliver of
    // sun so shade reads as shade instead of a uniform wash.
    float wrap = ndl * 0.84 + 0.16;

    // --- Crisp directional shadow map (preset-sized PCF, slope-scaled bias) --
    // uShadowTaps comes from PerfPreset: 1 tap on LOW (one lookup), 4 taps
    // on BAL (2x2 PCF), 9 taps on HIGH (3x3 PCF). Kernels share a wider
    // ±1.7 texel footprint so shadows feel larger and softer; the preset only
    // changes how many taps fill that footprint.
    //
    // Every kernel is fully unrolled: dynamic-bound loops around texture
    // fetches stall mobile fragment schedulers (and prevent the compiler
    // from interleaving the taps).
    float shadow = 1.0;
    if (uHasShadow > 0.5) {
        vec4 sc = uLightVP * vec4(vWorldPos, 1.0);
        vec3 proj = sc.xyz / sc.w * 0.5 + 0.5;
        if (proj.x > 0.002 && proj.x < 0.998 && proj.y > 0.002 && proj.y < 0.998 &&
            proj.z < 0.999) {
            float bias = 0.0009 + 0.0028 * (1.0 - ndl);
            float sum;
            float taps;
            if (uShadowTaps < 1.5) {
                sum = shadowTap(proj, bias);
                taps = 1.0;
            } else if (uShadowTaps < 6.0) {
                // Unrolled 2×2 PCF on a ±1.7 texel footprint.
                vec2 o = vec2(uShadowTexel * 1.7);
                sum = shadowTap(proj + vec3(-o.x, -o.y, 0.0), bias)
                    + shadowTap(proj + vec3( o.x, -o.y, 0.0), bias)
                    + shadowTap(proj + vec3(-o.x,  o.y, 0.0), bias)
                    + shadowTap(proj + vec3( o.x,  o.y, 0.0), bias);
                taps = 4.0;
            } else {
                // Unrolled 3×3 PCF, same wider footprint — corners reach
                // ±1.7 texels so the penumbra reads as a real shadow edge.
                vec2 o = vec2(uShadowTexel * 1.7);
                sum = shadowTap(proj, bias)
                    + shadowTap(proj + vec3(-o.x, -o.y, 0.0), bias)
                    + shadowTap(proj + vec3( o.x, -o.y, 0.0), bias)
                    + shadowTap(proj + vec3(-o.x,  o.y, 0.0), bias)
                    + shadowTap(proj + vec3( o.x,  o.y, 0.0), bias)
                    + shadowTap(proj + vec3(-o.x, 0.0, 0.0), bias)
                    + shadowTap(proj + vec3( o.x, 0.0, 0.0), bias)
                    + shadowTap(proj + vec3(0.0, -o.y, 0.0), bias)
                    + shadowTap(proj + vec3(0.0,  o.y, 0.0), bias);
                taps = 9.0;
            }
            shadow = mix(1.0, sum / taps, uShadowStrength);
        }
    }

    // --- Sunlit lighting: directional key + cool sky fill + warm bounce ----
    // Ambient is deliberately lean (and further attenuated inside shadow) so
    // the sun carries the image: lit faces pop, shaded faces fall into a cool
    // blue-grey instead of staying bleached at mid-grey.
    vec3 vDir = normalize(uCamPos - vWorldPos);
    float hemi = n.y * 0.5 + 0.5;
    vec3 skyFill = uSkyTint * 0.34 + vec3(0.05, 0.06, 0.09);
    vec3 ambientLight = skyFill * uAmbient * (0.40 + 0.80 * hemi);
    ambientLight += vec3(0.05, 0.038, 0.028) * uAmbient * (1.0 - hemi) * 0.45;
    // Skylight is occluded too — shade gets roughly half the fill of lit air.
    ambientLight *= mix(0.42, 1.0, shadow);
    // Stronger key: low floor, steep ramp with N·L.
    vec3 sunLight = uLightColor * (0.10 + 1.05 * wrap) * shadow;
    // Cool the sun very slightly in shadow so the terminator reads warm/cool.
    sunLight = mix(uLightColor * 0.04 * uAmbient, sunLight, shadow);
    vec3 lit = albedo * (ambientLight + sunLight);

    vec3 hv = normalize(l + vDir);
    float spec = pow(max(dot(n, hv), 0.0), 56.0);
    float specAmt = uVoxelTerrain > 0.5 ? 0.12 : 0.24;
    lit += uLightColor * spec * specAmt * shadow * step(0.02, ndl);
    float rim = pow(1.0 - max(dot(n, vDir), 0.0), 3.5);
    lit += (uSkyTint * 0.40 + vec3(0.14, 0.18, 0.28)) * rim * 0.14 * uAmbient * (0.35 + 0.65 * shadow);

    // Breathing emissive (campfires). Clouds pass uEmitSteady=1 so their
    // white lift stays constant instead of pulsing.
    float pulse = 0.82 + 0.18 * sin(uTime * 2.1);
    float breathe = mix(pulse, 1.0, clamp(uEmitSteady, 0.0, 1.0));
    vec3 emissive = uEmissive * (uEmissiveBoost * breathe);

    vec3 color = lit + emissive;

    // Gentle filmic knee: compresses the sun's hottest hits so albedo stops
    // clipping to white (the "bleached" look) while leaving midtones alone.
    color = color / (1.0 + max(color - vec3(0.85), vec3(0.0)) * 0.55);

    // --- Distance fog: aerial perspective toward the horizon haze --------
    float fogDist = length(vWorldPos - uCamPos);
    float fog = 1.0 - exp(-fogDist * fogDist * uFogDensity * uFogDensity);
    color = mix(color, uFogColor, clamp(fog, 0.0, 0.70));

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
uniform vec3 uCamPos;
uniform vec3 uFogColor;
uniform float uFogDensity;

out vec4 fragColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 l = normalize(uLightDir);
    float ndl = max(dot(n, l), 0.0);
    // Match the terrain pass: tighter wrap so shaded water stays saturated.
    float wrap = ndl * 0.84 + 0.16;

    // Precomputed downscaled field: R = basin depth, G = shore proximity.
    vec3 field = texture(uWaterField, vFieldUv).rgb * uFieldOn;
    float depth = field.r;
    float shore = field.g;

    // Bright sunlit tabletop water: turquoise near shores, rich blue deeper.
    vec3 deepColor = vColor.rgb;
    vec3 shallowColor = vec3(0.30, 0.72, 0.94);
    vec3 albedo = mix(deepColor, shallowColor, shore * 0.62);
    albedo *= mix(1.0, 0.86, depth);

    // Lean hemispheric fill — same coefficients as the scene shader so water
    // never reads as a brighter, flatter plate next to the terrain.
    vec3 vDir = normalize(uCamPos - vWorldPos);
    float hemi = n.y * 0.5 + 0.5;
    vec3 skyFill = uSkyTint * 0.34 + vec3(0.05, 0.06, 0.09);
    vec3 ambientLight = skyFill * uAmbient * (0.40 + 0.80 * hemi);
    vec3 sunLight = uLightColor * (0.10 + 1.05 * wrap);
    vec3 lit = albedo * (ambientLight + sunLight);

    // Shader-driven flow ripple (visual interpolation between slow sim ticks)
    float w1 = sin(vWorldPos.x * 21.0 + vWorldPos.z * 17.0 + uTime * 2.1);
    float w2 = cos(vWorldPos.z * 24.0 - vWorldPos.x * 19.0 - uTime * 1.7);
    float shimmer = (w1 + w2) * 0.5;
    lit += vec3(0.04, 0.10, 0.15) * shimmer;
    lit += uLightColor * (pow(max(shimmer, 0.0), 8.0) * 0.22);
    lit += vec3(0.015, 0.06, 0.08) * 0.25;

    // Sun glint: tight Blinn sparkle off the ripple-perturbed surface.
    vec3 hv = normalize(l + vDir);
    float glint = pow(max(dot(n, hv), 0.0), 72.0);
    lit += uLightColor * glint * 0.30;

    // Same filmic knee as terrain — keeps glints from clipping to paper white.
    lit = lit / (1.0 + max(lit - vec3(0.85), vec3(0.0)) * 0.55);

    // Distance fog (matches the terrain pass).
    float fogDist = length(vWorldPos - uCamPos);
    float fog = 1.0 - exp(-fogDist * fogDist * uFogDensity * uFogDensity);
    lit = mix(lit, uFogColor, clamp(fog, 0.0, 0.70));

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
     * Fullscreen sky vertex: reconstructs a world-space view ray from NDC
     * (used by the outdoor gradient). World-Table mode draws a 3D room mesh
     * instead. NON-AR only.
     */
    val SKY_VERTEX = """
#version 300 es
layout(location = 0) in vec2 aPos;
uniform mat4 uInvViewProj;
out vec3 vRayDir;
out vec2 vNdc;
void main() {
    vec4 near = uInvViewProj * vec4(aPos, -1.0, 1.0);
    vec4 far  = uInvViewProj * vec4(aPos,  1.0, 1.0);
    near /= near.w;
    far  /= far.w;
    vRayDir = far.xyz - near.xyz;
    vNdc = aPos;
    gl_Position = vec4(aPos, 0.9999, 1.0);
}
""".trimIndent()

    /**
     * Fullscreen outdoor sky (open WORLD mode only). World Table draws a
     * true 3D low-poly room mesh instead (see [ROOM_MESH_VERTEX]).
     */
    val SKY_FRAGMENT = """
#version 300 es
precision highp float;
in vec3 vRayDir;
in vec2 vNdc;

uniform vec3 uSkyTint;
uniform float uAmbient;

out vec4 fragColor;

void main() {
    vec3 rd = normalize(vRayDir);
    float day01 = clamp(uAmbient, 0.0, 1.15);
    float h = clamp(rd.y * 0.5 + 0.5, 0.0, 1.0);
    vec3 horizon = mix(vec3(0.62, 0.70, 0.82), vec3(0.92, 0.78, 0.58), 0.35 + 0.25 * day01);
    vec3 zenith = mix(vec3(0.12, 0.18, 0.32), vec3(0.28, 0.48, 0.78), day01);
    vec3 hdr = mix(horizon, zenith, smoothstep(0.48, 1.0, h));
    float sun = pow(max(rd.y, 0.0), 2.0) * 0.12 + pow(max(dot(rd, normalize(vec3(0.35, 0.55, 0.45))), 0.0), 18.0) * 0.45;
    hdr += vec3(1.0, 0.92, 0.72) * sun * (0.35 + 0.65 * day01);
    hdr *= mix(0.55, 1.0, day01);
    hdr *= uSkyTint;

    // Soft warm-dark vignette — guides the eye onto the scene centre.
    float vig = 1.0 - smoothstep(0.62, 1.42, length(vNdc * vec2(1.0, 0.9)));
    hdr *= vec3(mix(0.74, 1.0, vig), mix(0.73, 1.0, vig), mix(0.72, 1.0, vig));

    fragColor = vec4(hdr, 1.0);
}
""".trimIndent()

    /**
     * Low-poly study-room mesh (NON-AR World Table). Vertex colours carry the
     * painted palette; lighting is a warm interior key from the window wall
     * plus a floor-lamp pool — no shadow map, no outdoor sun.
     */
    val ROOM_MESH_VERTEX = """
#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec3 vNormal;
out vec4 vColor;
out vec3 vWorldPos;

void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vWorldPos = world.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vColor = aColor;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
""".trimIndent()

    val ROOM_MESH_FRAGMENT = """
#version 300 es
precision highp float;

in vec3 vNormal;
in vec4 vColor;
in vec3 vWorldPos;

uniform float uAmbient;
uniform vec3 uCamPos;
uniform vec3 uSkyTint;

out vec4 fragColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 albedo = vColor.rgb;

    // Hemispheric interior ambient: warm from the ceiling, cooler at the floor.
    float hemi = n.y * 0.5 + 0.5;
    vec3 ambLow = vec3(0.22, 0.21, 0.24);
    vec3 ambHigh = vec3(0.58, 0.54, 0.48);
    vec3 ambient = mix(ambLow, ambHigh, hemi) * mix(0.55, 1.15, clamp(uAmbient, 0.0, 1.2));

    // Window key from +Z (afternoon sun through the study window).
    vec3 keyDir = normalize(vec3(-0.28, 0.55, 1.0));
    float ndl = max(dot(n, keyDir), 0.0);
    float wrap = ndl * 0.78 + 0.22;
    vec3 key = vec3(1.0, 0.90, 0.72) * wrap * (0.35 + 0.55 * clamp(uAmbient, 0.0, 1.2));

    // Floor-lamp pool near the reading corner.
    vec3 lampPos = vec3(2.48, 0.85, -2.30);
    vec3 toLamp = lampPos - vWorldPos;
    float lampD2 = max(dot(toLamp, toLamp), 0.04);
    float lamp = 1.0 / (1.0 + lampD2 * 1.65);
    float lampNdl = max(dot(n, normalize(toLamp)), 0.0);
    vec3 lampLit = vec3(1.0, 0.72, 0.42) * lamp * (0.35 + 0.65 * lampNdl) * 0.85;

    // Cool fill creeping into corners far from the window.
    float fromWin = length(vWorldPos - vec3(-0.5, 1.2, 3.2));
    float cool = smoothstep(2.8, 7.0, fromWin);
    vec3 fill = mix(vec3(1.0), vec3(0.92, 0.95, 1.04), cool * 0.45);

    vec3 lit = albedo * (ambient + key) * fill + albedo * lampLit;

    // Window glow spill onto nearby surfaces.
    vec2 wc = vec2(vWorldPos.x + 0.5, vWorldPos.y - 1.2);
    float glow = exp(-dot(wc, wc) * 0.22) * step(0.0, vWorldPos.z);
    lit += vec3(1.0, 0.88, 0.64) * glow * 0.16 * clamp(uAmbient, 0.0, 1.2) * albedo;

    // Gentle filmic knee + slight desaturation so the room stays calm.
    lit = lit / (1.0 + max(lit - vec3(0.82), vec3(0.0)) * 0.50);
    float lum = dot(lit, vec3(0.299, 0.587, 0.114));
    lit = mix(vec3(lum), lit, 0.92);
    lit *= uSkyTint * vec3(1.04, 1.01, 0.98);

    // Screen-edge vignette (guides the eye onto the tabletop).
    float vr = length(vWorldPos - uCamPos);
    float vig = 1.0 - smoothstep(2.2, 5.5, vr) * 0.18;
    lit *= vig;

    fragColor = vec4(lit, 1.0);
}
""".trimIndent()

    /**
     * Shared fullscreen quad vertex for the room-blur chain: UV is derived
     * from the NDC position, so the existing position-only sky quad VAO can
     * be reused (no extra buffers).
     */
    val ROOM_QUAD_VERTEX = """
#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
""".trimIndent()

    /**
     * One separable Gaussian blur tap (5-tap linear-sampled kernel, weights
     * sum to 1). `uTexel` = direction × texel size × step scale; run twice
     * (horizontal then vertical) for a cheap isotropic blur.
     */
    val ROOM_BLUR_FRAGMENT = """
#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform vec2 uTexel;
out vec4 fragColor;
void main() {
    vec3 c = texture(uTex, vUv).rgb * 0.227027;
    c += (texture(uTex, vUv + uTexel * 1.3846).rgb +
          texture(uTex, vUv - uTexel * 1.3846).rgb) * 0.3162162;
    c += (texture(uTex, vUv + uTexel * 3.2308).rgb +
          texture(uTex, vUv - uTexel * 3.2308).rgb) * 0.0702703;
    fragColor = vec4(c, 1.0);
}
""".trimIndent()

    /** Blit the blurred low-res room back over the frame (opaque). */
    val ROOM_COMPOSITE_FRAGMENT = """
#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
out vec4 fragColor;
void main() {
    fragColor = vec4(texture(uTex, vUv).rgb, 1.0);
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

    /**
     * Atmosphere VOLUME over the diorama: a dome — the top half of an
     * ellipsoid whose footprint ends at the terrain border and whose base
     * ring sits on the tray floor. The mesh only supplies one fragment per
     * covered pixel (the wall the ray enters through); the fragment then
     * integrates a soft-bottomed haze density along the analytic ray–
     * ellipsoid chord and resolves it with Beer–Lambert alpha. Tangent rays
     * get vanishing chords, so every silhouette edge dissolves gradually —
     * a volume of air, not a soap bubble. Local voxel coordinates; drawn
     * with the island model matrix before the opaque map.
     */
    val ATMO_VERTEX = """
#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec3 vWorldPos;
out vec3 vNormal;
out vec3 vLocalPos;

void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vWorldPos = world.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vLocalPos = aPos;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
""".trimIndent()

    val ATMO_FRAGMENT = """
#version 300 es
precision highp float;

in vec3 vWorldPos;
in vec3 vNormal;
in vec3 vLocalPos;

uniform vec3 uCamPos;
uniform vec3 uCamLocal;
uniform vec3 uLightDir;
uniform vec3 uLightColor;
uniform float uAmbient;
uniform vec3 uAtmoR;
uniform vec3 uAtmoCenter;
uniform float uAtmoStrength;

out vec4 fragColor;

void main() {
    vec3 n = normalize(vNormal);

    // Local-space eye ray (model = rotate + uniform scale + translate).
    vec3 toFrag = vLocalPos - uCamLocal;
    float dd = dot(toFrag, toFrag);
    if (dd < 1e-12) discard;
    vec3 rd = toFrag * inversesqrt(dd);
    vec3 ro = uCamLocal;

    // Keep only the wall the ray ENTERS the volume through: the near wall
    // from outside, the exit wall when the eye is inside. Every pixel the
    // volume projects onto gets exactly one fragment, so the chord integral
    // below is applied once (no double-blend with the far wall).
    float camR = length((ro - uAtmoCenter) / uAtmoR);
    float facing = dot(n, normalize(vWorldPos - uCamPos));
    bool keep = camR > 1.0 ? (facing < 0.0) : (facing > 0.0);
    if (!keep) discard;

    // Analytic ray–ellipsoid chord in local space.
    vec3 inv = 1.0 / uAtmoR;
    vec3 oc = (ro - uAtmoCenter) * inv;
    vec3 nd = rd * inv;
    float a = dot(nd, nd);
    float b = 2.0 * dot(oc, nd);
    float c = dot(oc, oc) - 1.0;
    float disc = b * b - 4.0 * a * c;
    if (disc <= 0.0) discard;
    float sq = sqrt(disc);
    float t0 = max((-b - sq) / (2.0 * a), 0.0);
    float t1 = (-b + sq) / (2.0 * a);
    if (t1 <= t0) discard;

    // Fixed-step midpoint integration of the haze layer: densest at the tray
    // floor and thinning with altitude, so the dome reads as air sitting on
    // the map rather than a bubble around it. No band or graze terms — those
    // brightened the tangent rim and made the shell read as a bubble.
    const int STEPS = 7;
    float dt = (t1 - t0) / float(STEPS);
    float ry = uAtmoR.y;
    float sumD = 0.0;
    vec3 colW = vec3(0.0);
    for (int i = 0; i < STEPS; i++) {
        vec3 sp = ro + rd * (t0 + (float(i) + 0.5) * dt);
        float hn = clamp((sp.y - uAtmoCenter.y + ry) / (2.0 * ry), 0.0, 1.0);
        float d = smoothstep(0.0, 0.15, hn) * exp(-hn * 2.4);
        sumD += d;
        colW += mix(vec3(0.74, 0.82, 0.94), vec3(0.42, 0.60, 0.90),
                    smoothstep(0.25, 0.85, hn)) * d;
    }
    float dens = sumD * dt;

    // Beer–Lambert opacity scaled by chord length (local rx reference).
    float optical = dens / uAtmoR.x * uAtmoStrength;
    float alpha = clamp(1.0 - exp(-optical), 0.0, 0.75);

    float dayF = clamp(uAmbient, 0.15, 1.2);
    vec3 col = colW / max(sumD, 1e-4);
    col *= 0.32 + 0.78 * dayF;
    // Forward sun scattering brightens the air toward the sun.
    vec3 v = normalize(vWorldPos - uCamPos);
    float sunGlow = pow(max(dot(v, normalize(uLightDir)), 0.0), 5.0);
    col += uLightColor * sunGlow * 0.45 * dayF;

    fragColor = vec4(col, alpha);
}
""".trimIndent()

    /**
     * Sunbeams: parallel volumetric shafts slanting along the sun direction
     * over the island. Vertex `aNormal` carries beam params (x = across
     * -1..1, y = along 0..1, z = seed); `aColor` is the sun tint with per
     * -beam weight in alpha. Additive blend, depth-tested against terrain.
     */
    val BEAM_VERTEX = """
#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec4 aColor;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec3 vParam;
out vec4 vTint;
out vec3 vWorldPos;

void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vWorldPos = world.xyz;
    vParam = aNormal;
    vTint = aColor;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
""".trimIndent()

    val BEAM_FRAGMENT = """
#version 300 es
precision highp float;

in vec3 vParam;
in vec4 vTint;
in vec3 vWorldPos;

uniform vec3 uCamPos;
uniform float uTime;
uniform float uBeamStrength;

out vec4 fragColor;

void main() {
    float across = vParam.x;
    float along = vParam.y;
    float seed = vParam.z;
    // Soft gaussian core across the shaft, faded at both ends. Wider core
    // and a longer tail than the first pass — the shafts were too faint
    // to read against the bright room/sky.
    float core = exp(-across * across * 4.0);
    float ends = smoothstep(0.0, 0.10, along) * (1.0 - smoothstep(0.58, 1.0, along));
    float shimmer = 0.82 + 0.18 * sin(uTime * 0.9 + along * 7.0 + seed * 6.2831);
    // Fade when the camera is about to fly through a shaft.
    float dist = length(vWorldPos - uCamPos);
    float nearFade = smoothstep(0.05, 0.25, dist);
    float a = core * ends * shimmer * nearFade * uBeamStrength * vTint.a;
    fragColor = vec4(vTint.rgb * a, a);
}
""".trimIndent()
}
