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
 *
 * The pivot→eye segment is a spring arm: [springArm] reports where solid
 * geometry (table + map) starts along it, and the eye is held short of that
 * hit — snapping in at once, easing back out when the path clears.
 */
class FreeCameraController(
    /**
     * Longest island axis in render units. Defaults to the World-Table
     * framing; open World mode passes a much larger span so distance/pan
     * limits scale with the landscape.
     */
    private val islandSpan: Float = 3.4f
) {

    @Volatile
    var yawDeg: Float = DEFAULT_YAW
        private set

    @Volatile
    var pitchDeg: Float = DEFAULT_PITCH
        private set

    @Volatile
    var distance: Float = 0f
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

    /**
     * Spring-arm collision: (pivot xyz, desired-eye xyz, desired arm length)
     * → distance from the pivot to the first blocking surface, or the
     * desired length when the path is clear. Set by the renderer; null leaves
     * the orbit unclamped (AR mode / tests).
     */
    var springArm: ((Float, Float, Float, Float, Float, Float, Float) -> Float)? = null

    /** Framing scale vs the 3.4-unit World-Table island. */
    private val frameScale: Float = (islandSpan / 3.4f).coerceAtLeast(0.25f)

    /** Arm actually used this frame: collision-limited, then smoothed. */
    private var armNow = 0f
    private var armSmoothed = 0f
    private var armInit = false

    init {
        reset()
    }

    private fun defaultDistance(): Float = BASE_DISTANCE * frameScale
    private fun maxDistance(): Float = BASE_MAX_DISTANCE * frameScale
    private fun maxPan(): Float = BASE_MAX_PAN * frameScale

    var onTap: ((x: Float, y: Float) -> Unit)? = null

    fun reset() {
        yawDeg = DEFAULT_YAW
        pitchDeg = DEFAULT_PITCH
        distance = defaultDistance()
        targetX = 0f
        targetZ = 0f
        targetHeightInit = false
        armInit = false
    }

    /** Orbit by a drag delta in view pixels. */
    fun orbitBy(dxPx: Float, dyPx: Float) {
        yawDeg = (yawDeg - dxPx * ORBIT_SENS) % 360f
        pitchDeg = (pitchDeg + dyPx * ORBIT_SENS).coerceIn(MIN_PITCH, MAX_PITCH)
    }

    /** Dolly by a pinch scale factor (>1 zooms in). */
    fun zoomBy(factor: Float) {
        if (factor <= 0.01f) return
        distance = (distance / factor).coerceIn(MIN_DISTANCE, maxDistance())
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
            .coerceIn(-maxPan(), maxPan())
        targetZ = (targetZ + (sinY * dxPx - cosY * dyPx) * scale)
            .coerceIn(-maxPan(), maxPan())
    }

    /**
     * Keep the orbit target glued to [worldY] (the renderer passes the
     * terrain surface plus a hover clearance so low props near the look-at
     * never collapse the spring arm).
     */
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
        // Arm set by projectionMatrix, which runs first each frame.
        val d = armNow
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
        // Spring arm first: near/far then track the arm the collision allows,
        // so a camera pressed against geometry never clips through it.
        armNow = updateArm()
        val d = armNow.coerceAtLeast(0.02f)
        // Near/far track the arm so close-ups keep depth precision while deep
        // zooms never clip into nearby micro-voxels.
        val near = (d * NEAR_FRAC).coerceIn(MIN_NEAR, MAX_NEAR)
        // Keep the far plane beyond the whole diorama even at close-up zoom so
        // nearby ground and the far side of the island never clip away.
        val far = (d * 10f).coerceIn(8f, 120f)
        Matrix.perspectiveM(out, 0, FOV_DEG, a, near, far)
    }

    /**
     * Desired arm → collision-limited arm. Pulls in the instant geometry
     * blocks the path and eases back out when it clears, and never reaches
     * past the hit, so the eye cannot end up inside the table or the map.
     */
    private fun updateArm(): Float {
        val desired = distance * fitScale
        var allowed = desired
        val cb = springArm
        if (cb != null) {
            val yaw = Math.toRadians(yawDeg.toDouble()).toFloat()
            val pitch = Math.toRadians(pitchDeg.toDouble()).toFloat()
            val cp = cos(pitch)
            val px = targetX
            val py = targetY
            val pz = targetZ
            val ex = px + desired * cp * sin(yaw)
            val ey = py + desired * sin(pitch)
            val ez = pz + desired * cp * cos(yaw)
            val hit = cb(px, py, pz, ex, ey, ez, desired)
            if (hit.isFinite() && hit < desired) {
                // Stand off the surface by more than the near plane this hit
                // length would produce, or the wall clips away in front of us.
                val near = (hit * NEAR_FRAC).coerceIn(MIN_NEAR, MAX_NEAR)
                allowed = (hit - near * SKIN_SCALE).coerceAtLeast(MIN_ARM)
            }
        }
        if (!armInit) {
            armSmoothed = allowed
            armInit = true
        } else if (allowed < armSmoothed) {
            armSmoothed = allowed
        } else {
            armSmoothed += (allowed - armSmoothed) * ARM_LAG
        }
        return armSmoothed
    }

    companion object {
        private const val FOV_DEG = 46f

        /** Elevated 3/4 tabletop framing: ~34° pitch, centred on the island. */
        private const val DEFAULT_YAW = 32f
        private const val DEFAULT_PITCH = 34f
        // Scaled with the island span (World-Table default 3.4).
        private const val BASE_DISTANCE = 6.7f

        /** Ultra close-up floor: ~0.02 render units (a few dozen micro-voxels). */
        const val MIN_DISTANCE = 0.02f
        private const val BASE_MAX_DISTANCE = 32f

        private const val MIN_PITCH = -70f
        private const val MAX_PITCH = 78f

        /** Degrees of orbit per pixel of drag. */
        private const val ORBIT_SENS = 0.22f

        /** Fraction of the target-distance visible width moved per drag pixel. */
        private const val PAN_SENS = 0.00055f

        /** Keep the pan target within the island footprint plus a small margin. */
        private const val BASE_MAX_PAN = 2.0f

        /** Near plane as a fraction of the arm (see projectionMatrix). */
        private const val NEAR_FRAC = 0.02f
        private const val MIN_NEAR = 0.0005f
        private const val MAX_NEAR = 0.08f

        /** Spring-arm stand-off: comfortably wider than the near plane. */
        private const val SKIN_SCALE = 1.25f

        /** Never let the eye land exactly on the pivot (degenerate look-at). */
        private const val MIN_ARM = 0.004f

        /** Per-frame ease when the arm is allowed to grow back out. */
        private const val ARM_LAG = 0.3f
    }
}
