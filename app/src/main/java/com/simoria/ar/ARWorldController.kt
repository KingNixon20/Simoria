package com.simoria.ar

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import kotlin.math.PI
import kotlin.math.atan2

/**
 * Owns the ARCore [Session], horizontal-plane hit-testing, anchoring of the
 * floating voxel island, reticle pose, pinch-to-scale / two-finger twist,
 * and environmental light estimation.
 *
 * GL-dependent ARCore calls ([Session.update], camera texture binding)
 * run on the GL thread. Gesture callbacks arrive on the UI thread and
 * mutate thread-safe gesture state.
 */
class ARWorldController(private val context: Context) {

    enum class Tracking {
        UNAVAILABLE,
        INSTALLING,
        READY,
        TRACKING,
        PAUSED
    }

    data class ReticleState(
        val hasPose: Boolean = false,
        val pose: Pose? = null
    )

    var session: Session? = null
        private set

    @Volatile
    var tracking: Tracking = Tracking.UNAVAILABLE
        private set

    @Volatile
    var installRequested = false

    @Volatile
    var cameraTextureId: Int = -1

    @Volatile
    var isPlaced: Boolean = false
        private set

    @Volatile
    var anchor: Anchor? = null
        private set

    @Volatile
    var reticle: ReticleState = ReticleState()
        private set

    @Volatile
    var userYawDeg: Float = 0f
        private set

    @Volatile
    var userScale: Float = 1f
        private set

    private var gestureScale = 1f

    var onPlaced: (() -> Unit)? = null
    var onReset: (() -> Unit)? = null
    var onTap: ((x: Float, y: Float) -> Unit)? = null

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    fun trySetup(): Boolean {
        if (session != null) return true

        val availability = ArCoreApk.getInstance().checkAvailability(context)
        if (availability.isTransient) {
            tracking = Tracking.INSTALLING
            return false
        }
        if (!availability.isSupported) {
            tracking = Tracking.UNAVAILABLE
            return false
        }

        return try {
            val newSession = Session(context).also { s ->
                val config = Config(s).apply {
                    planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                    focusMode = Config.FocusMode.AUTO
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
                    // Prefer HDR environmental lighting when available
                    try {
                        depthMode = Config.DepthMode.DISABLED
                    } catch (_: Throwable) {
                    }
                }
                s.configure(config)
            }
            session = newSession
            tracking = Tracking.READY
            true
        } catch (_: Exception) {
            tracking = Tracking.UNAVAILABLE
            false
        }
    }

    fun requestInstall(activity: android.app.Activity): ArCoreApk.InstallStatus? {
        if (installRequested) return null
        return try {
            val result = ArCoreApk.getInstance().requestInstall(
                activity,
                /* userRequestedInstall = */ true
            )
            installRequested = true
            if (result == ArCoreApk.InstallStatus.INSTALLED) {
                tracking = Tracking.READY
                trySetup()
            }
            result
        } catch (_: Exception) {
            null
        }
    }

    fun resume() {
        val s = session ?: return
        try {
            s.resume()
            if (tracking == Tracking.INSTALLING || tracking == Tracking.PAUSED) {
                tracking = Tracking.READY
            }
        } catch (_: Exception) {
            tracking = Tracking.UNAVAILABLE
        }
    }

    fun pause() {
        try {
            session?.pause()
            if (tracking != Tracking.UNAVAILABLE) tracking = Tracking.PAUSED
        } catch (_: Exception) {
        }
    }

    fun destroy() {
        try {
            anchor?.detach()
            anchor = null
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        tracking = Tracking.UNAVAILABLE
        isPlaced = false
    }

    // ------------------------------------------------------------------
    // Frame loop (GL thread)
    // ------------------------------------------------------------------

    fun updateFrame(viewportWidth: Int, viewportHeight: Int): Frame? {
        val s = session ?: return null
        if (cameraTextureId >= 0) {
            s.setCameraTextureName(cameraTextureId)
        }

        if (viewportWidth > 0 && viewportHeight > 0) {
            try {
                s.setDisplayGeometry(viewportWidth, viewportHeight, displayRotation())
            } catch (_: Exception) {
            }
        }

        val frame = try {
            s.update()
        } catch (_: Exception) {
            return null
        }

        if (frame.camera.trackingState != TrackingState.TRACKING) {
            if (frame.camera.trackingState == TrackingState.PAUSED) {
                tracking = Tracking.PAUSED
            }
            return frame
        }
        tracking = Tracking.TRACKING

        if (!isPlaced && viewportWidth > 0 && viewportHeight > 0) {
            val hits = frame.hitTest(
                viewportWidth * 0.5f,
                viewportHeight * 0.5f
            )
            val planeHit = hits.firstOrNull { hit ->
                val trackable = hit.trackable
                trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)
            }
            reticle = if (planeHit != null) {
                ReticleState(true, planeHit.hitPose)
            } else {
                ReticleState(false, null)
            }
        }

        return frame
    }

    // ------------------------------------------------------------------
    // Placement
    // ------------------------------------------------------------------

    fun placeAtTouch(x: Float, y: Float): Boolean {
        if (session == null) return false
        if (isPlaced) return false
        pendingPlaceX = x
        pendingPlaceY = y
        pendingPlace = true
        return true
    }

    @Volatile
    private var pendingPlace = false

    @Volatile
    private var pendingPlaceX = 0f

    @Volatile
    private var pendingPlaceY = 0f

    fun consumePendingPlace(frame: Frame): Boolean {
        if (!pendingPlace) return false
        pendingPlace = false

        val x = pendingPlaceX
        val y = pendingPlaceY

        val planeHit = frame.hitTest(x, y).firstOrNull { hit ->
            val trackable = hit.trackable
            trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)
        }
        return if (planeHit != null) {
            placeAtPose(planeHit.hitPose)
        } else {
            reticle.pose?.let { placeAtPose(it) } ?: false
        }
    }

    fun placeAtPose(pose: Pose): Boolean {
        val s = session ?: return false
        return try {
            anchor?.detach()
            anchor = s.createAnchor(pose)
            isPlaced = true
            userYawDeg = 0f
            userScale = 1f
            gestureScale = 1f
            onPlaced?.invoke()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun reset() {
        try {
            anchor?.detach()
        } catch (_: Exception) {
        }
        anchor = null
        isPlaced = false
        userYawDeg = 0f
        userScale = 1f
        gestureScale = 1f
        reticle = ReticleState(false, null)
        onReset?.invoke()
    }

    // ------------------------------------------------------------------
    // Gestures: pinch scale + two-finger twist rotate + tap
    // ------------------------------------------------------------------

    fun attachGestures(view: View) {
        val gestureDetector = GestureDetector(
            view.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (isPlaced) {
                        onTap?.invoke(e.x, e.y)
                    } else {
                        placeAtTouch(e.x, e.y)
                    }
                    return true
                }
            }
        )

        val scaleDetector = ScaleGestureDetector(
            view.context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    gestureScale = userScale
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor
                    gestureScale = (gestureScale * factor).coerceIn(0.45f, 2.6f)
                    userScale = gestureScale
                    return true
                }
            }
        )

        var lastAngle = 0f
        var rotating = false

        view.setOnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            scaleDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    rotating = false
                    lastAngle = 0f
                    v.performClick()
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        rotating = true
                        lastAngle = twoFingerAngle(event)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (rotating && event.pointerCount >= 2 && !scaleDetector.isInProgress) {
                        val angle = twoFingerAngle(event)
                        var delta = angle - lastAngle
                        while (delta > 180f) delta -= 360f
                        while (delta < -180f) delta += 360f
                        userYawDeg = (userYawDeg + delta) % 360f
                        lastAngle = angle
                    }
                }
                MotionEvent.ACTION_POINTER_UP,
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (event.pointerCount <= 2) rotating = false
                }
            }
            true
        }
    }

    private fun twoFingerAngle(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        val dx = event.getX(1) - event.getX(0)
        val dy = event.getY(1) - event.getY(0)
        return (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()
    }

    // ------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------

    fun anchorPoseMatrix(out: FloatArray) {
        val a = anchor
        if (a == null || a.trackingState != TrackingState.TRACKING) {
            android.opengl.Matrix.setIdentityM(out, 0)
        } else {
            a.pose.toMatrix(out, 0)
        }
    }

    fun hitTestScreen(x: Float, y: Float, frame: Frame): HitResult? {
        return frame.hitTest(x, y).firstOrNull()
    }

    private fun displayRotation(): Int {
        return try {
            @Suppress("DEPRECATION")
            val display = (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager)
                .defaultDisplay
            display.rotation
        } catch (_: Exception) {
            android.view.Surface.ROTATION_0
        }
    }
}
