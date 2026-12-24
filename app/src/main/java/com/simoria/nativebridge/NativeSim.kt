package com.simoria.nativebridge

/**
 * Minimal JNI surface for the native C++ simulation backend.
 *
 * All large data handoffs use pre-allocated direct ByteBuffers (little-endian
 * native order): a fixed 64 KiB frame snapshot double buffer and a dirty-chunk
 * ring packet. One JNI call per frame for the snapshot, one batched call for
 * dirty chunks; simulation runs on a native fixed-timestep worker thread.
 */
object NativeSim {
    init {
        System.loadLibrary("simoria_sim")
    }

    // Frame packet layout (must match app/src/main/cpp/sim_types.h).
    const val FRAME_BYTES = 65536
    const val HEADER_BYTES = 192
    const val VILLAGERS_OFFSET = 192
    const val VILLAGER_STRIDE_FLOATS = 12
    const val ANIMALS_OFFSET = 6336
    const val ANIMAL_STRIDE_FLOATS = 12
    const val PARTICLES_OFFSET = 18624
    // x,y,z,r,g,b,a,size,flavor — flavor 0 ordinary, 1 raindrop, 2 lightning.
    const val PARTICLE_STRIDE_FLOATS = 9
    // Must match sim_types.h: particles trimmed to 1200 (stride grew), then
    // birds, clouds, campfires, telemetry — each section's offset is derived.
    const val BIRDS_OFFSET = 61824
    const val BIRD_STRIDE_FLOATS = 7
    const val CLOUDS_OFFSET = 63168
    const val CLOUD_STRIDE_FLOATS = 7
    // Cloud cap grew 16→32 (896 bytes); campfires follow immediately.
    const val CAMPFIRES_OFFSET = 64064
    const val CAMPFIRE_STRIDE_FLOATS = 3

    const val DIRTY_ENTRY_BYTES = 8 + 8192
    const val DIRTY_MAX_ENTRIES = 8
    const val DIRTY_BUFFER_BYTES = 4 + DIRTY_MAX_ENTRIES * DIRTY_ENTRY_BYTES

    // Header byte offsets.
    const val H_MAGIC = 0
    const val H_VERSION = 4
    const val H_TICK = 8
    const val H_TIME_OF_DAY = 16
    const val H_SIM_SPEED = 20
    const val H_LIGHT_DIR_X = 24
    const val H_LIGHT_DIR_Y = 28
    const val H_LIGHT_DIR_Z = 32
    const val H_LIGHT_COLOR_R = 36
    const val H_LIGHT_COLOR_G = 40
    const val H_LIGHT_COLOR_B = 44
    const val H_AMBIENT = 48
    const val H_DAY_PHASE = 52
    const val H_SKY_R = 56
    const val H_SKY_G = 60
    const val H_SKY_B = 64
    const val H_VILLAGERS = 68
    const val H_ANIMALS = 72
    const val H_PARTICLES = 76
    const val H_CLOUDS = 80
    const val H_CAMPFIRES = 84
    const val H_TREES = 88
    const val H_FOOD = 92
    const val H_XP = 96
    const val H_LEVEL = 100
    const val H_WATER_CELLS = 104
    const val H_ACTIVE_WATER = 108
    const val H_FLOW_STEPS = 112
    const val H_WATER_GRACE = 116
    const val H_PROF_TICKS = 120
    const val H_PROF_TICK_AVG_MS = 124
    const val H_PROF_TICK_MAX_MS = 128
    const val H_PROF_AI_AVG_MS = 132
    const val H_PROF_WATER_AVG_MS = 136
    const val H_DIRTY_MESHED = 140
    const val H_DIRTY_PENDING = 144
    const val H_ACTIVE_ENTITIES = 148
    const val H_UPLOAD_MS = 152
    const val H_TERRAIN_REVISION = 156
    const val H_STORED_WOOD = 160
    const val H_STORED_FOOD = 164
    const val H_BARN_COUNT = 168
    const val H_BIRTHS = 172
    const val H_MATE_CHECKS = 176
    const val H_STOCKPILES = 180
    const val H_FALLING = 184
    const val H_BIRDS = 188
    // Ecology telemetry block appended after campfires (int32 slots).
    const val TELEMETRY_OFFSET = 64384
    const val H_CHICKENS = 0
    const val H_CHICKS = 1
    const val H_EGGS = 2
    const val H_COWS = 3
    const val H_CALVES = 4
    const val H_GRASS_TO_DIRT = 5
    const val H_PREDATOR_FLEES = 6
    const val H_EGGS_LAID = 7
    const val H_EGGS_HATCHED = 8
    const val H_EGGS_SPOILED = 9
    const val H_EGGS_COLLECTED = 10
    const val H_EGGS_STOLEN = 11
    const val H_COW_MATE_ATTEMPTS = 12
    const val H_COW_MATE_SUCCESS = 13
    const val H_COW_BIRTHS = 14
    const val H_GRASS_REGROWN = 15
    const val H_CULLED = 16
    const val H_WATER_DRIED = 17
    const val H_RAIN_ACTIVE = 18
    const val H_CHICKEN_FEMALES = 19
    const val H_COW_FEMALES = 20
    const val H_AGE = 21
    const val H_COMMUNITY = 22
    const val H_COMMUNITY_DONE = 23
    const val H_STORM = 24

    // Extended frame section: packed villager carry nibbles + death event.
    const val EXTRA_OFFSET = 64768
    const val EXTRA_CARRY_OFFSET = 64768
    const val EXTRA_DEATH_SERIAL_OFFSET = 65280
    const val EXTRA_DEATH_CAUSE_OFFSET = 65284
    const val FALLING_OFFSET = 65288
    const val FALLING_STRIDE_FLOATS = 8
    const val FALLING_MAX = 7

    @JvmStatic external fun nativeCreate(
        seed: Long, sizeX: Int, sizeY: Int, sizeZ: Int, startWorker: Boolean
    ): Long

    @JvmStatic external fun nativeDestroy(handle: Long)
    @JvmStatic external fun nativeReset(
        handle: Long, seed: Long, sizeX: Int, sizeY: Int, sizeZ: Int, waterLevel: Int
    )

    @JvmStatic external fun nativeSetActivityActive(handle: Long, active: Boolean)
    @JvmStatic external fun nativeSetPaused(handle: Long, paused: Boolean)
    @JvmStatic external fun nativeSetSimSpeed(handle: Long, speed: Float)
    @JvmStatic external fun nativeSetTickHz(handle: Long, hz: Float)
    @JvmStatic external fun nativeSetWaterQuality(handle: Long, quality: Int)

    @JvmStatic external fun nativeAdvance(handle: Long, dt: Float)
    @JvmStatic external fun nativeDrain(handle: Long)
    @JvmStatic external fun nativeResetProfile(handle: Long)

    @JvmStatic external fun nativePollFrame(handle: Long, directBuffer: java.nio.ByteBuffer): Int
    @JvmStatic external fun nativePollDirty(
        handle: Long, directBuffer: java.nio.ByteBuffer, maxEntries: Int
    ): Int

    @JvmStatic external fun nativeSetBlock(
        handle: Long, x: Int, y: Int, z: Int, id: Int
    )

    @JvmStatic external fun nativeSpawnElement(
        handle: Long, element: Int, x: Float, z: Float, groundY: Float, spread: Float, brush: Int
    )

    @JvmStatic external fun nativePlaceObject(
        handle: Long, element: Int, x: Float, z: Float, groundY: Float, animalKindOrd: Int
    )

    @JvmStatic external fun nativeTerrainTool(
        handle: Long, tool: Int, worldX: Float, worldZ: Float, brush: Int
    )

    @JvmStatic external fun nativeInteract(handle: Long, worldX: Float, worldZ: Float)
    @JvmStatic external fun nativeSkipDay(handle: Long)
    @JvmStatic external fun nativeSkipNight(handle: Long)

    @JvmStatic external fun nativeGodFood(handle: Long, worldX: Float, worldZ: Float)
    @JvmStatic external fun nativeCull(handle: Long, worldX: Float, worldZ: Float, radius: Float)
    @JvmStatic external fun nativeDryWater(handle: Long, worldX: Float, worldZ: Float, radius: Float)
    @JvmStatic external fun nativeWeather(handle: Long, rain: Boolean, duration: Float)
    @JvmStatic external fun nativeSummonStorm(handle: Long, worldX: Float, worldZ: Float)
    @JvmStatic external fun nativeGenerateTerrain(handle: Long)
    @JvmStatic external fun nativeTerrainRevision(handle: Long): Int
    @JvmStatic external fun nativeTerrainProgress(handle: Long): Float
    @JvmStatic external fun nativeTerrainChunkCount(handle: Long): Int
    @JvmStatic external fun nativeWaterBlockCount(handle: Long): Int
    @JvmStatic external fun nativeDownloadTerrainChunks(
        handle: Long, directBuffer: java.nio.ByteBuffer, startOrdinal: Int, maxChunks: Int
    ): Int
    @JvmStatic external fun nativeDownloadColumnMaps(
        handle: Long, heightBuffer: java.nio.ByteBuffer, topBuffer: java.nio.ByteBuffer,
        startCol: Int, count: Int
    )

    @JvmStatic external fun nativeUploadChunks(
        handle: Long, directBuffer: java.nio.ByteBuffer, count: Int
    )

    @JvmStatic external fun nativeExportState(handle: Long): ByteArray
    @JvmStatic external fun nativeImportState(handle: Long, blob: ByteArray)
    @JvmStatic external fun nativeReportMeshStats(
        handle: Long, dirtyMeshed: Int, uploadMs: Float
    )
}
