package com.simoria.rendering

import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin

/**
 * Orbit camera for NON-AR mode.
 *
 * - One-finger drag orbits around [target] (yaw / pitch)
 * - Pinch dollies in/out (distance)
 * - Single tap fires [onTap] in view pixels
 */
class FreeCameraController {

    @Volatile
    var yawDeg: Float = DEFAULT_YAW
        private set

    @Volatile
    var pitchDeg: Float = DEFAULT_PITCH
        private set

    @Volatile
    var distance: Float = DEFAULT_DISTANCE
        private set

    /** Point the camera orbits around — the island's visual centre. */
    val target = floatArrayOf(0f, 0.16f, 0f)

    var onTap: ((x: Float, y: Float) -> Unit)? = null

    fun reset() {
        yawDeg = DEFAULT_YAW
        pitchDeg = DEFAULT_PITCH
        distance = DEFAULT_DISTANCE
    }

    /** Orbit by a drag delta in view pixels. */
    fun orbitBy(dxPx: Float, dyPx: Float) {
        yawDeg = (yawDeg - dxPx * ORBIT_SENS) % 360f
        pitchDeg = (pitchDeg + dyPx * ORBIT_SENS).coerceIn(MIN_PITCH, MAX_PITCH)
    }

    /** Dolly by a pinch scale factor (>1 zooms in). */
    fun zoomBy(factor: Float) {
        if (factor <= 0.01f) return
        distance = (distance / factor).coerceIn(MIN_DISTANCE, MAX_DISTANCE)
    }

    fun viewMatrix(out: FloatArray) {
        val yaw = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitch = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val cp = cos(pitch)
        val eyeX = target[0] + distance * cp * sin(yaw)
        val eyeY = target[1] + distance * sin(pitch)
        val eyeZ = target[2] + distance * cp * cos(yaw)
        Matrix.setLookAtM(
            out, 0,
            eyeX, eyeY, eyeZ,
            target[0], target[1], target[2],
            0f, 1f, 0f
        )
    }

    fun projectionMatrix(out: FloatArray, aspect: Float) {
        Matrix.perspectiveM(out, 0, FOV_DEG, aspect.coerceAtLeast(0.01f), NEAR, FAR)
    }

    companion object {
        private const val FOV_DEG = 48f
        private const val NEAR = 0.05f
        private const val FAR = 120f

        private const val DEFAULT_YAW = 28f
        private const val DEFAULT_PITCH = 26f
        private const val DEFAULT_DISTANCE = 3.2f

        const val MIN_DISTANCE = 0.75f
        const val MAX_DISTANCE = 16f

        private const val MIN_PITCH = -70f
        private const val MAX_PITCH = 78f

        /** Degrees of orbit per pixel of drag. */
        private const val ORBIT_SENS = 0.22f
    }
}
