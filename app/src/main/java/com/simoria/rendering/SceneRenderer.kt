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
import com.simoria.simulation.CreateElement
import com.simoria.simulation.EcosystemSimulation
import com.simoria.world.TerrainWorld
import com.simoria.world.VoxelMeshBuilder
import com.simoria.world.VoxelTerrainGenerator
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sqrt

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
         * Default userScale is 0.5 → ~0.42 m tabletop, camera never inside the mesh.
         */
        const val ISLAND_PHYSICAL_SIZE = 0.85f

        /** How far the diorama sits above the detected table (meters). */
        const val ISLAND_FLOAT_HEIGHT = 0.004f

        /** Island span in free-camera world units (NON-AR mode). */
        const val FREE_ISLAND_SIZE = 1.7f

        /** Camera background is the live feed only — never a skybox/mesh. */
        private const val DRAW_WORLD_ONLY_WHEN_PLACED = true

        /** Terrain is meshed in XZ chunks so edits only rebuild a small region. */
        private const val CHUNK_BLOCKS = 96

        /** Max chunk meshes rebuilt per frame — keeps edits hitch-free. */
        private const val MAX_CHUNK_REBUILDS_PER_FRAME = 4

        /** Larger budget while the initial world mesh streams in. */
        private const val FULL_REBUILD_BUDGET = 8

        /** Directional shadow map resolution (square). */
        private const val SHADOW_MAP_SIZE = 1024

        /** How much of the direct sun is occluded inside cast shadows. */
        private const val SHADOW_STRENGTH = 0.80f

        /** Opaque blue-sky background — never dark/muddy when the feed lapses. */
        private const val CLEAR_R = 0.55f
        private const val CLEAR_G = 0.74f
        private const val CLEAR_B = 0.93f
    }

    private val freeMode: Boolean get() = freeCam != null

    private var sceneProgram: ShaderProgram? = null
    private var cameraProgram: ShaderProgram? = null
    private var skyProgram: ShaderProgram? = null
    private var shadowProgram: ShaderProgram? = null

    private var entityMesh: GLMesh? = null
    private var cloudMesh: GLMesh? = null
    private var reticleMesh: GLMesh? = null

    // Directional shadow map (depth-only FBO rendered from the sun)
    private var shadowFbo = 0
    private var shadowTex = 0
    private var shadowSize = 0
    private val lightView = FloatArray(16)
    private val lightProj = FloatArray(16)
    private val lightVP = FloatArray(16)
    private val shadowMvp = FloatArray(16)
    private val cubeCorner = FloatArray(4)
    private val cornerVec = FloatArray(4)

    // Chunked terrain meshes (opaque + water per XZ chunk)
    private var chunkCols = 0
    private var chunkRows = 0
    private var opaqueChunks: Array<GLMesh?> = emptyArray()
    private var waterChunks: Array<GLMesh?> = emptyArray()
    private var dirtyChunks: BooleanArray = BooleanArray(0)
    private var meshedWorld: TerrainWorld? = null
    private var pendingFullRebuild = true
    private var fullRebuildActive = false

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
    private var entityFrame = 0
    private var cloudFrame = 1

    // Pending tap in view space
    @Volatile
    private var pendingTapX = Float.NaN
    @Volatile
    private var pendingTapY = Float.NaN

    // Create mode input (written from UI thread, consumed on GL thread)
    @Volatile
    private var createMode = false
    @Volatile
    private var createElement = CreateElement.SAND
    @Volatile
    private var brushLevel = CreateElement.DEFAULT_BRUSH
    @Volatile
    private var createTapX = Float.NaN
    @Volatile
    private var createTapY = Float.NaN
    @Volatile
    private var createDragActive = false
    @Volatile
    private var createDragX = Float.NaN
    @Volatile
    private var createDragY = Float.NaN
    private var createSpawnAccum = 0f
    private val createOrigin = FloatArray(3)
    private val createDir = FloatArray(3)

    // Light estimation from ARCore (filled each frame)
    private var lightDir = floatArrayOf(0.35f, 0.85f, 0.4f)
    private var lightColor = floatArrayOf(1f, 0.98f, 0.94f)
    private var ambient = 0.65f

    init {
        sim.addTerrainListener { m -> markChunkDirty(m.x, m.z) }
    }

    fun enqueueTap(x: Float, y: Float) {
        pendingTapX = x
        pendingTapY = y
    }

    // --- Create mode API (UI thread → GL thread) ------------------------

    fun setCreateMode(enabled: Boolean, element: CreateElement) {
        createMode = enabled
        createElement = element
        createDragActive = false
        createTapX = Float.NaN
        createTapY = Float.NaN
        createSpawnAccum = 0f
    }

    fun setCreateElement(element: CreateElement) {
        createElement = element
        createSpawnAccum = 0f
    }

    /** Create-mode brush size 1..10: deposit footprint, pour rate and spread. */
    fun setBrushSize(level: Int) {
        brushLevel = level.coerceIn(CreateElement.MIN_BRUSH, CreateElement.MAX_BRUSH)
    }

    fun enqueueCreateTap(x: Float, y: Float) {
        createTapX = x
        createTapY = y
    }

    fun beginCreateDrag(x: Float, y: Float) {
        createDragX = x
        createDragY = y
        createDragActive = true
    }

    fun moveCreateDrag(x: Float, y: Float) {
        createDragX = x
        createDragY = y
        createDragActive = true
    }

    fun endCreateDrag() {
        createDragActive = false
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // Opaque daylight background — never transparent (alpha + composite = washed fog).
        GLES30.glClearColor(CLEAR_R, CLEAR_G, CLEAR_B, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_BLEND)

        sceneProgram = ShaderProgram(Shaders.SCENE_VERTEX, Shaders.SCENE_FRAGMENT)
        skyProgram = ShaderProgram(Shaders.SKY_VERTEX, Shaders.SKY_FRAGMENT)
        shadowProgram = ShaderProgram(Shaders.SHADOW_VERTEX, Shaders.SHADOW_FRAGMENT)
        ensureShadowMap()

        if (freeMode) {
            buildSkyQuad()
            pendingFullRebuild = true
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
        pendingFullRebuild = true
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
        GLES30.glClearColor(CLEAR_R, CLEAR_G, CLEAR_B, 1f)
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

        // Prefer the stable day-cycle direction, gently nudged by AR light
        // estimation. Keep the sun above the horizon so shadows stay anchored.
        var ldx = day.lightDirX * 0.72f + lightDir[0] * 0.28f
        var ldy = day.lightDirY * 0.72f + lightDir[1] * 0.28f
        var ldz = day.lightDirZ * 0.72f + lightDir[2] * 0.28f
        ldy = ldy.coerceAtLeast(0.12f)
        val lLen = sqrt(ldx * ldx + ldy * ldy + ldz * ldz).coerceAtLeast(1e-4f)
        ldx /= lLen
        ldy /= lLen
        ldz /= lLen

        // --- Matrices ----------------------------------------------------
        // Always prefer ARCore's camera projection so the background FOV
        // matches the live feed (no extra digital zoom).
        if (frame != null) {
            frame.camera.getProjectionMatrix(projection, 0, 0.08f, 40f)
            frame.camera.getViewMatrix(view, 0)
        } else {
            Matrix.perspectiveM(projection, 0, 50f, viewportW.toFloat() / viewportH, 0.05f, 60f)
            Matrix.setLookAtM(view, 0, 0f, 1.4f, 2.2f, 0f, 0.6f, 0f, 0f, 1f, 0f)
        }

        buildIslandModel(model)

        Matrix.multiplyMM(tmpA, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, tmpA, 0, model, 0)

        // Create-mode taps / drags run before the mesh rebuild so fresh edits
        // show up in the same frame (within the chunk rebuild budget).
        if (ar.isPlaced) processCreateInput(dt)

        // --- Geometry rebuild ---------------------------------------------
        updateTerrainMeshes()
        // Skip entity GPU rebuild while the island is hidden.
        if (ar.isPlaced) {
            maybeRebuildEntities(snap)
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
            val hasShadow = renderShadowMap(ldx, ldy, ldz)
            drawSceneMeshes(
                snap, ldx, ldy, ldz, lr, lg, lb, amb,
                day.skyTintR, day.skyTintG, day.skyTintB, hasShadow
            )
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
        GLES30.glClearColor(CLEAR_R, CLEAR_G, CLEAR_B, 1f)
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

        followFreeCameraTarget(cam)
        cam.projectionMatrix(projection, viewportW.toFloat() / viewportH)
        cam.viewMatrix(view)
        buildFreeIslandModel(model)

        Matrix.multiplyMM(tmpA, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, tmpA, 0, model, 0)

        processCreateInput(dt)
        consumeTapFree()
        drawSky(day, amb)

        updateTerrainMeshes()
        maybeRebuildEntities(snap)

        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        val hasShadow = renderShadowMap(ldx, ldy, ldz)
        drawSceneMeshes(
            snap, ldx, ldy, ldz, lr, lg, lb, amb,
            day.skyTintR, day.skyTintG, day.skyTintB, hasShadow
        )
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
        val s = (vox * ar.userScale).coerceIn(0.0005f, 0.04f)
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
     * Keep the free camera's orbit target at the terrain surface under its
     * XZ position, so zooming in focuses on the landscape instead of air.
     * Props (trees, huts, entities) are skipped to avoid vertical pops.
     */
    private fun followFreeCameraTarget(cam: FreeCameraController) {
        val w = sim.world
        val span = maxOf(w.sizeX, w.sizeZ).toFloat().coerceAtLeast(1f)
        val s = FREE_ISLAND_SIZE / span
        val ix = (w.centerX + cam.targetX / s).toInt().coerceIn(0, w.sizeX - 1)
        val iz = (w.centerZ + cam.targetZ / s).toInt().coerceIn(0, w.sizeZ - 1)
        var surfaceY = w.waterLevel * s
        var y = w.topAnyY(ix, iz)
        while (y >= 0) {
            if (w.getBlock(ix, y, iz).isTerrain) {
                surfaceY = (y + 1) * s
                break
            }
            y--
        }
        cam.followSurfaceHeight(surfaceY)
    }

    /**
     * NON-AR model: island centred at the origin, sized to [FREE_ISLAND_SIZE]
     * world units so the default orbit camera frames it nicely.
     */
    private fun buildFreeIslandModel(out: FloatArray) {
        Matrix.setIdentityM(out, 0)
        val span = maxOf(sim.world.sizeX, sim.world.sizeZ).toFloat().coerceAtLeast(1f)
        val s = FREE_ISLAND_SIZE / span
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
        skyR: Float, skyG: Float, skyB: Float,
        hasShadow: Boolean
    ) {
        val prog = sceneProgram ?: return
        prog.use()
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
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
        prog.setFloat("uVoxelTerrain", 1f)

        // Shadow lookup state shared by every lit pass below
        prog.setInt("uShadowMap", 0)
        prog.setMat4("uLightVP", lightVP)
        prog.setFloat("uShadowTexel", 1f / shadowSize.coerceAtLeast(1).toFloat())
        prog.setFloat("uShadowStrength", if (hasShadow) SHADOW_STRENGTH else 0f)
        prog.setFloat("uHasShadow", if (hasShadow) 1f else 0f)
        if (hasShadow && shadowTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        }

        for (i in opaqueChunks.indices) opaqueChunks[i]?.draw()

        // Entities with slight emissive lift at night (no terrain voxel grid)
        prog.setFloat("uVoxelTerrain", 0f)
        val nf = 1f - amb.coerceIn(0f, 1f)
        prog.setVec3("uEmissive", 0.15f * nf, 0.08f * nf, 0.02f * nf)
        prog.setFloat("uEmissiveBoost", nf * 0.4f)
        entityMesh?.draw()

        // Water pass
        prog.setFloat("uWaterPass", 1f)
        prog.setFloat("uAlpha", 0.80f)
        prog.setVec3("uEmissive", 0.02f, 0.08f, 0.10f)
        prog.setFloat("uEmissiveBoost", 0.25f)
        for (i in waterChunks.indices) waterChunks[i]?.draw()

        // Solid white micro-voxel clouds last: depth-written, no shadow lookup
        prog.setFloat("uWaterPass", 0f)
        prog.setFloat("uAlpha", 1f)
        prog.setVec3("uEmissive", 0f, 0f, 0f)
        prog.setFloat("uEmissiveBoost", 0f)
        prog.setFloat("uHasShadow", 0f)
        prog.setFloat("uShadowStrength", 0f)
        GLES30.glDepthMask(true)
        cloudMesh?.draw()

        if (hasShadow) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    // ------------------------------------------------------------------
    // Directional shadow map
    // ------------------------------------------------------------------

    private fun ensureShadowMap() {
        if (shadowFbo != 0) return
        val size = SHADOW_MAP_SIZE
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
            size, size, 0,
            GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_TEXTURE_2D, tex[0], 0
        )
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "shadow FBO incomplete: 0x${Integer.toHexString(status)}")
            GLES30.glDeleteFramebuffers(1, fbo, 0)
            GLES30.glDeleteTextures(1, tex, 0)
            return
        }
        shadowTex = tex[0]
        shadowFbo = fbo[0]
        shadowSize = size
    }

    /**
     * Fit an orthographic light frustum around the island's world-space
     * bounds along the sun direction, then render terrain + entities into the
     * depth-only shadow map. Returns false when no shadow map is available.
     */
    private fun renderShadowMap(ldx: Float, ldy: Float, ldz: Float): Boolean {
        val prog = shadowProgram ?: return false
        ensureShadowMap()
        if (shadowFbo == 0) return false

        updateLightVp(ldx, ldy, ldz)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, shadowSize, shadowSize)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)

        // Polygon offset as a second acne guard alongside the shader bias.
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(2.5f, 4f)

        prog.use()
        Matrix.multiplyMM(shadowMvp, 0, lightVP, 0, model, 0)
        prog.setMat4("uMvp", shadowMvp)

        for (i in opaqueChunks.indices) opaqueChunks[i]?.draw()
        entityMesh?.draw()

        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewportW, viewportH)
        return true
    }

    private fun updateLightVp(ldx: Float, ldy: Float, ldz: Float) {
        val w = sim.world
        val sizeX = w.sizeX.toFloat()
        val sizeY = w.sizeY.toFloat()
        val sizeZ = w.sizeZ.toFloat()

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (i in 0 until 8) {
            cubeCorner[0] = if ((i and 1) == 0) 0f else sizeX
            cubeCorner[1] = if ((i and 2) == 0) 0f else sizeY
            cubeCorner[2] = if ((i and 4) == 0) 0f else sizeZ
            cubeCorner[3] = 1f
            Matrix.multiplyMV(cornerVec, 0, model, 0, cubeCorner, 0)
            if (cornerVec[0] < minX) minX = cornerVec[0]
            if (cornerVec[1] < minY) minY = cornerVec[1]
            if (cornerVec[2] < minZ) minZ = cornerVec[2]
            if (cornerVec[0] > maxX) maxX = cornerVec[0]
            if (cornerVec[1] > maxY) maxY = cornerVec[1]
            if (cornerVec[2] > maxZ) maxZ = cornerVec[2]
        }

        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val cz = (minZ + maxZ) * 0.5f
        val extentX = (maxX - minX) * 0.5f
        val extentY = (maxY - minY) * 0.5f
        val extentZ = (maxZ - minZ) * 0.5f
        val radius = sqrt(extentX * extentX + extentY * extentY + extentZ * extentZ)
            .coerceAtLeast(0.05f)

        val lLen = sqrt(ldx * ldx + ldy * ldy + ldz * ldz).coerceAtLeast(1e-4f)
        val lx = ldx / lLen
        val ly = ldy / lLen
        val lz = ldz / lLen

        val dist = radius * 2.4f
        val ex = cx + lx * dist
        val ey = cy + ly * dist
        val ez = cz + lz * dist
        val upX: Float
        val upY: Float
        val upZ: Float
        if (abs(ly) > 0.95f) {
            upX = 0f; upY = 0f; upZ = 1f
        } else {
            upX = 0f; upY = 1f; upZ = 0f
        }
        Matrix.setLookAtM(lightView, 0, ex, ey, ez, cx, cy, cz, upX, upY, upZ)
        val half = radius * 1.08f
        Matrix.orthoM(lightProj, 0, -half, half, -half, half, 0.05f, dist + radius * 2.5f + 1f)
        Matrix.multiplyMM(lightVP, 0, lightProj, 0, lightView, 0)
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
        prog.setFloat("uHasShadow", 0f)
        prog.setFloat("uShadowStrength", 0f)
        prog.setFloat("uVoxelTerrain", 0f)
        mesh.draw()
    }

    // ------------------------------------------------------------------
    // Chunked terrain mesh build
    // ------------------------------------------------------------------

    /** Flag the chunk containing (x, z) — plus edge neighbours — for rebuild. */
    private fun markChunkDirty(x: Int, z: Int) {
        if (chunkCols <= 0 || dirtyChunks.isEmpty()) {
            pendingFullRebuild = true
            return
        }
        val cx = (x / CHUNK_BLOCKS).coerceIn(0, chunkCols - 1)
        val cz = (z / CHUNK_BLOCKS).coerceIn(0, chunkRows - 1)
        dirtyChunks[cz * chunkCols + cx] = true
        // Cluster edits reach ±RESOLUTION blocks past the mutating call site.
        val margin = VoxelTerrainGenerator.RESOLUTION + 1
        val lx = x - cx * CHUNK_BLOCKS
        val lz = z - cz * CHUNK_BLOCKS
        if (lx < margin && cx > 0) dirtyChunks[cz * chunkCols + cx - 1] = true
        if (lx >= CHUNK_BLOCKS - margin && cx < chunkCols - 1) dirtyChunks[cz * chunkCols + cx + 1] = true
        if (lz < margin && cz > 0) dirtyChunks[(cz - 1) * chunkCols + cx] = true
        if (lz >= CHUNK_BLOCKS - margin && cz < chunkRows - 1) dirtyChunks[(cz + 1) * chunkCols + cx] = true
    }

    /** Rebuild up to [MAX_CHUNK_REBUILDS_PER_FRAME] dirty chunks (GL thread). */
    private fun updateTerrainMeshes() {
        val w = sim.world
        val cols = (w.sizeX + CHUNK_BLOCKS - 1) / CHUNK_BLOCKS
        val rows = (w.sizeZ + CHUNK_BLOCKS - 1) / CHUNK_BLOCKS
        if (pendingFullRebuild || meshedWorld !== w || cols != chunkCols || rows != chunkRows) {
            deleteChunkMeshes()
            chunkCols = cols
            chunkRows = rows
            opaqueChunks = arrayOfNulls(cols * rows)
            waterChunks = arrayOfNulls(cols * rows)
            dirtyChunks = BooleanArray(cols * rows) { true }
            meshedWorld = w
            pendingFullRebuild = false
            fullRebuildActive = true
        }
        var budget = if (fullRebuildActive) FULL_REBUILD_BUDGET else MAX_CHUNK_REBUILDS_PER_FRAME
        var i = 0
        while (i < dirtyChunks.size && budget > 0) {
            if (dirtyChunks[i]) {
                rebuildChunk(i)
                dirtyChunks[i] = false
                budget--
            }
            i++
        }
        if (fullRebuildActive && budget > 0) fullRebuildActive = false
    }

    private fun rebuildChunk(index: Int) {
        val w = meshedWorld ?: return
        val cx = index % chunkCols
        val cz = index / chunkCols
        val minX = cx * CHUNK_BLOCKS
        val minZ = cz * CHUNK_BLOCKS
        val maxX = (minX + CHUNK_BLOCKS).coerceAtMost(w.sizeX)
        val maxZ = (minZ + CHUNK_BLOCKS).coerceAtMost(w.sizeZ)
        val meshes = VoxelMeshBuilder.buildRegion(w, minX, minZ, maxX, maxZ)

        opaqueChunks[index]?.delete()
        opaqueChunks[index] = if (meshes.opaque.vertexCount > 0) GLMesh(meshes.opaque) else null
        waterChunks[index]?.delete()
        waterChunks[index] = if (meshes.water.vertexCount > 0) GLMesh(meshes.water) else null
    }

    private fun deleteChunkMeshes() {
        opaqueChunks.forEach { it?.delete() }
        waterChunks.forEach { it?.delete() }
        opaqueChunks = emptyArray()
        waterChunks = emptyArray()
        dirtyChunks = BooleanArray(0)
        chunkCols = 0
        chunkRows = 0
        meshedWorld = null
    }

    /** Entities animate at half rate — halves per-frame GPU upload for the bigger fauna. */
    private fun maybeRebuildEntities(snap: com.simoria.simulation.SimTypes.SimSnapshot) {
        entityFrame = (entityFrame + 1) and 1
        if (entityFrame == 0) rebuildEntities(snap)
    }

    private fun rebuildEntities(snap: com.simoria.simulation.SimTypes.SimSnapshot) {
        val camp = snap.campfires.map { floatArrayOf(it.x, it.y, it.z) }
        val mesh = entityRenderer.buildEntityMesh(
            villagers = snap.villagers,
            animals = snap.animals,
            particles = snap.particles,
            campfires = camp
        )
        entityMesh = updateEntityMesh(entityMesh, mesh)

        // Clouds drift slowly — refresh their voxel mesh at half the entity rate
        cloudFrame = (cloudFrame + 1) and 1
        if (cloudFrame == 0 || cloudMesh == null) {
            val puffs = sim.cloudList().map {
                VoxelEntityRenderer.CloudPuff(it.x, it.y, it.z, it.scale, it.seed)
            }
            cloudMesh = updateEntityMesh(cloudMesh, entityRenderer.buildCloudMesh(puffs))
        }
    }

    private fun updateEntityMesh(existing: GLMesh?, mesh: VoxelMeshBuilder.MeshData): GLMesh {
        if (existing == null || existing.isEmpty) {
            existing?.delete()
            return GLMesh(mesh, dynamic = true)
        }
        existing.update(mesh)
        return existing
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
        // Each estimate is read independently — HDR-only fields can throw on
        // ambient-intensity sessions and must not discard the rest.
        try {
            val light = frame.lightEstimate
            try {
                val pixel = light.pixelIntensity
                ambient = (pixel / 200f).coerceIn(0.30f, 1.25f)
            } catch (_: Throwable) {
            }
            try {
                val color = FloatArray(16)
                light.getColorCorrection(color, 0)
                lightColor[0] = color[0].coerceIn(0.7f, 1.35f)
                lightColor[1] = color[5].coerceIn(0.7f, 1.35f)
                lightColor[2] = color[10].coerceIn(0.7f, 1.35f)
            } catch (_: Throwable) {
            }
            try {
                val dir = light.environmentalHdrMainLightDirection
                if (dir != null && dir.size >= 3) {
                    // ARCore light is in view space; flip Y so +Y is up in world-ish
                    val dirX = dir[0]
                    val dirY = -dir[1]
                    val dirZ = dir[2]
                    val len = sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ)
                    if (len > 1e-3f) {
                        lightDir[0] = dirX / len
                        lightDir[1] = dirY / len
                        lightDir[2] = dirZ / len
                    }
                }
            } catch (_: Throwable) {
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
        if (createMode) return
        interactAtScreenPoint(sx, sy)
    }

    private fun consumeTap() {
        val sx = pendingTapX
        val sy = pendingTapY
        if (sx.isNaN() || sy.isNaN()) return
        pendingTapX = Float.NaN
        pendingTapY = Float.NaN
        if (createMode) return
        interactAtScreenPoint(sx, sy)
    }

    // ------------------------------------------------------------------
    // Create mode: pointer → terrain
    // ------------------------------------------------------------------

    /**
     * Convert create-mode pointer input into particle pours or object
     * placements on the local voxel terrain.
     */
    private fun processCreateInput(dt: Float) {
        if (!createMode) {
            createSpawnAccum = 0f
            return
        }
        if (!freeMode && !ar.isPlaced) {
            createTapX = Float.NaN
            createTapY = Float.NaN
            return
        }
        val elem = createElement
        val brush = brushLevel
        val burst = 2 + brush
        val spawnRate = 5f + brush * 1.1f
        val spread = 2f + brush * 1.5f

        val tx = createTapX
        val ty = createTapY
        if (!tx.isNaN() && !ty.isNaN()) {
            createTapX = Float.NaN
            createTapY = Float.NaN
            val hit = screenToTerrain(tx, ty)
            if (hit != null) {
                if (elem.isParticle) {
                    repeat(burst) {
                        sim.spawnElementParticle(elem, hit[0], hit[2], hit[1], spread, brush)
                    }
                } else {
                    sim.placeCreateObject(elem, hit[0], hit[2], hit[1])
                }
                synth.playTone(
                    if (elem.isParticle) 330f else 523.25f,
                    durationMs = 130,
                    gain = 0.05f,
                    partials = 2
                )
            }
        }

        if (createDragActive && elem.isParticle) {
            val hit = screenToTerrain(createDragX, createDragY)
            if (hit != null) {
                createSpawnAccum += dt * spawnRate
                var count = kotlin.math.floor(createSpawnAccum).toInt()
                if (count > 10) count = 10
                if (count > 0) {
                    createSpawnAccum -= count
                    repeat(count) {
                        sim.spawnElementParticle(elem, hit[0], hit[2], hit[1], spread, brush)
                    }
                }
            }
        } else {
            createSpawnAccum = 0f
        }
    }

    /** Unproject a screen pixel into island-local voxel space (origin + dir). */
    private fun unprojectRay(
        sx: Float,
        sy: Float,
        origin: FloatArray,
        dir: FloatArray
    ): Boolean {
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
        if (abs(pN[3]) < 1e-6f || abs(pF[3]) < 1e-6f) return false
        for (i in 0..3) {
            pN[i] /= pN[3]
            pF[i] /= pF[3]
        }

        val invModel = FloatArray(16)
        if (!Matrix.invertM(invModel, 0, model, 0)) return false
        val lN = FloatArray(4)
        val lF = FloatArray(4)
        Matrix.multiplyMV(lN, 0, invModel, 0, pN, 0)
        Matrix.multiplyMV(lF, 0, invModel, 0, pF, 0)
        if (abs(lN[3]) < 1e-6f || abs(lF[3]) < 1e-6f) return false
        for (i in 0..3) {
            lN[i] /= lN[3]
            lF[i] /= lF[3]
        }

        origin[0] = lN[0]
        origin[1] = lN[1]
        origin[2] = lN[2]
        val dx = lF[0] - lN[0]
        val dy = lF[1] - lN[1]
        val dz = lF[2] - lN[2]
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 1e-5f) return false
        dir[0] = dx / len
        dir[1] = dy / len
        dir[2] = dz / len
        return true
    }

    /**
     * Ray-march from the screen point into the local voxel world and return
     * the surface hit as [x, groundY, z], or null when the ray misses.
     */
    private fun screenToTerrain(sx: Float, sy: Float): FloatArray? {
        if (!unprojectRay(sx, sy, createOrigin, createDir)) return null
        val world = sim.world
        val ox = createOrigin[0]
        val oy = createOrigin[1]
        val oz = createOrigin[2]
        val dx = createDir[0]
        val dy = createDir[1]
        val dz = createDir[2]

        // Slab test against the world AABB. Local distance from the camera to
        // the island can be thousands of micro-voxels when zoomed out, so the
        // upper bound must be effectively unbounded.
        var tMin = 0f
        var tMax = 1e9f
        val origins = floatArrayOf(ox, oy, oz)
        val dirs = floatArrayOf(dx, dy, dz)
        val maxs = floatArrayOf(
            world.sizeX.toFloat(),
            world.sizeY.toFloat(),
            world.sizeZ.toFloat()
        )
        for (axis in 0..2) {
            val o = origins[axis]
            val d = dirs[axis]
            if (abs(d) < 1e-6f) {
                if (o < 0f || o > maxs[axis]) return null
            } else {
                var t1 = (0f - o) / d
                var t2 = (maxs[axis] - o) / d
                if (t1 > t2) {
                    val tmp = t1
                    t1 = t2
                    t2 = tmp
                }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return null
            }
        }

        // March until the ray dips under the column surface (bounded so a
        // grazing ray can never stall a frame)
        var t = tMin
        var steps = 0
        while (t <= tMax && steps < 8000) {
            val px = ox + dx * t
            val py = oy + dy * t
            val pz = oz + dz * t
            if (px >= 0f && px < world.sizeX && pz >= 0f && pz < world.sizeZ) {
                val ix = px.toInt()
                val iz = pz.toInt()
                val surf = world.surfaceY(ix, iz)
                if (surf >= 0 && py <= surf + 1f) {
                    return floatArrayOf(px, (surf + 1).toFloat(), pz)
                }
            }
            t += 1.0f
            steps++
        }

        // Fallback: project onto the flat rock plane when the ray points down
        if (dy < -1e-4f) {
            val planeY = VoxelTerrainGenerator.INITIAL_SURFACE_Y
            val tp = (planeY - oy) / dy
            if (tp > 0f) {
                val px = ox + dx * tp
                val pz = oz + dz * tp
                if (px >= 0f && px < world.sizeX && pz >= 0f && pz < world.sizeZ) {
                    val surf = world.surfaceY(px.toInt(), pz.toInt())
                    val gy = if (surf >= 0) (surf + 1).toFloat() else planeY
                    return floatArrayOf(px, gy, pz)
                }
            }
        }
        return null
    }

    /**
     * Unproject a screen point and march the ray through the island's
     * heightmap (island-local voxel space) to find the surface column.
     *
     * @return true when the ray hit terrain in front of the camera
     */
    private fun interactAtScreenPoint(sx: Float, sy: Float): Boolean {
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
        if (abs(pN[3]) < 1e-6f || abs(pF[3]) < 1e-6f) return false
        for (i in 0..3) {
            pN[i] /= pN[3]
            pF[i] /= pF[3]
        }

        // World → island-local (voxel) space
        val invModel = FloatArray(16)
        if (!Matrix.invertM(invModel, 0, model, 0)) return false
        val lN = FloatArray(4)
        val lF = FloatArray(4)
        Matrix.multiplyMV(lN, 0, invModel, 0, pN, 0)
        Matrix.multiplyMV(lF, 0, invModel, 0, pF, 0)
        if (abs(lN[3]) < 1e-6f || abs(lF[3]) < 1e-6f) return false
        for (i in 0..3) {
            lN[i] /= lN[3]
            lF[i] /= lF[3]
        }

        val world = sim.world
        val ox = lN[0]
        val oy = lN[1]
        val oz = lN[2]
        var dx = lF[0] - lN[0]
        var dy = lF[1] - lN[1]
        var dz = lF[2] - lN[2]
        val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 1e-5f) return false
        dx /= len
        dy /= len
        dz /= len

        // Slab test against the world AABB so we skip empty space
        var tMin = 0f
        var tMax = len
        val origins = floatArrayOf(ox, oy, oz)
        val dirs = floatArrayOf(dx, dy, dz)
        val maxs = floatArrayOf(world.sizeX.toFloat(), world.sizeY.toFloat(), world.sizeZ.toFloat())
        for (axis in 0..2) {
            val o = origins[axis]
            val d = dirs[axis]
            if (abs(d) < 1e-6f) {
                if (o < 0f || o > maxs[axis]) return false
            } else {
                var t1 = (0f - o) / d
                var t2 = (maxs[axis] - o) / d
                if (t1 > t2) {
                    val tmp = t1
                    t1 = t2
                    t2 = tmp
                }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return false
            }
        }

        // March until the ray dips under the column surface
        var t = tMin
        while (t <= tMax) {
            val px = ox + dx * t
            val py = oy + dy * t
            val pz = oz + dz * t
            if (px >= 0f && px < world.sizeX && pz >= 0f && pz < world.sizeZ) {
                val surf = world.surfaceY(px.toInt(), pz.toInt())
                if (surf >= 0 && py <= surf + 1f) {
                    sim.interactAt(px, pz)
                    synth.playTone(523.25f, durationMs = 180, gain = 0.08f, partials = 2)
                    return true
                }
            }
            t += 0.5f
        }
        return false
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
        deleteChunkMeshes()
        pendingFullRebuild = true
        entityMesh?.delete()
        cloudMesh?.delete()
        reticleMesh?.delete()
        sceneProgram?.delete()
        cameraProgram?.delete()
        skyProgram?.delete()
        shadowProgram?.delete()
        entityMesh = null
        cloudMesh = null
        reticleMesh = null
        sceneProgram = null
        cameraProgram = null
        skyProgram = null
        shadowProgram = null
        if (shadowFbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
            shadowFbo = 0
        }
        if (shadowTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(shadowTex), 0)
            shadowTex = 0
        }
        shadowSize = 0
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
