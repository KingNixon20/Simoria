package com.simoria.math

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Lightweight 3-vector used by simulation + geometry builders. */
data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {

    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Float) = Vec3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z

    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x
    )

    fun length(): Float = sqrt(dot(this))

    fun normalized(): Vec3 {
        val len = length()
        return if (len < 1e-6f) Vec3(0f, 1f, 0f) else this / len
    }

    fun lerp(o: Vec3, t: Float): Vec3 = this + (o - this) * t

    companion object {
        val ZERO = Vec3()
        val UP = Vec3(0f, 1f, 0f)

        fun fromSpherical(radius: Float, theta: Float, phi: Float): Vec3 {
            val sinPhi = sin(phi)
            return Vec3(
                radius * sinPhi * cos(theta),
                radius * cos(phi),
                radius * sinPhi * sin(theta)
            )
        }
    }
}

/** Column-major 4x4 helpers wrapping android.opengl.Matrix semantics. */
object Mat4 {
    fun identity(): FloatArray {
        val m = FloatArray(16)
        android.opengl.Matrix.setIdentityM(m, 0)
        return m
    }

    fun perspective(fovYDeg: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val m = FloatArray(16)
        android.opengl.Matrix.perspectiveM(m, 0, fovYDeg, aspect, near, far)
        return m
    }

    fun lookAt(eye: Vec3, center: Vec3, up: Vec3): FloatArray {
        val m = FloatArray(16)
        android.opengl.Matrix.setLookAtM(
            m, 0,
            eye.x, eye.y, eye.z,
            center.x, center.y, center.z,
            up.x, up.y, up.z
        )
        return m
    }

    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        android.opengl.Matrix.multiplyMM(out, 0, a, 0, b, 0)
        return out
    }

    fun translate(m: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        val out = m.copyOf()
        android.opengl.Matrix.translateM(out, 0, x, y, z)
        return out
    }

    fun rotate(m: FloatArray, deg: Float, x: Float, y: Float, z: Float): FloatArray {
        val out = m.copyOf()
        android.opengl.Matrix.rotateM(out, 0, deg, x, y, z)
        return out
    }

    fun scale(m: FloatArray, s: Float): FloatArray {
        val out = m.copyOf()
        android.opengl.Matrix.scaleM(out, 0, s, s, s)
        return out
    }

    fun transformPoint(m: FloatArray, p: Vec3): Vec3 {
        val src = floatArrayOf(p.x, p.y, p.z, 1f)
        val dst = FloatArray(4)
        android.opengl.Matrix.multiplyMV(dst, 0, m, 0, src, 0)
        val w = if (dst[3] == 0f) 1f else dst[3]
        return Vec3(dst[0] / w, dst[1] / w, dst[2] / w)
    }
}
