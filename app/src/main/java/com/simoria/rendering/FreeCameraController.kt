package com.simoria.rendering

import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin

/**
 * Orbit camera for NON-AR mode.
 *
 * - One-finger drag orbits around the target (yaw / pitch)
 * - Two-finger drag pans the target horizontally across the ground plane
 * - Pinch dollies all the way down to micro-voxel close-ups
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

    /** Orbit target in island-render space (XZ pan offsets, Y follows terrain). */
    @Volatile
    var targetX: Float = 0f
        private set

    @Volatile
    var targetY: Float = 0f
        private set

    @Volatile
    var targetZ: Float = 0f
        private set

    /** Portrait compensation applied on top of [distance] (set per aspect). */
    @Volatile
    private var fitScale = 1f

    @Volatile
    private var targetHeightInit = false

    var onTap: ((x: Float, y: Float) -> Unit)? = null

    fun reset() {
        yawDeg = DEFAULT_YAW
        pitchDeg = DEFAULT_PITCH
        distance = DEFAULT_DISTANCE
        targetX = 0f
        targetZ = 0f
        targetHeightInit = false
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

    /** Two-finger drag: pan the target horizontally across the terrain. */
    fun panBy(dxPx: Float, dyPx: Float) {
        val yaw = Math.toRadians(yawDeg.toDouble()).toFloat()
        val sinY = sin(yaw)
        val cosY = cos(yaw)
        val scale = (distance * fitScale) * PAN_SENS
        // Camera-right and horizontal-forward axes; dragging pulls the scene
        // with the fingers, so the camera moves the opposite way horizontally.
        targetX = (targetX + (-cosY * dxPx - sinY * dyPx) * scale)
            .coerceIn(-MAX_PAN, MAX_PAN)
        targetZ = (targetZ + (sinY * dxPx - cosY * dyPx) * scale)
            .coerceIn(-MAX_PAN, MAX_PAN)
    }

    /** Keep the orbit target glued to the terrain surface under it. */
    fun followSurfaceHeight(worldY: Float) {
        if (!targetHeightInit) {
            targetY = worldY
            targetHeightInit = true
        } else {
            targetY += (worldY - targetY) * 0.22f
        }
    }

    fun viewMatrix(out: FloatArray) {
        val yaw = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitch = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val cp = cos(pitch)
        val d = distance * fitScale
        val tx = targetX
        val ty = targetY
        val tz = targetZ
        val eyeX = tx + d * cp * sin(yaw)
        val eyeY = ty + d * sin(pitch)
        val eyeZ = tz + d * cp * cos(yaw)
        Matrix.setLookAtM(
            out, 0,
            eyeX, eyeY, eyeZ,
            tx, ty, tz,
            0f, 1f, 0f
        )
    }

    fun projectionMatrix(out: FloatArray, aspect: Float) {
        val a = aspect.coerceAtLeast(0.01f)
        // Portrait screens have a narrow horizontal FOV — pull the camera back
        // so the whole diorama stays framed at the 3/4 tabletop angle.
        fitScale = if (a < 1f) (1f / a).coerceIn(1f, 1.6f) else 1f
        // Near/far track the zoom level so close-ups keep depth precision
        // while deep zooms never clip into nearby micro-voxels.
        val d = (distance * fitScale).coerceAtLeast(0.02f)
        val near = (d * 0.02f).coerceIn(0.0005f, 0.05f)
        // Keep the far plane beyond the whole diorama even at close-up zoom so
        // nearby ground and the far side of the island never clip away.
        val far = (d * 10f).coerceIn(5f, 60f)
        Matrix.perspectiveM(out, 0, FOV_DEG, a, near, far)
    }

    companion object {
        private const val FOV_DEG = 46f

        /** Elevated 3/4 tabletop framing: ~34° pitch, centred on the island. */
        private const val DEFAULT_YAW = 32f
        private const val DEFAULT_PITCH = 34f
        private const val DEFAULT_DISTANCE = 3.35f

        /** Ultra close-up floor: ~0.02 render units (a few dozen micro-voxels). */
        const val MIN_DISTANCE = 0.02f
        const val MAX_DISTANCE = 16f

        private const val MIN_PITCH = -70f
        private const val MAX_PITCH = 78f

        /** Degrees of orbit per pixel of drag. */
        private const val ORBIT_SENS = 0.22f

        /** Fraction of the target-distance visible width moved per drag pixel. */
        private const val PAN_SENS = 0.00055f

        /** Keep the pan target within the island footprint plus a small margin. */
        private const val MAX_PAN = 1.0f
    }
}
