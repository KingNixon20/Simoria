package com.simoria.rendering

/**
 * GLSL ES 3.00 sources for the Theoria-style voxel diorama.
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

void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vWorldPos = world.xyz;
    vNormal = mat3(uModel) * aNormal;
    vColor = aColor;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
""".trimIndent()

    val SCENE_FRAGMENT = """
#version 300 es
precision mediump float;

in vec3 vNormal;
in vec4 vColor;
in vec3 vWorldPos;

uniform vec3 uLightDir;
uniform vec3 uLightColor;
uniform float uAmbient;
uniform vec3 uSkyTint;
uniform vec3 uEmissive;
uniform float uEmissiveBoost;
uniform float uAlpha;
uniform float uTime;
uniform float uWaterPass;

out vec4 fragColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 l = normalize(uLightDir);
    float ndl = max(dot(n, l), 0.0);
    // Soft wrap lighting — matte, no harsh lambert cut
    float wrap = ndl * 0.55 + 0.45;

    vec3 fill = uSkyTint * 0.35;
    vec3 key = uLightColor * wrap;
    vec3 lit = vColor.rgb * (fill + key * uAmbient + key * 0.55);

    // Gentle horizon lift
    float up = max(n.y, 0.0);
    lit += uSkyTint * up * 0.06;

    // Breathing emissive (campfires)
    float breathe = 0.82 + 0.18 * sin(uTime * 2.1);
    vec3 emissive = uEmissive * (uEmissiveBoost * breathe);

    // Water shimmer
    if (uWaterPass > 0.5) {
        float shimmer = sin(vWorldPos.x * 6.0 + uTime * 1.8) * cos(vWorldPos.z * 5.5 - uTime * 1.3);
        lit += vec3(0.04, 0.10, 0.12) * shimmer;
        lit = mix(lit, uSkyTint * 0.65 + lit, 0.25);
    }

    vec3 color = lit + emissive;
    float alpha = clamp(vColor.a * uAlpha, 0.0, 1.0);
    fragColor = vec4(color, alpha);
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
     * a day-cycle gradient with sun glow + night stars. Used only in NON-AR mode.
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

    vec3 zenith  = uSkyTint * 0.32;
    vec3 horizon = uSkyTint * 0.88 + vec3(0.10, 0.08, 0.06);
    vec3 col = mix(horizon, zenith, smoothstep(0.02, 0.62, h));

    // Ground-side haze so the lower hemisphere is not a hard cut
    if (rd.y < 0.0) {
        vec3 ground = uSkyTint * 0.22 + vec3(0.04, 0.05, 0.05);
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
