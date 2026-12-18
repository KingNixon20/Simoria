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

    /** Point the camera orbits around — the settlement / island visual centre. */
    val target = floatArrayOf(0f, 0.14f, 0f)

    /** Portrait compensation applied on top of [distance] (set per aspect). */
    private var fitScale = 1f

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
        val d = distance * fitScale
        val eyeX = target[0] + d * cp * sin(yaw)
        val eyeY = target[1] + d * sin(pitch)
        val eyeZ = target[2] + d * cp * cos(yaw)
        Matrix.setLookAtM(
            out, 0,
            eyeX, eyeY, eyeZ,
            target[0], target[1], target[2],
            0f, 1f, 0f
        )
    }

    fun projectionMatrix(out: FloatArray, aspect: Float) {
        val a = aspect.coerceAtLeast(0.01f)
        // Portrait screens have a narrow horizontal FOV — pull the camera back
        // so the whole diorama stays framed at the 3/4 tabletop angle.
        fitScale = if (a < 1f) (1f / a).coerceIn(1f, 1.6f) else 1f
        Matrix.perspectiveM(out, 0, FOV_DEG, a, NEAR, FAR)
    }

    companion object {
        private const val FOV_DEG = 46f
        private const val NEAR = 0.05f
        private const val FAR = 60f

        /** Elevated 3/4 tabletop framing: ~34° pitch, centred on the keep. */
        private const val DEFAULT_YAW = 32f
        private const val DEFAULT_PITCH = 34f
        private const val DEFAULT_DISTANCE = 3.35f

        const val MIN_DISTANCE = 0.75f
        const val MAX_DISTANCE = 16f

        private const val MIN_PITCH = -70f
        private const val MAX_PITCH = 78f

        /** Degrees of orbit per pixel of drag. */
        private const val ORBIT_SENS = 0.22f
    }
}
