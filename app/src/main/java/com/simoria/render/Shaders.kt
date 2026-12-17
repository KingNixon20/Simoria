package com.simoria.render

/**
 * GLSL ES 3.00 sources for Simoria.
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
uniform vec3 uEmissive;
uniform float uEmissiveBoost;
uniform float uAlpha;
uniform float uTime;

out vec4 fragColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 l = normalize(uLightDir);
    float ndl = max(dot(n, l), 0.0);
    float wrap = ndl * 0.55 + 0.45;

    // Soft key + fill
    vec3 key = vec3(1.0, 0.98, 0.94);
    vec3 fill = vec3(0.35, 0.55, 0.60);
    vec3 lit = vColor.rgb * (fill * 0.35 + key * wrap);

    // Subtle rim for glass / frosted look
    float rim = pow(1.0 - max(dot(n, vec3(0.0, 1.0, 0.0)), 0.0), 2.0) * 0.12;

    // Breathing emissive
    float breathe = 0.85 + 0.15 * sin(uTime * 1.7);
    vec3 emissive = uEmissive * (uEmissiveBoost * breathe) + rim * uEmissive;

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
    fragColor = texture(uCameraTex, vUv);
}
""".trimIndent()
}
