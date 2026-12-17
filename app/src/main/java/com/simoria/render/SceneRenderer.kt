package com.simoria.render

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import com.simoria.ar.ARSceneController
import com.simoria.audio.HarmonicSynth
import com.simoria.math.Vec3
import com.simoria.simulation.ProceduralGeometryFactory
import com.simoria.simulation.SimulationEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * OpenGL ES 3.0 renderer for the Theoria-style AR sculpture.
 *
 * Pipeline per frame:
 *  1. ARCore session update + camera background blit
 *  2. SimulationEngine tick (dt from SystemClock)
 *  3. Draw reticle (pre-placement) or the living sculpture
 *
 * Every mesh is built at runtime via [ProceduralGeometryFactory].
 */
class SceneRenderer(
    private val ar: ARSceneController,
    private val sim: SimulationEngine,
    private val synth: HarmonicSynth
) : GLSurfaceView.Renderer {

    // --- GL resources --------------------------------------------------

    private var sceneProgram: ShaderProgram? = null
    private var cameraProgram: ShaderProgram? = null

    private var nodeMesh: GLMesh? = null
    private var edgeMesh: GLMesh? = null
    private var ringMesh: GLMesh? = null
    private var reticleMesh: GLMesh? = null
    private var floorMesh: GLMesh? = null

    private var cameraTexId = -1
    private var cameraQuadVao = 0
    private var cameraQuadVbo = 0
    private var cameraUvVbo = 0

    // Camera background UVs — updated each frame via ARCore coordinate transform
    private val cameraDisplayUv: FloatBuffer = ByteBuffer
        .allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            // Full-screen quad in GL NDC, triangle-strip order
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    private val cameraTexUv: FloatBuffer = ByteBuffer
        .allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    private var cameraUvDirty = true

    // --- Matrices ------------------------------------------------------

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val tmpA = FloatArray(16)
    private val tmpB = FloatArray(16)
    private val anchorM = FloatArray(16)

    // --- State ---------------------------------------------------------

    @Volatile
    private var viewportW = 1

    @Volatile
    private var viewportH = 1

    @Volatile
    var ready = false
        private set

    private var lastNanos = 0L
    private var timeSec = 0f

    /** Optional pointer for node picking — set from UI thread. */
    @Volatile
    private var pendingTap: FloatArray? = null

    fun enqueueTap(x: Float, y: Float) {
        pendingTap = floatArrayOf(x, y)
    }

    // ------------------------------------------------------------------
    // Renderer callbacks
    // ------------------------------------------------------------------

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.04f, 0.05f, 0.06f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)

        sceneProgram = ShaderProgram(Shaders.SCENE_VERTEX, Shaders.SCENE_FRAGMENT)
        cameraProgram = ShaderProgram(Shaders.CAMERA_VERTEX, Shaders.CAMERA_FRAGMENT)

        // Camera external OES texture
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        cameraTexId = tex[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_LINEAR
        )
        ar.cameraTextureId = cameraTexId

        buildCameraQuad()

        // Procedural meshes
        nodeMesh = GLMesh(
            ProceduralGeometryFactory.createNodeMesh(
                radius = 0.018f,
                color = ProceduralGeometryFactory.Rgba.CYAN
            )
        )
        // Unit cylinder along +Y, length 1, radius 1 — scaled per edge
        edgeMesh = GLMesh(
            ProceduralGeometryFactory.createCylinder(
                a = Vec3(0f, 0f, 0f),
                b = Vec3(0f, 1f, 0f),
                radius = 0.0045f,
                radialSegments = 8,
                color = ProceduralGeometryFactory.Rgba.CYAN
            )
        )
        ringMesh = GLMesh(
            ProceduralGeometryFactory.createTorus(
                majorRadius = 1f,
                minorRadius = 0.012f,
                majorSegments = 72,
                minorSegments = 6,
                color = ProceduralGeometryFactory.Rgba.CYAN,
                alpha = 0.55f
            )
        )
        reticleMesh = GLMesh(
            ProceduralGeometryFactory.createReticle(
                radius = 0.10f,
                thickness = 0.0055f
            )
        )
        floorMesh = GLMesh(
            ProceduralGeometryFactory.createDisc(
                radius = 0.18f,
                color = ProceduralGeometryFactory.Rgba.CYAN,
                alpha = 0.12f
            )
        )

        ready = true
        lastNanos = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width.coerceAtLeast(1)
        viewportH = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportW, viewportH)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000.0).toFloat()
        lastNanos = now
        timeSec += dt.coerceIn(0f, 0.05f)

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        val frame = ar.updateFrame(viewportW, viewportH)

        // Camera background
        if (frame != null && frame.camera.trackingState == TrackingState.TRACKING) {
            drawCameraBackground(frame)
        }

        // Simulation tick
        sim.update(dt.coerceIn(0f, 0.05f))

        // Handle pending tap → node activation
        pendingTap?.let { tap ->
            pendingTap = null
            if (ar.isPlaced) {
                pickAndActivate(tap[0], tap[1])
            }
        }

        // Placement flow
        if (frame != null) {
            ar.consumePendingPlace(frame)
        }

        if (frame == null || frame.camera.trackingState != TrackingState.TRACKING) {
            return
        }

        frame.camera.getViewMatrix(view, 0)
        frame.camera.getProjectionMatrix(projection, 0, 0.05f, 40f)

        if (!ar.isPlaced) {
            drawReticle(frame)
        } else {
            drawSculpture()
        }
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    private fun drawCameraBackground(frame: Frame) {
        updateCameraUvs(frame)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        val program = cameraProgram ?: return
        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        program.setInt("uCameraTex", 0)

        GLES30.glBindVertexArray(cameraQuadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawReticle(frame: Frame) {
        val program = sceneProgram ?: return
        val pose = ar.reticle.pose ?: return

        program.use()
        program.setVec3("uLightDir", 0.35f, 0.9f, 0.25f)
        program.setFloat("uTime", timeSec)
        program.setFloat("uAlpha", 1f)
        program.setVec3("uEmissive", 0.25f, 0.85f, 0.80f)
        program.setFloat("uEmissiveBoost", 0.55f + 0.25f * sin(timeSec * 2.4f))

        pose.toMatrix(model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, mvp, 0, model, 0)
        program.setMat4("uMvp", mvp)
        program.setMat4("uModel", model)
        reticleMesh?.draw()

        // Soft floor glow under reticle
        program.setVec3("uEmissive", 0.15f, 0.55f, 0.52f)
        program.setFloat("uEmissiveBoost", 0.35f)
        program.setFloat("uAlpha", 0.85f)
        floorMesh?.draw()
    }

    private fun drawSculpture() {
        val program = sceneProgram ?: return
        val snap = sim.snapshot()

        // Root transform: anchor * user yaw * user scale * bob
        ar.anchorPoseMatrix(anchorM)

        Matrix.setIdentityM(tmpA, 0)
        Matrix.translateM(tmpA, 0, 0f, snap.rootBob + 0.11f, 0f)
        Matrix.rotateM(tmpA, 0, snap.rootSpin + ar.userYawDeg, 0f, 1f, 0f)
        Matrix.rotateM(tmpA, 0, 8f * sin(timeSec * 0.25f), 1f, 0f, 0f)
        Matrix.scaleM(tmpA, 0, ar.userScale, ar.userScale, ar.userScale)

        Matrix.multiplyMM(tmpB, 0, anchorM, 0, tmpA, 0)
        // tmpB = sculpture local → world

        program.use()
        program.setVec3("uLightDir", 0.30f, 0.95f, 0.20f)
        program.setFloat("uTime", timeSec)

        // Floor ambience
        program.setFloat("uAlpha", 0.55f)
        program.setVec3("uEmissive", 0.12f, 0.42f, 0.40f)
        program.setFloat("uEmissiveBoost", 0.25f + 0.35f * snap.harmonyProgress)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, 0f, 0.002f, 0f)
        Matrix.multiplyMM(model, 0, tmpB, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, mvp, 0, model, 0)
        program.setMat4("uMvp", mvp)
        program.setMat4("uModel", model)
        floorMesh?.draw()

        // Rings
        snap.ringRadii.forEachIndexed { i, radius ->
            val spin = if (i < snap.ringSpins.size) snap.ringSpins[i] else 0f
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, 0f, 0.01f * i, 0f)
            Matrix.rotateM(model, 0, spin, 0f, 1f, 0f)
            Matrix.rotateM(model, 0, 12f * sin(timeSec * 0.2f + i), 1f, 0f, 0.2f)
            Matrix.scaleM(model, 0, radius, radius, radius)
            Matrix.multiplyMM(model, 0, tmpB, 0, model, 0)
            Matrix.multiplyMM(mvp, 0, projection, 0, view, 0)
            Matrix.multiplyMM(mvp, 0, mvp, 0, model, 0)

            val pulse = snap.harmonyProgress
            val mixT = (0.25f + 0.55f * pulse).coerceIn(0f, 1f)
            val er = 0.20f + 0.75f * mixT
            val eg = 0.55f + 0.35f * (1f - mixT)
            val eb = 0.60f + 0.30f * (1f - mixT)

            program.setMat4("uMvp", mvp)
            program.setMat4("uModel", model)
            program.setFloat("uAlpha", 0.42f + 0.35f * pulse)
            program.setVec3("uEmissive", er, eg, eb)
            program.setFloat("uEmissiveBoost", 0.35f + 0.85f * pulse)
            ringMesh?.draw()
        }

        // Edges
        val nodePos = snap.nodes
        snap.edges.forEach { (a, b, pulse) ->
            if (a !in nodePos.indices || b !in nodePos.indices) return@forEach
            drawEdge(nodePos[a], nodePos[b], pulse, tmpB, program)
        }

        // Nodes
        snap.nodes.forEachIndexed { i, pos ->
            drawNode(i, pos, snap, tmpB, program)
        }
    }

    private fun drawEdge(
        a: Vec3,
        b: Vec3,
        pulse: Float,
        root: FloatArray,
        program: ShaderProgram
    ) {
        val mesh = edgeMesh ?: return
        val dir = b - a
        val len = dir.length()
        if (len < 1e-5f) return

        // Orient unit-Y cylinder to dir, then scale & place
        Matrix.setIdentityM(model, 0)
        // translate to midpoint
        val mid = (a + b) * 0.5f
        Matrix.translateM(model, 0, mid.x, mid.y, mid.z)

        // rotate +Y to dir
        val d = dir.normalized()
        val dotY = (d.dot(Vec3.UP)).coerceIn(-1f, 1f)
        val angle = Math.toDegrees(kotlin.math.acos(dotY.toDouble())).toFloat()
        val axis = if (abs(dotY) > 0.999f) {
            Vec3(1f, 0f, 0f)
        } else {
            Vec3.UP.cross(d).normalized()
        }
        Matrix.rotateM(model, 0, angle, axis.x, axis.y, axis.z)
        Matrix.scaleM(model, 0, 1f, len, 1f)

        Matrix.multiplyMM(model, 0, root, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, mvp, 0, model, 0)

        program.setMat4("uMvp", mvp)
        program.setMat4("uModel", model)

        val glow = pulse.coerceIn(0f, 1f)
        // Cyan base → amber pulse
        program.setVec3(
            "uEmissive",
            0.18f + 0.85f * glow,
            0.55f + 0.25f * (1f - glow),
            0.62f - 0.15f * glow
        )
        program.setFloat("uEmissiveBoost", 0.25f + 1.35f * glow)
        program.setFloat("uAlpha", 0.45f + 0.55f * glow)
        mesh.draw()
    }

    private fun drawNode(
        index: Int,
        pos: Vec3,
        snap: SimulationEngine.Snapshot,
        root: FloatArray,
        program: ShaderProgram
    ) {
        val mesh = nodeMesh ?: return
        val phase = snap.phases.getOrElse(index) { 0f }
        val energy = snap.energies.getOrElse(index) { 0.5f }
        val glow = snap.glows.getOrElse(index) { 0f }

        // Breathing scale
        val breathe = 1f + 0.08f * sin(timeSec * 1.8f + index * 0.7f) + glow * 0.25f

        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, pos.x, pos.y, pos.z)
        Matrix.rotateM(model, 0, timeSec * 25f + index * 30f, 0f, 1f, 0f)
        Matrix.scaleM(model, 0, breathe, breathe, breathe)

        Matrix.multiplyMM(model, 0, root, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, mvp, 0, model, 0)

        program.setMat4("uMvp", mvp)
        program.setMat4("uModel", model)

        // Phase → cyan ↔ amber gradient
        val hueT = phase
        val er = 0.20f + 0.75f * hueT
        val eg = 0.85f - 0.15f * hueT
        val eb = 0.82f - 0.35f * hueT

        program.setVec3("uEmissive", er, eg, eb)
        program.setFloat("uEmissiveBoost", 0.25f + 1.1f * energy + 1.6f * glow)
        program.setFloat("uAlpha", 0.92f)
        mesh.draw()
    }

    // ------------------------------------------------------------------
    // Picking
    // ------------------------------------------------------------------

    private fun pickAndActivate(screenX: Float, screenY: Float) {
        val snap = sim.snapshot()
        if (snap.nodes.isEmpty()) return

        // Project each node to screen space and pick the closest
        var best = -1
        var bestDist = 96f // px

        val world = FloatArray(4)
        val clip = FloatArray(4)

        Matrix.multiplyMM(tmpA, 0, projection, 0, view, 0)
        // rebuild root
        ar.anchorPoseMatrix(anchorM)
        Matrix.setIdentityM(tmpB, 0)
        Matrix.translateM(tmpB, 0, 0f, snap.rootBob + 0.11f, 0f)
        Matrix.rotateM(tmpB, 0, snap.rootSpin + ar.userYawDeg, 0f, 1f, 0f)
        Matrix.scaleM(tmpB, 0, ar.userScale, ar.userScale, ar.userScale)
        Matrix.multiplyMM(anchorM, 0, anchorM, 0, tmpB, 0)
        Matrix.multiplyMM(tmpA, 0, tmpA, 0, anchorM, 0)

        snap.nodes.forEachIndexed { i, p ->
            world[0] = p.x; world[1] = p.y; world[2] = p.z; world[3] = 1f
            Matrix.multiplyMV(clip, 0, tmpA, 0, world, 0)
            if (clip[3] == 0f) return@forEachIndexed
            val ndcX = clip[0] / clip[3]
            val ndcY = clip[1] / clip[3]
            val sx = (ndcX * 0.5f + 0.5f) * viewportW
            val sy = (0.5f - ndcY * 0.5f) * viewportH
            val dx = sx - screenX
            val dy = sy - screenY
            val dist = sqrt(dx * dx + dy * dy)
            if (dist < bestDist) {
                bestDist = dist
                best = i
            }
        }

        if (best >= 0) {
            // activateNode() already fires onPulse → HarmonicSynth
            sim.activateNode(best)
        } else {
            // Empty tap: soft ambient pulse from the centre node
            sim.activateNode(0)
        }
    }

    // ------------------------------------------------------------------
    // Camera quad
    // ------------------------------------------------------------------

    private fun buildCameraQuad() {
        // Positions only (NDC). UVs are rewritten each frame from ARCore.
        val positions = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )
        val vao = IntArray(1)
        val vbo = IntArray(2)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(2, vbo, 0)
        cameraQuadVao = vao[0]
        cameraQuadVbo = vbo[0]
        val uvVbo = vbo[1]

        GLES30.glBindVertexArray(cameraQuadVao)

        // Attribute 0 — positions (static)
        val posBuf = ByteBuffer.allocateDirect(positions.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(positions).position(0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cameraQuadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, positions.size * 4, posBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)

        // Attribute 1 — texture UVs (dynamic)
        val defaultUv = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, uvVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, defaultUv, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 8, 0)

        cameraUvVbo = uvVbo
        GLES30.glBindVertexArray(0)
    }

    /** Rewrite camera UVs from ARCore display→texture transform. */
    private fun updateCameraUvs(frame: Frame) {
        if (!cameraUvDirty && !frame.hasDisplayGeometryChanged()) return
        try {
            cameraDisplayUv.position(0)
            cameraTexUv.position(0)
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                cameraDisplayUv,
                Coordinates2d.TEXTURE_NORMALIZED,
                cameraTexUv
            )
            cameraTexUv.position(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cameraUvVbo)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, 8 * 4, cameraTexUv)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            cameraUvDirty = false
        } catch (_: Exception) {
            // Keep default UVs if transform is not ready yet
        }
    }

    fun surfaceDestroyed() {
        // GL calls must run on the GL thread with a current context.
        nodeMesh?.delete()
        edgeMesh?.delete()
        ringMesh?.delete()
        reticleMesh?.delete()
        floorMesh?.delete()
        sceneProgram?.delete()
        cameraProgram?.delete()
        nodeMesh = null
        edgeMesh = null
        ringMesh = null
        reticleMesh = null
        floorMesh = null
        sceneProgram = null
        cameraProgram = null
        if (cameraTexId >= 0) {
            GLES30.glDeleteTextures(1, intArrayOf(cameraTexId), 0)
            cameraTexId = -1
        }
        if (cameraQuadVao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(cameraQuadVao), 0)
            cameraQuadVao = 0
        }
        if (cameraQuadVbo != 0) {
            GLES30.glDeleteBuffers(2, intArrayOf(cameraQuadVbo, cameraUvVbo), 0)
            cameraQuadVbo = 0
            cameraUvVbo = 0
        }
        cameraUvDirty = true
        ready = false
    }

    /** Queue [surfaceDestroyed] onto the GL thread. Safe from the UI thread. */
    fun releaseOnGlThread(glView: GLSurfaceView?) {
        if (glView != null) {
            glView.queueEvent { surfaceDestroyed() }
            glView.onPause()
        } else {
            surfaceDestroyed()
        }
    }
}
