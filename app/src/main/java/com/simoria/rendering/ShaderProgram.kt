package com.simoria.rendering

import android.opengl.GLES30
import android.util.Log

/** Thin wrapper around an OpenGL ES 3.0 program + uniform cache. */
class ShaderProgram(
    vertexSource: String,
    fragmentSource: String
) {
    val programId: Int
    private val uniformLocations = HashMap<String, Int>()

    init {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        programId = GLES30.glCreateProgram()
        GLES30.glAttachShader(programId, vs)
        GLES30.glAttachShader(programId, fs)
        GLES30.glLinkProgram(programId)
        val link = IntArray(1)
        GLES30.glGetProgramiv(programId, GLES30.GL_LINK_STATUS, link, 0)
        if (link[0] == 0) {
            val err = GLES30.glGetProgramInfoLog(programId)
            GLES30.glDeleteProgram(programId)
            throw RuntimeException("Program link failed: $err")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
    }

    fun use() = GLES30.glUseProgram(programId)

    fun uniform(name: String): Int {
        uniformLocations[name]?.let { return it }
        val loc = GLES30.glGetUniformLocation(programId, name)
        uniformLocations[name] = loc
        return loc
    }

    fun setMat4(name: String, m: FloatArray) {
        val loc = uniform(name)
        if (loc >= 0) GLES30.glUniformMatrix4fv(loc, 1, false, m, 0)
    }

    fun setVec3(name: String, x: Float, y: Float, z: Float) {
        val loc = uniform(name)
        if (loc >= 0) GLES30.glUniform3f(loc, x, y, z)
    }

    fun setVec2(name: String, x: Float, y: Float) {
        val loc = uniform(name)
        if (loc >= 0) GLES30.glUniform2f(loc, x, y)
    }

    fun setVec4(name: String, x: Float, y: Float, z: Float, w: Float) {
        val loc = uniform(name)
        if (loc >= 0) GLES30.glUniform4f(loc, x, y, z, w)
    }

    fun setFloat(name: String, v: Float) {
        val loc = uniform(name)
        if (loc >= 0) GLES30.glUniform1f(loc, v)
    }

    fun setInt(name: String, v: Int) {
        val loc = uniform(name)
        if (loc >= 0) GLES30.glUniform1i(loc, v)
    }

    fun delete() {
        GLES30.glDeleteProgram(programId)
    }

    companion object {
        private const val TAG = "ShaderProgram"

        private fun compile(type: Int, source: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, source)
            GLES30.glCompileShader(id)
            val compiled = IntArray(1)
            GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                val err = GLES30.glGetShaderInfoLog(id)
                GLES30.glDeleteShader(id)
                Log.e(TAG, "Shader compile failed: $err\n$source")
                throw RuntimeException("Shader compile failed: $err")
            }
            return id
        }
    }
}
