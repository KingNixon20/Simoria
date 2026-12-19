package com.simoria.ar

import android.content.Context
import android.util.Log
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

    /** App context for renderer resources (procedural scene textures). */
    val appContext: Context get() = context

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

    val hasSession: Boolean get() = session != null

    @Volatile
    var tracking: Tracking = Tracking.UNAVAILABLE
        private set

    @Volatile
    var installRequested = false

    @Volatile
    var cameraTextureId: Int = -1

    @Volatile
    var lastCameraTextureBound: Boolean = false
        private set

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

    /**
     * Model scale applied to the island. 1.0 = full [com.simoria.rendering.SceneRenderer.ISLAND_PHYSICAL_SIZE].
     * Default 0.5 keeps the diorama at half physical size so the camera is
     * never inside the mesh and the framing reads as normal tabletop AR.
     */
    @Volatile
    var userScale: Float = DEFAULT_USER_SCALE
        private set

    private var gestureScale = DEFAULT_USER_SCALE

    // ARCore per-frame call caches (GL thread only): avoid redundant JNI/
    // display-geometry work that can stall the render thread.
    private var lastBoundTextureId = -2
    private var lastDisplayW = -1
    private var lastDisplayH = -1
    private var lastDisplayRotation = -1
    private var rotationCheckCounter = 0
    private var reticleFrameCounter = 0

    companion object {
        private const val TAG = "SimoriaAR"
        const val DEFAULT_USER_SCALE = 0.5f
        const val MIN_USER_SCALE = 0.25f
        const val MAX_USER_SCALE = 1.8f
    }

    var onPlaced: (() -> Unit)? = null
    var onReset: (() -> Unit)? = null
    var onTap: ((x: Float, y: Float) -> Unit)? = null

    /** Called when a place tap found no surface. Lets the UI explain what to do. */
    var onPlaceMissed: (() -> Unit)? = null

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    fun trySetup(): Boolean {
        if (session != null) {
            Log.d(TAG, "trySetup: session already exists")
            return true
        }

        val availability = ArCoreApk.getInstance().checkAvailability(context)
        Log.i(TAG, "trySetup: ARCore availability=$availability transient=${availability.isTransient}")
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
                fun buildConfig(mode: Config.LightEstimationMode) = Config(s).apply {
                    planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                    focusMode = Config.FocusMode.AUTO
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    lightEstimationMode = mode
                    try {
                        depthMode = Config.DepthMode.DISABLED
                    } catch (_: Throwable) {
                    }
                }
                // Prefer full environmental HDR light estimation so the sun
                // direction / colour track the real room; fall back to ambient
                // intensity on devices without HDR support.
                val hdrOk = try {
                    s.configure(buildConfig(Config.LightEstimationMode.ENVIRONMENTAL_HDR))
                    true
                } catch (_: Throwable) {
                    false
                }
                if (!hdrOk) {
                    s.configure(buildConfig(Config.LightEstimationMode.AMBIENT_INTENSITY))
                }
            }
            session = newSession
            tracking = Tracking.READY
            Log.i(TAG, "trySetup: ARCore session created")
            true
        } catch (t: Exception) {
            Log.e(TAG, "trySetup: failed to create session", t)
            tracking = Tracking.UNAVAILABLE
            false
        }
    }

    fun requestInstall(activity: android.app.Activity): ArCoreApk.InstallStatus? {
        if (installRequested) {
            Log.d(TAG, "requestInstall: already requested")
            return null
        }
        return try {
            val result = ArCoreApk.getInstance().requestInstall(
                activity,
                /* userRequestedInstall = */ true
            )
            installRequested = true
            Log.i(TAG, "requestInstall: result=$result")
            if (result == ArCoreApk.InstallStatus.INSTALLED) {
                tracking = Tracking.READY
                if (trySetup()) {
                    resume()
                }
            }
            result
        } catch (t: Exception) {
            Log.e(TAG, "requestInstall: failed", t)
            null
        }
    }

    fun resume() {
        val s = session
        if (s == null) {
            Log.w(TAG, "resume: no session yet")
            return
        }
        try {
            s.resume()
            if (tracking == Tracking.INSTALLING || tracking == Tracking.PAUSED) {
                tracking = Tracking.READY
            }
            Log.i(TAG, "resume: session resumed, cameraTextureId=$cameraTextureId")
        } catch (t: Exception) {
            Log.e(TAG, "resume: failed (camera may be in use)", t)
            tracking = Tracking.UNAVAILABLE
        }
    }

    fun pause() {
        try {
            session?.pause()
            if (tracking != Tracking.UNAVAILABLE) tracking = Tracking.PAUSED
        } catch (t: Exception) {
            Log.w(TAG, "pause: failed", t)
        }
    }

    fun destroy() {
        try {
            anchor?.detach()
            anchor = null
            session?.close()
        } catch (t: Exception) {
            Log.w(TAG, "destroy: failed", t)
        }
        session = null
        tracking = Tracking.UNAVAILABLE
        isPlaced = false
        lastBoundTextureId = -2
        lastDisplayW = -1
        lastDisplayH = -1
        lastDisplayRotation = -1
    }

    // ------------------------------------------------------------------
    // Frame loop (GL thread)
    // ------------------------------------------------------------------

    /**
     * Called from the GL thread after the OES camera texture exists.
     * Binds it to the session and ensures the camera is running.
     */
    fun onCameraTextureReady(textureId: Int) {
        cameraTextureId = textureId
        val s = session ?: return
        try {
            s.setCameraTextureName(textureId)
            lastBoundTextureId = textureId
            lastCameraTextureBound = true
            Log.i(TAG, "onCameraTextureReady: bound tex=$textureId, resuming session")
        } catch (t: Exception) {
            Log.e(TAG, "onCameraTextureReady: setCameraTextureName failed", t)
        }
        // Some devices only produce camera frames after resume + texture bind.
        try {
            s.resume()
            tracking = Tracking.READY
        } catch (t: Exception) {
            Log.w(TAG, "onCameraTextureReady: resume failed", t)
        }
    }

    fun updateFrame(viewportWidth: Int, viewportHeight: Int): Frame? {
        val s = session
        if (s == null) {
            Log.w(TAG, "updateFrame: no session")
            return null
        }

        val texId = cameraTextureId
        if (texId >= 0) {
            if (texId != lastBoundTextureId) {
                s.setCameraTextureName(texId)
                lastBoundTextureId = texId
            }
            lastCameraTextureBound = true
        } else {
            lastCameraTextureBound = false
            Log.w(TAG, "updateFrame: camera GL texture not created yet")
        }

        if (viewportWidth > 0 && viewportHeight > 0) {
            // Only touch display geometry when the surface or rotation changed;
            // the rotation query itself is throttled.
            val checkRotation = viewportWidth != lastDisplayW || viewportHeight != lastDisplayH ||
                (++rotationCheckCounter >= 60)
            if (checkRotation) {
                rotationCheckCounter = 0
                val rot = displayRotation()
                if (viewportWidth != lastDisplayW || viewportHeight != lastDisplayH ||
                    rot != lastDisplayRotation
                ) {
                    lastDisplayW = viewportWidth
                    lastDisplayH = viewportHeight
                    lastDisplayRotation = rot
                    try {
                        s.setDisplayGeometry(viewportWidth, viewportHeight, rot)
                    } catch (t: Exception) {
                        Log.w(TAG, "setDisplayGeometry failed", t)
                    }
                }
            }
        }

        val frame = try {
            s.update()
        } catch (t: Exception) {
            Log.e(TAG, "session.update failed — camera stream not running", t)
            return null
        }

        val camState = frame.camera.trackingState
        if (camState != TrackingState.TRACKING) {
            if (camState == TrackingState.PAUSED) {
                tracking = Tracking.PAUSED
            }
            // Still return the frame so the background can paint when available.
            return frame
        }
        tracking = Tracking.TRACKING

        // Reticle hit-testing is JNI-heavy: refresh every 3rd frame (plenty
        // for a placement ring) instead of every rendered frame.
        if (!isPlaced && viewportWidth > 0 && viewportHeight > 0) {
            reticleFrameCounter++
            if (reticleFrameCounter % 3 == 0) {
                val hits = frame.hitTest(
                    viewportWidth * 0.5f,
                    viewportHeight * 0.5f
                )
                val planeHit = hits.firstOrNull { hit ->
                    val trackable = hit.trackable
                    trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)
                }
                val next = if (planeHit != null) {
                    ReticleState(true, planeHit.hitPose)
                } else {
                    ReticleState(false, null)
                }
                val prev = reticle
                if (prev.hasPose != next.hasPose || prev.pose != next.pose) {
                    reticle = next
                }
            }
        }

        return frame
    }

    // ------------------------------------------------------------------
    // Placement
    // ------------------------------------------------------------------

    fun placeAtTouch(x: Float, y: Float): Boolean {
        if (session == null) {
            Log.w(TAG, "placeAtTouch: no AR session yet")
            return false
        }
        if (isPlaced) return false
        pendingPlaceX = x
        pendingPlaceY = y
        pendingPlace = true
        Log.i(TAG, "placeAtTouch: queued ($x, $y)")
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

        val hits = try {
            frame.hitTest(x, y)
        } catch (t: Exception) {
            Log.w(TAG, "consumePendingPlace: hitTest($x,$y) failed", t)
            emptyList()
        }

        // ARCore plane polygons start tiny — requiring isPoseInPolygon alone
        // drops taps that are clearly on the table. Prefer an in-polygon hit,
        // then any plane hit, then any trackable hit.
        val inPolygon = hits.firstOrNull { hit ->
            val trackable = hit.trackable
            trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)
        }
        val anyPlane = hits.firstOrNull { it.trackable is Plane }
        val chosen = inPolygon ?: anyPlane ?: hits.firstOrNull()

        if (chosen != null) {
            if (placeAtHit(chosen)) return true
            if (placeAtPose(chosen.hitPose)) return true
        }

        // Last resort: the centre-screen reticle, if a plane is already visible.
        reticle.pose?.let {
            if (placeAtPose(it)) return true
        }

        Log.i(TAG, "consumePendingPlace: no surface at ($x,$y) hits=${hits.size} reticle=${reticle.hasPose}")
        onPlaceMissed?.invoke()
        return false
    }

    /** Prefer a trackable-attached anchor — more stable than a raw world pose. */
    fun placeAtHit(hit: HitResult): Boolean {
        val s = session ?: return false
        return try {
            anchor?.detach()
            anchor = hit.createAnchor()
            finishPlacement()
            true
        } catch (t: Exception) {
            Log.w(TAG, "placeAtHit: createAnchor from hit failed", t)
            false
        }
    }

    fun placeAtPose(pose: Pose): Boolean {
        val s = session ?: return false
        return try {
            anchor?.detach()
            anchor = s.createAnchor(pose)
            finishPlacement()
            true
        } catch (t: Exception) {
            Log.w(TAG, "placeAtPose: createAnchor failed", t)
            false
        }
    }

    private fun finishPlacement() {
        isPlaced = true
        userYawDeg = 0f
        userScale = DEFAULT_USER_SCALE
        gestureScale = DEFAULT_USER_SCALE
        Log.i(TAG, "finishPlacement: island anchored")
        onPlaced?.invoke()
    }

    /** Multiplier from a pinch — 1.0 is unchanged, >1 grows the island. */
    fun applyScaleFactor(factor: Float) {
        if (factor <= 0.01f) return
        gestureScale = (gestureScale * factor).coerceIn(MIN_USER_SCALE, MAX_USER_SCALE)
        userScale = gestureScale
    }

    /** Incremental two-finger twist in degrees. */
    fun applyRotationDelta(deltaDeg: Float) {
        userYawDeg = (userYawDeg + deltaDeg) % 360f
    }

    fun reset() {
        try {
            anchor?.detach()
        } catch (_: Exception) {
        }
        anchor = null
        isPlaced = false
        userYawDeg = 0f
        userScale = DEFAULT_USER_SCALE
        gestureScale = DEFAULT_USER_SCALE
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
                // Must return true or some devices never deliver onSingleTapUp.
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    Log.i(TAG, "onSingleTapUp: (${e.x}, ${e.y}) placed=$isPlaced")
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
                    gestureScale = (gestureScale * factor).coerceIn(MIN_USER_SCALE, MAX_USER_SCALE)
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
