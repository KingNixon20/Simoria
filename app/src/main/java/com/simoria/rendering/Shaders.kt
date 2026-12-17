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
