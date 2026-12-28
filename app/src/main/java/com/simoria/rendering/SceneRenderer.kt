package com.simoria.rendering

import android.opengl.GLES11Ext
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import com.simoria.ar.ARWorldController
import com.simoria.audio.HarmonicSynth
import com.simoria.R
import com.simoria.simulation.CreateElement
import com.simoria.simulation.EcosystemSimulation
import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.PerfPreset
import com.simoria.simulation.TerrainTool
import com.simoria.simulation.WaterQuality
import com.simoria.world.TerrainWorld
import com.simoria.world.VoxelMeshBuilder
import com.simoria.world.VoxelTerrainGenerator
import com.simoria.world.WaterFieldCache
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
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
    private val freeCam: FreeCameraController? = null,
    /** Open "WORLD" mode: outdoor sky, no table/room, giant island framing. */
    private val openWorld: Boolean = false
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "SimoriaAR"

        /**
         * Physical longest-axis size of the island in meters at userScale = 1.
         * Default userScale is 0.5 → ~0.85 m tabletop, camera never inside the mesh.
         */
        const val ISLAND_PHYSICAL_SIZE = 1.7f

        /** How far the diorama sits above the detected table (meters). */
        const val ISLAND_FLOAT_HEIGHT = 0.004f

        /** Island span in free-camera world units (NON-AR mode). */
        const val FREE_ISLAND_SIZE = 3.4f

        /**
         * Open "WORLD" mode framing: the same mesh is shown far larger so
         * the map reads as a landscape under an open sky, not a tabletop.
         */
        const val OPEN_WORLD_ISLAND_SIZE = 28f

        /**
         * Orbit pivot hover above the terrain surface, in voxels. Low props
         * (rock mounds are 1–3 tall, plus stockpiles/campfires) sit right on
         * the ground; starting the spring arm at the surface made every one
         * of them near the look-at snap the arm in and out while orbiting.
         * Hovering clears those without swallowing trunks or walls, which
         * still rise well past this height and keep blocking.
         */
        private const val PIVOT_HOVER_VOXELS = 16f

        /** Camera background is the live feed only — never a skybox/mesh. */
        private const val DRAW_WORLD_ONLY_WHEN_PLACED = true

        /** Fine terrain rebuild unit (XZ micro-voxel blocks). */
        private const val FINE_CHUNK_BLOCKS = 48

        /**
         * Fine chunks per mega-chunk side: 8×8 = 384 blocks per draw call.
         * Kept at 384 after the 96→48 fine split so the mega grid (draw
         * calls, shadow pass, LOD streaming, debug partition count) stays
         * byte-identical — only the meshing/edit granularity halves.
         */
        private const val MEGA_FINE_FACTOR = 8

        /** Max fine chunk meshes rebuilt per frame — keeps edits hitch-free. */
        private const val MAX_CHUNK_REBUILDS_PER_FRAME = 8

        /** Local voxel radius around the camera that gets full micro-voxel meshes. */
        private const val FINE_STREAM_RADIUS = 1100f

        /** Cap on high-detail mega batches kept in memory around the camera. */
        private const val MAX_FINE_MEGAS = 2

        /**
         * Inactive megas whose CPU fine-chunk meshes stay cached so a camera
         * LOD switch back into them does not rebuild from the world. Beyond
         * this count the farthest inactive cache is dropped.
         */
        private const val FINE_CACHE_MAX_MEGAS = 4

        /**
         * LOD step used on partitions that touch a fine mega. 2 is finer than
         * the distant preset step (4/4/2) so the shared edge is close, while
         * skirts seal residual height mismatch. Never 1: step=1 is a full
         * micro-voxel mega build and OOMs at the LOD→HD switch.
         */
        private const val PARTITION_STITCH_STEP = 2

        /** Larger budget while the initial world mesh streams in. */
        private const val FULL_REBUILD_BUDGET = 8

        /** Hard per-frame time budget for edit mesh rebuilds (ns). */
        private const val REBUILD_TIME_BUDGET_NS = 4_000_000L

        /** Initial world streaming budget — allows faster first-fill. */
        private const val FULL_REBUILD_TIME_BUDGET_NS = 12_000_000L

        /**
         * Hard cap on high-budget streaming mode. Water-flow churn can keep
         * the exit condition dirty indefinitely; without this cap every frame
         * keeps paying the unthrottled LOD + 16-chunk water budgets forever.
         * Matches the loading screen's 12 s streaming bound.
         */
        private const val STREAMING_MAX_NS = 12_000_000_000L

        /** Minimum gap between lazy LOD mesh builds — avoids hitching on edits. */
        private const val LOD_BUILD_MIN_INTERVAL_NS = 100_000_000L

        /**
         * Minimum gap between shadow re-renders that are triggered only by the
         * dirty flag (entity motion, chunk edits). Sun/pose changes still pass
         * through immediately. Matches the 10 Hz sim tick, so shadows track
         * entities without paying a second full geometry pass every frame.
         */
        private const val SHADOW_DIRTY_MIN_INTERVAL_NS = 100_000_000L

        /** Light-estimation samples are throttled — room lighting changes slowly. */
        private const val LIGHT_SAMPLE_EVERY_N_FRAMES = 6

        /**
         * Atmosphere volume: a dome over the map only — the TOP half of the
         * ellipsoid (base ring on the tray floor at y = 0, never below it),
         * with an XZ footprint that touches the terrain border and never
         * crosses it. Apex at [ATMOS_HEIGHT_FRAC] × span keeps the shell
         * above the cloud band (≤ 0.157 span) over the middle of the map.
         */
        private const val ATMOS_HEIGHT_FRAC = 0.26f

        /** Parallel sun shafts drawn over the island (1 draw call). */
        private const val BEAM_COUNT = 8

        /** How much of the direct sun is occluded inside cast shadows. */
        private const val SHADOW_STRENGTH = 1.0f

        /** Opaque blue-sky background — never dark/muddy when the feed lapses. */
        private const val CLEAR_R = 0.55f
        private const val CLEAR_G = 0.74f
        private const val CLEAR_B = 0.93f

        // --- GL_EXT_disjoint_timer_query (enums not exposed by GLES30) ----
        /** GL_TIME_ELAPSED_EXT — nanoseconds spent between begin/end. */
        private const val GL_TIME_ELAPSED_EXT = 0x88BF
        /** GL_GPU_DISJOINT_EXT — set when pending results were invalidated. */
        private const val GL_GPU_DISJOINT_EXT = 0x8FBB

        // Physical query slots. Only one GL_TIME_ELAPSED query may be active
        // at a time, so the scene pass is split into two segments around the
        // water pass and summed back into one "scene" figure.
        private const val GPU_ROOM = 0
        private const val GPU_SHADOW = 1
        private const val GPU_SCENE_A = 2
        private const val GPU_SCENE_B = 3
        private const val GPU_WATER = 4
        private const val GPU_PHYS_COUNT = 5

        // Logical PROFILE sections (scene = scene-A + scene-B).
        private const val GPU_SEC_ROOM = 0
        private const val GPU_SEC_SHADOW = 1
        private const val GPU_SEC_SCENE = 2
        private const val GPU_SEC_WATER = 3
        private const val GPU_SECTIONS = 4

        /**
         * Cloud puffs drift on the sim tick, not per rendered frame, so the
         * lattice is re-meshed at most at this rate (10 Hz — same rationale
         * as the shadow dirty throttle) instead of every other entity frame.
         */
        private const val CLOUD_REBUILD_MIN_INTERVAL_NS = 100_000_000L
    }

    private val freeMode: Boolean get() = freeCam != null

    private var sceneProgram: ShaderProgram? = null
    private var waterProgram: ShaderProgram? = null
    private var cameraProgram: ShaderProgram? = null
    private var skyProgram: ShaderProgram? = null
    private var roomProgram: ShaderProgram? = null
    private var shadowProgram: ShaderProgram? = null
    private var atmoProgram: ShaderProgram? = null
    private var beamProgram: ShaderProgram? = null
    private var roomBlurProgram: ShaderProgram? = null
    private var roomCompositeProgram: ShaderProgram? = null

    // Room background blur (NON-AR): two reused color-only FBOs ping-ponged
    // for a separable Gaussian at half (LOW) / quarter (HIGH) resolution.
    // Created lazily on size change, never per frame.
    @Volatile
    private var roomBlurLevel = RoomBlur.OFF
    private var roomFboA = 0
    private var roomFboB = 0
    private var roomTexA = 0
    private var roomTexB = 0
    private var roomDepthRbo = 0
    private var roomRTW = 0
    private var roomRTH = 0

    // Water quality / debug tier (UI thread → GL thread)
    @Volatile
    private var waterQuality = WaterQuality.MEDIUM
    @Volatile
    private var shadowsEnabled = true
    /** Draw chunk/mega partition outlines coloured by fine vs LOD level. */
    @Volatile
    private var debugChunkBounds = false
    private var debugBoundsMesh: GLMesh? = null
    private var debugBoundsWorld: TerrainWorld? = null
    private var debugBoundsDirty = true
    // Runtime performance preset (UI thread → GL thread)
    @Volatile
    private var perfPreset = PerfPreset.BALANCED
    @Volatile
    var currentFps: Float = 0f
        private set

    // Precomputed downscaled terrain masks (basin depth / shore / mask)
    private val waterFields = WaterFieldCache(stride = 4)
    private var waterFieldTex = 0
    private var waterFieldCols = 0
    private var waterFieldRows = 0

    // Frame profiler (rolling window, logged every ~2 s; no per-frame GC).
    // Every stage tracks an average sum AND a spike max for the window.
    private var profFrames = 0
    private var profWindowStart = 0L
    private var profFrameNsSum = 0L
    private var profFrameNsMax = 0L
    private var profArNsSum = 0L
    private var profArNsMax = 0L
    private var profSimNs = 0L
    private var profSimNsMax = 0L
    private var profMeshNs = 0L
    private var profMeshNsMax = 0L
    private var profEntityNs = 0L
    private var profEntityNsMax = 0L
    private var profShadowNs = 0L
    private var profShadowNsMax = 0L
    private var profDrawNs = 0L
    private var profDrawNsMax = 0L
    private var profDrawCallsSum = 0
    private var profDrawCallsMax = 0
    private var drawCallsThisFrame = 0
    private var profWaterRebuilds = 0
    private var profShadowPasses = 0
    private var profWaterActiveMax = 0
    private var profDirtyOpaqueMax = 0
    private var profDirtyWaterMax = 0
    private var dirtyChunksMeshedThisFrame = 0
    private var profDirtyMeshedSum = 0L
    private var profDirtyMeshedMax = 0
    private var profJniPollNsSum = 0L
    private var profJniPollNsMax = 0L
    private var profMirrorNsSum = 0L
    private var profMirrorNsMax = 0L
    private var profUiRecompsLast = 0
    private var profLodBuilds = 0
    private var profMegaCombines = 0
    private var lastLodBuildNs = 0L
    private var appliedLodStep = 0

    // --- GPU timer queries (GL_EXT_disjoint_timer_query) -----------------
    // Results are read a frame later and only when the driver reports them
    // available: timing never blocks the pipeline. A device without the
    // extension (or a driver that rejects the query target) leaves
    // [gpuQueriesReady] false and every gpuBegin/gpuEnd becomes a no-op, so
    // the PROFILE line simply logs gpuN=0 there.
    private var gpuExtOk = false
    private var gpuDisjointOk = false
    private var gpuQueriesReady = false
    private var gpuErrorChecked = false
    /** Physical query ids: room, shadow, scene-A, scene-B, water. */
    private val gpuQuery = IntArray(GPU_PHYS_COUNT)
    /** Bitmask of issued queries whose result has not been read yet. */
    private var gpuAwaiting = 0
    /** Physical slot with an open query (-1 = none). */
    private var gpuActive = -1
    /** False while a previous frame's result is still pending. */
    private var gpuCanIssue = false
    /** Window accumulators per logical section (scene = A + B segments). */
    private val profGpuNsSum = LongArray(GPU_SECTIONS)
    private val profGpuNsMax = LongArray(GPU_SECTIONS)
    private val profGpuSamples = IntArray(GPU_SECTIONS)
    private var profGpuFrameNsSum = 0L
    private var profGpuFrameNsMax = 0L
    private var profGpuFrames = 0

    // Shadow-map throttling: only re-render when geometry, model/anchor pose
    // or light direction actually changed (static shadows are cached).
    private var shadowCacheValid = false
    private var shadowDirty = true
    private var shadowFrameCounter = 0
    private var shadowLastDx = 0f
    private var shadowLastDy = 0f
    private var shadowLastDz = 0f
    private val shadowLastModel = FloatArray(16)
    private var shadowHasLastModel = false
    private var shadowLastPassNs = 0L

    private var entityMesh: GLMesh? = null
    private var cloudMesh: GLMesh? = null
    private var reticleMesh: GLMesh? = null
    // Oval atmosphere dome (rebuilt when the world instance changes) and
    // per-frame sunbeam quads (camera-facing, rebuilt every frame).
    private var atmoMesh: GLMesh? = null
    private var atmoWorld: TerrainWorld? = null
    private var beamMesh: GLMesh? = null
    private val beamVerts = FloatArray(BEAM_COUNT * 4 * 10)
    private val beamIndices = IntArray(BEAM_COUNT * 6)
    // Camera eye in world/anchor space (same space as shader vWorldPos).
    private var camWorldX = 0f
    private var camWorldY = 0f
    private var camWorldZ = 0f
    // Per-frame distance-fog constants (scene + water + dome share these).
    private var fogR = 0.6f
    private var fogG = 0.7f
    private var fogB = 0.85f
    private var fogDensity = 0f
    private var tableBodyMesh: GLMesh? = null
    private var tableLegsMesh: GLMesh? = null
    private var tableHalfX = 0.9f
    private var tableHalfZ = 0.9f
    private var woodTexId = 0
    private var roomShellMesh: GLMesh? = null
    private var roomDressMesh: GLMesh? = null
    // Spring-arm collision for the free camera: table AABBs + voxel map.
    private val camCollision = CameraCollision()

    // Fine-detail terrain is streamed only in a small window around the camera;
    // the rest of the map is drawn with coarse LOD mega meshes so a fully
    // generated 2112² landscape stays within mobile memory budgets.
    private var fineActiveMega = BooleanArray(0)
    private var fineDesiredMega = BooleanArray(0)
    private val fineBestIdx = IntArray(MAX_FINE_MEGAS)
    private val fineBestDist = FloatArray(MAX_FINE_MEGAS)
    @Volatile
    private var initialTerrainStreaming = false
    private var streamingStartedNs = 0L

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

    // Fine chunk grid (CPU mesh data, rebuilt small on edits) batched into
    // coarse mega-chunks for draw calls (few GL meshes = few draw calls).
    // Dirty tracking is split so water flow only rebuilds water meshes.
    private var fineCols = 0
    private var fineRows = 0
    private var megaCols = 0
    private var megaRows = 0
    private var opaqueFineData: Array<VoxelMeshBuilder.MeshData?> = emptyArray()
    private var waterFineData: Array<VoxelMeshBuilder.MeshData?> = emptyArray()
    private var opaqueMegaMeshes: Array<GLMesh?> = emptyArray()
    private var waterMegaMeshes: Array<GLMesh?> = emptyArray()
    private var opaqueLodMeshes: Array<GLMesh?> = emptyArray()
    /** Stitch step each cached LOD mega was last built at (-1 = none). */
    private var lodMeshStep: IntArray = IntArray(0)
    private var opaqueDirtyFine: BooleanArray = BooleanArray(0)
    private var waterDirtyFine: BooleanArray = BooleanArray(0)
    private var opaqueMegaDirty: BooleanArray = BooleanArray(0)
    private var waterMegaDirty: BooleanArray = BooleanArray(0)
    private var lodDirty: BooleanArray = BooleanArray(0)
    // Coalescing rebuild queues for the fine-chunk passes. offer() is
    // idempotent (the queued bit is the dedup key), so rapid sculpting that
    // re-hits the same chunk/mega every frame collapses into one pending
    // entry before VoxelMeshBuilder ever runs. The dirty flags remain the
    // source of truth: entries are re-validated on poll, and an empty queue
    // is refilled from the flags so a missed offer can never strand an edit.
    private var opaqueQueue = CoalesceQueue(0)
    private var waterQueue = CoalesceQueue(0)
    @Volatile
    private var waterMeshFrameCounter = 0
    private var meshedWorld: TerrainWorld? = null
    private var pendingFullRebuild = true
    private var fullRebuildActive = false
    private val meshCombiner = MeshCombiner()

    // Frustum culling (6 planes extracted from MVP, tested in local space)
    private val frustumPlanes = FloatArray(24)

    // Camera position in island-local voxel space + island baseline distance,
    // used for chunk/entity distance culling and LOD selection.
    private val invModelScratch = FloatArray(16)
    private val camWorldScratch = FloatArray(4)
    private var camLocalX = 0f
    private var camLocalY = 0f
    private var camLocalZ = 0f
    private var camBaseline = 1f

    // Internal render-scale target (null-scale path renders straight to screen)
    private var scaleFbo = 0
    private var scaleColorTex = 0
    private var scaleDepthRb = 0
    private var scaleRTW = 0
    private var scaleRTH = 0
    private var renderTargetW = 1
    private var renderTargetH = 1
    private var renderScaled = false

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
    private val cameraUvFallback = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
    private val cameraUvSample = FloatArray(8)
    private val lightColorScratch = FloatArray(16)
    private var lightSampleCounter = 0

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val tmpA = FloatArray(16)
    private val identityM = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val tmpB = FloatArray(16)
    private val tmpC = FloatArray(16)

    private var viewportW = 1
    private var viewportH = 1
    private var lastNanos = 0L
    private var elapsed = 0f
    private var ready = false
    private var lastStatusLog = 0f

    private val entityRenderer = VoxelEntityRenderer()
    private var entityFrame = 0
    private var cloudFrame = 1
    private var lastCloudBuildNs = 0L
    private var lastEntityTick = -1L
    private var entitiesEverBuilt = false
    // Per-bucket entity rebuild dirt (single GLMesh VBO + glBufferSubData is
    // retained — only the buckets whose inputs changed do emission work).
    // Dynamic: villagers/animals/particles/birds/falling trees (animated).
    // Static: campfires and other idle props (cached in VoxelEntityRenderer).
    private var entityDynamicDirty = true
    private var entityStaticDirty = true
    private var entityStaticSig = -1
    // Persistent bird scratch — the rebuild used to allocate a fresh
    // ArrayList<Bird> every 1–2 frames (GC churn in the entity= stage).
    private val birdScratch = ArrayList<EcosystemSimulation.Bird>(48)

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
    private var createAnimalKind = AnimalKind.CHICKEN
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
    // Reused unproject/reticle scratch (avoids per-tap/drag allocations)
    private val rayVpScratch = FloatArray(16)
    private val rayInvVpScratch = FloatArray(16)
    private val rayInvModelScratch = FloatArray(16)
    private val rayNearScratch = FloatArray(4)
    private val rayFarScratch = FloatArray(4)
    private val rayPNScratch = FloatArray(4)
    private val rayPFScratch = FloatArray(4)
    private val rayLNScratch = FloatArray(4)
    private val rayLFScratch = FloatArray(4)
    private val reticleTmp = FloatArray(16)
    private val reticleFull = FloatArray(16)
    private val hitScratch = FloatArray(3)
    private val slabOrigins = FloatArray(3)
    private val slabDirs = FloatArray(3)
    private val slabMaxs = FloatArray(3)

    // Terrain-edit input (written from UI thread, consumed on GL thread)
    @Volatile
    private var terrainMode = false
    @Volatile
    private var terrainTool = TerrainTool.SMOOTH
    @Volatile
    private var terrainTapX = Float.NaN
    @Volatile
    private var terrainTapY = Float.NaN
    @Volatile
    private var terrainDragActive = false
    @Volatile
    private var terrainDragX = Float.NaN
    @Volatile
    private var terrainDragY = Float.NaN
    private var terrainStrokeAccum = 0f
    private var terrainHasStroke = false
    private var terrainLastX = Float.NaN
    private var terrainLastY = Float.NaN

    // Light estimation from ARCore (filled each frame)
    private var lightDir = floatArrayOf(0.35f, 0.85f, 0.4f)
    private var lightColor = floatArrayOf(1f, 0.98f, 0.94f)
    private var ambient = 0.65f

    init {
        sim.addTerrainListener { m ->
            if (m.waterOnly) markWaterChunkDirty(m.x, m.z) else markChunkDirty(m.x, m.z)
        }
        sim.addWaterListener { x, z -> markWaterChunkDirty(x, z) }
        sim.addTerrainResyncListener {
            pendingFullRebuild = true
            shadowDirty = true
        }
    }

    /** A/B quality tier: drives water sim tick, mesh rebuild cadence + shader detail. */
    fun setWaterQuality(quality: WaterQuality) {
        waterQuality = quality
        sim.waterQuality = quality
    }

    fun getWaterQuality(): WaterQuality = waterQuality

    /** Runtime performance preset: shadow res, LOD step, cull distance, render scale. */
    fun setPerfPreset(preset: PerfPreset) {
        perfPreset = preset
        shadowDirty = true
    }

    fun getPerfPreset(): PerfPreset = perfPreset

    /** Toggle the directional sun shadow pass (settings). */
    fun setShadowsEnabled(enabled: Boolean) {
        if (shadowsEnabled != enabled) {
            shadowsEnabled = enabled
            shadowDirty = true
        }
    }

    fun getShadowsEnabled(): Boolean = shadowsEnabled

    /** Toggle the chunk / LOD partition debug outlines (settings). */
    fun setDebugChunkBounds(enabled: Boolean) {
        if (debugChunkBounds != enabled) {
            debugChunkBounds = enabled
            debugBoundsDirty = true
            if (!enabled) {
                debugBoundsMesh?.delete()
                debugBoundsMesh = null
            }
        }
    }

    fun getDebugChunkBounds(): Boolean = debugChunkBounds

    /** Room background defocus quality (settings; UI thread → GL thread). */
    fun setRoomBlur(level: RoomBlur) {
        roomBlurLevel = level
    }

    fun getRoomBlur(): RoomBlur = roomBlurLevel

    /** True while coarse LOD meshes are streaming in after a terrain load. */
    fun isInitialTerrainStreaming(): Boolean = initialTerrainStreaming

    fun enqueueTap(x: Float, y: Float) {
        pendingTapX = x
        pendingTapY = y
    }

    // --- Create mode API (UI thread → GL thread) ------------------------

    fun setCreateMode(enabled: Boolean, element: CreateElement) {
        createMode = enabled
        if (enabled) terrainMode = false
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

    /** Species placed when the ANIMAL create element is active. */
    fun setCreateAnimalKind(kind: AnimalKind) {
        createAnimalKind = kind
    }

    // --- Terrain-edit API (UI thread → GL thread) -----------------------

    fun setTerrainMode(enabled: Boolean, tool: TerrainTool) {
        terrainMode = enabled
        if (enabled) createMode = false
        terrainTool = tool
        terrainDragActive = false
        terrainTapX = Float.NaN
        terrainTapY = Float.NaN
        terrainStrokeAccum = 0f
        terrainHasStroke = false
    }

    fun setTerrainTool(tool: TerrainTool) {
        terrainTool = tool
        terrainStrokeAccum = 0f
        terrainHasStroke = false
    }

    fun enqueueTerrainTap(x: Float, y: Float) {
        terrainTapX = x
        terrainTapY = y
    }

    fun beginTerrainDrag(x: Float, y: Float) {
        terrainDragX = x
        terrainDragY = y
        terrainDragActive = true
        terrainStrokeAccum = 0f
        terrainHasStroke = false
    }

    fun moveTerrainDrag(x: Float, y: Float) {
        terrainDragX = x
        terrainDragY = y
        terrainDragActive = true
    }

    fun endTerrainDrag() {
        terrainDragActive = false
        terrainStrokeAccum = 0f
        terrainHasStroke = false
    }

    // --- God-hand weather (UI thread → GL thread) -------------------------

    /**
     * Set from the HUD's RAIN button; the next frame drops a raincloud where
     * the camera is looking (orbit target / map centre when it misses).
     */
    @Volatile private var summonStormPending = false

    fun requestSummonStormAtView() {
        summonStormPending = true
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
        waterProgram = ShaderProgram(Shaders.WATER_VERTEX, Shaders.WATER_FRAGMENT)
        atmoProgram = ShaderProgram(Shaders.ATMO_VERTEX, Shaders.ATMO_FRAGMENT)
        beamProgram = ShaderProgram(Shaders.BEAM_VERTEX, Shaders.BEAM_FRAGMENT)
        skyProgram = ShaderProgram(Shaders.SKY_VERTEX, Shaders.SKY_FRAGMENT)
        roomProgram = ShaderProgram(Shaders.ROOM_MESH_VERTEX, Shaders.ROOM_MESH_FRAGMENT)
        shadowProgram = ShaderProgram(Shaders.SHADOW_VERTEX, Shaders.SHADOW_FRAGMENT)
        roomBlurProgram = ShaderProgram(Shaders.ROOM_QUAD_VERTEX, Shaders.ROOM_BLUR_FRAGMENT)
        roomCompositeProgram = ShaderProgram(Shaders.ROOM_QUAD_VERTEX, Shaders.ROOM_COMPOSITE_FRAGMENT)
        shadowCacheValid = false
        shadowDirty = true
        shadowHasLastModel = false
        ensureShadowMap(perfPreset)
        initGpuTimers()
        deleteScaleTarget()
        ensureWaterFieldTexture()
        buildTableMeshes()
        buildRoomMeshes()
        // Free camera spring arm: pull the eye in before it would enter the
        // table or solid map geometry. Clouds, atmosphere and whole trees
        // (canopy + trunk) are pass-through, never blockers.
        freeCam?.springArm = { px, py, pz, ex, ey, ez, desired ->
            camCollision.firstHit(sim.world, px, py, pz, ex, ey, ez, desired)
        }
        woodTexId = 0
        ensureWoodTexture()
        profWindowStart = SystemClock.elapsedRealtimeNanos()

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
        gpuBeginFrame()
        val now = SystemClock.elapsedRealtimeNanos()
        val frameNs = now - lastNanos
        val dt = (frameNs / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
        lastNanos = now
        elapsed += dt
        profFrames++
        profFrameNsSum += frameNs
        if (frameNs > profFrameNsMax) profFrameNsMax = frameNs
        drawCallsThisFrame = 0
        val preset = perfPreset

        if (freeMode) {
            drawFreeFrame(dt, preset)
            endRenderTarget()
            addDrawCallSample()
            finishProfileFrame(now, preset)
            return
        }

        // --- ARCore frame acquisition ------------------------------------
        val tAr = SystemClock.elapsedRealtimeNanos()
        val frame = ar.updateFrame(viewportW, viewportH)
        val arDt = SystemClock.elapsedRealtimeNanos() - tAr
        profArNsSum += arDt
        if (arDt > profArNsMax) profArNsMax = arDt

        beginRenderTarget(preset)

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
            lightSampleCounter++
            if (lightSampleCounter % LIGHT_SAMPLE_EVERY_N_FRAMES == 0) sampleLight(frame)
        }

        // --- Simulation --------------------------------------------------
        var t0 = SystemClock.elapsedRealtimeNanos()
        sim.update(dt)
        val snap = sim.snapshot()
        val simDt = SystemClock.elapsedRealtimeNanos() - t0
        profSimNs += simDt
        if (simDt > profSimNsMax) profSimNsMax = simDt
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
        extractFrustum(mvp)
        updateCameraLocal(view, model)

        // Create-mode taps / drags run before the mesh rebuild so fresh edits
        // show up in the same frame (within the chunk rebuild budget).
        if (ar.isPlaced) {
            processCreateInput(dt)
            processTerrainInput(dt)
            processSummonStorm()
        } else {
            // No island to aim at yet — drop a pre-placement summon instead
            // of firing it the moment the island is placed.
            summonStormPending = false
        }

        // --- Geometry rebuild ---------------------------------------------
        t0 = SystemClock.elapsedRealtimeNanos()
        updateTerrainMeshes(preset)
        val meshDt = SystemClock.elapsedRealtimeNanos() - t0
        profMeshNs += meshDt
        if (meshDt > profMeshNsMax) profMeshNsMax = meshDt
        // Skip entity GPU rebuild while the island is hidden.
        if (ar.isPlaced) {
            val te = SystemClock.elapsedRealtimeNanos()
            maybeRebuildEntities(snap, preset)
            val edt = SystemClock.elapsedRealtimeNanos() - te
            profEntityNs += edt
            if (edt > profEntityNsMax) profEntityNsMax = edt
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
            val ts = SystemClock.elapsedRealtimeNanos()
            gpuBegin(GPU_SHADOW)
            val hasShadow = renderShadowMap(ldx, ldy, ldz, preset)
            gpuEnd(GPU_SHADOW)
            val shadowDt = SystemClock.elapsedRealtimeNanos() - ts
            profShadowNs += shadowDt
            if (shadowDt > profShadowNsMax) profShadowNsMax = shadowDt
            val td = SystemClock.elapsedRealtimeNanos()
            // drawSceneMeshes times its own scene/water segments internally.
            drawSceneMeshes(
                snap, ldx, ldy, ldz, lr, lg, lb, amb,
                day.skyTintR, day.skyTintG, day.skyTintB, hasShadow, preset
            )
            val drawDt = SystemClock.elapsedRealtimeNanos() - td
            profDrawNs += drawDt
            if (drawDt > profDrawNsMax) profDrawNsMax = drawDt
        }
        endRenderTarget()
        addDrawCallSample()
        finishProfileFrame(now, preset)
    }

    /**
     * NON-AR frame: procedural skybox + island from the free orbit camera.
     * No camera feed, no plane placement — the island is always visible.
     */
    private fun drawFreeFrame(dt: Float, preset: PerfPreset) {
        val cam = freeCam ?: return

        beginRenderTarget(preset)

        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glClearColor(CLEAR_R, CLEAR_G, CLEAR_B, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        var t0 = SystemClock.elapsedRealtimeNanos()
        sim.update(dt)
        val snap = sim.snapshot()
        val simDt = SystemClock.elapsedRealtimeNanos() - t0
        profSimNs += simDt
        if (simDt > profSimNsMax) profSimNsMax = simDt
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
        extractFrustum(mvp)
        updateCameraLocal(view, model)

        processCreateInput(dt)
        processTerrainInput(dt)
        processSummonStorm()
        consumeTapFree()
        gpuBegin(GPU_ROOM)
        drawRoomBackground(day, amb)
        gpuEnd(GPU_ROOM)

        t0 = SystemClock.elapsedRealtimeNanos()
        updateTerrainMeshes(preset)
        val meshDt = SystemClock.elapsedRealtimeNanos() - t0
        profMeshNs += meshDt
        if (meshDt > profMeshNsMax) profMeshNsMax = meshDt
        val te = SystemClock.elapsedRealtimeNanos()
        maybeRebuildEntities(snap, preset)
        val edt = SystemClock.elapsedRealtimeNanos() - te
        profEntityNs += edt
        if (edt > profEntityNsMax) profEntityNsMax = edt

        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        val ts = SystemClock.elapsedRealtimeNanos()
        gpuBegin(GPU_SHADOW)
        val hasShadow = renderShadowMap(ldx, ldy, ldz, preset)
        gpuEnd(GPU_SHADOW)
        val shadowDt = SystemClock.elapsedRealtimeNanos() - ts
        profShadowNs += shadowDt
        if (shadowDt > profShadowNsMax) profShadowNsMax = shadowDt
        val td = SystemClock.elapsedRealtimeNanos()
        // drawSceneMeshes times its own scene/water segments internally.
        drawSceneMeshes(
            snap, ldx, ldy, ldz, lr, lg, lb, amb,
            day.skyTintR, day.skyTintG, day.skyTintB, hasShadow, preset
        )
        val drawDt = SystemClock.elapsedRealtimeNanos() - td
        profDrawNs += drawDt
        if (drawDt > profDrawNsMax) profDrawNsMax = drawDt
    }

    private fun addDrawCallSample() {
        profDrawCallsSum += drawCallsThisFrame
        if (drawCallsThisFrame > profDrawCallsMax) profDrawCallsMax = drawCallsThisFrame
    }

    /** Roll per-frame counters into a compact ~2 s log line. */
    private fun finishProfileFrame(now: Long, preset: PerfPreset) {
        val active = sim.activeWaterCount
        if (active > profWaterActiveMax) profWaterActiveMax = active
        val dO = countDirty(opaqueDirtyFine)
        if (dO > profDirtyOpaqueMax) profDirtyOpaqueMax = dO
        val dW = countDirty(waterDirtyFine)
        if (dW > profDirtyWaterMax) profDirtyWaterMax = dW
        val jniNs = (sim.lastJniPollMs * 1_000_000f).toLong()
        profJniPollNsSum += jniNs
        if (jniNs > profJniPollNsMax) profJniPollNsMax = jniNs
        val mirrorNs = (sim.lastMirrorApplyMs * 1_000_000f).toLong()
        profMirrorNsSum += mirrorNs
        if (mirrorNs > profMirrorNsMax) profMirrorNsMax = mirrorNs
        profDirtyMeshedSum += dirtyChunksMeshedThisFrame
        if (dirtyChunksMeshedThisFrame > profDirtyMeshedMax) {
            profDirtyMeshedMax = dirtyChunksMeshedThisFrame
        }
        val span = now - profWindowStart
        if (span < 2_000_000_000L || profFrames == 0) return
        val n = profFrames.toFloat()
        val secs = span / 1_000_000_000f
        val fps = n / secs
        currentFps = fps

        val uiNow = PerfCounters.hudRecompositions
        val uiDelta = uiNow - profUiRecompsLast
        profUiRecompsLast = uiNow
        val uiGapMaxMs = PerfCounters.hudMaxRecomposeGapNs / 1e6f
        PerfCounters.hudMaxRecomposeGapNs = 0L

        val tickCount = sim.profTickCount
        val tickAvgMs = if (tickCount > 0) sim.profTickNsSum / 1e6f / tickCount else 0f
        val tickMaxMs = sim.profTickNsMax / 1e6f
        val aiAvgMs = if (tickCount > 0) sim.profAiNsSum / 1e6f / tickCount else 0f
        val waterAvgMs = if (tickCount > 0) sim.profWaterNsSum / 1e6f / tickCount else 0f
        val activeEntities = sim.activeEntityCount
        val dirtyMeshedAvg = profDirtyMeshedSum.toFloat() / n
        val jniPollAvgMs = profJniPollNsSum / 1e6f / n
        val jniPollMaxMs = profJniPollNsMax / 1e6f
        val mirrorAvgMs = profMirrorNsSum / 1e6f / n
        val mirrorMaxMs = profMirrorNsMax / 1e6f
        sim.reportMeshStats(dirtyChunksMeshedThisFrame, sim.lastJniPollMs)
        sim.resetProfileCounters()

        // GPU time from GL_TIME_ELAPSED queries (results arrive a frame late,
        // so the window may lag CPU stages by one frame). gpuN = frames with
        // a complete sample; 0 means the extension is missing or timing was
        // skipped for the whole window.
        val gpuN = profGpuFrames
        val gpuAvgMs = if (gpuN > 0) profGpuFrameNsSum / 1e6f / gpuN else 0f
        val gpuMaxMs = profGpuFrameNsMax / 1e6f
        fun sectionMs(sec: Int): Float {
            val s = profGpuSamples[sec]
            return if (s > 0) profGpuNsSum[sec] / 1e6f / s else 0f
        }
        val gpuRoomMs = sectionMs(GPU_SEC_ROOM)
        val gpuShadowMs = sectionMs(GPU_SEC_SHADOW)
        val gpuSceneMs = sectionMs(GPU_SEC_SCENE)
        val gpuWaterMs = sectionMs(GPU_SEC_WATER)

        Log.i(
            TAG,
            String.format(
                Locale.US,
                "PROFILE preset=%s q=%s fps=%.1f frameAvg=%.2fms frameMax=%.2fms | " +
                    "ar=%.2f/%.2f sim=%.2f/%.2f mesh=%.2f/%.2f entity=%.2f/%.2f " +
                    "shadow=%.2f/%.2f draw=%.2f/%.2f ms (avg/max) | " +
                    "drawCalls=%.1f/%d simTicks=%d tickAvg=%.2f tickMax=%.2f " +
                    "aiAvg=%.2f waterAvg=%.2f activeEntities=%d humans=%d " +
                    "storedWood=%d storedFood=%d barns=%d stockpiles=%d " +
                    "births=%d mateChecks=%d " +
                    "dirtyMeshed=%.2f/%d jniPoll=%.2f/%.2fms mirror=%.2f/%.2fms | " +
                    "uiRecomp=%d uiRecompMaxGap=%.0fms | " +
                    "shadowRes=%d shadowPasses=%d lodBuilds=%d megaCombines=%d " +
                    "waterCells=%d activeMax=%d flowSteps=%d waterGrace=%.1f " +
                    "waterRebuilds=%d dirtyOpaqueMax=%d dirtyWaterMax=%d | " +
                    "gpu=%.2f/%.2fms gpuN=%d room=%.2f shadow=%.2f scene=%.2f " +
                    "water=%.2f",
                preset.label,
                waterQuality.label,
                fps,
                profFrameNsSum / 1e6f / n,
                profFrameNsMax / 1e6f,
                profArNsSum / 1e6f / n,
                profArNsMax / 1e6f,
                profSimNs / 1e6f / n,
                profSimNsMax / 1e6f,
                profMeshNs / 1e6f / n,
                profMeshNsMax / 1e6f,
                profEntityNs / 1e6f / n,
                profEntityNsMax / 1e6f,
                profShadowNs / 1e6f / n,
                profShadowNsMax / 1e6f,
                profDrawNs / 1e6f / n,
                profDrawNsMax / 1e6f,
                profDrawCallsSum.toFloat() / n,
                profDrawCallsMax,
                tickCount,
                tickAvgMs,
                tickMaxMs,
                aiAvgMs,
                waterAvgMs,
                activeEntities,
                sim.hudVillagers,
                sim.hudStoredWood,
                sim.hudStoredFood,
                sim.hudBarns,
                sim.hudStockpiles,
                sim.hudBirths,
                sim.hudMateChecks,
                dirtyMeshedAvg,
                profDirtyMeshedMax,
                jniPollAvgMs,
                jniPollMaxMs,
                mirrorAvgMs,
                mirrorMaxMs,
                uiDelta,
                uiGapMaxMs,
                preset.shadowMapSize,
                profShadowPasses,
                profLodBuilds,
                profMegaCombines,
                sim.waterCellCount,
                profWaterActiveMax,
                sim.waterFlowStepCount,
                sim.waterGraceRemaining,
                profWaterRebuilds,
                profDirtyOpaqueMax,
                profDirtyWaterMax,
                gpuAvgMs,
                gpuMaxMs,
                gpuN,
                gpuRoomMs,
                gpuShadowMs,
                gpuSceneMs,
                gpuWaterMs
            )
        )
        profFrames = 0
        profWindowStart = now
        profFrameNsSum = 0L
        profFrameNsMax = 0L
        profArNsSum = 0L
        profArNsMax = 0L
        profSimNs = 0L
        profSimNsMax = 0L
        profMeshNs = 0L
        profMeshNsMax = 0L
        profEntityNs = 0L
        profEntityNsMax = 0L
        profShadowNs = 0L
        profShadowNsMax = 0L
        profDrawNs = 0L
        profDrawNsMax = 0L
        profDrawCallsSum = 0
        profDrawCallsMax = 0
        profWaterRebuilds = 0
        profShadowPasses = 0
        profWaterActiveMax = 0
        profDirtyOpaqueMax = 0
        profDirtyWaterMax = 0
        profDirtyMeshedSum = 0L
        profDirtyMeshedMax = 0
        profJniPollNsSum = 0L
        profJniPollNsMax = 0L
        profMirrorNsSum = 0L
        profMirrorNsMax = 0L
        profLodBuilds = 0
        profMegaCombines = 0
        profGpuFrameNsSum = 0L
        profGpuFrameNsMax = 0L
        profGpuFrames = 0
        for (s in 0 until GPU_SECTIONS) {
            profGpuNsSum[s] = 0L
            profGpuNsMax[s] = 0L
            profGpuSamples[s] = 0
        }
    }

    private fun countDirty(flags: BooleanArray): Int {
        var c = 0
        for (b in flags) if (b) c++
        return c
    }

    // ------------------------------------------------------------------
    // GPU timer queries (GL_EXT_disjoint_timer_query)
    // ------------------------------------------------------------------

    /** Detect the extension and allocate query objects (GL thread only). */
    private fun initGpuTimers() {
        // Forget any previous context's query names WITHOUT deleting them:
        // onSurfaceCreated may run against a replaced context where those
        // ids now alias unrelated objects in the shared GL namespace.
        forgetGpuTimers()
        val tokens = (GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: "").split(' ')
        gpuDisjointOk = tokens.contains("GL_EXT_disjoint_timer_query")
        gpuExtOk = gpuDisjointOk || tokens.contains("GL_EXT_disjoint_timer_query2")
        if (!gpuExtOk) {
            Log.i(TAG, "GPU timers off: GL_EXT_disjoint_timer_query not exposed")
            return
        }
        GLES30.glGenQueries(GPU_PHYS_COUNT, gpuQuery, 0)
        for (id in gpuQuery) {
            if (id == 0) {
                Log.w(TAG, "GPU timers off: glGenQueries failed")
                forgetGpuTimers()
                return
            }
        }
        gpuQueriesReady = true
        Log.i(TAG, "GPU timers on: GL_EXT_disjoint_timer_query")
    }

    /** Delete query objects on a live context, then drop the bookkeeping. */
    private fun releaseGpuTimers() {
        if (gpuQueriesReady) GLES30.glDeleteQueries(GPU_PHYS_COUNT, gpuQuery, 0)
        forgetGpuTimers()
    }

    private fun forgetGpuTimers() {
        java.util.Arrays.fill(gpuQuery, 0)
        gpuQueriesReady = false
        gpuAwaiting = 0
        gpuActive = -1
        gpuCanIssue = false
        gpuErrorChecked = false
    }

    /**
     * Start-of-frame bookkeeping: drain whatever results the driver has
     * already produced (never blocking) and decide whether new queries may
     * be issued. A frame whose previous results are still pending skips
     * timing entirely rather than stalling on the GPU or reusing an
     * outstanding query name.
     */
    private fun gpuBeginFrame() {
        if (!gpuQueriesReady) return
        if (gpuDisjointOk) {
            val dis = IntArray(1)
            GLES30.glGetIntegerv(GL_GPU_DISJOINT_EXT, dis, 0)
            if (dis[0] != 0) gpuAwaiting = 0 // results invalidated — drop them
        }
        var readNs = 0L
        for (p in 0 until GPU_PHYS_COUNT) {
            val bit = 1 shl p
            if ((gpuAwaiting and bit) == 0) continue
            val avail = IntArray(1)
            GLES30.glGetQueryObjectuiv(gpuQuery[p], GLES30.GL_QUERY_RESULT_AVAILABLE, avail, 0)
            if (avail[0] == 0) continue // not ready — retry next frame
            val res = IntArray(1)
            GLES30.glGetQueryObjectuiv(gpuQuery[p], GLES30.GL_QUERY_RESULT, res, 0)
            gpuAwaiting = gpuAwaiting and bit.inv()
            // 64-bit timer read through the 32-bit entry point: the low half
            // of the nanosecond count, exact for any span under 4.29 s — far
            // beyond any frame section.
            val ns = res[0].toLong() and 0xFFFFFFFFL
            readNs += ns
            val sec = gpuSectionOf(p)
            profGpuNsSum[sec] += ns
            if (ns > profGpuNsMax[sec]) profGpuNsMax[sec] = ns
            profGpuSamples[sec]++
        }
        if (readNs > 0) {
            profGpuFrameNsSum += readNs
            if (readNs > profGpuFrameNsMax) profGpuFrameNsMax = readNs
            profGpuFrames++
        }
        gpuCanIssue = gpuAwaiting == 0
    }

    private fun gpuSectionOf(phys: Int): Int = when (phys) {
        GPU_ROOM -> GPU_SEC_ROOM
        GPU_SHADOW -> GPU_SEC_SHADOW
        GPU_WATER -> GPU_SEC_WATER
        else -> GPU_SEC_SCENE // scene-A + scene-B segments
    }

    /** Opens a GL_TIME_ELAPSED query; false when timing is off or skipped. */
    private fun gpuBegin(phys: Int): Boolean {
        if (!gpuQueriesReady || !gpuCanIssue || gpuActive >= 0) return false
        GLES30.glBeginQuery(GL_TIME_ELAPSED_EXT, gpuQuery[phys])
        gpuActive = phys
        return true
    }

    private fun gpuEnd(phys: Int) {
        if (gpuActive != phys) return
        GLES30.glEndQuery(GL_TIME_ELAPSED_EXT)
        gpuActive = -1
        gpuAwaiting = gpuAwaiting or (1 shl phys)
        if (!gpuErrorChecked) {
            // One-shot driver probe: an unsupported query target surfaces as
            // INVALID_ENUM here. Drop timing instead of raising GL errors on
            // every frame of an unlucky driver.
            gpuErrorChecked = true
            val err = GLES30.glGetError()
            if (err == GLES30.GL_INVALID_ENUM) {
                Log.w(TAG, "GPU timers off: driver rejected GL_TIME_ELAPSED_EXT")
                releaseGpuTimers()
            } else if (err != 0) {
                Log.w(TAG, "GL error 0x${Integer.toHexString(err)} during GPU timer probe")
            }
        }
    }

    // ------------------------------------------------------------------
    // Frustum + local camera helpers
    // ------------------------------------------------------------------

    private fun extractFrustum(m: FloatArray) {
        // Column-major MVP: rows r0=(m0,m4,m8,m12), r1=(m1,m5,m9,m13),
        // r2=(m2,m6,m10,m14), r3=(m3,m7,m11,m15).
        val p = frustumPlanes
        var o = 0
        // left = r3 + r0
        p[o++] = m[3] + m[0]; p[o++] = m[7] + m[4]; p[o++] = m[11] + m[8]; p[o++] = m[15] + m[12]
        // right = r3 - r0
        p[o++] = m[3] - m[0]; p[o++] = m[7] - m[4]; p[o++] = m[11] - m[8]; p[o++] = m[15] - m[12]
        // bottom = r3 + r1
        p[o++] = m[3] + m[1]; p[o++] = m[7] + m[5]; p[o++] = m[11] + m[9]; p[o++] = m[15] + m[13]
        // top = r3 - r1
        p[o++] = m[3] - m[1]; p[o++] = m[7] - m[5]; p[o++] = m[11] - m[9]; p[o++] = m[15] - m[13]
        // near = r3 + r2
        p[o++] = m[3] + m[2]; p[o++] = m[7] + m[6]; p[o++] = m[11] + m[10]; p[o++] = m[15] + m[14]
        // far = r3 - r2
        p[o++] = m[3] - m[2]; p[o++] = m[7] - m[6]; p[o++] = m[11] - m[10]; p[o++] = m[15] - m[14]
    }

    private fun boxInFrustum(
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float
    ): Boolean {
        val p = frustumPlanes
        var i = 0
        while (i < 24) {
            val a = p[i]
            val b = p[i + 1]
            val c = p[i + 2]
            val d = p[i + 3]
            val x = if (a >= 0f) maxX else minX
            val y = if (b >= 0f) maxY else minY
            val z = if (c >= 0f) maxZ else minZ
            if (a * x + b * y + c * z + d < 0f) return false
            i += 4
        }
        return true
    }

    /** Camera position in island-local voxel space + distance to island centre. */
    private fun updateCameraLocal(viewM: FloatArray, modelM: FloatArray) {
        if (!Matrix.invertM(invModelScratch, 0, modelM, 0)) return
        // eye = -R^T * T from the rigid view matrix (column-major)
        val ex = -(viewM[0] * viewM[12] + viewM[1] * viewM[13] + viewM[2] * viewM[14])
        val ey = -(viewM[4] * viewM[12] + viewM[5] * viewM[13] + viewM[6] * viewM[14])
        val ez = -(viewM[8] * viewM[12] + viewM[9] * viewM[13] + viewM[10] * viewM[14])
        camWorldX = ex
        camWorldY = ey
        camWorldZ = ez
        val cw = camWorldScratch
        cw[0] = ex; cw[1] = ey; cw[2] = ez; cw[3] = 1f
        Matrix.multiplyMV(cw, 0, invModelScratch, 0, cw, 0)
        val iw = if (abs(cw[3]) > 1e-6f) 1f / cw[3] else 1f
        camLocalX = cw[0] * iw
        camLocalY = cw[1] * iw
        camLocalZ = cw[2] * iw
        val w = sim.world
        val dx = camLocalX - w.centerX
        val dy = camLocalY - 2f
        val dz = camLocalZ - w.centerZ
        val span = maxOf(w.sizeX, w.sizeZ).toFloat().coerceAtLeast(1f)
        camBaseline = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(span * 0.05f)
    }

    // ------------------------------------------------------------------
    // Render-scale target (FBO upscale when preset scale < 1)
    // ------------------------------------------------------------------

    private fun beginRenderTarget(preset: PerfPreset) {
        val scale = preset.renderScale.coerceIn(0.5f, 1f)
        if (scale >= 0.999f) {
            renderScaled = false
            renderTargetW = viewportW
            renderTargetH = viewportH
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewportW, viewportH)
            return
        }
        val rw = (viewportW * scale).toInt().coerceAtLeast(1)
        val rh = (viewportH * scale).toInt().coerceAtLeast(1)
        if (scaleFbo == 0 || rw != scaleRTW || rh != scaleRTH) {
            deleteScaleTarget()
            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            scaleColorTex = tex[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, scaleColorTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                rw, rh, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            val rb = IntArray(1)
            GLES30.glGenRenderbuffers(1, rb, 0)
            scaleDepthRb = rb[0]
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, scaleDepthRb)
            GLES30.glRenderbufferStorage(
                GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, rw, rh
            )
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)
            val fboArr = IntArray(1)
            GLES30.glGenFramebuffers(1, fboArr, 0)
            scaleFbo = fboArr[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scaleFbo)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, scaleColorTex, 0
            )
            GLES30.glFramebufferRenderbuffer(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                GLES30.GL_RENDERBUFFER, scaleDepthRb
            )
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                Log.w(TAG, "render-scale FBO incomplete: 0x${Integer.toHexString(status)}")
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                deleteScaleTarget()
                renderScaled = false
                renderTargetW = viewportW
                renderTargetH = viewportH
                GLES30.glViewport(0, 0, viewportW, viewportH)
                return
            }
            scaleRTW = rw
            scaleRTH = rh
        }
        renderScaled = true
        renderTargetW = rw
        renderTargetH = rh
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scaleFbo)
        GLES30.glViewport(0, 0, rw, rh)
    }

    private fun endRenderTarget() {
        if (!renderScaled) return
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, scaleFbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        GLES30.glBlitFramebuffer(
            0, 0, scaleRTW, scaleRTH,
            0, 0, viewportW, viewportH,
            GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewportW, viewportH)
    }

    private fun deleteScaleTarget() {
        if (scaleFbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(scaleFbo), 0)
            scaleFbo = 0
        }
        if (scaleColorTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(scaleColorTex), 0)
            scaleColorTex = 0
        }
        if (scaleDepthRb != 0) {
            GLES30.glDeleteRenderbuffers(1, intArrayOf(scaleDepthRb), 0)
            scaleDepthRb = 0
        }
        scaleRTW = 0
        scaleRTH = 0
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
     * Keep the free camera's orbit target hovered [PIVOT_HOVER_VOXELS] above
     * the terrain surface under its XZ position, so zooming in focuses on the
     * landscape instead of air — and so the spring-arm origin clears low
     * props near the look-at (they no longer snap the arm while orbiting).
     * Tall geometry (trees, huts) is still found by the arm past the hover.
     * Props are skipped when sampling the surface to avoid vertical pops.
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
        cam.followSurfaceHeight(surfaceY + PIVOT_HOVER_VOXELS * s)
    }

    /**
     * NON-AR model: island centred at the origin. World-table uses the
     * compact [FREE_ISLAND_SIZE] framing; open [openWorld] mode stretches
     * the same mesh to [OPEN_WORLD_ISLAND_SIZE] so it reads as landscape.
     */
    private fun buildFreeIslandModel(out: FloatArray) {
        Matrix.setIdentityM(out, 0)
        val span = maxOf(sim.world.sizeX, sim.world.sizeZ).toFloat().coerceAtLeast(1f)
        val s = islandRenderSize() / span
        Matrix.scaleM(out, 0, s, s, s)
        Matrix.translateM(out, 0, -sim.world.centerX, 0f, -sim.world.centerZ)
    }

    private fun islandRenderSize(): Float =
        if (openWorld) OPEN_WORLD_ISLAND_SIZE else FREE_ISLAND_SIZE

    /**
     * NON-AR backdrop. World Table draws the low-poly 3D study room mesh
     * (the table sits in it); open WORLD uses a fullscreen outdoor gradient.
     */
    private fun drawSky(day: com.simoria.simulation.SimTypes.DayTint, amb: Float) {
        if (!openWorld) {
            drawRoomMeshes(day, amb)
            return
        }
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
        prog.setFloat("uAmbient", amb)

        GLES30.glBindVertexArray(skyQuadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        drawCallsThisFrame++

        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    /**
     * Draw the fancy low-poly study room in free-render world space.
     * Depth is written so the antique table and map sit inside the room.
     */
    private fun drawRoomMeshes(day: com.simoria.simulation.SimTypes.DayTint, amb: Float) {
        val prog = roomProgram ?: return
        val shell = roomShellMesh
        val dress = roomDressMesh
        if (shell == null && dress == null) return

        // Identity model: room is authored in world space around the island.
        Matrix.multiplyMM(tmpA, 0, projection, 0, view, 0)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        prog.use()
        prog.setMat4("uMvp", tmpA)
        prog.setMat4("uModel", identityM)
        prog.setFloat("uAmbient", amb)
        prog.setVec3("uCamPos", camWorldX, camWorldY, camWorldZ)
        prog.setVec3("uSkyTint", day.skyTintR, day.skyTintG, day.skyTintB)

        if (shell != null && shell.draw()) drawCallsThisFrame++
        if (dress != null && dress.draw()) drawCallsThisFrame++
    }

    /**
     * NON-AR room background with optional defocus. RoomBlur.OFF draws the
     * 3D study-room meshes straight into the frame (depth-tested against
     * the table). LOW/HIGH render the room into a reused half/quarter-res
     * color FBO, run a separable 2-pass Gaussian (ping-pong A→B→A), and
     * composite the soft result behind the crisp table + voxel map.
     */
    private fun drawRoomBackground(
        day: com.simoria.simulation.SimTypes.DayTint,
        amb: Float
    ) {
        val level = roomBlurLevel
        if (level == RoomBlur.OFF || skyQuadVao == 0) {
            drawSky(day, amb)
            return
        }
        val div = if (level == RoomBlur.LOW) 2 else 4
        val rw = (renderTargetW / div).coerceAtLeast(1)
        val rh = (renderTargetH / div).coerceAtLeast(1)
        if (!ensureRoomBlurTarget(rw, rh)) {
            drawSky(day, amb)
            return
        }

        // 1) Draw the 3D room into the low-res color target.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, roomFboA)
        GLES30.glViewport(0, 0, rw, rh)
        GLES30.glClearColor(0.22f, 0.21f, 0.24f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        drawSky(day, amb)

        // 2+3) Separable Gaussian: A → B (horizontal), B → A (vertical).
        // HIGH widens the step so the quarter-res kernel matches Low's reach.
        val stepScale = if (level == RoomBlur.HIGH) 1.7f else 1.3f
        blurRoomPass(roomTexA, roomFboB, rw, rh, true, stepScale)
        blurRoomPass(roomTexB, roomFboA, rw, rh, false, stepScale)

        // 4) Composite the soft room onto the same target the frame renders
        // into (render-scale FBO or the default framebuffer).
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, if (renderScaled) scaleFbo else 0)
        GLES30.glViewport(0, 0, renderTargetW, renderTargetH)
        compositeRoom(roomTexA)
    }

    /** One horizontal/vertical blur tap: src texture → dst FBO (full quad). */
    private fun blurRoomPass(
        srcTex: Int,
        dstFbo: Int,
        w: Int,
        h: Int,
        horizontal: Boolean,
        stepScale: Float
    ) {
        val prog = roomBlurProgram ?: return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dstFbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_BLEND)
        prog.use()
        prog.setInt("uTex", 0)
        if (horizontal) {
            prog.setVec2("uTexel", stepScale / w, 0f)
        } else {
            prog.setVec2("uTexel", 0f, stepScale / h)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glBindVertexArray(skyQuadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        drawCallsThisFrame++
    }

    /** Fullscreen blit of the blurred room texture (opaque, depth off). */
    private fun compositeRoom(texId: Int) {
        val prog = roomCompositeProgram ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_BLEND)
        prog.use()
        prog.setInt("uTex", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glBindVertexArray(skyQuadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        drawCallsThisFrame++
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    /**
     * Lazily create (or resize) the two room-blur targets. A carries a depth
     * renderbuffer so the 3D room self-occludes before defocus; B is color-only
     * (blur ping-pong). Returns false when GL refuses, so the caller can fall
     * back to a direct room draw. The previously bound framebuffer is restored.
     */
    private fun ensureRoomBlurTarget(w: Int, h: Int): Boolean {
        if (roomFboA != 0 && w == roomRTW && h == roomRTH) return true
        val prev = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, prev, 0)
        deleteRoomBlurTarget()

        val tex = IntArray(2)
        GLES30.glGenTextures(2, tex, 0)
        roomTexA = tex[0]
        roomTexB = tex[1]
        for (t in tex) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        val depth = IntArray(1)
        GLES30.glGenRenderbuffers(1, depth, 0)
        roomDepthRbo = depth[0]
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, roomDepthRbo)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, w, h)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)

        val fbos = IntArray(2)
        GLES30.glGenFramebuffers(2, fbos, 0)
        roomFboA = fbos[0]
        roomFboB = fbos[1]
        var ok = true
        for (i in fbos.indices) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, tex[i], 0
            )
            if (i == 0) {
                GLES30.glFramebufferRenderbuffer(
                    GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                    GLES30.GL_RENDERBUFFER, roomDepthRbo
                )
            }
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) !=
                GLES30.GL_FRAMEBUFFER_COMPLETE) {
                ok = false
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, prev[0])
        if (!ok) {
            Log.w(TAG, "room-blur FBO incomplete — falling back to direct room draw")
            deleteRoomBlurTarget()
            return false
        }
        roomRTW = w
        roomRTH = h
        return true
    }

    private fun deleteRoomBlurTarget() {
        if (roomFboA != 0 || roomFboB != 0) {
            GLES30.glDeleteFramebuffers(2, intArrayOf(roomFboA, roomFboB), 0)
            roomFboA = 0
            roomFboB = 0
        }
        if (roomTexA != 0 || roomTexB != 0) {
            GLES30.glDeleteTextures(2, intArrayOf(roomTexA, roomTexB), 0)
            roomTexA = 0
            roomTexB = 0
        }
        if (roomDepthRbo != 0) {
            GLES30.glDeleteRenderbuffers(1, intArrayOf(roomDepthRbo), 0)
            roomDepthRbo = 0
        }
        roomRTW = 0
        roomRTH = 0
    }

    private fun buildTableMeshes() {
        if (openWorld) {
            // Open WORLD mode: no antique table — the island is landscape.
            tableBodyMesh?.delete()
            tableLegsMesh?.delete()
            tableBodyMesh = null
            tableLegsMesh = null
            camCollision.setTableBoxes(FloatArray(0), 0f, 0f, 1f)
            return
        }
        val w = sim.world
        val table = AntiqueTableBuilder.build(w.sizeX, w.sizeZ)
        tableHalfX = table.halfExtentX
        tableHalfZ = table.halfExtentZ
        tableBodyMesh?.delete()
        tableLegsMesh?.delete()
        tableBodyMesh = GLMesh(table.body)
        tableLegsMesh = GLMesh(table.legs)
        // Same transform buildFreeIslandModel applies, so the spring arm can
        // test the table's boxes straight in free-render world space.
        val span = maxOf(w.sizeX, w.sizeZ).toFloat().coerceAtLeast(1f)
        camCollision.setTableBoxes(
            table.collision, w.centerX, w.centerZ, FREE_ISLAND_SIZE / span
        )
    }

    /**
     * Load the HD antique-wood texture (CC0 ambientCG "Wood 066") used by the
     * table pass via triplanar sampling in the scene shader.
     */
    private fun ensureWoodTexture() {
        if (woodTexId != 0) return
        val bmp = runCatching {
            BitmapFactory.decodeResource(ar.appContext.resources, R.drawable.table_wood)
        }.getOrNull()
        if (bmp == null) {
            Log.w(TAG, "ensureWoodTexture: table_wood resource missing")
            return
        }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR
        )
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        Log.i(TAG, "ensureWoodTexture: loaded ${bmp.width}x${bmp.height}")
        bmp.recycle()
        woodTexId = id
    }

    /**
     * Build the fancy low-poly study room (World Table backdrop).
     * Geometry is static — built once per GL context.
     */
    private fun buildRoomMeshes() {
        roomShellMesh?.delete()
        roomDressMesh?.delete()
        roomShellMesh = null
        roomDressMesh = null
        if (openWorld) return
        val room = StudyRoomBuilder.build()
        roomShellMesh = GLMesh(room.shell)
        roomDressMesh = GLMesh(room.dressing)
        Log.i(
            TAG,
            "buildRoomMeshes: shell=${room.shell.vertexCount}v " +
                "dress=${room.dressing.vertexCount}v"
        )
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
        hasShadow: Boolean,
        preset: PerfPreset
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
        prog.setFloat("uEmitSteady", 0f)
        prog.setFloat("uVoxelTerrain", 1f)
        prog.setFloat("uUseWoodTex", 0f)
        prog.setInt("uWoodTex", 1)

        // Camera eye + shared distance-fog constants (also used by water).
        val w = sim.world
        val spanX = sqrt(model[0] * model[0] + model[1] * model[1] + model[2] * model[2]) * w.sizeX
        val spanZ = sqrt(model[8] * model[8] + model[9] * model[9] + model[10] * model[10]) * w.sizeZ
        val spanW = max(spanX, spanZ).coerceAtLeast(0.1f)
        fogDensity = 1f / (spanW * 3.2f)
        val dayF = amb.coerceIn(0.15f, 1.2f)
        fogR = ((0.55f + skyR * 0.35f) * (0.30f + 0.70f * dayF)).coerceIn(0f, 1f)
        fogG = ((0.66f + skyG * 0.30f) * (0.32f + 0.68f * dayF)).coerceIn(0f, 1f)
        fogB = ((0.82f + skyB * 0.25f) * (0.40f + 0.60f * dayF)).coerceIn(0f, 1f)
        prog.setVec3("uCamPos", camWorldX, camWorldY, camWorldZ)
        prog.setVec3("uFogColor", fogR, fogG, fogB)
        prog.setFloat("uFogDensity", fogDensity)

        // Shadow lookup state shared by every lit pass below
        prog.setInt("uShadowMap", 0)
        prog.setMat4("uLightVP", lightVP)
        prog.setFloat("uShadowTexel", 1f / shadowSize.coerceAtLeast(1).toFloat())
        prog.setFloat("uShadowStrength", if (hasShadow) SHADOW_STRENGTH else 0f)
        prog.setFloat("uHasShadow", if (hasShadow) 1f else 0f)
        // PCF width follows the preset (1 / 4 / 9 taps) — see PerfPreset.
        prog.setFloat("uShadowTaps", preset.shadowTaps.toFloat())
        if (hasShadow && shadowTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        }

        // 0) Atmosphere volume over the background, BEFORE the opaque map:
        //    the entry-wall chord integral blends onto the room/floor (haze
        //    spills past the table edges), then terrain/table replace it so
        //    the diorama stays crisp. No depth writes; clouds still draw in
        //    front later.
        // Scene segment A: everything up to (but not including) water.
        gpuBegin(GPU_SCENE_A)
        drawAtmosphere(ldx, ldy, ldz, lr, lg, lb, amb)
        prog.use() // dome switched programs; rebind for terrain/table

        // 1) Opaque terrain: mega-chunk batches, frustum + distance culled,
        //    far batches swap to the coarse LOD mesh.
        drawTerrainBatches(preset, water = false)

        // 1b) Antique wooden table framing the map (receives terrain shadows).
        prog.setFloat("uVoxelTerrain", 0f)
        prog.setFloat("uWoodGrain", 1f)
        prog.setFloat(
            "uWoodScale",
            1f / maxOf(sim.world.sizeX, sim.world.sizeZ).coerceAtLeast(1).toFloat()
        )
        prog.setInt("uWoodTex", 1)
        if (woodTexId != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, woodTexId)
            prog.setFloat("uUseWoodTex", 1f)
        } else {
            prog.setFloat("uUseWoodTex", 0f)
        }
        val tb = tableBodyMesh
        if (tb != null && tb.draw()) drawCallsThisFrame++
        if (freeCam != null && !openWorld) {
            val tl = tableLegsMesh
            if (tl != null && tl.draw()) drawCallsThisFrame++
        }
        prog.setFloat("uUseWoodTex", 0f)
        prog.setFloat("uWoodGrain", 0f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        // 2) Entities with slight emissive lift at night (no terrain voxel grid)
        prog.setFloat("uVoxelTerrain", 0f)
        val nf = 1f - amb.coerceIn(0f, 1f)
        prog.setVec3("uEmissive", 0.15f * nf, 0.08f * nf, 0.02f * nf)
        prog.setFloat("uEmissiveBoost", nf * 0.4f)
        val em = entityMesh
        if (em != null && em.draw()) drawCallsThisFrame++

        // 3) Puffy white clouds before water, no shadow lookup.
        //    Depth writes are off so overlapping lobes blend smoothly.
        //    Steady white emissive lift keeps them cotton-bright under the
        //    lean scene ambient (no campfire pulse).
        prog.setFloat("uAlpha", 0.98f)
        prog.setVec3("uEmissive", 0.42f, 0.43f, 0.46f)
        prog.setFloat("uEmissiveBoost", 1f)
        prog.setFloat("uEmitSteady", 1f)
        prog.setFloat("uHasShadow", 0f)
        prog.setFloat("uShadowStrength", 0f)
        GLES30.glDepthMask(false)
        val cm = cloudMesh
        if (cm != null && cm.draw()) drawCallsThisFrame++
        GLES30.glDepthMask(true)
        // Restore defaults for any later scene-program use this frame.
        prog.setFloat("uEmitSteady", 0f)
        prog.setVec3("uEmissive", 0f, 0f, 0f)
        prog.setFloat("uEmissiveBoost", 0f)
        prog.setFloat("uAlpha", 1f)

        // 4) Transparent water last via its own lightweight mobile shader.
        //    Water never casts shadows (excluded from the shadow pass), does
        //    no reflection/refraction grab, and samples no shadow map.
        // GL_TIME_ELAPSED queries cannot nest, so scene segment A closes
        // here, water gets its own query, and segment B re-opens after it —
        // finishProfileFrame sums A+B back into one scene figure.
        gpuEnd(GPU_SCENE_A)
        gpuBegin(GPU_WATER)
        drawWaterPass(ldx, ldy, ldz, lr, lg, lb, amb, skyR, skyG, skyB, preset)
        gpuEnd(GPU_WATER)
        gpuBegin(GPU_SCENE_B)

        // 4b) Chunk / LOD partition outlines (debug only).
        drawChunkBoundsDebug()

        // 5) Sunbeams: additive shafts slanting along the sun, depth-tested
        //    against the terrain so ridges occlude them.
        drawSunBeams(ldx, ldy, ldz, lr, lg, lb, amb)
        gpuEnd(GPU_SCENE_B)

        if (hasShadow) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    // ------------------------------------------------------------------
    // Oval atmosphere dome + sunbeams
    // ------------------------------------------------------------------

    private fun smoothstep01(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Top-half ellipsoid shell (a dome) in local voxel space: [rx]/[rz] run
     * from the map centre to the terrain border — never past it — and the
     * latitude sweep stops at the equator, so the volume covers the terrain
     * from the tray floor (y = 0) up and nothing below it. Outward normals
     * from the implicit gradient; the fragment shader keeps only the entry
     * wall, so winding never matters. This matches the ray–ellipsoid chord
     * the fragment integrates exactly (no carrier/integration mismatch).
     */
    private fun buildAtmosphereMesh(
        w: TerrainWorld,
        rx: Float,
        ry: Float,
        rz: Float
    ): VoxelMeshBuilder.MeshData {
        val lonSegs = 48
        val latSegs = 24
        val cx = w.centerX
        val cz = w.centerZ
        val vertCount = (lonSegs + 1) * (latSegs + 1)
        val verts = FloatArray(vertCount * 10)
        val pi = Math.PI.toFloat()
        val twoPi = (Math.PI * 2.0).toFloat()
        // Latitude 0 (apex) → π/2 (base ring on the tray floor).
        val latSpan = pi * 0.5f
        var o = 0
        for (lat in 0..latSegs) {
            val phi = (lat.toFloat() / latSegs) * latSpan
            val cosP = cos(phi)
            val sinP = sin(phi)
            for (lon in 0..lonSegs) {
                val th = (lon.toFloat() / lonSegs) * twoPi
                val ux = rx * sinP * cos(th)
                val uy = ry * cosP
                val uz = rz * sinP * sin(th)
                val gx = ux / (rx * rx)
                val gy = uy / (ry * ry)
                val gz = uz / (rz * rz)
                val gl = sqrt(gx * gx + gy * gy + gz * gz).coerceAtLeast(1e-6f)
                verts[o++] = cx + ux
                verts[o++] = uy
                verts[o++] = cz + uz
                verts[o++] = gx / gl
                verts[o++] = gy / gl
                verts[o++] = gz / gl
                verts[o++] = 1f
                verts[o++] = 1f
                verts[o++] = 1f
                verts[o++] = 1f
            }
        }
        val idx = IntArray(lonSegs * latSegs * 6)
        var ii = 0
        for (lat in 0 until latSegs) {
            for (lon in 0 until lonSegs) {
                val a = lat * (lonSegs + 1) + lon
                val b = a + 1
                val c = a + (lonSegs + 1)
                val d = c + 1
                idx[ii++] = a; idx[ii++] = c; idx[ii++] = b
                idx[ii++] = b; idx[ii++] = c; idx[ii++] = d
            }
        }
        return VoxelMeshBuilder.MeshData(verts, idx, vertCount, ii)
    }

    /** Draws the atmosphere dome (entry wall only, no depth writes). */
    private fun drawAtmosphere(
        ldx: Float, ldy: Float, ldz: Float,
        lr: Float, lg: Float, lb: Float,
        amb: Float
    ) {
        val prog = atmoProgram ?: return
        val w = sim.world
        val span = maxOf(w.sizeX, w.sizeZ).toFloat().coerceAtLeast(1f)
        // Single source for the shell + the shader chord: the footprint ends
        // at the terrain border and never crosses it, and the vertical
        // semi-axis reaches up from the tray floor.
        val rx = (w.sizeX - 1) * 0.5f
        val ry = span * ATMOS_HEIGHT_FRAC
        val rz = (w.sizeZ - 1) * 0.5f
        if (atmoMesh == null || atmoWorld !== w) {
            atmoMesh?.delete()
            atmoMesh = GLMesh(buildAtmosphereMesh(w, rx, ry, rz))
            atmoWorld = w
        }
        val mesh = atmoMesh ?: return
        if (mesh.isEmpty) return
        prog.use()
        prog.setMat4("uMvp", mvp)
        prog.setMat4("uModel", model)
        prog.setVec3("uCamPos", camWorldX, camWorldY, camWorldZ)
        prog.setVec3("uCamLocal", camLocalX, camLocalY, camLocalZ)
        prog.setVec3("uLightDir", ldx, ldy, ldz)
        prog.setVec3("uLightColor", lr, lg, lb)
        prog.setFloat("uAmbient", amb)
        prog.setVec3("uAtmoR", rx, ry, rz)
        prog.setVec3("uAtmoCenter", w.centerX.toFloat(), 0f, w.centerZ.toFloat())
        // CPU-measured: with 0.5, typical background chords land at 8-12%
        // alpha (invisible over the room). 3.0 puts them at ~35-45%.
        prog.setFloat("uAtmoStrength", 3.0f)
        GLES30.glDepthMask(false)
        if (mesh.draw()) drawCallsThisFrame++
        GLES30.glDepthMask(true)
    }

    /**
     * Rebuilds the camera-facing sunbeam quads (parallel shafts slanted
     * along the sun) into the shared preallocated arrays and draws them
     * additively. One draw call; skipped at night.
     */
    private fun drawSunBeams(
        ldx: Float, ldy: Float, ldz: Float,
        lr: Float, lg: Float, lb: Float,
        amb: Float
    ) {
        val prog = beamProgram ?: return
        // Strongest with the sun low; fades out overhead; gone at night.
        val sunAmt = smoothstep01(0.05f, 0.16f, ldy) *
            (1f - 0.55f * smoothstep01(0.35f, 0.95f, ldy))
        val strength = sunAmt * 0.55f * (0.45f + 0.55f * amb.coerceIn(0f, 1f))
        if (strength < 0.01f) return

        // Model's linear part is rotation × uniform scale, so dots with the
        // model columns recover the sun direction in local space (the scale
        // factor cancels in normalize).
        val m = model
        var slx = m[0] * ldx + m[1] * ldy + m[2] * ldz
        var sly = m[4] * ldx + m[5] * ldy + m[6] * ldz
        var slz = m[8] * ldx + m[9] * ldy + m[10] * ldz
        val slLen = sqrt(slx * slx + sly * sly + slz * slz).coerceAtLeast(1e-6f)
        slx /= slLen; sly /= slLen; slz /= slLen
        // Light travel direction (away from the sun, downward).
        val dx = -slx
        val dy = -sly
        val dz = -slz
        // Spread basis perpendicular to the shaft axis.
        var p1x = -dz
        var p1y = 0f
        var p1z = dx
        var p1l = sqrt(p1x * p1x + p1z * p1z)
        if (p1l < 0.05f) {
            p1x = 1f; p1y = 0f; p1z = 0f; p1l = 1f
        }
        p1x /= p1l; p1z /= p1l
        val p2x = dy * p1z - dz * p1y
        val p2y = dz * p1x - dx * p1z
        val p2z = dx * p1y - dy * p1x

        val w = sim.world
        val span = maxOf(w.sizeX, w.sizeZ).toFloat().coerceAtLeast(1f)
        val cxf = w.centerX
        val czf = w.centerZ
        val midY = span * 0.11f // through the cloud band
        val len = span * 0.30f
        val spread = span * 0.13f

        var vo = 0
        for (k in 0 until BEAM_COUNT) {
            val ang = k * 2.39996f // golden-angle spiral
            val t = (k + 0.5f) / BEAM_COUNT
            val rad = spread * sqrt(t)
            val ca = cos(ang)
            val sa = sin(ang)
            val bcx = cxf + (p1x * ca + p2x * sa) * rad
            val bcy = midY + (p1y * ca + p2y * sa) * rad
            val bcz = czf + (p1z * ca + p2z * sa) * rad
            // Camera-facing width; edge-on view falls back to the spread axis.
            var wx = dy * (bcz - camLocalZ) - dz * (bcy - camLocalY)
            var wy = dz * (bcx - camLocalX) - dx * (bcz - camLocalZ)
            var wz = dx * (bcy - camLocalY) - dy * (bcx - camLocalX)
            val wl = sqrt(wx * wx + wy * wy + wz * wz)
            if (wl < 1e-3f) {
                wx = p1x; wy = p1y; wz = p1z
            } else {
                wx /= wl; wy /= wl; wz /= wl
            }
            val hw = span * (0.044f + (k % 3) * 0.022f)
            val t0 = -len * 0.55f
            val t1 = len * 0.45f
            val weight = 0.55f + 0.45f * ((k * 7 % 5) / 4f)
            val seed = k / BEAM_COUNT.toFloat()
            // v0/v1 at the sunward end (along = 0), v2/v3 at the ground end.
            for (v in 0..3) {
                val alongT = if (v < 2) t0 else t1
                val side = if (v == 0 || v == 3) hw else -hw
                beamVerts[vo++] = bcx + dx * alongT + wx * side
                beamVerts[vo++] = bcy + dy * alongT + wy * side
                beamVerts[vo++] = bcz + dz * alongT + wz * side
                beamVerts[vo++] = if (v == 0 || v == 3) 1f else -1f
                beamVerts[vo++] = if (v < 2) 0f else 1f
                beamVerts[vo++] = seed
                beamVerts[vo++] = lr
                beamVerts[vo++] = lg
                beamVerts[vo++] = lb
                beamVerts[vo++] = weight
            }
            val b = k * 4
            beamIndices[k * 6 + 0] = b
            beamIndices[k * 6 + 1] = b + 1
            beamIndices[k * 6 + 2] = b + 2
            beamIndices[k * 6 + 3] = b
            beamIndices[k * 6 + 4] = b + 2
            beamIndices[k * 6 + 5] = b + 3
        }
        val data = VoxelMeshBuilder.MeshData(
            beamVerts, beamIndices, BEAM_COUNT * 4, BEAM_COUNT * 6
        )
        val existing = beamMesh
        if (existing == null) {
            beamMesh = GLMesh(data, dynamic = true)
        } else {
            existing.update(data)
        }
        prog.use()
        prog.setMat4("uMvp", mvp)
        prog.setMat4("uModel", model)
        prog.setVec3("uCamPos", camWorldX, camWorldY, camWorldZ)
        prog.setFloat("uTime", elapsed)
        prog.setFloat("uBeamStrength", strength)
        GLES30.glEnable(GLES30.GL_BLEND)
        // Premultiplied additive: the fragment already folds alpha into rgb.
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        GLES30.glDepthMask(false)
        val bm = beamMesh
        if (bm != null && bm.draw()) drawCallsThisFrame++
        GLES30.glDepthMask(true)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    /**
     * Draw the terrain mega-batch array (opaque or water). Batches outside the
     * view frustum or beyond the preset's distance ratio are skipped; distant
     * opaque batches use their coarse LOD mesh when available.
     */
    private fun drawTerrainBatches(preset: PerfPreset, water: Boolean) {
        val w = meshedWorld ?: return
        val meshes = if (water) waterMegaMeshes else opaqueMegaMeshes
        if (meshes.isEmpty() || megaCols <= 0) return
        val sizeY = w.sizeY.toFloat()
        val islandSpan = maxOf(w.sizeX, w.sizeZ).toFloat().coerceAtLeast(1f)
        val megaBlocks = (MEGA_FINE_FACTOR * FINE_CHUNK_BLOCKS).toFloat()
        // Close-up cameras must never cull the terrain around them: camBaseline
        // shrinks to the orbit radius when zoomed in, so floor the cull radius
        // at the island footprint instead of the camera->centre distance.
        val cullDist = maxOf(
            camBaseline * preset.terrainCullDistanceRatio,
            islandSpan * 1.6f
        )
        val lodDist = maxOf(
            camBaseline * preset.lodDistanceRatio,
            megaBlocks * 0.85f
        )
        for (mi in meshes.indices) {
            val full = meshes[mi]
            val lodMesh = if (!water && mi < opaqueLodMeshes.size) opaqueLodMeshes[mi] else null
            val hasFull = full != null && !full.isEmpty
            val hasLod = lodMesh != null && !lodMesh.isEmpty
            if (!hasFull && !hasLod) continue
            val mx = mi % megaCols
            val mz = mi / megaCols
            val minX = mx * megaBlocks
            val minZ = mz * megaBlocks
            val maxX = (minX + megaBlocks).coerceAtMost(w.sizeX.toFloat())
            val maxZ = (minZ + megaBlocks).coerceAtMost(w.sizeZ.toFloat())
            if (!boxInFrustum(minX, 0f, minZ, maxX, sizeY, maxZ)) continue
            // Distance to the batch AABB (not its centre): a batch the camera
            // is inside or touching has distance 0 and is always drawn.
            val nearX = camLocalX.coerceIn(minX, maxX)
            val nearY = camLocalY.coerceIn(0f, sizeY)
            val nearZ = camLocalZ.coerceIn(minZ, maxZ)
            val dx = nearX - camLocalX
            val dy = nearY - camLocalY
            val dz = nearZ - camLocalZ
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            if (dist > cullDist) continue
            // Fine batches only exist inside the camera-local streaming
            // window, so whenever they are present draw them; everything
            // else uses the coarse whole-map LOD mesh.
            val chosen: GLMesh? = if (hasFull) full else lodMesh
            if (chosen != null && chosen.draw()) drawCallsThisFrame++
        }
    }

    private fun drawWaterPass(
        ldx: Float, ldy: Float, ldz: Float,
        lr: Float, lg: Float, lb: Float,
        amb: Float,
        skyR: Float, skyG: Float, skyB: Float,
        preset: PerfPreset
    ) {
        if (sim.world.waterBlocks == 0) return
        ensureWaterFieldTexture()
        val prog = waterProgram ?: return
        prog.use()
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
        // Pull water slightly toward the eye so shoreline/snow coplanar
        // fragments win the depth tie instead of z-fighting bright slivers.
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(-1f, -1f)

        prog.setMat4("uMvp", mvp)
        prog.setMat4("uModel", model)
        prog.setVec3("uLightDir", ldx, ldy, ldz)
        prog.setVec3("uLightColor", lr, lg, lb)
        prog.setFloat("uAmbient", amb)
        prog.setVec3("uSkyTint", skyR, skyG, skyB)
        prog.setFloat("uTime", elapsed)
        prog.setFloat("uAlpha", 0.80f)
        prog.setVec2("uInvWorldSize", 1f / sim.world.sizeX, 1f / sim.world.sizeZ)
        prog.setInt("uWaterField", 0)
        prog.setVec3("uCamPos", camWorldX, camWorldY, camWorldZ)
        prog.setVec3("uFogColor", fogR, fogG, fogB)
        prog.setFloat("uFogDensity", fogDensity)

        if (waterFieldTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, waterFieldTex)
            prog.setFloat("uFieldOn", 1f)
        } else {
            prog.setFloat("uFieldOn", 0f)
        }
        drawTerrainBatches(preset, water = true)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        if (waterFieldTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    /**
     * Create the downscaled water field texture (1×1 dummy until the cache
     * builds on the first frame) and upload when the precomputed field changes.
     */
    private fun ensureWaterFieldTexture() {
        if (waterFieldTex == 0) {
            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            waterFieldTex = tex[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, waterFieldTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            val one = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            one.put(0).put(0).put(0xFF.toByte()).put(0xFF.toByte())
            one.position(0)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, one
            )
            waterFieldCols = 1
            waterFieldRows = 1
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        if (!waterFields.ensureFresh(sim.world)) return
        val cols = waterFields.cols
        val rows = waterFields.rows
        if (cols <= 0 || rows <= 0) return
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, waterFieldTex)
        waterFields.pixels.position(0)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            cols, rows, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, waterFields.pixels
        )
        waterFieldCols = cols
        waterFieldRows = rows
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    // ------------------------------------------------------------------
    // Directional shadow map
    // ------------------------------------------------------------------

    private fun ensureShadowMap(preset: PerfPreset): Boolean {
        val wanted = preset.shadowMapSize.coerceAtLeast(256)
        if (shadowFbo != 0 && shadowTex != 0 && shadowSize == wanted) return true
        if (shadowFbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
            shadowFbo = 0
        }
        if (woodTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(woodTexId), 0)
            woodTexId = 0
        }
        if (shadowTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(shadowTex), 0)
            shadowTex = 0
        }
        shadowSize = 0
        shadowCacheValid = false
        shadowHasLastModel = false
        val size = wanted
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
            return false
        }
        shadowTex = tex[0]
        shadowFbo = fbo[0]
        shadowSize = size
        shadowDirty = true
        return true
    }

    /**
     * Fit an orthographic light frustum around the island's world-space
     * bounds along the sun direction, then render terrain + entities into the
     * depth-only shadow map. Returns false when no shadow map is available.
     */
    private fun renderShadowMap(
        ldx: Float, ldy: Float, ldz: Float,
        preset: PerfPreset
    ): Boolean {
        if (!shadowsEnabled) return false
        val prog = shadowProgram ?: return false
        if (!ensureShadowMap(preset)) return false

        // Skip the extra depth pass entirely when nothing moved: geometry
        // dirty flag, sun direction, and island model/anchor pose are checked.
        shadowFrameCounter++
        val lightDelta = abs(ldx - shadowLastDx) + abs(ldy - shadowLastDy) + abs(ldz - shadowLastDz)
        var modelDelta = 0f
        if (shadowHasLastModel) {
            for (i in 0 until 16) modelDelta += abs(model[i] - shadowLastModel[i])
        } else {
            modelDelta = 1f
        }
        if (shadowCacheValid && !shadowDirty && lightDelta < 0.02f && modelDelta < 1e-4f) {
            return true
        }
        // Dirty-only refreshes (entity rebuilds every 2 frames, chunk edits)
        // are rate-limited: a 100 ms-old depth map is visually identical at
        // the 10 Hz sim tick, and this drops the second full geometry pass
        // from ~30+/s to ≤10/s. shadowDirty stays set so a later frame
        // performs the deferred pass; sun/pose changes still pass immediately.
        if (shadowCacheValid && lightDelta < 0.02f && modelDelta < 1e-4f &&
            SystemClock.elapsedRealtimeNanos() - shadowLastPassNs < SHADOW_DIRTY_MIN_INTERVAL_NS
        ) {
            return true
        }
        shadowLastPassNs = SystemClock.elapsedRealtimeNanos()
        shadowDirty = false
        profShadowPasses++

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

        // Opaque mega-batches (fine where active, coarse LOD elsewhere) plus
        // entities cast shadows. Water never casts shadows.
        for (i in opaqueMegaMeshes.indices) {
            val m = opaqueMegaMeshes[i]
            val lod = if (i < opaqueLodMeshes.size) opaqueLodMeshes[i] else null
            val chosen = if (m != null && !m.isEmpty) m else lod
            if (chosen != null && chosen.draw()) drawCallsThisFrame++
        }
        val em = entityMesh
        if (em != null && em.draw()) drawCallsThisFrame++

        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, if (renderScaled) scaleFbo else 0)
        GLES30.glViewport(0, 0, renderTargetW, renderTargetH)
        shadowCacheValid = true
        shadowLastDx = ldx
        shadowLastDy = ldy
        shadowLastDz = ldz
        System.arraycopy(model, 0, shadowLastModel, 0, 16)
        shadowHasLastModel = true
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

        Matrix.multiplyMM(reticleTmp, 0, projection, 0, view, 0)
        Matrix.multiplyMM(reticleFull, 0, reticleTmp, 0, tmpA, 0)

        prog.use()
        prog.setMat4("uMvp", reticleFull)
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
        prog.setVec3("uCamPos", camWorldX, camWorldY, camWorldZ)
        prog.setVec3("uFogColor", fogR, fogG, fogB)
        prog.setFloat("uFogDensity", fogDensity)
        if (mesh.draw()) drawCallsThisFrame++
    }

    // ------------------------------------------------------------------
    // Chunked terrain mesh build (fine rebuild + mega-batch draw)
    // ------------------------------------------------------------------

    private fun markChunkDirty(x: Int, z: Int) {
        if (fineCols <= 0 || opaqueDirtyFine.isEmpty()) {
            pendingFullRebuild = true
            return
        }
        val cx = (x / FINE_CHUNK_BLOCKS).coerceIn(0, fineCols - 1)
        val cz = (z / FINE_CHUNK_BLOCKS).coerceIn(0, fineRows - 1)
        val i = cz * fineCols + cx
        opaqueDirtyFine[i] = true
        opaqueQueue.offer(i)
        waterDirtyFine[i] = true
        waterQueue.offer(i)
        markLodDirtyForFine(cx, cz)
        // Cluster edits reach ±RESOLUTION blocks past the mutating call site.
        val margin = VoxelTerrainGenerator.RESOLUTION + 1
        val lx = x - cx * FINE_CHUNK_BLOCKS
        val lz = z - cz * FINE_CHUNK_BLOCKS
        if (lx < margin && cx > 0) markFineBoth(cz, cx - 1)
        if (lx >= FINE_CHUNK_BLOCKS - margin && cx < fineCols - 1) markFineBoth(cz, cx + 1)
        if (lz < margin && cz > 0) markFineBoth(cz - 1, cx)
        if (lz >= FINE_CHUNK_BLOCKS - margin && cz < fineRows - 1) markFineBoth(cz + 1, cx)
    }

    private fun markFineBoth(cz: Int, cx: Int) {
        val i = cz * fineCols + cx
        opaqueDirtyFine[i] = true
        opaqueQueue.offer(i)
        waterDirtyFine[i] = true
        waterQueue.offer(i)
        markLodDirtyForFine(cx, cz)
    }

    private fun markLodDirtyForFine(cx: Int, cz: Int) {
        if (megaCols <= 0) return
        val mi = (cz / MEGA_FINE_FACTOR) * megaCols + (cx / MEGA_FINE_FACTOR)
        if (mi in lodDirty.indices) lodDirty[mi] = true
    }

    /** Water-only dirty: flow ticks never touch opaque terrain meshes. */
    private fun markWaterChunkDirty(x: Int, z: Int) {
        if (fineCols <= 0 || waterDirtyFine.isEmpty()) {
            pendingFullRebuild = true
            return
        }
        val cx = (x / FINE_CHUNK_BLOCKS).coerceIn(0, fineCols - 1)
        val cz = (z / FINE_CHUNK_BLOCKS).coerceIn(0, fineRows - 1)
        val i0 = cz * fineCols + cx
        waterDirtyFine[i0] = true
        waterQueue.offer(i0)
        // Face culling across chunk borders depends on the adjacent cell.
        val lx = x - cx * FINE_CHUNK_BLOCKS
        val lz = z - cz * FINE_CHUNK_BLOCKS
        if (lx == 0 && cx > 0) {
            val i = i0 - 1
            waterDirtyFine[i] = true
            waterQueue.offer(i)
        }
        if (lx == FINE_CHUNK_BLOCKS - 1 && cx < fineCols - 1) {
            val i = i0 + 1
            waterDirtyFine[i] = true
            waterQueue.offer(i)
        }
        if (lz == 0 && cz > 0) {
            val i = (cz - 1) * fineCols + cx
            waterDirtyFine[i] = true
            waterQueue.offer(i)
        }
        if (lz == FINE_CHUNK_BLOCKS - 1 && cz < fineRows - 1) {
            val i = (cz + 1) * fineCols + cx
            waterDirtyFine[i] = true
            waterQueue.offer(i)
        }
    }

    private fun megaIndexOfFine(fineIndex: Int): Int {
        val fx = fineIndex % fineCols
        val fz = fineIndex / fineCols
        return (fz / MEGA_FINE_FACTOR) * megaCols + (fx / MEGA_FINE_FACTOR)
    }

    private fun setupFreshMeshGrid(w: TerrainWorld, cols: Int, rows: Int) {
        deleteChunkMeshes()
        fineCols = cols
        fineRows = rows
        megaCols = (cols + MEGA_FINE_FACTOR - 1) / MEGA_FINE_FACTOR
        megaRows = (rows + MEGA_FINE_FACTOR - 1) / MEGA_FINE_FACTOR
        val fineCount = cols * rows
        val megaCount = megaCols * megaRows
        opaqueFineData = arrayOfNulls(fineCount)
        waterFineData = arrayOfNulls(fineCount)
        opaqueMegaMeshes = arrayOfNulls(megaCount)
        waterMegaMeshes = arrayOfNulls(megaCount)
        opaqueLodMeshes = arrayOfNulls(megaCount)
        lodMeshStep = IntArray(megaCount) { -1 }
        // Fine chunks start clean; only the camera-local active megas are
        // queued for detail meshing in updateFineActiveMegas().
        opaqueDirtyFine = BooleanArray(fineCount)
        waterDirtyFine = BooleanArray(fineCount) { true }
        opaqueQueue = CoalesceQueue(fineCount)
        waterQueue = CoalesceQueue(fineCount)
        refillQueue(waterQueue, waterDirtyFine)
        opaqueMegaDirty = BooleanArray(megaCount)
        waterMegaDirty = BooleanArray(megaCount) { true }
        lodDirty = BooleanArray(megaCount) { true }
        fineActiveMega = BooleanArray(megaCount)
        fineDesiredMega = BooleanArray(megaCount)
        meshedWorld = w
        pendingFullRebuild = false
        fullRebuildActive = false
        initialTerrainStreaming = true
        streamingStartedNs = SystemClock.elapsedRealtimeNanos()
        shadowCacheValid = false
        shadowDirty = true
        debugBoundsDirty = true
    }

    /**
     * Terrain mesh update:
     *  - Coarse LOD mega meshes cover the whole map (streamed after a
     *    generation/resync so memory stays bounded).
     *  - Full micro-voxel fine meshes are built lazily only for the closest
     *    mega batches around the camera. CPU chunk meshes and LOD VBOs are
     *    cached across fine-active toggles so a camera LOD switch restores
     *    them instead of rebuilding; only edits and stitch-step changes
     *    dirty a rebuild. Inactive CPU caches beyond [FINE_CACHE_MAX_MEGAS]
     *    are dropped farthest-first.
     *  - Water is meshed for the whole map (cheap after the column-scan pass).
     */
    private fun updateTerrainMeshes(preset: PerfPreset) {
        val w = sim.world
        val cols = (w.sizeX + FINE_CHUNK_BLOCKS - 1) / FINE_CHUNK_BLOCKS
        val rows = (w.sizeZ + FINE_CHUNK_BLOCKS - 1) / FINE_CHUNK_BLOCKS
        if (pendingFullRebuild || meshedWorld !== w || cols != fineCols || rows != fineRows) {
            setupFreshMeshGrid(w, cols, rows)
        }
        val frameStart = SystemClock.elapsedRealtimeNanos()
        dirtyChunksMeshedThisFrame = 0
        if (appliedLodStep != preset.lodStep) {
            appliedLodStep = preset.lodStep
            java.util.Arrays.fill(lodDirty, true)
            initialTerrainStreaming = true
            streamingStartedNs = frameStart
        }
        updateFineActiveMegas()

        // --- Opaque fine pass (active megas near the camera only) -------
        var budget = MAX_CHUNK_REBUILDS_PER_FRAME
        val timeBudget = REBUILD_TIME_BUDGET_NS
        var done = 0
        // Drain the coalescing queue; when it runs dry, top it up from the
        // dirty flags so a mark path that skipped offer() can never strand
        // an edit (idle frames therefore cost one scan, as before). Only
        // active-mega chunks are refilled — inactive dirty chunks stay dirty
        // (and cached) until the camera brings that mega back.
        if (opaqueQueue.isEmpty()) refillActiveOpaqueQueue()
        while (budget > 0) {
            val i = opaqueQueue.poll()
            if (i < 0) break
            // Entry cleared by another path (mega eviction) — already done.
            if (!opaqueDirtyFine[i]) continue
            val fx = i % fineCols
            val fz = i / fineCols
            val mi = (fz / MEGA_FINE_FACTOR) * megaCols + (fx / MEGA_FINE_FACTOR)
            if (mi < fineActiveMega.size && fineActiveMega[mi]) {
                rebuildOpaqueFine(i)
                opaqueDirtyFine[i] = false
                budget--
                done++
                if (done >= 1 &&
                    SystemClock.elapsedRealtimeNanos() - frameStart > timeBudget
                ) break
            }
            // Inactive: leave the dirty flag set so a later reactivation
            // rebuilds (or restores) the cached chunk instead of dropping
            // the edit on the floor.
        }
        dirtyChunksMeshedThisFrame += done

        // --- Water fine pass (whole map, throttled by quality tier) ------
        if (w.waterBlocks == 0) {
            if (hasAnyMesh(waterMegaMeshes) || hasAnyData(waterFineData)) {
                clearWaterMeshes()
            }
            java.util.Arrays.fill(waterDirtyFine, false)
        } else {
            val q = waterQuality
            waterMeshFrameCounter++
            val interval = if (initialTerrainStreaming) 1 else q.meshRebuildIntervalFrames.coerceAtLeast(1)
            if (waterMeshFrameCounter % interval == 0) {
                var waterBudget = if (initialTerrainStreaming) 48 else q.meshRebuildBudget
                val waterTimeBudget = if (initialTerrainStreaming) {
                    FULL_REBUILD_TIME_BUDGET_NS
                } else {
                    REBUILD_TIME_BUDGET_NS
                }
                if (waterQueue.isEmpty()) refillQueue(waterQueue, waterDirtyFine)
                var waterDone = 0
                while (waterBudget > 0) {
                    val wi = waterQueue.poll()
                    if (wi < 0) break
                    if (!waterDirtyFine[wi]) continue
                    rebuildWaterFine(wi)
                    waterDirtyFine[wi] = false
                    waterBudget--
                    waterDone++
                    dirtyChunksMeshedThisFrame++
                    if (waterDone >= 1 &&
                        SystemClock.elapsedRealtimeNanos() - frameStart > waterTimeBudget
                    ) break
                }
            }
        }

        // --- Mega-batch combine (few draw calls) ------------------------
        var megaBudget = 2
        for (mi in opaqueMegaDirty.indices) {
            if (!opaqueMegaDirty[mi]) continue
            if (megaStillHasDirtyFine(mi, opaqueDirtyFine)) continue
            combineMega(mi, water = false)
            opaqueMegaDirty[mi] = false
            megaBudget--
            if (megaBudget <= 0) break
        }
        if (sim.world.waterBlocks > 0) {
            var wBudget = 2
            for (mi in waterMegaDirty.indices) {
                if (!waterMegaDirty[mi]) continue
                if (megaStillHasDirtyFine(mi, waterDirtyFine)) continue
                combineMega(mi, water = true)
                waterMegaDirty[mi] = false
                wBudget--
                if (wBudget <= 0) break
            }
        }

        // --- Whole-map LOD mesh streaming (unthrottled while initial) ----
        val step = preset.lodStep.coerceAtLeast(1)
        val nowLod = SystemClock.elapsedRealtimeNanos()
        if (initialTerrainStreaming) {
            for (mi in lodDirty.indices) {
                if (!lodDirty[mi]) continue
                if (opaqueMegaDirty[mi] || megaStillHasDirtyFine(mi, opaqueDirtyFine)) continue
                if (buildLodMega(mi, w, step)) {
                    lodDirty[mi] = false
                }
                lastLodBuildNs = SystemClock.elapsedRealtimeNanos()
                if (SystemClock.elapsedRealtimeNanos() - frameStart > FULL_REBUILD_TIME_BUDGET_NS) break
            }
            if ((!anyDirty(lodDirty) && !anyDirty(waterDirtyFine)) ||
                nowLod - streamingStartedNs > STREAMING_MAX_NS
            ) {
                initialTerrainStreaming = false
            }
        } else if (nowLod - lastLodBuildNs >= LOD_BUILD_MIN_INTERVAL_NS) {
            for (mi in lodDirty.indices) {
                if (!lodDirty[mi]) continue
                if (opaqueMegaDirty[mi] || megaStillHasDirtyFine(mi, opaqueDirtyFine)) continue
                if (nowLod - frameStart > REBUILD_TIME_BUDGET_NS) break
                if (buildLodMega(mi, w, step)) {
                    lodDirty[mi] = false
                }
                lastLodBuildNs = nowLod
                break
            }
        }
    }

    /** Pick the closest mega batches around the camera for fine meshing. */
    private fun updateFineActiveMegas() {
        val megaCount = fineActiveMega.size
        if (megaCount <= 0 || megaCols <= 0) return
        java.util.Arrays.fill(fineDesiredMega, false)
        for (k in 0 until MAX_FINE_MEGAS) {
            fineBestIdx[k] = -1
            fineBestDist[k] = Float.MAX_VALUE
        }
        val radius2 = FINE_STREAM_RADIUS * FINE_STREAM_RADIUS
        val blocks = (MEGA_FINE_FACTOR * FINE_CHUNK_BLOCKS).toFloat()
        val w = sim.world
        for (mi in 0 until megaCount) {
            val mx = mi % megaCols
            val mz = mi / megaCols
            val minX = mx * blocks
            val maxX = minOf((mx + 1) * blocks, w.sizeX.toFloat())
            val minZ = mz * blocks
            val maxZ = minOf((mz + 1) * blocks, w.sizeZ.toFloat())
            val dx = when {
                camLocalX < minX -> minX - camLocalX
                camLocalX > maxX -> camLocalX - maxX
                else -> 0f
            }
            val dy = when {
                camLocalY < 0f -> -camLocalY
                camLocalY > w.sizeY.toFloat() -> camLocalY - w.sizeY.toFloat()
                else -> 0f
            }
            val dz = when {
                camLocalZ < minZ -> minZ - camLocalZ
                camLocalZ > maxZ -> camLocalZ - maxZ
                else -> 0f
            }
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > radius2) continue
            for (k in 0 until MAX_FINE_MEGAS) {
                if (d2 < fineBestDist[k]) {
                    for (j in MAX_FINE_MEGAS - 1 downTo k + 1) {
                        fineBestDist[j] = fineBestDist[j - 1]
                        fineBestIdx[j] = fineBestIdx[j - 1]
                    }
                    fineBestDist[k] = d2
                    fineBestIdx[k] = mi
                    break
                }
            }
        }
        for (k in 0 until MAX_FINE_MEGAS) {
            val mi = fineBestIdx[k]
            if (mi >= 0) fineDesiredMega[mi] = true
        }
        // LRU drop of inactive CPU fine caches beyond the budget, farthest first.
        evictStaleFineCache()
        for (mi in 0 until megaCount) {
            val want = fineDesiredMega[mi]
            if (want == fineActiveMega[mi]) continue
            val mx = mi % megaCols
            val mz = mi / megaCols
            val fx0 = mx * MEGA_FINE_FACTOR
            val fz0 = mz * MEGA_FINE_FACTOR
            val fx1 = minOf(fx0 + MEGA_FINE_FACTOR, fineCols)
            val fz1 = minOf(fz0 + MEGA_FINE_FACTOR, fineRows)
            // Snapshot edge-neighbour stitch state BEFORE the toggle so LODs
            // are dirtied only when their stitch step actually changes.
            val neighborIds = neighborMegas(mi)
            val oldNeighborStitch = BooleanArray(neighborIds.size)
            for (n in neighborIds.indices) {
                val nmi = neighborIds[n]
                oldNeighborStitch[n] = if (nmi >= 0) hasFinePartitionNeighbor(nmi) else false
            }

            fineActiveMega[mi] = want
            if (want) {
                for (fz in fz0 until fz1) {
                    val row = fz * fineCols
                    for (fx in fx0 until fx1) {
                        val fi = row + fx
                        val cached = opaqueFineData[fi]
                        if (cached == null || opaqueDirtyFine[fi]) {
                            // No usable cache (or an edit landed while inactive)
                            // — rebuild this chunk into the active mega.
                            recycleFineData(opaqueFineData, fi)
                            opaqueDirtyFine[fi] = true
                            opaqueQueue.offer(fi)
                        }
                        // Clean cached chunk is left as-is: combineMega will
                        // reuse it without touching VoxelMeshBuilder.
                    }
                }
                opaqueMegaDirty[mi] = true
                // Keep the coarse LOD VBO: it is far smaller than the HD mega
                // and restoring it on the next deactivation is a cache hit.
            } else {
                // Keep CPU fine meshes (and any pending dirty flags) so the
                // next activation can skip a full rebuild. Only the HD GPU
                // mega is released.
                opaqueMegaMeshes[mi]?.delete()
                opaqueMegaMeshes[mi] = null
                opaqueMegaDirty[mi] = false
                shadowDirty = true
                // Leaving fine: the LOD must cover this partition again. Reuse
                // the cached VBO when its stitch step still matches.
                val desired = desiredLodStep(mi, appliedLodStep.coerceAtLeast(1))
                val lod = opaqueLodMeshes[mi]
                if (lod == null || lod.isEmpty || lodMeshStep[mi] != desired || lodDirty[mi]) {
                    lodDirty[mi] = true
                } else {
                    lodDirty[mi] = false
                }
            }

            // Neighbours only need a LOD rebuild when gaining/losing this fine
            // mega changes their stitch step.
            for (n in neighborIds.indices) {
                val nmi = neighborIds[n]
                if (nmi < 0) continue
                val newStitch = hasFinePartitionNeighbor(nmi)
                if (newStitch != oldNeighborStitch[n]) {
                    lodDirty[nmi] = true
                }
            }
            debugBoundsDirty = true
        }
    }

    /** Edge-adjacent mega indices (out-of-grid slots are -1). */
    private fun neighborMegas(mi: Int): IntArray {
        val mx = mi % megaCols
        val mz = mi / megaCols
        return intArrayOf(
            if (mx > 0) mi - 1 else -1,
            if (mx < megaCols - 1) mi + 1 else -1,
            if (mz > 0) mi - megaCols else -1,
            if (mz < megaRows - 1) mi + megaCols else -1
        )
    }

    /** Coarse LOD step this mega should be built at given current fine borders. */
    private fun desiredLodStep(mi: Int, presetStep: Int): Int {
        return if (hasFinePartitionNeighbor(mi)) {
            PARTITION_STITCH_STEP
        } else {
            presetStep.coerceAtLeast(1)
        }
    }

    private fun megaHasFineData(mi: Int): Boolean {
        if (megaCols <= 0 || fineCols <= 0) return false
        val mx = mi % megaCols
        val mz = mi / megaCols
        val fx0 = mx * MEGA_FINE_FACTOR
        val fz0 = mz * MEGA_FINE_FACTOR
        val fx1 = minOf(fx0 + MEGA_FINE_FACTOR, fineCols)
        val fz1 = minOf(fz0 + MEGA_FINE_FACTOR, fineRows)
        for (fz in fz0 until fz1) {
            val row = fz * fineCols
            for (fx in fx0 until fx1) {
                if (opaqueFineData[row + fx] != null) return true
            }
        }
        return false
    }

    private fun clearFineCacheMega(mi: Int) {
        val mx = mi % megaCols
        val mz = mi / megaCols
        val fx0 = mx * MEGA_FINE_FACTOR
        val fz0 = mz * MEGA_FINE_FACTOR
        val fx1 = minOf(fx0 + MEGA_FINE_FACTOR, fineCols)
        val fz1 = minOf(fz0 + MEGA_FINE_FACTOR, fineRows)
        for (fz in fz0 until fz1) {
            val row = fz * fineCols
            for (fx in fx0 until fx1) {
                val fi = row + fx
                recycleFineData(opaqueFineData, fi)
                opaqueDirtyFine[fi] = false
            }
        }
    }

    /**
     * Drop CPU fine-chunk caches for inactive megas beyond [FINE_CACHE_MAX_MEGAS],
     * farthest from the camera first. Active megas are never evicted.
     */
    private fun evictStaleFineCache() {
        if (megaCols <= 0 || megaRows <= 0) return
        val megaCount = fineActiveMega.size
        if (megaCount <= 0) return
        val holders = ArrayList<Int>(8)
        for (mi in 0 until megaCount) {
            if (fineActiveMega[mi]) continue
            if (megaHasFineData(mi)) holders.add(mi)
        }
        if (holders.size <= FINE_CACHE_MAX_MEGAS) return
        val blocks = (MEGA_FINE_FACTOR * FINE_CHUNK_BLOCKS).toFloat()
        val w = sim.world
        fun distSq(mi: Int): Float {
            val mx = mi % megaCols
            val mz = mi / megaCols
            val minX = mx * blocks
            val maxX = minOf((mx + 1) * blocks, w.sizeX.toFloat())
            val minZ = mz * blocks
            val maxZ = minOf((mz + 1) * blocks, w.sizeZ.toFloat())
            val dx = when {
                camLocalX < minX -> minX - camLocalX
                camLocalX > maxX -> camLocalX - maxX
                else -> 0f
            }
            val dy = when {
                camLocalY < 0f -> -camLocalY
                camLocalY > w.sizeY.toFloat() -> camLocalY - w.sizeY.toFloat()
                else -> 0f
            }
            val dz = when {
                camLocalZ < minZ -> minZ - camLocalZ
                camLocalZ > maxZ -> camLocalZ - maxZ
                else -> 0f
            }
            return dx * dx + dy * dy + dz * dz
        }
        holders.sortBy { distSq(it) }
        val drop = holders.size - FINE_CACHE_MAX_MEGAS
        for (i in 0 until drop) {
            clearFineCacheMega(holders[i])
        }
    }

    private fun anyDirty(flags: BooleanArray): Boolean {
        for (f in flags) if (f) return true
        return false
    }

    private fun hasAnyMesh(meshes: Array<GLMesh?>): Boolean {
        for (m in meshes) if (m != null) return true
        return false
    }

    private fun hasAnyData(data: Array<VoxelMeshBuilder.MeshData?>): Boolean {
        for (d in data) if (d != null) return true
        return false
    }

    private fun megaStillHasDirtyFine(megaIndex: Int, dirty: BooleanArray): Boolean {
        val mx = megaIndex % megaCols
        val mz = megaIndex / megaCols
        val fx0 = mx * MEGA_FINE_FACTOR
        val fz0 = mz * MEGA_FINE_FACTOR
        val fx1 = minOf(fx0 + MEGA_FINE_FACTOR, fineCols)
        val fz1 = minOf(fz0 + MEGA_FINE_FACTOR, fineRows)
        for (fz in fz0 until fz1) {
            val row = fz * fineCols
            for (fx in fx0 until fx1) {
                if (dirty[row + fx]) return true
            }
        }
        return false
    }

    private fun rebuildOpaqueFine(index: Int) {
        val w = meshedWorld ?: return
        val cx = index % fineCols
        val cz = index / fineCols
        val minX = cx * FINE_CHUNK_BLOCKS
        val minZ = cz * FINE_CHUNK_BLOCKS
        val maxX = (minX + FINE_CHUNK_BLOCKS).coerceAtMost(w.sizeX)
        val maxZ = (minZ + FINE_CHUNK_BLOCKS).coerceAtMost(w.sizeZ)
        val mesh = VoxelMeshBuilder.buildOpaqueRegion(w, minX, minZ, maxX, maxZ)
        recycleFineData(opaqueFineData, index)
        opaqueFineData[index] = if (mesh.vertexCount > 0 && mesh.indexCount > 0) mesh else null
        val mi = megaIndexOfFine(index)
        opaqueMegaDirty[mi] = true
        // Fine-active megas have no LOD VBO; don't queue a rebuild for them.
        if (mi !in fineActiveMega.indices || !fineActiveMega[mi]) {
            lodDirty[mi] = true
        }
        shadowDirty = true
    }

    private fun rebuildWaterFine(index: Int) {
        val w = meshedWorld ?: return
        val cx = index % fineCols
        val cz = index / fineCols
        val minX = cx * FINE_CHUNK_BLOCKS
        val minZ = cz * FINE_CHUNK_BLOCKS
        val maxX = (minX + FINE_CHUNK_BLOCKS).coerceAtMost(w.sizeX)
        val maxZ = (minZ + FINE_CHUNK_BLOCKS).coerceAtMost(w.sizeZ)
        val mesh = VoxelMeshBuilder.buildWaterRegion(w, minX, minZ, maxX, maxZ)
        recycleFineData(waterFineData, index)
        waterFineData[index] = if (mesh.vertexCount > 0 && mesh.indexCount > 0) mesh else null
        waterMegaDirty[megaIndexOfFine(index)] = true
        profWaterRebuilds++
    }

    /**
     * Retire a chunk slot's MeshData so its vertex/index arrays go back to
     * the VoxelMeshBuilder pool instead of becoming garbage on every edit.
     */
    private fun recycleFineData(data: Array<VoxelMeshBuilder.MeshData?>, index: Int) {
        val mesh = data[index] ?: return
        data[index] = null
        VoxelMeshBuilder.recycle(mesh)
    }

    private fun recycleAllFineData(data: Array<VoxelMeshBuilder.MeshData?>) {
        for (i in data.indices) recycleFineData(data, i)
    }

    private fun combineMega(megaIndex: Int, water: Boolean) {
        val data = if (water) waterFineData else opaqueFineData
        val meshes = if (water) waterMegaMeshes else opaqueMegaMeshes
        val mx = megaIndex % megaCols
        val mz = megaIndex / megaCols
        val fx0 = mx * MEGA_FINE_FACTOR
        val fz0 = mz * MEGA_FINE_FACTOR
        val fx1 = minOf(fx0 + MEGA_FINE_FACTOR, fineCols)
        val fz1 = minOf(fz0 + MEGA_FINE_FACTOR, fineRows)
        val combiner = meshCombiner
        combiner.reset()
        for (fz in fz0 until fz1) {
            val row = fz * fineCols
            for (fx in fx0 until fx1) {
                val chunk = data[row + fx] ?: continue
                combiner.append(chunk)
            }
        }
        val existing = meshes[megaIndex]
        if (combiner.isEmpty()) {
            if (existing != null) {
                existing.delete()
                meshes[megaIndex] = null
            }
        } else {
            val mesh = combiner.toMesh()
            if (existing == null) {
                meshes[megaIndex] = GLMesh(mesh, dynamic = true)
            } else {
                existing.update(mesh)
            }
        }
        profMegaCombines++
        if (!water) shadowDirty = true
    }

    /**
     * Build (or refresh) the coarse LOD mega. Returns false when the build
     * was skipped (fine-active partition) so the caller keeps lodDirty set
     * for the eventual deactivation. Callers only invoke this when the LOD
     * is actually dirty (terrain edit or stitch-step change) — a matching
     * cached VBO is reused via [lodMeshStep] to avoid needless rebuilds at
     * the camera LOD switch.
     */
    private fun buildLodMega(megaIndex: Int, w: TerrainWorld, step: Int): Boolean {
        val desired = desiredLodStep(megaIndex, step)
        // Fine-active megas draw their combined HD mesh. Keep the cached LOD
        // VBO (small compared to the HD mega) so deactivation is a restore
        // instead of a rebuild. Never build step=1: that is a full-res
        // duplicate of the same 384² region and was the LOD→HD OOM.
        if (megaIndex in fineActiveMega.indices && fineActiveMega[megaIndex]) {
            return false
        }
        val existing = opaqueLodMeshes[megaIndex]
        val mx = megaIndex % megaCols
        val mz = megaIndex / megaCols
        val blocks = MEGA_FINE_FACTOR * FINE_CHUNK_BLOCKS
        val minX = mx * blocks
        val minZ = mz * blocks
        val maxX = (minX + blocks).coerceAtMost(w.sizeX)
        val maxZ = (minZ + blocks).coerceAtMost(w.sizeZ)
        // Partitions that touch a fine mega stitch at step=2 (finer than the
        // distant lodStep) plus the perimeter skirt.
        val mesh = VoxelMeshBuilder.buildLodRegion(w, minX, minZ, maxX, maxZ, desired)
        if (mesh.vertexCount <= 0 || mesh.indexCount <= 0) {
            if (existing != null) {
                existing.delete()
                opaqueLodMeshes[megaIndex] = null
            }
            lodMeshStep[megaIndex] = desired
            VoxelMeshBuilder.recycle(mesh)
            debugBoundsDirty = true
            return true
        }
        if (existing == null) {
            opaqueLodMeshes[megaIndex] = GLMesh(mesh, dynamic = true)
        } else {
            existing.update(mesh)
        }
        // GLMesh copied what it needed into its own staging buffer.
        VoxelMeshBuilder.recycle(mesh)
        lodMeshStep[megaIndex] = desired
        profLodBuilds++
        shadowDirty = true
        debugBoundsDirty = true
        return true
    }

    /**
     * True when [mi] itself or an edge-adjacent mega is drawing fine
     * micro-voxel geometry. Those borders stitch at [PARTITION_STITCH_STEP]
     * plus the region skirt (never a full-res step=1 mega build).
     */
    private fun hasFinePartitionNeighbor(mi: Int): Boolean {
        if (megaCols <= 0 || megaRows <= 0) return false
        if (mi in fineActiveMega.indices && fineActiveMega[mi]) return true
        val mx = mi % megaCols
        val mz = mi / megaCols
        if (mx > 0 && fineActiveMega[mi - 1]) return true
        if (mx < megaCols - 1 && fineActiveMega[mi + 1]) return true
        if (mz > 0 && fineActiveMega[mi - megaCols]) return true
        if (mz < megaRows - 1 && fineActiveMega[mi + megaCols]) return true
        return false
    }

    private fun clearWaterMeshes() {
        for (i in waterMegaMeshes.indices) {
            waterMegaMeshes[i]?.delete()
            waterMegaMeshes[i] = null
        }
        recycleAllFineData(waterFineData)
        java.util.Arrays.fill(waterMegaDirty, false)
    }

    // ------------------------------------------------------------------
    // Chunk / LOD partition debug outlines
    // ------------------------------------------------------------------

    /**
     * Thin coloured quads tracing each FINE chunk (48-block meshing unit).
     * Green = chunk sits inside a fine micro-voxel mega, orange = coarse
     * LOD. Built on toggle/edit so seams and the chunk grid can be
     * verified directly on device.
     */
    private fun rebuildChunkBoundsDebug() {
        val w = meshedWorld
        debugBoundsMesh?.delete()
        debugBoundsMesh = null
        debugBoundsWorld = w
        if (!debugChunkBounds || w == null || megaCols <= 0 || megaRows <= 0) {
            debugBoundsDirty = false
            return
        }
        val blocks = FINE_CHUNK_BLOCKS
        val batch = VoxelMeshBuilder.BoxBatch(fineCols * fineRows * 4)
        val color = FloatArray(4)
        for (fz in 0 until fineRows) {
            for (fx in 0 until fineCols) {
                val minX = fx * blocks
                val minZ = fz * blocks
                val maxX = (minX + blocks).coerceAtMost(w.sizeX)
                val maxZ = (minZ + blocks).coerceAtMost(w.sizeZ)
                if (maxX <= minX || maxZ <= minZ) continue
                // Lift the outline just above the local surface so it stays visible.
                var top = w.waterLevel
                for (z in minZ until maxZ step 4) {
                    for (x in minX until maxX step 4) {
                        val h = w.topAnyY(x, z)
                        if (h > top) top = h
                    }
                }
                val y = (top + 2).toFloat()
                val mi = (fz / MEGA_FINE_FACTOR) * megaCols + (fx / MEGA_FINE_FACTOR)
                val fine = mi in fineActiveMega.indices && fineActiveMega[mi]
                if (fine) {
                    color[0] = 0.25f; color[1] = 1f; color[2] = 0.35f; color[3] = 1f
                } else {
                    color[0] = 1f; color[1] = 0.55f; color[2] = 0.1f; color[3] = 1f
                }
                // 4 edge bars (1 block thick, 0.35 tall) around the footprint.
                val t = 0.35f
                val x0 = minX.toFloat()
                val x1 = maxX.toFloat()
                val z0 = minZ.toFloat()
                val z1 = maxZ.toFloat()
                batch.addBox((x0 + x1) * 0.5f, y, z0 + t * 0.5f, x1 - x0, t, t, color)
                batch.addBox((x0 + x1) * 0.5f, y, z1 - t * 0.5f, x1 - x0, t, t, color)
                batch.addBox(x0 + t * 0.5f, y, (z0 + z1) * 0.5f, t, t, z1 - z0, color)
                batch.addBox(x1 - t * 0.5f, y, (z0 + z1) * 0.5f, t, t, z1 - z0, color)
            }
        }
        val mesh = batch.toMesh()
        debugBoundsMesh = if (mesh.vertexCount > 0) GLMesh(mesh, dynamic = false) else null
        debugBoundsDirty = false
    }

    private fun drawChunkBoundsDebug() {
        if (!debugChunkBounds) return
        if (debugBoundsDirty || debugBoundsMesh == null || debugBoundsWorld !== meshedWorld) {
            rebuildChunkBoundsDebug()
        }
        val mesh = debugBoundsMesh ?: return
        val prog = sceneProgram ?: return
        prog.use()
        prog.setFloat("uVoxelTerrain", 0f)
        prog.setFloat("uWoodGrain", 0f)
        prog.setFloat("uUseWoodTex", 0f)
        prog.setFloat("uAlpha", 1f)
        prog.setVec3("uEmissive", 1f, 1f, 1f)
        prog.setFloat("uEmissiveBoost", 0.85f)
        prog.setFloat("uHasShadow", 0f)
        prog.setFloat("uShadowStrength", 0f)
        if (mesh.draw()) drawCallsThisFrame++
        // Restore defaults for subsequent passes (sunbeams / next frame).
        prog.setVec3("uEmissive", 0f, 0f, 0f)
        prog.setFloat("uEmissiveBoost", 0f)
    }

    private fun deleteChunkMeshes() {
        for (m in opaqueMegaMeshes) m?.delete()
        for (m in waterMegaMeshes) m?.delete()
        for (m in opaqueLodMeshes) m?.delete()
        debugBoundsMesh?.delete()
        debugBoundsMesh = null
        debugBoundsWorld = null
        debugBoundsDirty = true
        opaqueMegaMeshes = emptyArray()
        waterMegaMeshes = emptyArray()
        opaqueLodMeshes = emptyArray()
        lodMeshStep = IntArray(0)
        recycleAllFineData(opaqueFineData)
        recycleAllFineData(waterFineData)
        opaqueFineData = emptyArray()
        waterFineData = emptyArray()
        opaqueQueue.clear()
        waterQueue.clear()
        opaqueDirtyFine = BooleanArray(0)
        waterDirtyFine = BooleanArray(0)
        opaqueMegaDirty = BooleanArray(0)
        waterMegaDirty = BooleanArray(0)
        lodDirty = BooleanArray(0)
        fineCols = 0
        fineRows = 0
        megaCols = 0
        megaRows = 0
        meshedWorld = null
    }

    /**
     * Entities rebuild at the preset cadence; skipped entirely when nothing is
     * alive/animating (paused + no particles + unchanged tick). Entity mesh
     * changes dirtify the cached shadow map.
     *
     * Dirt is tracked per bucket so the two kinds of content are scheduled
     * independently: the **dynamic** bucket (villagers, animals, particles,
     * birds, falling trees) changes with every sim tick, while the **static**
     * bucket (campfires and other idle props) only changes when its set
     * changes — a paused world with an unchanged campfire set does no work
     * at all. Both buckets still land in the one entity GLMesh.
     */
    private fun maybeRebuildEntities(snap: com.simoria.simulation.SimTypes.SimSnapshot, preset: PerfPreset) {
        entityFrame++
        val dynamicParticles = snap.particles.isNotEmpty()
        val tickFrozen = entitiesEverBuilt && lastEntityTick == snap.tick
        entityDynamicDirty = !sim.isPaused || dynamicParticles || !tickFrozen
        // The static signature is only recorded once a rebuild actually runs
        // (see rebuildEntities) — recording it here would let the cadence
        // gate swallow a change that then never gets emitted.
        entityStaticDirty = !entitiesEverBuilt || snap.campfires.size != entityStaticSig
        if (!entityDynamicDirty && !entityStaticDirty) return
        val interval = preset.entityRebuildEveryNFrames.coerceAtLeast(1)
        if (entityFrame % interval != 0) return
        rebuildEntities(snap, preset)
    }

    private fun rebuildEntities(snap: com.simoria.simulation.SimTypes.SimSnapshot, preset: PerfPreset) {
        val hasEntities = snap.villagers.isNotEmpty() || snap.animals.isNotEmpty() ||
            snap.fallingTrees.isNotEmpty() ||
            snap.particles.isNotEmpty() || snap.campfires.isNotEmpty()
        if (hasEntities) {
            val w = sim.world
            val islandSpan = maxOf(w.sizeX, w.sizeZ).toFloat().coerceAtLeast(1f)
            val maxDist = maxOf(
                camBaseline * preset.entityCullDistanceRatio,
                islandSpan * 1.6f
            )
            // Persistent scratch — a fresh ArrayList<Bird> per rebuild was a
            // steady GC churn point in the entity= stage.
            val birds = birdScratch
            birds.clear()
            for (i in 0 until sim.birdCount) birds.add(sim.birdAt(i))
            val mesh = entityRenderer.buildEntityMesh(
                villagers = snap.villagers,
                animals = snap.animals,
                fallingTrees = snap.fallingTrees,
                particles = snap.particles,
                campfires = snap.campfires,
                birds = birds,
                camX = camLocalX,
                camY = camLocalY,
                camZ = camLocalZ,
                maxDist = maxDist,
                coarse = preset.entityCoarseGeometry,
                staticDirty = entityStaticDirty
            )
            entityMesh = updateEntityMesh(entityMesh, mesh)
            entitiesEverBuilt = true
            lastEntityTick = snap.tick
            entityStaticSig = snap.campfires.size
            shadowDirty = true
            entityDynamicDirty = false
            entityStaticDirty = false
        } else if (entitiesEverBuilt) {
            entityMesh?.delete()
            entityMesh = null
            entitiesEverBuilt = false
            lastEntityTick = snap.tick
            entityStaticSig = -1
            shadowDirty = true
        }

        // Clouds drift on the sim tick, not per rendered frame: refresh their
        // puff-lobe mesh at the entity cadence but never faster than 10 Hz —
        // ~28 boxes × 16 clouds is the slow bucket's dominant cost.
        cloudFrame = (cloudFrame + 1) and 1
        val nowCloud = SystemClock.elapsedRealtimeNanos()
        val cloudDue = !sim.isPaused && cloudFrame == 0 &&
            nowCloud - lastCloudBuildNs >= CLOUD_REBUILD_MIN_INTERVAL_NS
        if (cloudMesh == null || cloudDue) {
            lastCloudBuildNs = nowCloud
            cloudMesh = updateEntityMesh(cloudMesh, entityRenderer.buildCloudMesh(sim))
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

    /**
     * Coalescing index queue for a fine-chunk rebuild pass.
     *
     * [offer] is idempotent — the queued bit is the dedup key — so a sculpt
     * stroke that re-hits the same chunk (or the same mega, which marks its
     * neighbours) on every frame collapses into exactly one pending entry
     * before VoxelMeshBuilder runs. Entries are re-validated against the
     * dirty flag on [poll], so a chunk another path already cleared is
     * skipped instead of meshed twice, and one it re-dirties later can be
     * offered again.
     */
    private class CoalesceQueue(private val capacity: Int) {
        private val items = IntArray(capacity)
        private val queued = BooleanArray(capacity)
        private var head = 0
        private var size = 0

        fun isEmpty(): Boolean = size == 0

        /** Enqueue [index] unless it is already waiting (or out of range). */
        fun offer(index: Int) {
            if (index < 0 || index >= capacity || queued[index]) return
            // Full means every slot is already pending — nothing to add.
            if (size >= capacity) return
            items[(head + size) % capacity] = index
            queued[index] = true
            size++
        }

        /** Next candidate, or -1 when empty. Clears its queued bit. */
        fun poll(): Int {
            if (size == 0) return -1
            val index = items[head]
            head = (head + 1) % capacity
            size--
            queued[index] = false
            return index
        }

        fun clear() {
            head = 0
            size = 0
            java.util.Arrays.fill(queued, false)
        }
    }

    /** Enqueue every dirty-but-unqueued index (cheap safety net). */
    private fun refillQueue(queue: CoalesceQueue, dirty: BooleanArray) {
        for (i in dirty.indices) if (dirty[i]) queue.offer(i)
    }

    /**
     * Refill the opaque rebuild queue with dirty chunks that sit inside a
     * currently fine-active mega. Inactive dirty chunks stay cached and
     * dirty until the camera brings that mega back.
     */
    private fun refillActiveOpaqueQueue() {
        if (fineCols <= 0 || megaCols <= 0) return
        for (i in opaqueDirtyFine.indices) {
            if (!opaqueDirtyFine[i]) continue
            val fx = i % fineCols
            val fz = i / fineCols
            val mi = (fz / MEGA_FINE_FACTOR) * megaCols + (fx / MEGA_FINE_FACTOR)
            if (mi < fineActiveMega.size && fineActiveMega[mi]) {
                opaqueQueue.offer(i)
            }
        }
    }

    /** Growable scratch buffer that concatenates fine chunk meshes into one batch. */
    private class MeshCombiner {
        private var verts = FloatArray(16 * 1024)
        private var idx = IntArray(6 * 1024)
        private var vertCount = 0
        private var idxCount = 0

        fun reset() {
            vertCount = 0
            idxCount = 0
        }

        fun isEmpty(): Boolean = vertCount == 0 || idxCount == 0

        fun append(mesh: VoxelMeshBuilder.MeshData) {
            val addVerts = mesh.vertexCount * VoxelMeshBuilder.FLOATS_PER_VERTEX
            var addIdx = mesh.indexCount
            if (addVerts == 0 || addIdx == 0) return
            if (vertCount + addVerts > verts.size) {
                verts = verts.copyOf(maxOf(vertCount + addVerts, verts.size * 2))
            }
            if (idxCount + addIdx > idx.size) {
                idx = idx.copyOf(maxOf(idxCount + addIdx, idx.size * 2))
            }
            System.arraycopy(mesh.vertices, 0, verts, vertCount, addVerts)
            val baseVertex = vertCount / VoxelMeshBuilder.FLOATS_PER_VERTEX
            for (i in 0 until addIdx) {
                idx[idxCount + i] = mesh.indices[i] + baseVertex
            }
            vertCount += addVerts
            idxCount += addIdx
        }

        fun toMesh(): VoxelMeshBuilder.MeshData = VoxelMeshBuilder.MeshData(
            verts, idx, vertCount / VoxelMeshBuilder.FLOATS_PER_VERTEX, idxCount
        )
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
        val fallback = cameraUvFallback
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
            val sample = cameraUvSample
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
        drawCallsThisFrame++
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
                val color = lightColorScratch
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
        if (createMode || terrainMode) return
        interactAtScreenPoint(sx, sy)
    }

    private fun consumeTap() {
        val sx = pendingTapX
        val sy = pendingTapY
        if (sx.isNaN() || sy.isNaN()) return
        pendingTapX = Float.NaN
        pendingTapY = Float.NaN
        if (createMode || terrainMode) return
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
                } else if (elem == CreateElement.RAINCLOUD) {
                    // Same tap-to-place gesture as animals: a weather cell +
                    // wide cloud deck lands on the tapped ground.
                    sim.summonStorm(hit[0], hit[2])
                } else {
                    sim.placeCreateObject(elem, hit[0], hit[2], hit[1], createAnimalKind)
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

    /**
     * Convert terrain-edit taps / drags into sculpt strokes. Drag strokes are
     * rate-limited by time and pointer travel so sweeping the brush applies
     * evenly without hammering the terrain every frame.
     */
    private fun processTerrainInput(dt: Float) {
        if (!terrainMode) {
            terrainStrokeAccum = 0f
            terrainHasStroke = false
            return
        }
        if (!freeMode && !ar.isPlaced) {
            terrainTapX = Float.NaN
            terrainTapY = Float.NaN
            return
        }
        val tool = terrainTool
        val brush = brushLevel
        val tx = terrainTapX
        val ty = terrainTapY
        if (!tx.isNaN() && !ty.isNaN()) {
            terrainTapX = Float.NaN
            terrainTapY = Float.NaN
            val hit = screenToTerrain(tx, ty)
            if (hit != null) {
                sim.applyTerrainTool(tool, hit[0], hit[2], brush)
                synth.playTone(
                    when (tool) {
                        TerrainTool.SMOOTH -> 392f
                        TerrainTool.RAISE -> 440f
                        TerrainTool.LOWER -> 294f
                        TerrainTool.REMOVE -> 247f
                    },
                    durationMs = 110,
                    gain = 0.05f,
                    partials = 2
                )
            }
        }
        if (terrainDragActive) {
            terrainStrokeAccum += dt
            val dx = terrainDragX - terrainLastX
            val dy = terrainDragY - terrainLastY
            val moved = if (terrainHasStroke) sqrt(dx * dx + dy * dy) else Float.MAX_VALUE
            if (!terrainHasStroke || terrainStrokeAccum >= 0.10f || moved >= 14f) {
                val hit = screenToTerrain(terrainDragX, terrainDragY)
                if (hit != null) {
                    sim.applyTerrainTool(tool, hit[0], hit[2], brush)
                    terrainHasStroke = true
                    terrainLastX = terrainDragX
                    terrainLastY = terrainDragY
                    terrainStrokeAccum = 0f
                }
            }
        } else {
            terrainStrokeAccum = 0f
            terrainHasStroke = false
        }
    }

    /**
     * One-shot god-hand weather: drop a raincloud at the screen centre (the
     * ground the camera is looking at), falling back to the orbit target and
     * finally the map centre when the ray only sees open sky.
     */
    private fun processSummonStorm() {
        if (!summonStormPending) return
        summonStormPending = false
        val hit = screenToTerrain(viewportW * 0.5f, viewportH * 0.5f)
        val wx: Float
        val wz: Float
        if (hit != null) {
            wx = hit[0]
            wz = hit[2]
        } else {
            val fc = freeCam
            if (fc != null) {
                wx = fc.targetX
                wz = fc.targetZ
            } else {
                wx = sim.world.sizeX * 0.5f
                wz = sim.world.sizeZ * 0.5f
            }
        }
        sim.summonStorm(wx, wz)
    }

    /** Unproject a screen pixel into island-local voxel space (origin + dir). */
    private fun unprojectRay(
        sx: Float,
        sy: Float,
        origin: FloatArray,
        dir: FloatArray
    ): Boolean {
        val invVp = rayInvVpScratch
        val vp = rayVpScratch
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
        if (!Matrix.invertM(invVp, 0, vp, 0)) return false

        val nx = 2f * sx / viewportW - 1f
        val ny = 1f - 2f * sy / viewportH
        val near = rayNearScratch
        near[0] = nx; near[1] = ny; near[2] = -1f; near[3] = 1f
        val far = rayFarScratch
        far[0] = nx; far[1] = ny; far[2] = 1f; far[3] = 1f
        val pN = rayPNScratch
        val pF = rayPFScratch
        Matrix.multiplyMV(pN, 0, invVp, 0, near, 0)
        Matrix.multiplyMV(pF, 0, invVp, 0, far, 0)
        if (abs(pN[3]) < 1e-6f || abs(pF[3]) < 1e-6f) return false
        for (i in 0..3) {
            pN[i] /= pN[3]
            pF[i] /= pF[3]
        }

        val invModel = rayInvModelScratch
        if (!Matrix.invertM(invModel, 0, model, 0)) return false
        val lN = rayLNScratch
        val lF = rayLFScratch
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
        slabOrigins[0] = ox; slabOrigins[1] = oy; slabOrigins[2] = oz
        slabDirs[0] = dx; slabDirs[1] = dy; slabDirs[2] = dz
        slabMaxs[0] = world.sizeX.toFloat()
        slabMaxs[1] = world.sizeY.toFloat()
        slabMaxs[2] = world.sizeZ.toFloat()
        for (axis in 0..2) {
            val o = slabOrigins[axis]
            val d = slabDirs[axis]
            if (abs(d) < 1e-6f) {
                if (o < 0f || o > slabMaxs[axis]) return null
            } else {
                var t1 = (0f - o) / d
                var t2 = (slabMaxs[axis] - o) / d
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
                    hitScratch[0] = px
                    hitScratch[1] = (surf + 1).toFloat()
                    hitScratch[2] = pz
                    return hitScratch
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
                    hitScratch[0] = px
                    hitScratch[1] = gy
                    hitScratch[2] = pz
                    return hitScratch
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
        if (!unprojectRay(sx, sy, createOrigin, createDir)) return false
        val world = sim.world
        val ox = createOrigin[0]
        val oy = createOrigin[1]
        val oz = createOrigin[2]
        val dx = createDir[0]
        val dy = createDir[1]
        val dz = createDir[2]

        // Slab test against the world AABB so we skip empty space
        var tMin = 0f
        var tMax = 1e9f
        slabOrigins[0] = ox; slabOrigins[1] = oy; slabOrigins[2] = oz
        slabDirs[0] = dx; slabDirs[1] = dy; slabDirs[2] = dz
        slabMaxs[0] = world.sizeX.toFloat()
        slabMaxs[1] = world.sizeY.toFloat()
        slabMaxs[2] = world.sizeZ.toFloat()
        for (axis in 0..2) {
            val o = slabOrigins[axis]
            val d = slabDirs[axis]
            if (abs(d) < 1e-6f) {
                if (o < 0f || o > slabMaxs[axis]) return false
            } else {
                var t1 = (0f - o) / d
                var t2 = (slabMaxs[axis] - o) / d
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

        // March until the ray dips under the column surface (bounded)
        var t = tMin
        var steps = 0
        while (t <= tMax && steps < 8000) {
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
            steps++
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
        deleteScaleTarget()
        deleteRoomBlurTarget()
        releaseGpuTimers()
        pendingFullRebuild = true
        entityMesh?.delete()
        cloudMesh?.delete()
        reticleMesh?.delete()
        tableBodyMesh?.delete()
        tableLegsMesh?.delete()
        roomShellMesh?.delete()
        roomDressMesh?.delete()
        atmoMesh?.delete()
        beamMesh?.delete()
        sceneProgram?.delete()
        cameraProgram?.delete()
        skyProgram?.delete()
        roomProgram?.delete()
        shadowProgram?.delete()
        waterProgram?.delete()
        atmoProgram?.delete()
        beamProgram?.delete()
        roomBlurProgram?.delete()
        roomCompositeProgram?.delete()
        entityMesh = null
        cloudMesh = null
        reticleMesh = null
        tableBodyMesh = null
        tableLegsMesh = null
        roomShellMesh = null
        roomDressMesh = null
        atmoMesh = null
        atmoWorld = null
        beamMesh = null
        sceneProgram = null
        cameraProgram = null
        skyProgram = null
        roomProgram = null
        shadowProgram = null
        waterProgram = null
        atmoProgram = null
        beamProgram = null
        roomBlurProgram = null
        roomCompositeProgram = null
        if (shadowFbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
            shadowFbo = 0
        }
        if (woodTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(woodTexId), 0)
            woodTexId = 0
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
