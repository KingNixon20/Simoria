package com.simoria.rendering

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import com.simoria.ar.ARWorldController
import com.simoria.audio.HarmonicSynth
import com.simoria.simulation.EcosystemSimulation
import com.simoria.world.VoxelMeshBuilder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

/**
 * OpenGL ES 3.0 renderer for the floating Theoria-style voxel diorama.
 *
 * Two modes:
 *  - AR ([freeCam] == null): ARCore camera background + anchored island
 *  - NON-AR ([freeCam] != null): procedural skybox + orbit camera
 *
 * AR frame:
 *  1. ARCore session update + camera background blit
 *  2. Ecosystem tick + interpolation
 *  3. Draw reticle (pre-placement) or terrain + entities
 *
 * NON-AR frame:
 *  1. Ecosystem tick
 *  2. Skybox, then terrain + entities from the free orbit camera
 */
class SceneRenderer(
    private val ar: ARWorldController,
    private val sim: EcosystemSimulation,
    private val synth: HarmonicSynth,
    private val freeCam: FreeCameraController? = null
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "SimoriaAR"

        /**
         * Physical longest-axis size of the island in meters at userScale = 1.
         * Default userScale is 0.5 → ~0.28 m tabletop, camera never inside the mesh.
         */
        const val ISLAND_PHYSICAL_SIZE = 0.55f

        /** How far the diorama floats above the detected table (meters). */
        const val ISLAND_FLOAT_HEIGHT = 0.025f

        /** Island span in free-camera world units (NON-AR mode). */
        const val FREE_ISLAND_SIZE = 1.7f

        /** Camera background is the live feed only — never a skybox/mesh. */
        private const val DRAW_WORLD_ONLY_WHEN_PLACED = true
    }

    private val freeMode: Boolean get() = freeCam != null

    private var sceneProgram: ShaderProgram? = null
    private var cameraProgram: ShaderProgram? = null
    private var skyProgram: ShaderProgram? = null

    private var terrainMesh: GLMesh? = null
    private var waterMesh: GLMesh? = null
    private var entityMesh: GLMesh? = null
    private var reticleMesh: GLMesh? = null

    private var cameraTexId = -1
    private var cameraQuadVao = 0
    private var cameraQuadVbo = 0
    private var cameraUvVbo = 0

    private var skyQuadVao = 0
    private var skyQuadVbo = 0

    private val cameraDisplayUv: FloatBuffer = ByteBuffer
        .allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    private val cameraTexUv: FloatBuffer = ByteBuffer
        .allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    private var cameraUvDirty = true

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val tmpA = FloatArray(16)
    private val tmpB = FloatArray(16)

    private var viewportW = 1
    private var viewportH = 1
    private var lastNanos = 0L
    private var elapsed = 0f
    private var ready = false
    private var lastStatusLog = 0f

    private val entityRenderer = VoxelEntityRenderer()
    private var terrainDirty = true

    // Pending tap in view space
    @Volatile
    private var pendingTapX = Float.NaN
    @Volatile
    private var pendingTapY = Float.NaN

    // Light estimation from ARCore (filled each frame)
    private var lightDir = floatArrayOf(0.35f, 0.85f, 0.4f)
    private var lightColor = floatArrayOf(1f, 0.98f, 0.94f)
    private var ambient = 0.65f

    init {
        sim.addTerrainListener { terrainDirty = true }
    }

    fun enqueueTap(x: Float, y: Float) {
        pendingTapX = x
        pendingTapY = y
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // Opaque dark grey — never transparent (alpha + composite = washed fog).
        GLES30.glClearColor(0.05f, 0.05f, 0.06f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)

        sceneProgram = ShaderProgram(Shaders.SCENE_VERTEX, Shaders.SCENE_FRAGMENT)
        skyProgram = ShaderProgram(Shaders.SKY_VERTEX, Shaders.SKY_FRAGMENT)

        if (freeMode) {
            buildSkyQuad()
            terrainDirty = true
            ready = true
            lastNanos = SystemClock.elapsedRealtimeNanos()
            Log.i(TAG, "onSurfaceCreated: FREE mode scene=${sceneProgram?.programId} sky=${skyProgram?.programId}")
            return
        }

        cameraProgram = ShaderProgram(Shaders.CAMERA_VERTEX, Shaders.CAMERA_FRAGMENT)

        // Camera texture (OES external — ARCore writes the live feed into this)
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        cameraTexId = tex[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        // Bind + resume immediately so ARCore starts writing camera frames.
        ar.onCameraTextureReady(cameraTexId)

        buildCameraQuad()
        buildSkyQuad()
        buildReticle()
        terrainDirty = true
        ready = true
        lastNanos = SystemClock.elapsedRealtimeNanos()
        Log.i(TAG, "onSurfaceCreated: cameraTexId=$cameraTexId scene=${sceneProgram?.programId} cam=${cameraProgram?.programId}")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width.coerceAtLeast(1)
        viewportH = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportW, viewportH)
        Log.i(TAG, "onSurfaceChanged: ${viewportW}x${viewportH}")
    }

    override fun onDrawFrame(gl: GL10?) {
        if (!ready) return
        val now = SystemClock.elapsedRealtimeNanos()
        val dt = ((now - lastNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
        lastNanos = now
        elapsed += dt

        if (freeMode) {
            drawFreeFrame(dt)
            return
        }

        // --- ARCore camera background (always first, opaque) ---------------
        val frame = ar.updateFrame(viewportW, viewportH)

        // Full-screen opaque clear so we never expose a transparent layer.
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glClearColor(0.05f, 0.05f, 0.06f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        if (frame != null && cameraTexId >= 0) {
            updateCameraUv(frame)
            drawCameraBackground()
        }
        logCameraStatus(frame)

        if (frame != null && frame.camera.trackingState == TrackingState.TRACKING) {
            ar.consumePendingPlace(frame)
            consumeTap()
            sampleLight(frame)
        }

        // --- Simulation --------------------------------------------------
        sim.update(dt)
        val snap = sim.snapshot()
        val day = snap.dayTint

        // Blend ARCore ambient intensity with day cycle
        val amb = (day.ambient * 0.7f + ambient * 0.3f).coerceIn(0.2f, 1.2f)
        val lr = day.lightColorR * 0.65f + lightColor[0] * 0.35f
        val lg = day.lightColorG * 0.65f + lightColor[1] * 0.35f
        val lb = day.lightColorB * 0.65f + lightColor[2] * 0.35f

        // Prefer day-cycle direction, gently blend toward AR light
        val ldx = day.lightDirX * 0.6f + lightDir[0] * 0.4f
        val ldy = day.lightDirY * 0.6f + lightDir[1] * 0.4f
        val ldz = day.lightDirZ * 0.6f + lightDir[2] * 0.4f

        // --- Matrices ----------------------------------------------------
        // Always prefer ARCore's camera projection so the background FOV
        // matches the live feed (no extra digital zoom).
        if (frame != null) {
            frame.camera.getProjectionMatrix(projection, 0, 0.06f, 48f)
            frame.camera.getViewMatrix(view, 0)
        } else {
            Matrix.perspectiveM(projection, 0, 50f, viewportW.toFloat() / viewportH, 0.05f, 50f)
            Matrix.setLookAtM(view, 0, 0f, 1.4f, 2.2f, 0f, 0.6f, 0f, 0f, 1f, 0f)
        }

        buildIslandModel(model)

        Matrix.multiplyMM(tmpA, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, tmpA, 0, model, 0)

        // --- Geometry rebuild ---------------------------------------------
        if (terrainDirty) {
            rebuildTerrain()
            terrainDirty = false
        }
        // Skip entity GPU rebuild while the island is hidden.
        if (ar.isPlaced) {
            rebuildEntities(snap)
        }

        // --- Draw ----------------------------------------------------------
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        if (!ar.isPlaced && DRAW_WORLD_ONLY_WHEN_PLACED) {
            // Camera feed + reticle ONLY. Never draw terrain/entities/water
            // at the origin — that puts the camera inside the map.
            drawReticle()
        } else if (ar.isPlaced) {
            drawSceneMeshes(snap, ldx, ldy, ldz, lr, lg, lb, amb, day.skyTintR, day.skyTintG, day.skyTintB)
        }
    }

    /**
     * NON-AR frame: procedural skybox + island from the free orbit camera.
     * No camera feed, no plane placement — the island is always visible.
     */
    private fun drawFreeFrame(dt: Float) {
        val cam = freeCam ?: return

        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glClearColor(0.05f, 0.05f, 0.06f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        sim.update(dt)
        val snap = sim.snapshot()
        val day = snap.dayTint

        // Day-cycle lighting only (no ARCore light estimate in free mode)
        val amb = day.ambient.coerceIn(0.25f, 1.2f)
        val lr = day.lightColorR
        val lg = day.lightColorG
        val lb = day.lightColorB
        val ldx = day.lightDirX
        val ldy = day.lightDirY
        val ldz = day.lightDirZ

        cam.projectionMatrix(projection, viewportW.toFloat() / viewportH)
        cam.viewMatrix(view)
        buildFreeIslandModel(model)

        Matrix.multiplyMM(tmpA, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, tmpA, 0, model, 0)

        consumeTapFree()
        drawSky(day, amb)

        if (terrainDirty) {
            rebuildTerrain()
            terrainDirty = false
        }
        rebuildEntities(snap)

        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        drawSceneMeshes(snap, ldx, ldy, ldz, lr, lg, lb, amb, day.skyTintR, day.skyTintG, day.skyTintB)
    }

    private fun buildIslandModel(out: FloatArray) {
        Matrix.setIdentityM(out, 0)
        val a = ar.anchor
        if (a == null || a.trackingState != TrackingState.TRACKING || !ar.isPlaced) {
            // Identity model with no draw = camera is never inside the island.
            return
        }

        a.pose.toMatrix(tmpB, 0)
        Matrix.multiplyMM(out, 0, tmpB, 0, out, 0)

        // Sit on the table, floating slightly above the detected surface
        Matrix.translateM(out, 0, 0f, ISLAND_FLOAT_HEIGHT, 0f)

        if (abs(ar.userYawDeg) > 0.01f) {
            Matrix.rotateM(out, 0, ar.userYawDeg, 0f, 1f, 0f)
        }

        // Default userScale = 0.5 → half-size diorama (normal tabletop framing)
        val vox = islandVoxelScale()
        val s = (vox * ar.userScale).coerceIn(0.002f, 0.04f)
        Matrix.scaleM(out, 0, s, s, s)

        // Centre the voxel island on its XZ midpoint, base at y=0
        Matrix.translateM(out, 0, -sim.world.centerX, 0f, -sim.world.centerZ)
    }

    /** Maps one voxel block to meters so the island is [ISLAND_PHYSICAL_SIZE] wide. */
    private fun islandVoxelScale(): Float {
        val span = maxOf(sim.world.sizeX, sim.world.sizeZ).toFloat().coerceAtLeast(1f)
        return ISLAND_PHYSICAL_SIZE / span
    }

    /**
     * NON-AR model: island centred at the origin, sized to [FREE_ISLAND_SIZE]
     * world units so the default orbit camera frames it nicely.
     */
    private fun buildFreeIslandModel(out: FloatArray) {
        Matrix.setIdentityM(out, 0)
        val span = maxOf(sim.world.sizeX, sim.world.sizeZ).toFloat().coerceAtLeast(1f)
        val s = FREE_ISLAND_SIZE / span
        Matrix.translateM(out, 0, 0f, -0.12f, 0f)
        Matrix.scaleM(out, 0, s, s, s)
        Matrix.translateM(out, 0, -sim.world.centerX, 0f, -sim.world.centerZ)
    }

    /** Fullscreen gradient sky (NON-AR). Drawn first, no depth. */
    private fun drawSky(day: com.simoria.simulation.SimTypes.DayTint, amb: Float) {
        val prog = skyProgram ?: return
        if (skyQuadVao == 0) return

        // Reconstruct world-space view rays from the inverse view-projection
        Matrix.multiplyMM(tmpA, 0, projection, 0, view, 0)
        if (!Matrix.invertM(tmpB, 0, tmpA, 0)) return

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_BLEND)

        prog.use()
        prog.setMat4("uInvViewProj", tmpB)
        prog.setVec3("uSkyTint", day.skyTintR, day.skyTintG, day.skyTintB)
        prog.setVec3("uLightDir", day.lightDirX, day.lightDirY, day.lightDirZ)
        prog.setVec3("uLightColor", day.lightColorR, day.lightColorG, day.lightColorB)
        prog.setFloat("uAmbient", amb)
        prog.setFloat("uTime", elapsed)

        GLES30.glBindVertexArray(skyQuadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)

        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun buildSkyQuad() {
        if (skyQuadVao != 0) return
        val vao = IntArray(1)
        val vbo = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        skyQuadVao = vao[0]
        skyQuadVbo = vbo[0]

        GLES30.glBindVertexArray(skyQuadVao)
        val verts = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        verts.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        verts.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, skyQuadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, verts, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun drawSceneMeshes(
        snap: com.simoria.simulation.SimTypes.SimSnapshot,
        ldx: Float, ldy: Float, ldz: Float,
        lr: Float, lg: Float, lb: Float,
        amb: Float,
        skyR: Float, skyG: Float, skyB: Float
    ) {
        val prog = sceneProgram ?: return
        prog.use()
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        prog.setMat4("uMvp", mvp)
        prog.setMat4("uModel", model)
        prog.setVec3("uLightDir", ldx, ldy, ldz)
        prog.setVec3("uLightColor", lr, lg, lb)
        prog.setFloat("uAmbient", amb)
        prog.setVec3("uSkyTint", skyR, skyG, skyB)
        prog.setFloat("uTime", elapsed)
        prog.setFloat("uAlpha", 1f)
        prog.setFloat("uWaterPass", 0f)
        prog.setVec3("uEmissive", 0f, 0f, 0f)
        prog.setFloat("uEmissiveBoost", 0f)

        terrainMesh?.draw()

        // Entities with slight emissive lift at night
        val nf = 1f - amb.coerceIn(0f, 1f)
        prog.setVec3("uEmissive", 0.15f * nf, 0.08f * nf, 0.02f * nf)
        prog.setFloat("uEmissiveBoost", nf * 0.4f)
        entityMesh?.draw()

        // Water pass
        prog.setFloat("uWaterPass", 1f)
        prog.setFloat("uAlpha", 0.78f)
        prog.setVec3("uEmissive", 0.02f, 0.08f, 0.10f)
        prog.setFloat("uEmissiveBoost", 0.35f)
        waterMesh?.draw()
    }

    private fun drawReticle() {
        val mesh = reticleMesh ?: return
        val prog = sceneProgram ?: return
        ar.reticle.pose?.toMatrix(tmpA, 0) ?: return
        Matrix.translateM(tmpA, 0, 0f, 0.012f, 0f)
        val pulse = 1f + 0.03f * kotlin.math.sin(elapsed * 2.5f)
        Matrix.scaleM(tmpA, 0, pulse, 1f, pulse)

        val pv = FloatArray(16)
        val full = FloatArray(16)
        Matrix.multiplyMM(pv, 0, projection, 0, view, 0)
        Matrix.multiplyMM(full, 0, pv, 0, tmpA, 0)

        prog.use()
        prog.setMat4("uMvp", full)
        prog.setMat4("uModel", tmpA)
        prog.setVec3("uLightDir", 0.3f, 1f, 0.2f)
        prog.setVec3("uLightColor", 1f, 1f, 1f)
        prog.setFloat("uAmbient", 1f)
        prog.setVec3("uSkyTint", 0.4f, 0.9f, 0.85f)
        prog.setFloat("uTime", elapsed)
        prog.setFloat("uAlpha", 0.85f)
        prog.setFloat("uWaterPass", 0f)
        prog.setVec3("uEmissive", 0.25f, 0.85f, 0.8f)
        prog.setFloat("uEmissiveBoost", 0.55f)
        mesh.draw()
    }

    // ------------------------------------------------------------------
    // Mesh build
    // ------------------------------------------------------------------

    private fun rebuildTerrain() {
        terrainMesh?.delete()
        waterMesh?.delete()
        val meshes = VoxelMeshBuilder.build(sim.world)
        terrainMesh = GLMesh(meshes.opaque)
        waterMesh = GLMesh(meshes.water)
    }

    private fun rebuildEntities(snap: com.simoria.simulation.SimTypes.SimSnapshot) {
        val clouds = sim.cloudList().map {
            VoxelEntityRenderer.CloudQuad(it.x, it.y, it.z, it.scale)
        }
        val camp = snap.campfires.map { floatArrayOf(it.x, it.y, it.z) }
        val mesh = entityRenderer.buildEntityMesh(
            villagers = snap.villagers,
            animals = snap.animals,
            particles = snap.particles,
            clouds = clouds,
            campfires = camp
        )
        val existing = entityMesh
        if (existing == null || existing.isEmpty) {
            existing?.delete()
            entityMesh = GLMesh(mesh, dynamic = true)
        } else {
            existing.update(mesh)
        }
    }

    // ------------------------------------------------------------------
    // Camera background
    // ------------------------------------------------------------------

    private fun buildCameraQuad() {
        val vao = IntArray(1)
        val vbo = IntArray(2)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(2, vbo, 0)
        cameraQuadVao = vao[0]
        cameraQuadVbo = vbo[0]
        cameraUvVbo = vbo[1]

        GLES30.glBindVertexArray(cameraQuadVao)

        val verts = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        verts.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        verts.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cameraQuadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, verts, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)

        cameraTexUv.put(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))
        cameraTexUv.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cameraUvVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, cameraTexUv, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 8, 0)

        GLES30.glBindVertexArray(0)
    }

    private fun updateCameraUv(frame: Frame) {
        // Keep safe full-quad UVs unless ARCore gives us valid ones.
        val fallback = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
        try {
            cameraDisplayUv.position(0)
            cameraDisplayUv.rewind()
            cameraTexUv.position(0)
            cameraTexUv.rewind()
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                cameraDisplayUv,
                Coordinates2d.TEXTURE_NORMALIZED,
                cameraTexUv
            )
            cameraDisplayUv.rewind()
            cameraTexUv.rewind()

            // Validate — a zeroed/stale transform samples one texel (flat fog).
            var ok = true
            var sum = 0f
            val sample = FloatArray(8)
            cameraTexUv.get(sample)
            cameraTexUv.rewind()
            for (v in sample) {
                if (v.isNaN() || v.isInfinite()) ok = false
                sum += kotlin.math.abs(v)
            }
            if (!ok || sum < 1e-3f) {
                Log.w(TAG, "updateCameraUv: rejecting bad UVs (sum=$sum), using fallback")
                cameraTexUv.put(fallback)
                cameraTexUv.rewind()
            }
            cameraUvDirty = true
        } catch (t: Exception) {
            Log.w(TAG, "updateCameraUv: transform failed, using fallback", t)
            cameraTexUv.rewind()
            cameraTexUv.put(fallback)
            cameraTexUv.rewind()
            cameraUvDirty = true
        }
    }

    private fun drawCameraBackground() {
        if (cameraTexId < 0) {
            Log.w(TAG, "drawCameraBackground: no camera texture")
            return
        }
        val prog = cameraProgram ?: return

        if (cameraUvDirty) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cameraUvVbo)
            cameraTexUv.position(0)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, 8 * 4, cameraTexUv)
            cameraUvDirty = false
        }

        // Camera pass: opaque, no depth, no blend — full-screen live feed.
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)

        prog.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        prog.setInt("uCameraTex", 0)
        GLES30.glBindVertexArray(cameraQuadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        // Clear depth only so 3D (reticle / island) sits above the camera image.
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
    }

    private fun logCameraStatus(frame: Frame?) {
        if (elapsed - lastStatusLog < 2f) return
        lastStatusLog = elapsed
        val sb = StringBuilder("camera status: ")
        sb.append("session=").append(if (ar.hasSession) "yes" else "NO")
        sb.append(" tracking=").append(ar.tracking)
        sb.append(" texId=").append(cameraTexId)
        sb.append(" texBound=").append(ar.lastCameraTextureBound)
        sb.append(" frame=").append(if (frame == null) "null" else "ok")
        if (frame != null) {
            sb.append(" camState=").append(frame.camera.trackingState)
        }
        sb.append(" placed=").append(ar.isPlaced)
        Log.i(TAG, sb.toString())
    }

    // ------------------------------------------------------------------
    // Light estimation
    // ------------------------------------------------------------------

    private fun sampleLight(frame: Frame) {
        try {
            val light = frame.lightEstimate
            val pixel = light.pixelIntensity
            ambient = (pixel / 200f).coerceIn(0.25f, 1.25f)
            val color = FloatArray(16)
            light.getColorCorrection(color, 0)
            lightColor[0] = color[0].coerceIn(0.6f, 1.4f)
            lightColor[1] = color[5].coerceIn(0.6f, 1.4f)
            lightColor[2] = color[10].coerceIn(0.6f, 1.4f)
            val dir = light.environmentalHdrMainLightDirection
            if (dir != null && dir.size >= 3) {
                // ARCore light is in view space; flip Y so +Y is up in world-ish
                lightDir[0] = dir[0]
                lightDir[1] = -dir[1]
                lightDir[2] = dir[2]
                val len = kotlin.math.sqrt(
                    lightDir[0] * lightDir[0] + lightDir[1] * lightDir[1] + lightDir[2] * lightDir[2]
                )
                if (len > 1e-3f) {
                    lightDir[0] /= len
                    lightDir[1] /= len
                    lightDir[2] /= len
                }
            }
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------
    // Tap → world
    // ------------------------------------------------------------------

    private fun consumeTapFree() {
        val sx = pendingTapX
        val sy = pendingTapY
        if (sx.isNaN() || sy.isNaN()) return
        pendingTapX = Float.NaN
        pendingTapY = Float.NaN
        interactAtScreenPoint(sx, sy)
    }

    private fun consumeTap() {
        val sx = pendingTapX
        val sy = pendingTapY
        if (sx.isNaN() || sy.isNaN()) return
        pendingTapX = Float.NaN
        pendingTapY = Float.NaN
        interactAtScreenPoint(sx, sy)
    }

    /**
     * Unproject a screen point onto the island's interaction plane (y = 1
     * in island-local space) and poke the simulation there.
     *
     * @return true when the ray hit the plane in front of the camera
     */
    private fun interactAtScreenPoint(sx: Float, sy: Float): Boolean {
        // Prefer island-space approximation: unproject onto y = 0.5 in model
        val invVp = FloatArray(16)
        val vp = FloatArray(16)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        if (!Matrix.invertM(invVp, 0, vp, 0)) return false

        val nx = 2f * sx / viewportW - 1f
        val ny = 1f - 2f * sy / viewportH
        val near = floatArrayOf(nx, ny, -1f, 1f)
        val far = floatArrayOf(nx, ny, 1f, 1f)
        val pN = FloatArray(4)
        val pF = FloatArray(4)
        Matrix.multiplyMV(pN, 0, invVp, 0, near, 0)
        Matrix.multiplyMV(pF, 0, invVp, 0, far, 0)
        for (i in 0..3) {
            pN[i] /= pN[3]
            pF[i] /= pF[3]
        }

        // Transform ray into island-local space using inverse model
        val invModel = FloatArray(16)
        if (!Matrix.invertM(invModel, 0, model, 0)) return false
        val lN = FloatArray(4)
        val lF = FloatArray(4)
        Matrix.multiplyMV(lN, 0, invModel, 0, pN, 0)
        Matrix.multiplyMV(lF, 0, invModel, 0, pF, 0)
        for (i in 0..3) {
            lN[i] /= lN[3]
            lF[i] /= lF[3]
        }

        val ox = lN[0]; val oy = lN[1]; val oz = lN[2]
        val dx = lF[0] - lN[0]
        val dy = lF[1] - lN[1]
        val dz = lF[2] - lN[2]
        val planeY = 1.0f
        val t = if (abs(dy) < 1e-4f) 0f else (planeY - oy) / dy
        if (t < 0f) return false
        val wx = ox + dx * t
        val wz = oz + dz * t

        sim.interactAt(wx, wz)
        synth.playTone(523.25f, durationMs = 180, gain = 0.08f, partials = 2)
        return true
    }

    // ------------------------------------------------------------------
    // Reticle mesh (ring)
    // ------------------------------------------------------------------

    private fun buildReticle() {
        reticleMesh?.delete()
        // Torus-like ring built from thin boxes
        var mesh = VoxelMeshBuilder.MeshData(FloatArray(0), IntArray(0), 0)
        val segments = 28
        val radius = 0.12f
        for (i in 0 until segments) {
            val a0 = i * Math.PI.toFloat() * 2f / segments
            val a1 = (i + 1) * Math.PI.toFloat() * 2f / segments
            val x0 = kotlin.math.cos(a0) * radius
            val z0 = kotlin.math.sin(a0) * radius
            val x1 = kotlin.math.cos(a1) * radius
            val z1 = kotlin.math.sin(a1) * radius
            val mx = (x0 + x1) * 0.5f
            val mz = (z0 + z1) * 0.5f
            val seg = kotlin.math.sqrt((x1 - x0) * (x1 - x0) + (z1 - z0) * (z1 - z0))
            mesh = VoxelMeshBuilder.merge(
                mesh,
                VoxelMeshBuilder.buildBox(
                    mx, 0f, mz,
                    seg * 1.15f, 0.008f, 0.018f,
                    floatArrayOf(0.30f, 0.91f, 0.88f, 0.75f)
                )
            )
        }
        // Inner dot
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                0f, 0f, 0f,
                0.03f, 0.01f, 0.03f,
                floatArrayOf(0.30f, 0.91f, 0.88f, 0.9f)
            )
        )
        reticleMesh = GLMesh(mesh)
    }

    fun surfaceDestroyed() {
        terrainMesh?.delete()
        waterMesh?.delete()
        entityMesh?.delete()
        reticleMesh?.delete()
        sceneProgram?.delete()
        cameraProgram?.delete()
        skyProgram?.delete()
        terrainMesh = null
        waterMesh = null
        entityMesh = null
        reticleMesh = null
        sceneProgram = null
        cameraProgram = null
        skyProgram = null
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
        if (skyQuadVao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(skyQuadVao), 0)
            skyQuadVao = 0
        }
        if (skyQuadVbo != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(skyQuadVbo), 0)
            skyQuadVbo = 0
        }
        cameraUvDirty = true
        ready = false
    }

    fun releaseOnGlThread(glView: GLSurfaceView?) {
        if (glView != null) {
            glView.queueEvent { surfaceDestroyed() }
            glView.onPause()
        } else {
            surfaceDestroyed()
        }
    }
}
