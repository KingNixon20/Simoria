package com.simoria.simulation

import com.simoria.math.Vec3
import com.simoria.nativebridge.NativeSim
import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.SimTypes.AnimalSnapshot
import com.simoria.simulation.SimTypes.AnimalState
import com.simoria.simulation.SimTypes.DayTint
import com.simoria.simulation.SimTypes.ParticleSnapshot
import com.simoria.simulation.SimTypes.SimSnapshot
import com.simoria.simulation.SimTypes.VillagerSnapshot
import com.simoria.simulation.SimTypes.VillagerState
import com.simoria.world.BlockType
import com.simoria.world.TerrainWorld
import com.simoria.world.VoxelTerrainGenerator
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Thin Kotlin bridge to the native C++ simulation backend.
 *
 * The native engine owns authoritative terrain chunks, water cells, entities,
 * AI and spatial hashing on a dedicated fixed-timestep worker thread. This
 * class only:
 *  - forwards create/terrain/interaction commands to the native command queue,
 *  - keeps a Kotlin [TerrainWorld] render mirror in sync from the native
 *    dirty-chunk ring (so the existing mesh builder is unchanged),
 *  - parses the double-buffered entity/day/telemetry frame packet for
 *    [snapshot] and the Compose HUD.
 */
class EcosystemSimulation(
    seed: Long = System.nanoTime(),
    startWorker: Boolean = false,
    sizeX: Int = DEFAULT_ISLAND_X,
    sizeZ: Int = DEFAULT_ISLAND_Z
) {
    companion object {
        const val DEFAULT_TICK_HZ = 8
        const val DEFAULT_ISLAND_X = VoxelTerrainGenerator.DEFAULT_SIZE_X
        const val DEFAULT_ISLAND_Z = VoxelTerrainGenerator.DEFAULT_SIZE_Z
        const val DEFAULT_HEIGHT = VoxelTerrainGenerator.DEFAULT_HEIGHT
        /** Open "WORLD" mode: 2× each axis (4× area) of the tabletop island. */
        const val OPEN_WORLD_X = 5952
        const val OPEN_WORLD_Z = 3072
        const val DAY_LENGTH_SECONDS = 1440f
        const val OBJECT_RANGE_SCALE =
            VoxelTerrainGenerator.RESOLUTION.toFloat() * VoxelTerrainGenerator.OBJECT_SCALE
        private const val MAX_DIRTY_BATCHES_PER_FRAME = 2
        private const val RESYNC_CHUNK_BATCH = 512
        private const val RESYNC_CHUNKS_PER_FRAME = 512
        private const val RESYNC_COL_BATCH = 65536
        private const val RESYNC_COL_BATCHES_PER_FRAME = 8
    }

    data class TerrainMutated(
        val x: Int,
        val y: Int,
        val z: Int,
        val block: BlockType,
        val waterOnly: Boolean = false
    )

    private val async = startWorker

    var seed: Long = seed
        private set

    private var gen: VoxelTerrainGenerator.GenerationResult = VoxelTerrainGenerator(seed).generate(
        sizeX, DEFAULT_HEIGHT, sizeZ
    )
    val world: TerrainWorld get() = gen.world

    private val handle: Long = NativeSim.nativeCreate(
        seed, world.sizeX, world.sizeY, world.sizeZ, startWorker
    )
    private var destroyed = false

    private val frameBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(NativeSim.FRAME_BYTES).order(ByteOrder.nativeOrder())
    private val dirtyBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(NativeSim.DIRTY_BUFFER_BYTES).order(ByteOrder.nativeOrder())
    private val chunkScratch = ByteArray(8192)

    private val terrainListeners = ArrayList<(TerrainMutated) -> Unit>()
    private val waterListeners = ArrayList<(Int, Int) -> Unit>()
    private val resyncListeners = ArrayList<() -> Unit>()

    // --- Config mirrored to native atomics ---------------------------------
    @Volatile private var pausedState = false
    var isPaused: Boolean
        get() = pausedState
        set(value) {
            if (pausedState != value) {
                pausedState = value
                if (!destroyed) NativeSim.nativeSetPaused(handle, value)
            }
        }

    @Volatile private var simSpeedValue = 1f
    var simSpeed: Float
        get() = simSpeedValue
        set(value) {
            simSpeedValue = value
            if (!destroyed) NativeSim.nativeSetSimSpeed(handle, value)
        }

    @Volatile private var tickHzValue = DEFAULT_TICK_HZ.toFloat()
    var tickHz: Float
        get() = tickHzValue
        set(value) {
            tickHzValue = value
            if (!destroyed) NativeSim.nativeSetTickHz(handle, value)
        }

    @Volatile private var waterQualityValue = WaterQuality.MEDIUM
    var waterQuality: WaterQuality
        get() = waterQualityValue
        set(value) {
            waterQualityValue = value
            if (!destroyed) NativeSim.nativeSetWaterQuality(handle, value.ordinal)
        }

    // --- Scalars published from the frame packet ---------------------------
    @Volatile private var tickValue = 0L
    @Volatile private var hudTimeOfDayValue = 0.28f
    @Volatile private var hudVillagersValue = 0
    @Volatile private var hudAnimalsValue = 0
    @Volatile private var hudTreesValue = 0
    @Volatile private var hudStoredWoodValue = 0
    @Volatile private var hudStoredFoodValue = 0
    @Volatile private var hudBarnsValue = 0
    @Volatile private var hudBirthsValue = 0
    @Volatile private var hudMateChecksValue = 0
    @Volatile private var hudStockpilesValue = 0
    @Volatile private var hudXpValue = 0
    @Volatile private var hudLevelValue = 1
    @Volatile private var hudAgeValue = 1
    @Volatile private var waterCellCountValue = 0
    @Volatile private var activeWaterCountValue = 0
    @Volatile private var waterFlowStepCountValue = 0
    @Volatile private var waterGraceValue = 0f
    @Volatile private var activeEntityCountValue = 0
    @Volatile private var dirtyChunksMeshedValue = 0
    @Volatile private var dirtyChunksPendingValue = 0
    @Volatile private var profTickCountValue = 0
    @Volatile private var profTickAvgMsValue = 0f
    @Volatile private var profTickMaxMsValue = 0f
    @Volatile private var profAiAvgMsValue = 0f
    @Volatile private var profWaterAvgMsValue = 0f
    @Volatile private var jniUploadMsValue = 0f
    @Volatile private var lastJniPollMsValue = 0f
    // Ecology telemetry (chickens/eggs/cows/grass/predator counters).
    @Volatile private var hudChickensValue = 0
    @Volatile private var hudChicksValue = 0
    @Volatile private var hudEggsValue = 0
    @Volatile private var hudCowsValue = 0
    @Volatile private var hudCalvesValue = 0
    @Volatile private var hudGrassToDirtValue = 0
    @Volatile private var hudPredatorFleesValue = 0
    @Volatile private var hudEggsLaidValue = 0
    @Volatile private var hudEggsHatchedValue = 0
    @Volatile private var hudEggsSpoiledValue = 0
    @Volatile private var hudEggsCollectedValue = 0
    @Volatile private var hudEggsStolenValue = 0
    @Volatile private var hudCowMateAttemptsValue = 0
    @Volatile private var hudCowMateSuccessValue = 0
    @Volatile private var hudCowBirthsValue = 0
    @Volatile private var hudGrassRegrownValue = 0
    @Volatile private var hudCulledValue = 0
    @Volatile private var hudWaterDriedValue = 0
    @Volatile private var hudRainActiveValue = 0
    @Volatile private var hudStormValue = 0
    @Volatile private var hudCommunityValue = 0
    @Volatile private var hudCommunityDoneValue = 0
    @Volatile var lastMirrorApplyMs: Float = 0f; private set

    // Rolling profiling bridge for SceneRenderer's existing log line.
    @Volatile var profTickCount: Int = 0; private set
    @Volatile var profTickNsSum: Long = 0L; private set
    @Volatile var profTickNsMax: Long = 0L; private set
    @Volatile var profAiNsSum: Long = 0L; private set
    @Volatile var profWaterNsSum: Long = 0L; private set

    val activeEntityCount: Int get() = activeEntityCountValue
    val dirtyChunksMeshed: Int get() = dirtyChunksMeshedValue
    val dirtyChunksPending: Int get() = dirtyChunksPendingValue
    val profTickAvgMs: Float get() = profTickAvgMsValue
    val profTickMaxMs: Float get() = profTickMaxMsValue
    val profAiAvgMs: Float get() = profAiAvgMsValue
    val profWaterAvgMs: Float get() = profWaterAvgMsValue
    val jniUploadMs: Float get() = jniUploadMsValue
    val lastJniPollMs: Float get() = lastJniPollMsValue

    // Pooled snapshot output.
    private val cachedDayTint = DayTint()
    private val snapVillagers = SimTypes.PooledList { VillagerSnapshot() }
    private val snapAnimals = SimTypes.PooledList { AnimalSnapshot() }
    private val snapFalling = SimTypes.PooledList { SimTypes.FallingTreeSnapshot() }
    private val snapParticles = SimTypes.PooledList { ParticleSnapshot() }
    private val renderSnapshot = SimSnapshot(dayTint = cachedDayTint)
    private var campfireList: List<Vec3> = emptyList()
    private val cloudCache = Array(32) { Cloud(0f, 0f, 0f, 0f, 0f, 0f) }
    private val birdCache = Array(48) { Bird(0f, 0f, 0f, 0f, 0f, 0, 0) }
    private var lastTerrainRevision = 0

    // Incremental, in-place terrain mirror resync (no second world allocation).
    private var resyncActive = false
    private var resyncTotalChunks = 0
    private var resyncChunkOrdinal = 0
    private var resyncColStart = 0
    private var resyncPresent: BooleanArray? = null
    private var resyncChunkBuf: ByteBuffer? = null
    private var resyncHBuf: ByteBuffer? = null
    private var resyncTBuf: ByteBuffer? = null
    private var resyncHArr: ShortArray? = null
    private var resyncTArr: ShortArray? = null

    // Observable loading state for the in-game loading screen.
    @Volatile private var terrainLoadInFlight = false
    @Volatile private var terrainLoadProgressValue = 0f
    @Volatile private var deathSerialValue = 0
    @Volatile private var deathCauseValue = 0

    init {
        wireWorld(world)
        NativeSim.nativeSetWaterQuality(handle, waterQualityValue.ordinal)
        NativeSim.nativeSetTickHz(handle, tickHzValue)
        NativeSim.nativeSetSimSpeed(handle, simSpeedValue)
        pollFrame()
    }

    private fun wireWorld(w: TerrainWorld) {
        w.onLocalEdit = { x, y, z, id ->
            if (!destroyed) NativeSim.nativeSetBlock(handle, x, y, z, id)
        }
    }

    // ------------------------------------------------------------------
    // Setup / lifecycle
    // ------------------------------------------------------------------

    fun regenerate(newSeed: Long = System.nanoTime()) {
        regenerate(newSeed, DEFAULT_ISLAND_X, DEFAULT_ISLAND_Z)
    }

    /**
     * Rebuild terrain at an explicit footprint. Used by open "WORLD" mode
     * to grow the island well past the tabletop size.
     */
    fun regenerate(newSeed: Long, sizeX: Int, sizeZ: Int) {
        cancelTerrainResync()
        seed = newSeed
        gen = VoxelTerrainGenerator(newSeed)
            .generate(sizeX, DEFAULT_HEIGHT, sizeZ)
        wireWorld(gen.world)
        if (!destroyed) {
            NativeSim.nativeReset(
                handle, newSeed, world.sizeX, world.sizeY, world.sizeZ, 0
            )
            lastTerrainRevision = NativeSim.nativeTerrainRevision(handle)
        }
        campfireList = emptyList()
        tickValue = 0L
        pollDirtyAndDispatch()
        pollFrame()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        NativeSim.nativeDestroy(handle)
    }

    fun addTerrainListener(l: (TerrainMutated) -> Unit) {
        terrainListeners += l
    }

    fun addWaterListener(l: (Int, Int) -> Unit) {
        waterListeners += l
    }

    fun addTerrainResyncListener(l: () -> Unit) {
        resyncListeners += l
    }

    fun clearTerrainListeners() {
        terrainListeners.clear()
        waterListeners.clear()
        resyncListeners.clear()
    }

    /** True while an auto-generated terrain load (gen + mirror resync) runs. */
    val isTerrainLoading: Boolean get() = terrainLoadInFlight

    /** 0..1 progress of the terrain load, driven by native gen + mirror resync. */
    val terrainLoadProgress: Float get() = terrainLoadProgressValue

    /** Incrementing serial of the latest human death event (0 = none yet). */
    val lastDeathSerial: Int get() = deathSerialValue

    /** 1 = starved, 2 = dehydration, 3 = predator, 0 = other. */
    val lastDeathCause: Int get() = deathCauseValue

    // ------------------------------------------------------------------
    // Render-thread frame handoff
    // ------------------------------------------------------------------

    /**
     * Advance/poll the simulation. In sync mode (unit tests) this steps the
     * native engine by [dtSeconds]; in production the native worker thread
     * ticks independently and this simply pulls the latest snapshot and
     * dirty chunks.
     */
    fun update(dtSeconds: Float) {
        if (destroyed) return
        val t0 = System.nanoTime()
        if (!async) {
            NativeSim.nativeAdvance(handle, dtSeconds)
        }
        val tMirror = System.nanoTime()
        pollDirtyAndDispatch(MAX_DIRTY_BATCHES_PER_FRAME)
        val tPoll = System.nanoTime()
        pollFrame()
        val tEnd = System.nanoTime()
        lastMirrorApplyMs = (tPoll - tMirror) / 1_000_000f
        lastJniPollMsValue = (tEnd - t0) / 1_000_000f
    }

    fun setActivityActive(active: Boolean) {
        if (!destroyed) NativeSim.nativeSetActivityActive(handle, active)
    }

    private fun drainSyncAndPoll() {
        if (async || destroyed) return
        NativeSim.nativeDrain(handle)
        pollDirtyAndDispatch()
        pollFrame()
        // Sync mode has no frame loop: finish any terrain mirror resync now.
        while (resyncActive) stepTerrainResync()
    }

    private fun pollDirtyAndDispatch(maxBatches: Int = MAX_DIRTY_BATCHES_PER_FRAME) {
        var guard = 0
        while (guard < maxBatches) {
            val count = NativeSim.nativePollDirty(
                handle, dirtyBuffer, NativeSim.DIRTY_MAX_ENTRIES
            )
            if (count <= 0) break
            val chunksX = (world.sizeX + 31) ushr 5
            val chunksZ = (world.sizeZ + 31) ushr 5
            for (i in 0 until count) {
                val base = 4 + i * NativeSim.DIRTY_ENTRY_BYTES
                val chunkIndex = dirtyBuffer.getInt(base)
                val flags = dirtyBuffer.getInt(base + 4)
                dirtyBuffer.position(base + 8)
                dirtyBuffer.get(chunkScratch, 0, 8192)
                val terrainChanged = (flags and 1) != 0
                val waterChanged = (flags and 2) != 0
                world.applyRawChunk(chunkIndex, chunkScratch, terrainChanged)
                if (terrainListeners.isEmpty() && waterListeners.isEmpty()) continue
                val cx = chunkIndex % chunksX
                val rem = chunkIndex / chunksX
                val cz = rem % chunksZ
                val minX = cx shl 5
                val minZ = cz shl 5
                val maxX = minOf(world.sizeX - 1, minX + 31)
                val maxZ = minOf(world.sizeZ - 1, minZ + 31)
                if (terrainChanged) {
                    notifyTerrain(minX, minZ, waterOnly = false)
                    notifyTerrain(maxX, maxZ, waterOnly = false)
                    notifyTerrain(minX, maxZ, waterOnly = false)
                    notifyTerrain(maxX, minZ, waterOnly = false)
                } else if (waterChanged) {
                    notifyTerrain(minX, minZ, waterOnly = true)
                    notifyTerrain(maxX, maxZ, waterOnly = true)
                    notifyTerrain(minX, maxZ, waterOnly = true)
                    notifyTerrain(maxX, minZ, waterOnly = true)
                }
            }
            guard++
        }
    }

    private fun notifyTerrain(x: Int, z: Int, waterOnly: Boolean) {
        if (waterOnly) {
            for (i in waterListeners.indices) waterListeners[i](x, z)
        } else {
            val m = TerrainMutated(x, 0, z, BlockType.STONE, false)
            for (i in terrainListeners.indices) terrainListeners[i](m)
        }
    }

    private fun pollFrame() {
        if (destroyed) return
        val ok = NativeSim.nativePollFrame(handle, frameBuffer)
        if (ok == 0) return
        tickValue = frameBuffer.getLong(NativeSim.H_TICK)
        hudTimeOfDayValue = frameBuffer.getFloat(NativeSim.H_TIME_OF_DAY)
        hudVillagersValue = frameBuffer.getInt(NativeSim.H_VILLAGERS)
        hudAnimalsValue = frameBuffer.getInt(NativeSim.H_ANIMALS)
        hudTreesValue = frameBuffer.getInt(NativeSim.H_TREES)
        hudStoredWoodValue = frameBuffer.getInt(NativeSim.H_STORED_WOOD)
        hudStoredFoodValue = frameBuffer.getInt(NativeSim.H_STORED_FOOD)
        hudBarnsValue = frameBuffer.getInt(NativeSim.H_BARN_COUNT)
        hudBirthsValue = frameBuffer.getInt(NativeSim.H_BIRTHS)
        hudMateChecksValue = frameBuffer.getInt(NativeSim.H_MATE_CHECKS)
        hudStockpilesValue = frameBuffer.getInt(NativeSim.H_STOCKPILES)
        hudXpValue = frameBuffer.getInt(NativeSim.H_XP)
        hudLevelValue = frameBuffer.getInt(NativeSim.H_LEVEL)
        hudAgeValue = telemetryInt(NativeSim.H_AGE)
        waterCellCountValue = frameBuffer.getInt(NativeSim.H_WATER_CELLS)
        activeWaterCountValue = frameBuffer.getInt(NativeSim.H_ACTIVE_WATER)
        waterFlowStepCountValue = frameBuffer.getInt(NativeSim.H_FLOW_STEPS)
        waterGraceValue = frameBuffer.getFloat(NativeSim.H_WATER_GRACE)
        hudChickensValue = telemetryInt(NativeSim.H_CHICKENS)
        hudChicksValue = telemetryInt(NativeSim.H_CHICKS)
        hudEggsValue = telemetryInt(NativeSim.H_EGGS)
        hudCowsValue = telemetryInt(NativeSim.H_COWS)
        hudCalvesValue = telemetryInt(NativeSim.H_CALVES)
        hudGrassToDirtValue = telemetryInt(NativeSim.H_GRASS_TO_DIRT)
        hudPredatorFleesValue = telemetryInt(NativeSim.H_PREDATOR_FLEES)
        hudEggsLaidValue = telemetryInt(NativeSim.H_EGGS_LAID)
        hudEggsHatchedValue = telemetryInt(NativeSim.H_EGGS_HATCHED)
        hudEggsSpoiledValue = telemetryInt(NativeSim.H_EGGS_SPOILED)
        hudEggsCollectedValue = telemetryInt(NativeSim.H_EGGS_COLLECTED)
        hudEggsStolenValue = telemetryInt(NativeSim.H_EGGS_STOLEN)
        hudCowMateAttemptsValue = telemetryInt(NativeSim.H_COW_MATE_ATTEMPTS)
        hudCowMateSuccessValue = telemetryInt(NativeSim.H_COW_MATE_SUCCESS)
        hudCowBirthsValue = telemetryInt(NativeSim.H_COW_BIRTHS)
        hudGrassRegrownValue = telemetryInt(NativeSim.H_GRASS_REGROWN)
        hudCulledValue = telemetryInt(NativeSim.H_CULLED)
        hudWaterDriedValue = telemetryInt(NativeSim.H_WATER_DRIED)
        hudRainActiveValue = telemetryInt(NativeSim.H_RAIN_ACTIVE)
        hudStormValue = telemetryInt(NativeSim.H_STORM)
        hudCommunityValue = telemetryInt(NativeSim.H_COMMUNITY)
        hudCommunityDoneValue = telemetryInt(NativeSim.H_COMMUNITY_DONE)
        activeEntityCountValue = frameBuffer.getInt(NativeSim.H_ACTIVE_ENTITIES)
        dirtyChunksMeshedValue = frameBuffer.getInt(NativeSim.H_DIRTY_MESHED)
        dirtyChunksPendingValue = frameBuffer.getInt(NativeSim.H_DIRTY_PENDING)
        jniUploadMsValue = frameBuffer.getFloat(NativeSim.H_UPLOAD_MS)
        val terrainRev = frameBuffer.getInt(NativeSim.H_TERRAIN_REVISION)
        if (lastTerrainRevision == 0) {
            lastTerrainRevision = terrainRev
        } else if (terrainRev != lastTerrainRevision) {
            lastTerrainRevision = terrainRev
            beginTerrainResync()
        }
        stepTerrainResync()
        updateTerrainLoadProgress()

        val tickCount = frameBuffer.getInt(NativeSim.H_PROF_TICKS)
        val tickAvg = frameBuffer.getFloat(NativeSim.H_PROF_TICK_AVG_MS)
        val tickMax = frameBuffer.getFloat(NativeSim.H_PROF_TICK_MAX_MS)
        val aiAvg = frameBuffer.getFloat(NativeSim.H_PROF_AI_AVG_MS)
        val waterAvg = frameBuffer.getFloat(NativeSim.H_PROF_WATER_AVG_MS)
        profTickCountValue = tickCount
        profTickAvgMsValue = tickAvg
        profTickMaxMsValue = tickMax
        profAiAvgMsValue = aiAvg
        profWaterAvgMsValue = waterAvg
        profTickCount = tickCount
        profTickNsMax = (tickMax * 1_000_000f).toLong()
        val n = tickCount.coerceAtLeast(1)
        profTickNsSum = (tickAvg * n * 1_000_000f).toLong()
        profAiNsSum = (aiAvg * n * 1_000_000f).toLong()
        profWaterNsSum = (waterAvg * n * 1_000_000f).toLong()
    }

    private fun telemetryInt(slot: Int): Int =
        frameBuffer.getInt(NativeSim.TELEMETRY_OFFSET + slot * 4)

    private fun cancelTerrainResync() {
        resyncActive = false
        resyncPresent = null
        resyncTotalChunks = 0
        resyncChunkOrdinal = 0
        resyncColStart = 0
        terrainLoadInFlight = false
        terrainLoadProgressValue = 0f
    }

    private fun updateTerrainLoadProgress() {
        if (!terrainLoadInFlight) return
        if (resyncActive) {
            val chunkFrac = if (resyncTotalChunks > 0) {
                resyncChunkOrdinal.toFloat() / resyncTotalChunks
            } else {
                1f
            }
            val cols = world.sizeX * world.sizeZ
            val colFrac = if (cols > 0) resyncColStart.toFloat() / cols else 1f
            terrainLoadProgressValue =
                0.62f + 0.30f * (chunkFrac * 0.6f + colFrac * 0.4f)
        } else {
            val np = NativeSim.nativeTerrainProgress(handle)
            if (np >= 0f) {
                terrainLoadProgressValue = 0.04f + 0.56f * np.coerceIn(0f, 1f)
            } else if (terrainLoadProgressValue < 0.03f) {
                terrainLoadProgressValue = 0.03f
            }
        }
    }

    private fun beginTerrainResync() {
        if (destroyed) return
        val w = world
        resyncPresent = BooleanArray(w.chunkSlotCount)
        resyncTotalChunks = NativeSim.nativeTerrainChunkCount(handle)
        resyncChunkOrdinal = 0
        resyncColStart = 0
        if (resyncChunkBuf == null) {
            resyncChunkBuf = ByteBuffer
                .allocateDirect(RESYNC_CHUNK_BATCH * (8 + 8192))
                .order(ByteOrder.nativeOrder())
            resyncHBuf = ByteBuffer
                .allocateDirect(RESYNC_COL_BATCH * 2)
                .order(ByteOrder.nativeOrder())
            resyncTBuf = ByteBuffer
                .allocateDirect(RESYNC_COL_BATCH * 2)
                .order(ByteOrder.nativeOrder())
            resyncHArr = ShortArray(RESYNC_COL_BATCH)
            resyncTArr = ShortArray(RESYNC_COL_BATCH)
        }
        resyncActive = true
    }

    /**
     * Pull the regenerated terrain mirror across frames in bounded slices,
     * reusing existing chunk buffers in place. Keeps the render thread
     * responsive and avoids allocating a second full-size world (which could
     * otherwise OOM on large generated landscapes).
     */
    private fun stepTerrainResync() {
        if (!resyncActive || destroyed) return
        val w = world
        val present = resyncPresent ?: run {
            resyncActive = false
            return
        }
        val chunkBuf = resyncChunkBuf ?: return
        val recordBytes = 8 + 8192

        var chunksThisFrame = 0
        while (resyncChunkOrdinal < resyncTotalChunks &&
            chunksThisFrame < RESYNC_CHUNKS_PER_FRAME
        ) {
            val want = minOf(
                RESYNC_CHUNK_BATCH,
                RESYNC_CHUNKS_PER_FRAME - chunksThisFrame,
                resyncTotalChunks - resyncChunkOrdinal
            )
            val n = NativeSim.nativeDownloadTerrainChunks(
                handle, chunkBuf, resyncChunkOrdinal, want
            )
            if (n <= 0) {
                resyncTotalChunks = resyncChunkOrdinal
                break
            }
            for (i in 0 until n) {
                val base = i * recordBytes
                val idx = chunkBuf.getInt(base)
                if (idx in present.indices) present[idx] = true
                chunkBuf.position(base + 8)
                chunkBuf.get(chunkScratch, 0, 8192)
                w.acceptSyncChunk(idx, chunkScratch)
            }
            resyncChunkOrdinal += n
            chunksThisFrame += n
        }

        val cols = w.sizeX * w.sizeZ
        val hBuf = resyncHBuf ?: return
        val tBuf = resyncTBuf ?: return
        val hArr = resyncHArr ?: return
        val tArr = resyncTArr ?: return
        var colBatches = 0
        while (resyncColStart < cols && colBatches < RESYNC_COL_BATCHES_PER_FRAME) {
            val n = minOf(RESYNC_COL_BATCH, cols - resyncColStart)
            NativeSim.nativeDownloadColumnMaps(handle, hBuf, tBuf, resyncColStart, n)
            hBuf.position(0)
            tBuf.position(0)
            hBuf.asShortBuffer().get(hArr, 0, n)
            tBuf.asShortBuffer().get(tArr, 0, n)
            w.applySyncColumnMaps(resyncColStart, hArr, tArr, n)
            resyncColStart += n
            colBatches++
        }

        if (resyncChunkOrdinal >= resyncTotalChunks && resyncColStart >= cols) {
            w.retainSyncChunks(present)
            w.adoptWaterBlockCount(NativeSim.nativeWaterBlockCount(handle))
            w.markTerrainVersionForSync()
            gen = VoxelTerrainGenerator.GenerationResult(
                w, 0, w.walkSurfaceY(w.sizeX / 2, w.sizeZ / 2)
            )
            campfireList = emptyList()
            resyncActive = false
            resyncPresent = null
            if (terrainLoadInFlight) {
                terrainLoadProgressValue = 0.94f
                terrainLoadInFlight = false
            }
            for (i in resyncListeners.indices) resyncListeners[i]()
        }
    }

    fun resetProfileCounters() {
        profTickCount = 0
        profTickNsSum = 0L
        profTickNsMax = 0L
        profAiNsSum = 0L
        profWaterNsSum = 0L
        profTickCountValue = 0
        if (!destroyed) NativeSim.nativeResetProfile(handle)
    }

    fun reportMeshStats(dirtyChunksMeshed: Int, uploadMs: Float) {
        if (!destroyed) NativeSim.nativeReportMeshStats(handle, dirtyChunksMeshed, uploadMs)
    }

    // ------------------------------------------------------------------
    // Create mode / terrain commands
    // ------------------------------------------------------------------

    fun spawnElementParticle(
        element: CreateElement,
        x: Float,
        z: Float,
        groundY: Float,
        spread: Float = 11.5f,
        brush: Int = CreateElement.DEFAULT_BRUSH
    ) {
        if (!element.isParticle || destroyed) return
        NativeSim.nativeSpawnElement(
            handle, element.ordinal, x, z, groundY, spread, brush
        )
        drainSyncAndPoll()
    }

    fun placeCreateObject(
        element: CreateElement,
        x: Float,
        z: Float,
        groundY: Float,
        animalKind: AnimalKind? = null
    ) {
        if (element.isParticle || destroyed) return
        if (element == CreateElement.RAINCLOUD) {
            summonStorm(x, z)
            return
        }
        NativeSim.nativePlaceObject(
            handle, element.ordinal, x, z, groundY, animalKind?.ordinal ?: -1
        )
        drainSyncAndPoll()
    }

    fun applyTerrainTool(tool: TerrainTool, worldX: Float, worldZ: Float, brush: Int) {
        if (destroyed) return
        NativeSim.nativeTerrainTool(handle, tool.ordinal, worldX, worldZ, brush)
        drainSyncAndPoll()
    }

    fun interactAt(worldX: Float, worldZ: Float) {
        if (destroyed) return
        NativeSim.nativeInteract(handle, worldX, worldZ)
        drainSyncAndPoll()
    }

    fun skipToDay() {
        if (destroyed) return
        NativeSim.nativeSkipDay(handle)
        drainSyncAndPoll()
    }

    fun skipToNight() {
        if (destroyed) return
        NativeSim.nativeSkipNight(handle)
        drainSyncAndPoll()
    }

    fun generateTerrain() {
        if (destroyed) return
        terrainLoadInFlight = true
        terrainLoadProgressValue = 0.02f
        NativeSim.nativeGenerateTerrain(handle)
        drainSyncAndPoll()
    }

    // --- God-hand hooks -----------------------------------------------------

    fun godDropFood(worldX: Float, worldZ: Float) {
        if (destroyed) return
        NativeSim.nativeGodFood(handle, worldX, worldZ)
        drainSyncAndPoll()
    }

    fun cullAt(worldX: Float, worldZ: Float, radius: Float = 6f) {
        if (destroyed) return
        NativeSim.nativeCull(handle, worldX, worldZ, radius)
        drainSyncAndPoll()
    }

    fun dryWaterAt(worldX: Float, worldZ: Float, radius: Float = 4f) {
        if (destroyed) return
        NativeSim.nativeDryWater(handle, worldX, worldZ, radius)
        drainSyncAndPoll()
    }

    fun triggerWeather(rain: Boolean, durationSeconds: Float = 120f) {
        if (destroyed) return
        NativeSim.nativeWeather(handle, rain, durationSeconds)
        drainSyncAndPoll()
    }

    /** God-hand: yank a raincloud bank to (worldX, worldZ) and start a storm. */
    fun summonStorm(worldX: Float, worldZ: Float) {
        if (destroyed) return
        NativeSim.nativeSummonStorm(handle, worldX, worldZ)
        drainSyncAndPoll()
    }

    // ------------------------------------------------------------------
    // Snapshot (GL thread)
    // ------------------------------------------------------------------

    fun snapshot(): SimSnapshot {
        val tint = cachedDayTint
        tint.lightDirX = frameBuffer.getFloat(NativeSim.H_LIGHT_DIR_X)
        tint.lightDirY = frameBuffer.getFloat(NativeSim.H_LIGHT_DIR_Y)
        tint.lightDirZ = frameBuffer.getFloat(NativeSim.H_LIGHT_DIR_Z)
        tint.lightColorR = frameBuffer.getFloat(NativeSim.H_LIGHT_COLOR_R)
        tint.lightColorG = frameBuffer.getFloat(NativeSim.H_LIGHT_COLOR_G)
        tint.lightColorB = frameBuffer.getFloat(NativeSim.H_LIGHT_COLOR_B)
        tint.ambient = frameBuffer.getFloat(NativeSim.H_AMBIENT)
        tint.dayPhase = frameBuffer.getFloat(NativeSim.H_DAY_PHASE)
        tint.skyTintR = frameBuffer.getFloat(NativeSim.H_SKY_R)
        tint.skyTintG = frameBuffer.getFloat(NativeSim.H_SKY_G)
        tint.skyTintB = frameBuffer.getFloat(NativeSim.H_SKY_B)

        val nVillagers = frameBuffer.getInt(NativeSim.H_VILLAGERS)
        snapVillagers.clearCount()
        var off = NativeSim.VILLAGERS_OFFSET
        for (i in 0 until nVillagers) {
            val v = snapVillagers.next()
            v.id = frameBuffer.getInt(off)
            v.state = VillagerState.entries.getOrElse(frameBuffer.getInt(off + 4)) {
                VillagerState.ROAM
            }
            v.x = frameBuffer.getFloat(off + 8)
            v.y = frameBuffer.getFloat(off + 12)
            v.z = frameBuffer.getFloat(off + 16)
            v.yaw = frameBuffer.getFloat(off + 20)
            v.hunger = frameBuffer.getFloat(off + 24)
            v.energy = frameBuffer.getFloat(off + 28)
            v.health = frameBuffer.getFloat(off + 32)
            v.moving = frameBuffer.getInt(off + 36) != 0
            v.bobPhase = frameBuffer.getFloat(off + 40)
            v.thirst = frameBuffer.getFloat(off + 44)
            off += NativeSim.VILLAGER_STRIDE_FLOATS * 4
        }
        for (i in 0 until nVillagers) {
            val v = snapVillagers[i]
            val pack = frameBuffer.getInt(NativeSim.EXTRA_CARRY_OFFSET + i * 4)
            v.carryWood = pack and 0xF
            v.carryFood = (pack ushr 4) and 0xF
            v.carryRock = (pack ushr 8) and 0xF
            v.carryOre = (pack ushr 12) and 0xF
        }
        deathSerialValue = frameBuffer.getInt(NativeSim.EXTRA_DEATH_SERIAL_OFFSET)
        deathCauseValue = frameBuffer.getInt(NativeSim.EXTRA_DEATH_CAUSE_OFFSET)

        val nAnimals = frameBuffer.getInt(NativeSim.H_ANIMALS)
        snapAnimals.clearCount()
        off = NativeSim.ANIMALS_OFFSET
        for (i in 0 until nAnimals) {
            val a = snapAnimals.next()
            a.id = frameBuffer.getInt(off)
            a.kind = AnimalKind.entries.getOrElse(frameBuffer.getInt(off + 4)) {
                AnimalKind.DEER
            }
            a.state = AnimalState.entries.getOrElse(frameBuffer.getInt(off + 8)) {
                AnimalState.WANDER
            }
            a.x = frameBuffer.getFloat(off + 12)
            a.y = frameBuffer.getFloat(off + 16)
            a.z = frameBuffer.getFloat(off + 20)
            a.yaw = frameBuffer.getFloat(off + 24)
            a.health = frameBuffer.getFloat(off + 28)
            a.hunger = frameBuffer.getFloat(off + 32)
            a.moving = frameBuffer.getInt(off + 36) != 0
            a.hopPhase = frameBuffer.getFloat(off + 40)
            a.growth = frameBuffer.getFloat(off + 44)
            off += NativeSim.ANIMAL_STRIDE_FLOATS * 4
        }

        val nFalling = frameBuffer.getInt(NativeSim.H_FALLING)
            .coerceIn(0, NativeSim.FALLING_MAX)
        snapFalling.clearCount()
        off = NativeSim.FALLING_OFFSET
        for (i in 0 until nFalling) {
            val ft = snapFalling.next()
            ft.x = frameBuffer.getFloat(off + 0)
            ft.y = frameBuffer.getFloat(off + 4)
            ft.z = frameBuffer.getFloat(off + 8)
            ft.yaw = frameBuffer.getFloat(off + 12)
            ft.progress = frameBuffer.getFloat(off + 16)
            ft.trunkH = frameBuffer.getFloat(off + 20)
            ft.style = frameBuffer.getFloat(off + 24).toInt()
            ft.canopyR = frameBuffer.getFloat(off + 28)
            off += NativeSim.FALLING_STRIDE_FLOATS * 4
        }

        val nParticles = frameBuffer.getInt(NativeSim.H_PARTICLES)
        snapParticles.clearCount()
        off = NativeSim.PARTICLES_OFFSET
        for (i in 0 until nParticles) {
            val p = snapParticles.next()
            p.x = frameBuffer.getFloat(off)
            p.y = frameBuffer.getFloat(off + 4)
            p.z = frameBuffer.getFloat(off + 8)
            p.r = frameBuffer.getFloat(off + 12)
            p.g = frameBuffer.getFloat(off + 16)
            p.b = frameBuffer.getFloat(off + 20)
            p.a = frameBuffer.getFloat(off + 24)
            p.size = frameBuffer.getFloat(off + 28)
            p.flavor = frameBuffer.getFloat(off + 32).toInt()
            off += NativeSim.PARTICLE_STRIDE_FLOATS * 4
        }

        val nCampfires = frameBuffer.getInt(NativeSim.H_CAMPFIRES)
        if (campfireList.size != nCampfires) {
            val list = ArrayList<Vec3>(nCampfires)
            var co = NativeSim.CAMPFIRES_OFFSET
            for (i in 0 until nCampfires) {
                list.add(
                    Vec3(
                        frameBuffer.getFloat(co),
                        frameBuffer.getFloat(co + 4),
                        frameBuffer.getFloat(co + 8)
                    )
                )
                co += NativeSim.CAMPFIRE_STRIDE_FLOATS * 4
            }
            campfireList = list
        }

        val snap = renderSnapshot
        snap.tick = tickValue
        snap.timeOfDay = hudTimeOfDayValue
        snap.dayTint = tint
        snap.villagers = snapVillagers
        snap.animals = snapAnimals
        snap.fallingTrees = snapFalling
        snap.particles = snapParticles
        snap.campfires = campfireList
        snap.treesAlive = hudTreesValue
        snap.foodAvailable = frameBuffer.getFloat(NativeSim.H_FOOD)
        snap.simSpeed = frameBuffer.getFloat(NativeSim.H_SIM_SPEED)
        return snap
    }

    class Cloud(
        var x: Float,
        var z: Float,
        var y: Float,
        var scale: Float,
        var speed: Float,
        var seed: Float,
        /** 0..1 storm shading — banked rainclouds grey out as intensity rises. */
        var dark: Float = 0f
    )

    val cloudCount: Int
        get() = frameBuffer.getInt(NativeSim.H_CLOUDS).coerceIn(0, cloudCache.size)

    fun cloudAt(i: Int): Cloud {
        val c = cloudCache[i.coerceIn(0, cloudCache.size - 1)]
        val off = NativeSim.CLOUDS_OFFSET + i * NativeSim.CLOUD_STRIDE_FLOATS * 4
        c.x = frameBuffer.getFloat(off)
        c.y = frameBuffer.getFloat(off + 4)
        c.z = frameBuffer.getFloat(off + 8)
        c.scale = frameBuffer.getFloat(off + 12)
        c.speed = frameBuffer.getFloat(off + 16)
        c.seed = frameBuffer.getFloat(off + 20)
        c.dark = frameBuffer.getFloat(off + 24)
        return c
    }

    /** One bird in a flock: position, facing, wing flap, AI state, flock id. */
    class Bird(
        var x: Float,
        var y: Float,
        var z: Float,
        var yaw: Float,
        var flap: Float,
        var state: Int,
        var flock: Int
    )

    val birdCount: Int
        get() = frameBuffer.getInt(NativeSim.H_BIRDS).coerceIn(0, birdCache.size)

    fun birdAt(i: Int): Bird {
        val b = birdCache[i.coerceIn(0, birdCache.size - 1)]
        val off = NativeSim.BIRDS_OFFSET + i * NativeSim.BIRD_STRIDE_FLOATS * 4
        b.x = frameBuffer.getFloat(off)
        b.y = frameBuffer.getFloat(off + 4)
        b.z = frameBuffer.getFloat(off + 8)
        b.yaw = frameBuffer.getFloat(off + 12)
        b.flap = frameBuffer.getFloat(off + 16)
        b.state = frameBuffer.getFloat(off + 20).toInt()
        b.flock = frameBuffer.getFloat(off + 24).toInt()
        return b
    }

    // ------------------------------------------------------------------
    // Diagnostics / HUD
    // ------------------------------------------------------------------

    val waterCellCount: Int get() = waterCellCountValue
    val activeWaterCount: Int get() = activeWaterCountValue
    val waterFlowStepCount: Int get() = waterFlowStepCountValue
    val waterGraceRemaining: Float get() = waterGraceValue

    val currentTick: Long get() = tickValue
    val villagerCount: Int get() = hudVillagersValue
    val animalCount: Int get() = hudAnimalsValue

    val hudTimeOfDay: Float get() = hudTimeOfDayValue
    val hudVillagers: Int get() = hudVillagersValue
    val hudAnimals: Int get() = hudAnimalsValue
    val hudTrees: Int get() = hudTreesValue
    val hudStoredWood: Int get() = hudStoredWoodValue
    val hudStoredFood: Int get() = hudStoredFoodValue
    val hudBarns: Int get() = hudBarnsValue
    val hudBirths: Int get() = hudBirthsValue
    val hudMateChecks: Int get() = hudMateChecksValue
    val hudStockpiles: Int get() = hudStockpilesValue
    val hudXp: Int get() = hudXpValue
    val hudLevel: Int get() = hudLevelValue
    /** Settlement age (1..kAgeCount) — advanced by human discoveries. */
    val hudAge: Int get() = hudAgeValue
    val hudChickens: Int get() = hudChickensValue
    val hudChicks: Int get() = hudChicksValue
    val hudEggs: Int get() = hudEggsValue
    val hudCows: Int get() = hudCowsValue
    val hudCalves: Int get() = hudCalvesValue
    val hudGrassToDirt: Int get() = hudGrassToDirtValue
    val hudPredatorFlees: Int get() = hudPredatorFleesValue
    val hudEggsLaid: Int get() = hudEggsLaidValue
    val hudEggsHatched: Int get() = hudEggsHatchedValue
    val hudEggsSpoiled: Int get() = hudEggsSpoiledValue
    val hudEggsCollected: Int get() = hudEggsCollectedValue
    val hudEggsStolen: Int get() = hudEggsStolenValue
    val hudCowMateAttempts: Int get() = hudCowMateAttemptsValue
    val hudCowMateSuccess: Int get() = hudCowMateSuccessValue
    val hudCowBirths: Int get() = hudCowBirthsValue
    val hudGrassRegrown: Int get() = hudGrassRegrownValue
    val hudCulled: Int get() = hudCulledValue
    val hudWaterDried: Int get() = hudWaterDriedValue
    val hudRainActive: Int get() = hudRainActiveValue
    /** Peak weather-cell storm intensity 0..100 (0 = no storm overhead). */
    val hudStorm: Int get() = hudStormValue
    /** Community civic buildings founded (one per settlement age at most). */
    val hudCommunity: Int get() = hudCommunityValue
    /** Community buildings whose five staged models are all stamped. */
    val hudCommunityDone: Int get() = hudCommunityDoneValue

    // ------------------------------------------------------------------
    // Save / load (world RLE via mirror + native ecosystem blob)
    // ------------------------------------------------------------------

    fun writeStateTo(out: DataOutputStream, savedPaused: Boolean = isPaused) {
        // Make sure every staged native dirty chunk is reflected in the mirror.
        if (!destroyed) pollDirtyAndDispatch(64)
        out.writeInt(4) // payload version 4 = native ecosystem blob
        out.writeLong(seed)
        val w = world
        out.writeInt(w.sizeX)
        out.writeInt(w.sizeY)
        out.writeInt(w.sizeZ)
        out.writeInt(w.waterLevel)
        w.writeChunksTo(out)
        out.writeFloat(simSpeedValue)
        out.writeBoolean(savedPaused)
        val blob = if (destroyed) ByteArray(0) else NativeSim.nativeExportState(handle)
        out.writeInt(blob.size)
        out.write(blob)
    }

    fun readStateFrom(inp: DataInputStream) {
        val version = inp.readInt()
        if (version != 4) throw IOException("Unsupported save payload version $version")
        val newSeed = inp.readLong()
        val sx = inp.readInt()
        val sy = inp.readInt()
        val sz = inp.readInt()
        val waterLevel = inp.readInt()
        val w = TerrainWorld(sx, sy, sz)
        w.waterLevel = waterLevel
        w.readChunksFrom(inp)
        val savedSpeed = inp.readFloat()
        val savedPaused = inp.readBoolean()
        val blobLen = inp.readInt()
        val blob = ByteArray(blobLen)
        inp.readFully(blob)

        cancelTerrainResync()
        seed = newSeed
        gen = VoxelTerrainGenerator.GenerationResult(
            w, waterLevel, w.walkSurfaceY(sx / 2, sz / 2)
        )
        wireWorld(w)

        if (!destroyed) {
            NativeSim.nativeReset(handle, newSeed, sx, sy, sz, waterLevel)
            var count = 0
            w.forEachChunk { _, _ -> count++ }
            if (count > 0) {
                val pack = ByteBuffer
                    .allocateDirect(count * (4 + 8192))
                    .order(ByteOrder.nativeOrder())
                w.forEachChunk { idx, bytes ->
                    pack.putInt(idx)
                    pack.put(bytes, 0, 8192)
                }
                pack.position(0)
                NativeSim.nativeUploadChunks(handle, pack, count)
            }
            NativeSim.nativeImportState(handle, blob)
            lastTerrainRevision = NativeSim.nativeTerrainRevision(handle)
            simSpeedValue = savedSpeed
            NativeSim.nativeSetSimSpeed(handle, savedSpeed)
            pausedState = savedPaused
            NativeSim.nativeSetPaused(handle, savedPaused)
        }
        campfireList = emptyList()
        pollDirtyAndDispatch()
        pollFrame()
    }
}
