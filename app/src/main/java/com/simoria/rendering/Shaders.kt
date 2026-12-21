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
     * Fullscreen room backdrop: reconstructs a world-space view ray from NDC
     * (raymarched living-room interior). `vNdc` rides along for the soft
     * screen-edge vignette. NON-AR only.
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

    val SKY_FRAGMENT = """
#version 300 es
precision highp float;
in vec3 vRayDir;
in vec2 vNdc;

uniform vec3 uSkyTint;
uniform vec3 uLightDir;
uniform vec3 uLightColor;
uniform float uAmbient;
uniform float uTime;
uniform vec3 uCamPos;
uniform float uTableHalfX;
uniform float uTableHalfZ;

out vec4 fragColor;

// Tight study: walls sit close around the table (table half ≈ 0.91×0.49)
// so there is far less empty floor on every side than the old ±4.5 box.
const float ROOM_RX = 3.2;
const float ROOM_RZ = 3.2;
const float FLOOR_Y = -0.75;
const float CEIL_Y = 2.15;

// Muted warm study palette — low-chroma plaster/oak/linen so the colorful
// voxel map on the table stays the visual focus.
const vec3 PLASTER = vec3(0.87, 0.83, 0.74);
const vec3 SAGE_WALL = vec3(0.72, 0.75, 0.66);
const vec3 BASEBOARD = vec3(0.86, 0.83, 0.76);
const vec3 WALNUT = vec3(0.36, 0.26, 0.18);
const vec3 WALNUT_DK = vec3(0.26, 0.19, 0.13);
const vec3 LINEN = vec3(0.84, 0.79, 0.68);

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float boxHit(vec3 ro, vec3 invRd, vec3 mn, vec3 mx) {
    vec3 t0 = (mn - ro) * invRd;
    vec3 t1 = (mx - ro) * invRd;
    vec3 tsm = min(t0, t1);
    vec3 tbg = max(t0, t1);
    float tn = max(max(tsm.x, tsm.y), tsm.z);
    float tf = min(min(tbg.x, tbg.y), tbg.z);
    if (tf < max(tn, 0.0)) return 1e5;
    return tn > 0.001 ? tn : 1e5;
}

vec3 boxNormal(vec3 p, vec3 mn, vec3 mx) {
    if (abs(p.x - mn.x) < 0.003) return vec3(-1.0, 0.0, 0.0);
    if (abs(p.x - mx.x) < 0.003) return vec3(1.0, 0.0, 0.0);
    if (abs(p.y - mn.y) < 0.003) return vec3(0.0, -1.0, 0.0);
    if (abs(p.y - mx.y) < 0.003) return vec3(0.0, 1.0, 0.0);
    if (abs(p.z - mn.z) < 0.003) return vec3(0.0, 0.0, -1.0);
    return vec3(0.0, 0.0, 1.0);
}

// rd rides along only to rebuild the hit point; invRd is shared by every
// test so the per-box reciprocal setup is paid once per pixel, not ~20×.
void testBox(
    vec3 ro, vec3 rd, vec3 invRd, vec3 mn, vec3 mx, vec3 col,
    inout float bestT, inout vec3 bestCol, inout vec3 bestN
) {
    float t = boxHit(ro, invRd, mn, mx);
    if (t < bestT) {
        vec3 p = ro + rd * t;
        bestT = t;
        bestCol = col;
        bestN = boxNormal(p, mn, mx);
    }
}

void main() {
    vec3 ro = uCamPos;
    vec3 rd = normalize(vRayDir);
    vec3 safeRd = vec3(
        abs(rd.x) < 1e-4 ? (rd.x < 0.0 ? -1e-4 : 1e-4) : rd.x,
        abs(rd.y) < 1e-4 ? (rd.y < 0.0 ? -1e-4 : 1e-4) : rd.y,
        abs(rd.z) < 1e-4 ? (rd.z < 0.0 ? -1e-4 : 1e-4) : rd.z
    );
    vec3 invRd = 1.0 / safeRd;

    float tx = ((rd.x > 0.0 ? ROOM_RX : -ROOM_RX) - ro.x) / safeRd.x;
    float ty = ((rd.y > 0.0 ? CEIL_Y : FLOOR_Y) - ro.y) / safeRd.y;
    float tz = ((rd.z > 0.0 ? ROOM_RZ : -ROOM_RZ) - ro.z) / safeRd.z;
    if (tx <= 0.0) tx = 1e5;
    if (ty <= 0.0) ty = 1e5;
    if (tz <= 0.0) tz = 1e5;

    float tRoom = min(tx, min(ty, tz));
    vec3 p = ro + rd * tRoom;
    vec3 n;
    vec3 albedo;
    bool windowPane = false;
    bool isFloor = false;

    if (ty <= tx && ty <= tz) {
        n = rd.y < 0.0 ? vec3(0.0, 1.0, 0.0) : vec3(0.0, -1.0, 0.0);
        if (rd.y < 0.0) {
            isFloor = true;
            // Soft desaturated oak — warm but no longer a high-contrast plank.
            albedo = vec3(0.47, 0.37, 0.27);
            float row = floor(p.z * 3.4);
            float stagger = hash21(vec2(row, 7.3));
            float px = p.x * 0.75 + stagger * 1.7;
            float plankId = floor(px);
            float seamX = abs(fract(px + 0.5) - 0.5);
            float seamZ = abs(fract(p.z * 3.4 + 0.5) - 0.5);
            float seam = smoothstep(0.455, 0.5, max(seamX, seamZ));
            float tone = 0.88 + 0.22 * hash21(vec2(plankId, row));
            float grain = 0.95 + 0.05 * sin(px * 22.0 + p.z * 5.0 + stagger * 8.0);
            albedo *= tone * grain * (1.0 - 0.30 * seam);

            // Warm low-contrast rug under the table legs (terracotta/linen/sage).
            float rugHalfX = uTableHalfX + 1.05;
            float rugHalfZ = uTableHalfZ + 0.70;
            float rugX = abs(p.x) / rugHalfX;
            float rugZ = abs(p.z) / rugHalfZ;
            float rugD = max(rugX, rugZ);
            if (rugD < 1.0) {
                vec3 rugA = vec3(0.64, 0.48, 0.38);
                vec3 rugB = vec3(0.84, 0.78, 0.66);
                vec3 rugC = vec3(0.54, 0.58, 0.49);
                float rpx = p.x / rugHalfX * 2.35;
                float rpz = p.z / rugHalfZ * 1.90;
                float diamond = abs(fract((rpx + rpz) * 0.62) - 0.5) +
                                abs(fract((rpx - rpz) * 0.86) - 0.5);
                float motif = smoothstep(0.48, 0.56, diamond);
                vec3 rug = mix(rugA, rugB, motif * 0.30);
                float medallion = 1.0 - smoothstep(0.22, 0.30, max(rugX, rugZ) * 0.8);
                rug = mix(rug, rugC, medallion * 0.42);
                float border = smoothstep(0.80, 0.84, rugD) *
                               (1.0 - smoothstep(0.92, 0.95, rugD));
                rug = mix(rug, rugB, border * 0.55);
                albedo = mix(albedo, rug, 1.0 - smoothstep(0.975, 1.0, rugD));
            }

            vec2 q = vec2(max(abs(p.x) - uTableHalfX, 0.0),
                          max(abs(p.z) - uTableHalfZ, 0.0));
            float shadow = 1.0 - smoothstep(0.0, 0.40, length(q));
            albedo *= 1.0 - 0.42 * shadow;
        } else {
            // Warm off-white ceiling with a soft edge band at the walls.
            albedo = vec3(0.89, 0.87, 0.82);
            if (abs(p.x) > ROOM_RX - 0.28 || abs(p.z) > ROOM_RZ - 0.28) {
                albedo = vec3(0.85, 0.83, 0.77);
            }
        }
    } else {
        if (tx <= tz) {
            n = rd.x < 0.0 ? vec3(1.0, 0.0, 0.0) : vec3(-1.0, 0.0, 0.0);
        } else {
            n = rd.z < 0.0 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 0.0, -1.0);
        }
        float uWall = abs(n.x) > 0.5 ? p.z : p.x;

        // Warm plaster with a whisper of texture; the window wall gets a
        // muted sage accent so the shelf/print have a calm backdrop.
        albedo = PLASTER;
        albedo *= 0.98 + 0.02 * sin(uWall * 46.0);
        albedo *= 0.985 + 0.015 * hash21(vec2(floor(uWall * 23.0), floor(p.y * 23.0)));
        if (n.z > 0.5) {
            albedo = SAGE_WALL * (0.98 + 0.02 * sin(uWall * 40.0));
            albedo *= 0.99 + 0.01 * hash21(vec2(floor(uWall * 21.0), floor(p.y * 21.0)));
        }

        // Simple cream baseboard with a cap highlight and shoe line — no
        // heavy wainscot to fight the diorama for attention.
        if (p.y < FLOOR_Y + 0.14) {
            albedo = BASEBOARD * (0.97 + 0.03 * hash21(vec2(floor(uWall * 30.0), 3.7)));
            if (p.y > FLOOR_Y + 0.125) albedo *= 1.05;
            if (p.y < FLOOR_Y + 0.035) albedo *= 0.80;
        }

        if (n.z > 0.5) {
            float wx = p.x;
            float wy = p.y;
            if (wx > -2.35 && wx < 1.0 && wy > 0.42 && wy < 1.95) {
                bool frame = wx < -2.23 || wx > 0.88 || wy < 0.54 || wy > 1.83;
                bool mullion = abs(wx + 0.675) < 0.035 || abs(wy - 1.285) < 0.035;
                if (frame || mullion) {
                    albedo = WALNUT;
                } else {
                    float vy = clamp((wy - 0.54) / 1.49, 0.0, 1.0);
                    vec3 skyLow = vec3(1.0, 0.94, 0.80);
                    vec3 skyHigh = vec3(0.50, 0.68, 0.85);
                    albedo = mix(skyLow, skyHigh, smoothstep(0.05, 0.85, vy));
                    float hillBase = 0.72 + 0.06 * sin(wx * 3.1);
                    float hill = smoothstep(hillBase, hillBase + 0.04, wy);
                    albedo = mix(albedo, vec3(0.55, 0.66, 0.52), hill * 0.55);
                    windowPane = true;
                }
            }
            // Linen curtains + walnut rod (rod sits just under the lower ceiling).
            if (wy > 0.30 && wy < 2.00 &&
                ((wx > -2.80 && wx < -2.35) || (wx > 1.0 && wx < 1.45))) {
                float fold = 0.84 + 0.16 * sin(wx * 62.0);
                albedo = LINEN * fold;
            }
            if (wy > 2.00 && wy < 2.07 && wx > -2.90 && wx < 1.55) {
                albedo = WALNUT_DK;
            }
            if (wx > 1.15 && wx < 3.05 && wy > FLOOR_Y + 0.12 && wy < 2.05) {
                if (wx < 1.23 || wx > 2.97 || wy > 1.97) {
                    albedo = WALNUT;
                } else {
                    // Four-ish shelf rows; muted cohesive spines (linen,
                    // dusty blue, terracotta, forest, leather) with varied
                    // heights and occasional gaps showing the shelf back.
                    float sy = (wy - FLOOR_Y) * 2.1;
                    float shelfRow = floor(sy);
                    float inRow = fract(sy);
                    float bookPos = (wx - 1.25) * 9.5;
                    float bookId = floor(bookPos);
                    float bh = hash21(vec2(bookId, shelfRow));
                    float bookLine = fract(bookPos);
                    if (inRow < 0.075) {
                        albedo = WALNUT * 1.25;
                    } else {
                        float bookTop = 0.30 + 0.52 * bh;
                        if (bh > 0.13 && inRow < bookTop) {
                            float ci = floor(hash21(vec2(bookId + 47.0, shelfRow + 9.0)) * 5.0);
                            vec3 bcol = ci < 1.0 ? vec3(0.82, 0.78, 0.68)
                                      : ci < 2.0 ? vec3(0.45, 0.54, 0.63)
                                      : ci < 3.0 ? vec3(0.67, 0.45, 0.36)
                                      : ci < 4.0 ? vec3(0.33, 0.45, 0.34)
                                                 : vec3(0.53, 0.38, 0.27);
                            float spine = smoothstep(0.0, 0.12, bookLine) *
                                          (1.0 - smoothstep(0.88, 1.0, bookLine));
                            albedo = bcol * (0.80 + 0.20 * spine);
                        } else {
                            albedo = vec3(0.18, 0.15, 0.12);
                        }
                        // Bottom row: a short stack of two horizontal books.
                        if (shelfRow < 0.5 && wx > 1.29 && wx < 1.97 &&
                            inRow > 0.10 && inRow < 0.52) {
                            float band = floor((inRow - 0.10) / 0.14);
                            vec3 hcol = mod(band, 2.0) < 1.0
                                ? vec3(0.67, 0.45, 0.36) : vec3(0.45, 0.54, 0.63);
                            float edge = fract((inRow - 0.10) / 0.14);
                            albedo = hcol * (0.82 + 0.18 * smoothstep(0.0, 0.15, min(edge, 1.0 - edge)));
                        }
                    }
                    // Small ceramic vase on the third shelf.
                    vec2 vp = vec2((wx - 2.76) / 0.10, (wy - 0.84) / 0.13);
                    if (wy > 0.70 && wy < 1.00 && dot(vp, vp) < 1.0) {
                        albedo = vp.y > 0.40 ? vec3(0.70, 0.66, 0.60)
                                             : vec3(0.83, 0.79, 0.72);
                    }
                }
            }
        }

        if (n.x > 0.5) {
            float wz = p.z;
            float wy = p.y;
            // Clean framed minimalist print: cream matte, sage lower field,
            // terracotta sun disc — no busy landscape.
            if (wz > -1.70 && wz < 0.50 && wy > 0.55 && wy < 1.95) {
                bool frame = wz < -1.60 || wz > 0.40 || wy < 0.65 || wy > 1.85;
                if (frame) {
                    albedo = WALNUT_DK;
                } else {
                    albedo = vec3(0.92, 0.89, 0.81);
                    albedo = mix(albedo, vec3(0.58, 0.62, 0.52),
                                 1.0 - smoothstep(0.96, 1.0, wy));
                    float sun = 1.0 - smoothstep(0.13, 0.16,
                                length(vec2(wz + 0.60, wy - 1.42)));
                    albedo = mix(albedo, vec3(0.78, 0.52, 0.42), sun);
                    albedo = mix(albedo, vec3(0.45, 0.48, 0.42),
                                 1.0 - smoothstep(0.0, 0.012, abs(wy - 1.00)));
                }
            }
            // Minimalist wall clock: walnut rim, cream face.
            vec2 c = vec2(wz - 2.10, wy - 1.78);
            float cr = length(c);
            if (cr < 0.36) {
                if (cr > 0.30) {
                    albedo = WALNUT_DK;
                } else {
                    albedo = vec3(0.94, 0.91, 0.85);
                    float handA = atan(c.y, c.x);
                    float hourHand = 1.0 - smoothstep(0.0, 0.05, abs(sin(handA - 1.9)) * cr);
                    float minHand = 1.0 - smoothstep(0.0, 0.035, abs(sin(handA + 0.7)) * cr);
                    if (cr < 0.19 && hourHand + minHand > 0.75) {
                        albedo = vec3(0.25, 0.20, 0.16);
                    }
                }
            }
        }
    }

    float bestT = 1e5;
    vec3 fCol = vec3(0.0);
    vec3 fN = vec3(0.0);

    // --- Cluster pre-tests ------------------------------------------------
    // The furniture lives in three disjoint AABBs. Each ray pays one box
    // test per cluster and only runs the detailed boxes of the clusters it
    // can still reach before the current best hit: a pixel that misses all
    // three drops from ~20 box tests to 3, and one that lands on the lamp
    // or plant pays 6–8 instead of 20. A cluster hit at t >= bestT can only
    // contain members at t >= bestT too, so filtering is exact.
    const vec3 SOFA_MN = vec3(-3.14, FLOOR_Y, -2.46);
    const vec3 SOFA_MX = vec3(-1.70, FLOOR_Y + 0.98, 1.86);
    const vec3 LAMP_MN = vec3(2.18, FLOOR_Y, -2.68);
    const vec3 LAMP_MX = vec3(2.82, 1.62, -2.04);
    const vec3 PLANT_MN = vec3(-2.92, FLOOR_Y, -2.85);
    const vec3 PLANT_MX = vec3(-2.42, FLOOR_Y + 1.24, -2.35);

    // --- Grounded sofa (left wall): walnut legs, sage base, two cushions,
    // backrest against the wall, low arms — no single boxy slab. ----------
    // Pulled in for the tighter ±3.2 room (was set against the ±4.5 wall).
    if (boxHit(ro, invRd, SOFA_MN, SOFA_MX) < bestT) {
        vec3 uph = vec3(0.45, 0.49, 0.43);
        vec3 uphDk = vec3(0.40, 0.44, 0.39);
        vec3 cush = vec3(0.51, 0.55, 0.48);
        vec3 legW = vec3(0.27, 0.20, 0.14);
        testBox(ro, rd, invRd, vec3(-3.00, FLOOR_Y, -2.25), vec3(-2.86, FLOOR_Y + 0.10, -2.11),
                legW, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-3.00, FLOOR_Y, 1.61), vec3(-2.86, FLOOR_Y + 0.10, 1.75),
                legW, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-1.86, FLOOR_Y, -2.25), vec3(-1.72, FLOOR_Y + 0.10, -2.11),
                legW, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-1.86, FLOOR_Y, 1.61), vec3(-1.72, FLOOR_Y + 0.10, 1.75),
                legW, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-3.04, FLOOR_Y + 0.10, -2.30), vec3(-1.70, FLOOR_Y + 0.36, 1.70),
                uph, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-2.98, FLOOR_Y + 0.36, -2.24), vec3(-1.76, FLOOR_Y + 0.52, -0.30),
                cush, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-2.98, FLOOR_Y + 0.36, -0.22), vec3(-1.76, FLOOR_Y + 0.52, 1.64),
                cush, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-3.14, FLOOR_Y + 0.10, -2.34), vec3(-2.78, FLOOR_Y + 0.98, 1.74),
                uphDk, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-3.04, FLOOR_Y + 0.10, -2.46), vec3(-1.80, FLOOR_Y + 0.58, -2.30),
                uphDk, bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-3.04, FLOOR_Y + 0.10, 1.70), vec3(-1.80, FLOOR_Y + 0.58, 1.86),
                uphDk, bestT, fCol, fN);
        // Throw pillows (linen + terracotta) leaning on the backrest.
        testBox(ro, rd, invRd, vec3(-2.80, FLOOR_Y + 0.52, -1.55), vec3(-2.56, FLOOR_Y + 0.86, -1.05),
                vec3(0.84, 0.78, 0.66), bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-2.80, FLOOR_Y + 0.52, 0.35), vec3(-2.56, FLOOR_Y + 0.84, 0.90),
                vec3(0.68, 0.46, 0.37), bestT, fCol, fN);
    }

    // --- Corner reading lamp (walnut pole/base, warm linen shade) --------
    if (boxHit(ro, invRd, LAMP_MN, LAMP_MX) < bestT) {
        testBox(ro, rd, invRd, vec3(2.46, FLOOR_Y, -2.42), vec3(2.54, 1.22, -2.34),
                vec3(0.32, 0.24, 0.17), bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(2.18, 1.22, -2.68), vec3(2.82, 1.62, -2.04),
                vec3(0.92, 0.84, 0.68), bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(2.18, FLOOR_Y, -2.68), vec3(2.82, FLOOR_Y + 0.05, -2.04),
                vec3(0.30, 0.22, 0.15), bestT, fCol, fN);
    }

    // --- Soft potted plant in the far corner (terracotta pot, muted       --
    //     forest-green foliage clusters at varied heights). ---------------
    if (boxHit(ro, invRd, PLANT_MN, PLANT_MX) < bestT) {
        testBox(ro, rd, invRd, vec3(-2.92, FLOOR_Y, -2.85), vec3(-2.42, FLOOR_Y + 0.34, -2.35),
                vec3(0.62, 0.44, 0.35), bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-2.76, FLOOR_Y + 0.34, -2.69), vec3(-2.58, FLOOR_Y + 1.04, -2.51),
                vec3(0.30, 0.42, 0.30), bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-2.90, FLOOR_Y + 0.52, -2.74), vec3(-2.72, FLOOR_Y + 0.88, -2.56),
                vec3(0.34, 0.46, 0.33), bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-2.64, FLOOR_Y + 0.46, -2.62), vec3(-2.46, FLOOR_Y + 0.80, -2.44),
                vec3(0.28, 0.40, 0.29), bestT, fCol, fN);
        testBox(ro, rd, invRd, vec3(-2.72, FLOOR_Y + 1.04, -2.65), vec3(-2.62, FLOOR_Y + 1.24, -2.55),
                vec3(0.38, 0.50, 0.36), bestT, fCol, fN);
    }

    if (bestT < tRoom) {
        p = ro + rd * bestT;
        n = fN;
        albedo = fCol;
        windowPane = false;
        isFloor = false;
        albedo *= 0.94 + 0.06 * hash21(floor(p.xz * 55.0 + p.y * 37.0));
    }

    vec3 nrm = normalize(n);
    vec3 ldir = normalize(uLightDir);
    float ndl = max(dot(nrm, ldir), 0.0);
    float wrap = 0.60 + 0.40 * ndl;
    float dayF = clamp(uAmbient, 0.12, 1.15);
    float day01 = clamp(dayF, 0.0, 1.0);
    // Warm afternoon ambient (key) with a cooler hemispheric fill.
    vec3 roomAmb = mix(vec3(0.17, 0.16, 0.20), vec3(0.66, 0.61, 0.53), day01);
    vec3 lit = albedo * (roomAmb * 0.74 + uLightColor * wrap * (0.20 + 0.16 * dayF));
    lit += albedo * max(nrm.y, 0.0) * 0.06;

    // Cooler fill creeping into the corners far from the window.
    float fromWin = length(vec3(p.x + 0.675, (p.y - 1.3) * 0.6, p.z - ROOM_RZ));
    float cool = smoothstep(2.6, 6.2, fromWin);
    lit *= mix(vec3(1.0), vec3(0.92, 0.95, 1.03), cool * 0.40);

    if (windowPane) {
        lit = albedo * (1.02 + 0.22 * dayF);
    }

    // Warm light spilling from the window onto the sage wall.
    if (!windowPane && n.z > 0.5 && !isFloor) {
        vec2 wc = vec2(p.x + 0.675, p.y - 1.285);
        float glow = exp(-dot(wc, wc) * 0.30);
        lit += vec3(1.0, 0.88, 0.64) * glow * 0.20 * dayF;
    }

    // Desk-lamp pool on the far side (stronger as the day dims).
    float lampD = length(p - vec3(2.50, 1.42, -2.36));
    float lamp = 1.0 / (1.0 + lampD * lampD * 2.4);
    lit += vec3(1.0, 0.72, 0.40) * lamp * 0.50 * (1.10 - 0.55 * day01);

    // Afternoon window sunlight landing on the floor (soft light shaft).
    if (isFloor) {
        vec2 sp = vec2(p.x * 0.92 + p.z * 0.38 + 0.4, p.z * 0.92 - p.x * 0.38);
        float sunPatch = 1.0 - smoothstep(0.55, 1.15,
                        length((sp - vec2(-0.2, 1.55)) * vec2(0.72, 0.48)));
        lit += uLightColor * vec3(1.0, 0.93, 0.78) * sunPatch * 0.26 * dayF;
    }

    // --- Focus separation (cheap Option-B dressing) -----------------------
    // Very light warm haze only at the far walls — the room is tight around
    // the table now, so almost none of the floor path is fogged. The Room
    // Blur toggle still layers a real two-pass defocus on top.
    float haze = smoothstep(3.4, 9.5, tRoom) * 0.10;
    vec3 hazeCol = vec3(0.78, 0.72, 0.62) * (0.35 + 0.65 * day01);
    lit = mix(lit, hazeCol, haze);
    float lum = dot(lit, vec3(0.299, 0.587, 0.114));
    lit = mix(vec3(lum), lit, 0.94);

    lit *= mix(1.0, 0.94, smoothstep(4.0, 11.0, tRoom));

    // Very light warm-dark vignette around the screen edge — guides the
    // eye onto the tabletop without dimming the diorama itself.
    float vig = 1.0 - smoothstep(0.62, 1.42, length(vNdc * vec2(1.0, 0.9)));
    lit *= vec3(mix(0.74, 1.0, vig), mix(0.73, 1.0, vig), mix(0.72, 1.0, vig));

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
