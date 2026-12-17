package com.simoria.rendering

import android.opengl.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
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
    val target = floatArrayOf(0f, 0.38f, 0f)

    var onTap: ((x: Float, y: Float) -> Unit)? = null

    private var gestureDistance = DEFAULT_DISTANCE

    fun reset() {
        yawDeg = DEFAULT_YAW
        pitchDeg = DEFAULT_PITCH
        distance = DEFAULT_DISTANCE
        gestureDistance = DEFAULT_DISTANCE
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

    fun attachGestures(view: View) {
        val gestureDetector = GestureDetector(
            view.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    onTap?.invoke(e.x, e.y)
                    return true
                }

                override fun onDown(e: MotionEvent): Boolean = true
            }
        )

        val scaleDetector = ScaleGestureDetector(
            view.context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    gestureDistance = distance
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor
                    if (factor > 0.01f) {
                        gestureDistance = (gestureDistance / factor)
                            .coerceIn(MIN_DISTANCE, MAX_DISTANCE)
                        distance = gestureDistance
                    }
                    return true
                }
            }
        )

        var lastX = 0f
        var lastY = 0f
        var orbiting = false

        view.setOnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            scaleDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    orbiting = true
                    lastX = event.x
                    lastY = event.y
                    v.performClick()
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) orbiting = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (orbiting && event.pointerCount == 1 && !scaleDetector.isInProgress) {
                        val dx = event.x - lastX
                        val dy = event.y - lastY
                        lastX = event.x
                        lastY = event.y
                        // Turntable orbit: drag right → camera swings left around target.
                        yawDeg = (yawDeg - dx * ORBIT_SENS) % 360f
                        pitchDeg = (pitchDeg + dy * ORBIT_SENS)
                            .coerceIn(MIN_PITCH, MAX_PITCH)
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    // One finger remains after a pinch — resume orbit from its position.
                    if (event.pointerCount - 1 == 1) {
                        val idx = if (event.actionIndex == 0) 1 else 0
                        lastX = event.getX(idx)
                        lastY = event.getY(idx)
                        orbiting = true
                    } else {
                        orbiting = false
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    orbiting = false
                }
            }
            true
        }
    }

    companion object {
        private const val FOV_DEG = 48f
        private const val NEAR = 0.05f
        private const val FAR = 120f

        private const val DEFAULT_YAW = 28f
        private const val DEFAULT_PITCH = 24f
        private const val DEFAULT_DISTANCE = 3.6f

        const val MIN_DISTANCE = 1.1f
        const val MAX_DISTANCE = 14f

        private const val MIN_PITCH = -70f
        private const val MAX_PITCH = 78f

        /** Degrees of orbit per pixel of drag. */
        private const val ORBIT_SENS = 0.22f
    }
}
