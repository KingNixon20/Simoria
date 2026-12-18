package com.simoria.simulation

import com.simoria.math.Vec3
import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.SimTypes.AnimalSnapshot
import com.simoria.simulation.SimTypes.DayTint
import com.simoria.simulation.SimTypes.ResourceKind
import com.simoria.simulation.SimTypes.ResourceNode
import com.simoria.simulation.SimTypes.SimSnapshot
import com.simoria.simulation.SimTypes.VillagerSnapshot
import com.simoria.world.BlockType
import com.simoria.world.TerrainWorld
import com.simoria.world.VoxelTerrainGenerator
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fixed-tick ecosystem simulation for the tabletop sandbox.
 *
 * The world starts empty (a flat rock layer). Create mode feeds this
 * simulation: element particles (sand / dirt / water) fall with simple
 * physics and edit the terrain on impact, water flows between cells, and
 * saplings grow over time. Villagers and animals live on top of whatever
 * the player builds.
 *
 * Pure Kotlin — safe to unit-test. Terrain mutation callbacks notify the
 * renderer to rebuild mesh sections.
 */
class EcosystemSimulation(
    seed: Long = System.nanoTime()
) {
    companion object {
        /** Default AI/ecosystem tick rate — kept in the 5–15 Hz throttle band. */
        const val DEFAULT_TICK_HZ = 10
        const val DEFAULT_ISLAND = VoxelTerrainGenerator.DEFAULT_SIZE
        const val DEFAULT_HEIGHT = VoxelTerrainGenerator.DEFAULT_HEIGHT
        /** Full day length in simulation seconds. */
        const val DAY_LENGTH_SECONDS = 120f

        /** Element particle physics (blocks / s²). */
        private const val ELEMENT_GRAVITY = 110f
        private const val MAX_ELEMENT_PARTICLES = 700
        private const val MAX_WATER_CELLS = 16000
        private const val MAX_ACORNS = 160
        /** Population cap for farm/wild animals (breeding stops at the cap). */
        private const val MAX_ANIMALS = 140
        private const val ACORN_GRAVITY = 78f
        private const val ACORN_REST_SECONDS = 12f
        /** Keep re-checking water for this long after its last move before settling. */
        private const val WATER_SETTLE_GRACE_SECONDS = 45f
        /** Interval between full water re-checks while in the grace window. */
        private const val WATER_RECHECK_INTERVAL = 0.5f
        /** How far a surface water cell looks downhill to hop across terraces. */
        private const val WATER_SLOPE_LOOKAHEAD = 14
        /** Orthogonal neighbour offsets shared by water flow + wakeups. */
        private val WATER_DX = intArrayOf(1, -1, 0, 0)
        private val WATER_DZ = intArrayOf(0, 0, 1, -1)

        /** World-unit range scale for interaction ranges (old grid × 3). */
        const val OBJECT_RANGE_SCALE =
            VoxelTerrainGenerator.RESOLUTION.toFloat() * VoxelTerrainGenerator.OBJECT_SCALE
    }

    data class TerrainMutated(
        val x: Int,
        val y: Int,
        val z: Int,
        val block: BlockType,
        /** True when only the transparent water mesh is affected. */
        val waterOnly: Boolean = false
    )

    @Volatile var simSpeed: Float = 1f
    @Volatile var isPaused: Boolean = false
    /** Water sim/render tier — also drives the A/B HUD toggle. */
    @Volatile var waterQuality: WaterQuality = WaterQuality.MEDIUM
    /** Throttled AI/ecosystem tick rate (Hz), driven by the perf preset. */
    @Volatile var tickHz: Float = DEFAULT_TICK_HZ.toFloat()

    private val generator = VoxelTerrainGenerator(seed)
    var seed: Long = seed
        private set

    private var gen: VoxelTerrainGenerator.GenerationResult = generator.generate(
        DEFAULT_ISLAND, DEFAULT_HEIGHT, DEFAULT_ISLAND
    )

    val world: TerrainWorld get() = gen.world

    private val villagers = ArrayList<VillagerAI>()
    private val animals = ArrayList<AnimalAI>()
    private val resources = ArrayList<ResourceNode>()
    private val campfires = ArrayList<Vec3>()
    private val clouds = ArrayList<Cloud>()
    private val fireflies = ArrayList<Firefly>()
    private val saplings = ArrayList<Sapling>()
    private val acorns = ArrayList<Acorn>()
    private val elementParticles = ArrayList<ElementParticle>()
    private val waterCells = IntHashSet(2048)
    private val activeWaterCells = IntHashSet(2048)
    private var waterSnapshot: IntArray = IntArray(1024)
    private var waterWakeSnapshot: IntArray = IntArray(1024)

    private val terrainListeners = ArrayList<(TerrainMutated) -> Unit>()
    private val waterListeners = ArrayList<(Int, Int) -> Unit>()

    private var tick: Long = 0
    private var timeOfDay: Float = 0.28f // start mid-morning
    // Thread-safe HUD stats published from the GL thread (captureSnapshot)
    @Volatile private var hudTimeOfDayValue: Float = 0.28f
    @Volatile private var hudVillagersValue: Int = 0
    @Volatile private var hudAnimalsValue: Int = 0
    @Volatile private var hudTreesValue: Int = 0
    @Volatile private var hudXpValue: Int = 0
    @Volatile private var hudLevelValue: Int = 1
    private var xpValue: Int = 0
    private var levelValue: Int = 1
    private var accumulator: Float = 0f
    private var waterTickAccum: Float = 0f
    private var waterFlowSteps: Int = 0
    private var waterGraceTimer: Float = 0f
    private var waterRecheckAccum: Float = 0f
    private var waterMovedThisStep: Boolean = false
    private var ambienceSpawned: Boolean = false
    private var nextVillagerId: Int = 0
    private var nextAnimalId: Int = 0
    private var nextResourceId: Int = 100

    // Interpolation buffers — pooled mutable snapshots swapped every tick.
    private var prevVillagers = SimTypes.PooledList { VillagerSnapshot() }
    private var nextVillagers = SimTypes.PooledList { VillagerSnapshot() }
    private var prevAnimals = SimTypes.PooledList { AnimalSnapshot() }
    private var nextAnimals = SimTypes.PooledList { AnimalSnapshot() }
    private val snapVillagers = SimTypes.PooledList { VillagerSnapshot() }
    private val snapAnimals = SimTypes.PooledList { AnimalSnapshot() }
    private val snapParticles = SimTypes.PooledList { SimTypes.ParticleSnapshot() }
    private val cachedDayTint = DayTint()
    private val renderSnapshot = SimSnapshot(dayTint = cachedDayTint)
    private var cachedFood: Float = 0f
    private var alpha: Float = 1f

    // Allocation-free spatial buckets rebuilt once per AI tick.
    private val predatorGrid = SpatialGrid()
    private val herbivoreGrid = SpatialGrid()
    private val threatGrid = SpatialGrid()
    private val foodGrid = SpatialGrid()
    private val treeGrid = SpatialGrid()
    private val herdCenterX = FloatArray(AnimalKind.entries.size)
    private val herdCenterZ = FloatArray(AnimalKind.entries.size)
    private val herdCount = IntArray(AnimalKind.entries.size)
    private var gridsConfigured = false

    // Rolling per-window profile counters (read + reset by the GL thread).
    var profTickCount: Int = 0; private set
    var profTickNsSum: Long = 0L; private set
    var profTickNsMax: Long = 0L; private set
    var profAiNsSum: Long = 0L; private set
    var profWaterNsSum: Long = 0L; private set

    fun resetProfileCounters() {
        profTickCount = 0
        profTickNsSum = 0L
        profTickNsMax = 0L
        profAiNsSum = 0L
        profWaterNsSum = 0L
    }

    private val rng = RngLite(seed xor 0xA5A5A5A5L)

    private val sandColor = floatArrayOf(0.88f, 0.76f, 0.52f)
    private val dirtColor = floatArrayOf(0.62f, 0.42f, 0.24f)
    private val waterColor = floatArrayOf(0.16f, 0.48f, 0.86f)

    data class Cloud(
        var x: Float,
        var z: Float,
        var y: Float,
        var scale: Float,
        var speed: Float,
        var seed: Float
    )

    data class Firefly(
        var x: Float,
        var y: Float,
        var z: Float,
        var phase: Float,
        var speed: Float
    )

    private data class ElementParticle(
        var x: Float,
        var y: Float,
        var z: Float,
        var vy: Float,
        val kind: CreateElement,
        val brush: Int
    )

    private class Sapling(
        val x: Int,
        val z: Int,
        val baseY: Int,
        val style: Int,
        val node: ResourceNode
    ) {
        var stage: Int = 0
        var age: Float = 0f
        var acornTimer: Float = 0f
    }

    private data class Acorn(
        var x: Float,
        var y: Float,
        var z: Float,
        var vy: Float = 0f,
        var vx: Float = 0f,
        var vz: Float = 0f,
        var landed: Boolean = false,
        var life: Float = 0f
    )

    init {
        populateFromGeneration()
        spawnAmbience()
        ambienceSpawned = true
        updateDayTint(timeOfDay)
        captureSnapshot()
    }

    // ------------------------------------------------------------------
    // Setup
    // ------------------------------------------------------------------

    fun regenerate(newSeed: Long = System.nanoTime()) {
        seed = newSeed
        gen = VoxelTerrainGenerator(newSeed)
            .generate(DEFAULT_ISLAND, DEFAULT_HEIGHT, DEFAULT_ISLAND)
        villagers.clear()
        animals.clear()
        resources.clear()
        campfires.clear()
        clouds.clear()
        fireflies.clear()
        saplings.clear()
        acorns.clear()
        elementParticles.clear()
        waterCells.clear()
        activeWaterCells.clear()
        ambienceSpawned = false
        nextVillagerId = 0
        nextAnimalId = 0
        nextResourceId = 100
        waterTickAccum = 0f
        waterFlowSteps = 0
        waterGraceTimer = 0f
        waterRecheckAccum = 0f
        xpValue = 0
        levelValue = 1
        hudXpValue = 0
        hudLevelValue = 1
        populateFromGeneration()
        spawnAmbience()
        ambienceSpawned = true
        tick = 0
        gridsConfigured = false
        updateDayTint(timeOfDay)
        captureSnapshot()
    }

    /** The starting world is just a flat rock layer — nothing else spawns. */
    private fun populateFromGeneration() {
        // Empty by design: the player creates everything in create mode.
    }

    private fun spawnAmbience() {
        clouds.clear()
        fireflies.clear()
        val w = gen.world
        val scale = OBJECT_RANGE_SCALE
        val span = w.sizeX.toFloat()
        repeat(12) {
            clouds += Cloud(
                x = rng.nextFloat() * w.sizeX,
                z = rng.nextFloat() * w.sizeZ,
                // Small puffs hovering well above the landscape
                y = w.sizeY * 0.80f + rng.nextFloat() * 5f,
                scale = span * (0.016f + rng.nextFloat() * 0.012f),
                speed = 4.0f + rng.nextFloat() * 5.0f,
                seed = rng.nextFloat() * 100f
            )
        }
        repeat(48) {
            val fx = rng.nextFloat() * w.sizeX
            val fz = rng.nextFloat() * w.sizeZ
            val ground = w.walkSurfaceY(
                fx.toInt().coerceIn(0, w.sizeX - 1),
                fz.toInt().coerceIn(0, w.sizeZ - 1)
            )
            fireflies += Firefly(
                x = fx,
                y = ground + (0.5f + rng.nextFloat() * 1.5f) * scale,
                z = fz,
                phase = rng.nextFloat() * 6.28f,
                speed = 0.4f + rng.nextFloat() * 0.8f
            )
        }
    }

    private fun ensureAmbience() {
        if (ambienceSpawned) return
        ambienceSpawned = true
        spawnAmbience()
    }

    fun addTerrainListener(l: (TerrainMutated) -> Unit) {
        terrainListeners += l
    }

    /** Lightweight (x, z) callback fired only when a water voxel moves. */
    fun addWaterListener(l: (Int, Int) -> Unit) {
        waterListeners += l
    }

    fun clearTerrainListeners() {
        terrainListeners.clear()
        waterListeners.clear()
    }

    /** Profiling/diagnostic counters (read on the GL thread). */
    val waterCellCount: Int get() = waterCells.size
    val activeWaterCount: Int get() = activeWaterCells.size
    val waterFlowStepCount: Int get() = waterFlowSteps
    /** Seconds of re-check grace left after water last moved (0 = settled). */
    val waterGraceRemaining: Float get() = waterGraceTimer

    // ------------------------------------------------------------------
    // Create mode: elements, particles, objects
    // ------------------------------------------------------------------

    /**
     * Spawn one element particle high above the tapped column. It falls under
     * gravity and edits the terrain where it lands.
     */
    fun spawnElementParticle(
        element: CreateElement,
        x: Float,
        z: Float,
        groundY: Float,
        spread: Float = 11.5f,
        brush: Int = CreateElement.DEFAULT_BRUSH
    ) {
        if (!element.isParticle) return
        if (elementParticles.size >= MAX_ELEMENT_PARTICLES) return
        val w = gen.world
        val px = (x + (rng.nextFloat() - 0.5f) * 2f * spread).coerceIn(1f, w.sizeX - 2f)
        val pz = (z + (rng.nextFloat() - 0.5f) * 2f * spread).coerceIn(1f, w.sizeZ - 2f)
        val spawnY = (maxOf(groundY + 8f, (w.sizeY - 7).toFloat()) + rng.nextFloat() * 2f)
            .coerceAtMost(w.sizeY - 1f)
        val b = brush.coerceIn(CreateElement.MIN_BRUSH, CreateElement.MAX_BRUSH)
        elementParticles += ElementParticle(px, spawnY, pz, 0f, element, b)
    }

    /** Place a discrete object (sapling / animal / human) on the tapped terrain. */
    fun placeCreateObject(
        element: CreateElement,
        x: Float,
        z: Float,
        groundY: Float,
        animalKind: AnimalKind? = null
    ) {
        if (element.isParticle) return
        val w = gen.world
        val ix = floor(x).toInt().coerceIn(2, w.sizeX - 3)
        val iz = floor(z).toInt().coerceIn(2, w.sizeZ - 3)

        when (element) {
            CreateElement.SAPLING -> {
                var baseY = (w.surfaceY(ix, iz) + 1).coerceAtLeast(1)
                while (baseY < w.sizeY - 40 && !w.isAir(ix, baseY, iz)) baseY++
                if (baseY >= w.sizeY - 40) return
                val style = rng.nextInt(VoxelTerrainGenerator.TREE_STYLE_COUNT)
                VoxelTerrainGenerator.placeSaplingStage(w, ix, iz, baseY, style, 0)
                spreadGrass(w, ix, iz, 8f)
                val headroom = w.sizeY - 1 - baseY - VoxelTerrainGenerator.TREE_HEADROOM
                val node = ResourceNode(
                    id = nextResourceId++,
                    kind = ResourceKind.TREE,
                    x = ix.toFloat(),
                    y = baseY.toFloat(),
                    z = iz.toFloat(),
                    amount = VoxelTerrainGenerator.treeTrunkHeight(
                        style, 0, ix, iz, headroom
                    ).toFloat()
                )
                resources += node
                saplings += Sapling(ix, iz, baseY, style, node)
                val r0 = VoxelTerrainGenerator.treeCanopyRadius(style, 0).toInt() + 4
                notifyRegion(ix - r0, iz - r0, ix + r0, iz + r0, baseY + 8, BlockType.WOOD)
                awardXp(20)
                ensureAmbience()
                captureSnapshot()
            }
            CreateElement.ANIMAL -> {
                val kind = animalKind
                    ?: AnimalKind.entries[rng.nextInt(AnimalKind.entries.size)]
                val id = nextAnimalId++
                var by = (w.surfaceY(ix, iz) + 1).coerceAtLeast(1)
                while (by < w.sizeY - 12 && !w.isAir(ix, by, iz)) by++
                // Animals seed a grazed meadow around where they are placed
                spreadGrass(w, ix, iz, 15f)
                scatterMeadowTufts(w, ix, iz, by, 15f)
                animals += AnimalAI(
                    id, kind, ix + 0.5f, iz + 0.5f, by.toFloat(),
                    RngLite(seed + 9000L + id * 31L)
                )
                awardXp(25)
                captureSnapshot()
            }
            CreateElement.HUMAN -> {
                val id = nextVillagerId++
                var by = (w.surfaceY(ix, iz) + 1).coerceAtLeast(1)
                while (by < w.sizeY - 12 && !w.isAir(ix, by, iz)) by++
                // People terraform a flat camp lawn with a campfire beside them
                placeHumanCamp(w, ix, iz, by)
                villagers += VillagerAI(
                    id, ix + 0.5f, iz + 0.5f, by.toFloat(),
                    RngLite(seed + 5000L + id * 97L)
                )
                awardXp(30)
                captureSnapshot()
            }
            else -> {}
        }
    }

    // ------------------------------------------------------------------
    // Element terrain shaping
    // ------------------------------------------------------------------

    /**
     * Stamp a rough mound/dune centred on a landing column. Radius and peak
     * height scale with the brush so a single grain visibly reshapes terrain.
     */
    private fun stampMound(
        w: TerrainWorld,
        cx: Int,
        cz: Int,
        radius: Float,
        slope: Float,
        type: BlockType
    ) {
        val r = radius.coerceAtLeast(1f)
        val r2 = r * r
        val lim = ceil(r).toInt()
        val minX = (cx - lim).coerceAtLeast(1)
        val maxX = (cx + lim).coerceAtMost(w.sizeX - 2)
        val minZ = (cz - lim).coerceAtLeast(1)
        val maxZ = (cz + lim).coerceAtMost(w.sizeZ - 2)
        var maxY = 0
        for (z in minZ..maxZ) {
            val dz = z - cz
            for (x in minX..maxX) {
                val dx = x - cx
                val d2 = (dx * dx + dz * dz).toFloat()
                if (d2 > r2) continue
                val h = ((r - sqrt(d2)) * slope).toInt()
                if (h <= 0) continue
                var y = (w.surfaceY(x, z) + 1).coerceAtLeast(1)
                for (dy in 0 until h) {
                    if (y >= w.sizeY - 1) break
                    val cell = w.getBlock(x, y, z)
                    if (cell == BlockType.AIR || cell.isLiquid) {
                        if (cell.isLiquid) {
                            waterCells.remove(w.index(x, y, z))
                            activeWaterCells.remove(w.index(x, y, z))
                            waterGraceTimer = WATER_SETTLE_GRACE_SECONDS
                            waterRecheckAccum = 0f
                        }
                        w.setBlock(x, y, z, type)
                        wakeWaterAround(x, y, z)
                        if (y > maxY) maxY = y
                        y++
                    } else {
                        break
                    }
                }
            }
        }
        if (maxY > 0) notifyRegion(minX, minZ, maxX, maxZ, maxY, type)
    }

    /** Drop a pooling water plug (disc × height) at the landing column. */
    private fun stampWater(
        w: TerrainWorld,
        cx: Int,
        cz: Int,
        topY: Int,
        radius: Float,
        height: Int
    ) {
        val r = radius.coerceAtLeast(1f)
        val r2 = r * r
        val lim = ceil(r).toInt()
        val minX = (cx - lim).coerceAtLeast(1)
        val maxX = (cx + lim).coerceAtMost(w.sizeX - 2)
        val minZ = (cz - lim).coerceAtLeast(1)
        val maxZ = (cz + lim).coerceAtMost(w.sizeZ - 2)
        var maxY = topY
        var placedAny = false
        for (z in minZ..maxZ) {
            val dz = z - cz
            for (x in minX..maxX) {
                val dx = x - cx
                if ((dx * dx + dz * dz).toFloat() > r2) continue
                val surf = (w.surfaceY(x, z) + 1).coerceAtLeast(1)
                var y = maxOf(surf, topY)
                while (y < w.sizeY - 1 && w.getBlock(x, y, z) == BlockType.WATER) y++
                var placed = 0
                while (placed < height && y < w.sizeY - 1) {
                    if (waterCells.size >= waterQuality.maxCells.coerceAtMost(MAX_WATER_CELLS)) {
                        notifyRegion(minX, minZ, maxX, maxZ, maxY, BlockType.WATER, waterOnly = true)
                        return
                    }
                    when (w.getBlock(x, y, z)) {
                        BlockType.AIR -> {
                            w.setBlock(x, y, z, BlockType.WATER)
                            val idx = w.index(x, y, z)
                            waterCells.add(idx)
                            activeWaterCells.add(idx)
                            placedAny = true
                            if (y > maxY) maxY = y
                            placed++
                            y++
                        }
                        BlockType.WATER -> y++
                        else -> break
                    }
                }
            }
        }
        if (placedAny) {
            waterGraceTimer = WATER_SETTLE_GRACE_SECONDS
            waterRecheckAccum = 0f
        }
        notifyRegion(minX, minZ, maxX, maxZ, maxY, BlockType.WATER, waterOnly = true)
    }

    /** Turn the topmost block in a disc into grass so plants/life reshape the land. */
    private fun spreadGrass(w: TerrainWorld, cx: Int, cz: Int, radius: Float) {
        val r = radius.coerceAtLeast(1f)
        val r2 = r * r
        val lim = ceil(r).toInt()
        val minX = (cx - lim).coerceAtLeast(1)
        val maxX = (cx + lim).coerceAtMost(w.sizeX - 2)
        val minZ = (cz - lim).coerceAtLeast(1)
        val maxZ = (cz + lim).coerceAtMost(w.sizeZ - 2)
        var maxY = 0
        for (z in minZ..maxZ) {
            val dz = z - cz
            for (x in minX..maxX) {
                val dx = x - cx
                if ((dx * dx + dz * dz).toFloat() > r2) continue
                val top = w.surfaceY(x, z)
                if (top < 1 || top >= w.sizeY - 1) continue
                val type = when (w.getBlock(x, top, z)) {
                    BlockType.DIRT, BlockType.DIRT_DARK, BlockType.SAND,
                    BlockType.STONE, BlockType.STONE_DARK -> BlockType.GRASS
                    else -> null
                }
                if (type != null) {
                    w.setBlock(x, top, z, type)
                    if (top > maxY) maxY = top
                }
            }
        }
        if (maxY > 0) notifyRegion(minX, minZ, maxX, maxZ, maxY, BlockType.GRASS)
    }

    /** Scatter a few grass/flower tufts across a fresh meadow. */
    private fun scatterMeadowTufts(w: TerrainWorld, cx: Int, cz: Int, baseY: Int, radius: Float) {
        repeat(10) {
            val ang = rng.nextFloat() * 6.2831855f
            val dist = rng.nextFloat() * radius
            val x = (cx + cos(ang) * dist).toInt()
            val z = (cz + sin(ang) * dist).toInt()
            if (x < 1 || x >= w.sizeX - 1 || z < 1 || z >= w.sizeZ - 1) return@repeat
            val y = (w.surfaceY(x, z) + 1).coerceAtLeast(1)
            if (y >= w.sizeY - 1 || !w.isAir(x, y, z)) return@repeat
            if (w.getBlock(x, y - 1, z) != BlockType.GRASS) return@repeat
            w.setBlock(
                x, y, z,
                if (rng.nextFloat() < 0.3f) BlockType.FLOWER else BlockType.TALL_GRASS
            )
        }
        notifyRegion(cx - radius.toInt(), cz - radius.toInt(), cx + radius.toInt(), cz + radius.toInt(), baseY + 1, BlockType.TALL_GRASS)
    }

    /**
     * Human placement terraforms a flat grass camp pad and builds a campfire
     * beside the villager so people visibly reshape the landscape.
     */
    private fun placeHumanCamp(w: TerrainWorld, cx: Int, cz: Int, baseY: Int) {
        val r = 8
        val padTop = baseY - 1
        val innerR2 = (r - 3) * (r - 3)
        var changed = false
        for (dz in -r..r) {
            val z = cz + dz
            if (z < 1 || z >= w.sizeZ - 1) continue
            for (dx in -r..r) {
                val x = cx + dx
                if (x < 1 || x >= w.sizeX - 1) continue
                val d2 = dx * dx + dz * dz
                if (d2 > r * r) continue
                val surf = w.surfaceY(x, z)
                if (surf > padTop) {
                    for (y in padTop + 1..surf) {
                        setBlockTracked(w, x, y, z, BlockType.AIR)
                    }
                } else if (surf < padTop) {
                    for (y in (surf + 1)..padTop) {
                        setBlockTracked(w, x, y, z, BlockType.DIRT)
                    }
                }
                setBlockTracked(
                    w, x, padTop, z,
                    if (d2 <= innerR2) BlockType.GRASS else BlockType.DIRT
                )
                changed = true
            }
        }

        // Campfire + stone ring beside the villager (within the pad)
        val fx = (cx + 5).coerceIn(cx - r + 2, cx + r - 2)
        val fz = cz
        if (w.inBounds(fx, baseY, fz) && w.inBounds(fx, baseY + 1, fz)) {
            setBlockTracked(w, fx, baseY, fz, BlockType.CAMPFIRE)
            setBlockTracked(w, fx, baseY + 1, fz, BlockType.EMBER)
            for (dx in -2..2) {
                for (dz in -2..2) {
                    val d = dx * dx + dz * dz
                    if (d in 4..5) {
                        val x = fx + dx
                        val z = fz + dz
                        if (w.isAir(x, baseY, z)) {
                            setBlockTracked(w, x, baseY, z, BlockType.STONE_DARK)
                        }
                    }
                }
            }
            campfires += Vec3(fx.toFloat(), baseY.toFloat(), fz.toFloat())
        }
        if (changed) {
            notifyRegion(cx - r, cz - r, cx + r, cz + r, baseY + 1, BlockType.CAMPFIRE)
        }
    }

    // ------------------------------------------------------------------
    // Terrain editing
    // ------------------------------------------------------------------

    /** Ground top of the topmost terrain block at a column (-1 when none). */
    private fun terrainTop(w: TerrainWorld, x: Int, z: Int): Int {
        var y = w.surfaceY(x, z)
        while (y >= 0 && !w.getBlock(x, y, z).isTerrain) y--
        return y
    }

    /** Fill and cap materials that match the existing terrain column. */
    private fun terrainMaterials(w: TerrainWorld, x: Int, topY: Int, z: Int): Pair<BlockType, BlockType> {
        val base = if (topY >= 0) w.getBlock(x, topY, z) else BlockType.DIRT
        return when (base) {
            BlockType.GRASS, BlockType.GRASS_LIGHT, BlockType.GRASS_FOREST ->
                BlockType.DIRT to BlockType.GRASS
            BlockType.SAND -> BlockType.SAND to BlockType.SAND
            BlockType.SNOW -> BlockType.SNOW to BlockType.SNOW
            BlockType.SANDSTONE -> BlockType.SANDSTONE to BlockType.SANDSTONE
            BlockType.DIRT, BlockType.DIRT_DARK -> BlockType.DIRT to BlockType.DIRT
            BlockType.STONE, BlockType.STONE_DARK, BlockType.PATH, BlockType.PLAZA ->
                base to base
            else -> BlockType.DIRT to BlockType.GRASS
        }
    }

    /** Add one terrain layer onto a column, returning true if anything changed. */
    private fun addTerrainBlock(
        w: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        type: BlockType
    ): Boolean {
        if (y < 1 || y >= w.sizeY - 1) return false
        val cell = w.getBlock(x, y, z)
        if (cell != BlockType.AIR && !cell.isLiquid) return false
        setBlockTracked(w, x, y, z, type)
        return true
    }

    /** Sculpt terrain with [tool] around world column (x, z). */
    fun applyTerrainTool(tool: TerrainTool, worldX: Float, worldZ: Float, brush: Int) {
        val w = gen.world
        val cx = floor(worldX).toInt().coerceIn(1, w.sizeX - 2)
        val cz = floor(worldZ).toInt().coerceIn(1, w.sizeZ - 2)
        val b = brush.coerceIn(CreateElement.MIN_BRUSH, CreateElement.MAX_BRUSH)
        val radius = 2.5f + b * 1.1f
        val r2 = radius * radius
        val lim = ceil(radius).toInt()
        val minX = (cx - lim).coerceAtLeast(1)
        val maxX = (cx + lim).coerceAtMost(w.sizeX - 2)
        val minZ = (cz - lim).coerceAtLeast(1)
        val maxZ = (cz + lim).coerceAtMost(w.sizeZ - 2)
        var changed = false
        var maxY = 0
        val peak = 1 + b / 3

        when (tool) {
            TerrainTool.SMOOTH -> {
                // Average ground height inside the brush, then blend toward it.
                var sum = 0f
                var count = 0
                for (z in minZ..maxZ) {
                    val dz = z - cz
                    for (x in minX..maxX) {
                        val dx = x - cx
                        if ((dx * dx + dz * dz).toFloat() > r2) continue
                        val top = terrainTop(w, x, z)
                        if (top < 0) continue
                        sum += top
                        count++
                    }
                }
                if (count == 0) return
                val avg = sum / count
                for (z in minZ..maxZ) {
                    val dz = z - cz
                    for (x in minX..maxX) {
                        val dx = x - cx
                        if ((dx * dx + dz * dz).toFloat() > r2) continue
                        val top = terrainTop(w, x, z)
                        if (top < 0) continue
                        val target = kotlin.math.round(top + (avg - top) * 0.55f).toInt()
                        if (target > top) {
                            val (fill, cap) = terrainMaterials(w, x, top, z)
                            for (y in (top + 1)..target) {
                                if (addTerrainBlock(w, x, y, z, if (y == target) cap else fill)) {
                                    changed = true
                                    if (y > maxY) maxY = y
                                }
                            }
                        } else if (target < top) {
                            for (y in top downTo (target + 1)) {
                                if (y < 1) break
                                if (!w.getBlock(x, y, z).isTerrain) continue
                                setBlockTracked(w, x, y, z, BlockType.AIR)
                                changed = true
                                if (y > maxY) maxY = y
                            }
                        }
                    }
                }
            }
            TerrainTool.RAISE -> {
                for (z in minZ..maxZ) {
                    val dz = z - cz
                    for (x in minX..maxX) {
                        val dx = x - cx
                        val d2 = (dx * dx + dz * dz).toFloat()
                        if (d2 > r2) continue
                        val top = terrainTop(w, x, z)
                        if (top < 0) continue
                        val falloff = 1f - sqrt(d2) / radius
                        val add = kotlin.math.round(falloff * peak).toInt().coerceAtLeast(1)
                        val (fill, cap) = terrainMaterials(w, x, top, z)
                        for (i in 1..add) {
                            val y = top + i
                            val type = if (i == add) cap else fill
                            if (addTerrainBlock(w, x, y, z, type)) {
                                changed = true
                                if (y > maxY) maxY = y
                            }
                        }
                    }
                }
            }
            TerrainTool.LOWER -> {
                for (z in minZ..maxZ) {
                    val dz = z - cz
                    for (x in minX..maxX) {
                        val dx = x - cx
                        val d2 = (dx * dx + dz * dz).toFloat()
                        if (d2 > r2) continue
                        val top = terrainTop(w, x, z)
                        if (top < 1) continue
                        val falloff = 1f - sqrt(d2) / radius
                        val sub = kotlin.math.round(falloff * peak).toInt().coerceAtLeast(1)
                        for (i in 0 until sub) {
                            val y = top - i
                            if (y < 1) break
                            if (!w.getBlock(x, y, z).isTerrain) continue
                            setBlockTracked(w, x, y, z, BlockType.AIR)
                            changed = true
                            if (y > maxY) maxY = y
                        }
                    }
                }
            }
            TerrainTool.REMOVE -> {
                // Carve a ball of blocks around the hit column (props included).
                val hitTop = maxOf(terrainTop(w, cx, cz), 1)
                val cy = (hitTop + 1).coerceAtMost(w.sizeY - 2)
                val carveR = 2f + b * 0.75f
                val cr2 = carveR * carveR
                val clim = ceil(carveR).toInt()
                val y0 = (cy - clim).coerceAtLeast(1)
                val y1 = (cy + clim).coerceAtMost(w.sizeY - 1)
                val x0 = (cx - clim).coerceAtLeast(1)
                val x1 = (cx + clim).coerceAtMost(w.sizeX - 2)
                val z0 = (cz - clim).coerceAtLeast(1)
                val z1 = (cz + clim).coerceAtMost(w.sizeZ - 2)
                for (y in y0..y1) {
                    val dy = y - cy
                    for (z in z0..z1) {
                        val dz = z - cz
                        for (x in x0..x1) {
                            val dx = x - cx
                            if ((dx * dx + dy * dy + dz * dz).toFloat() > cr2) continue
                            if (w.getBlock(x, y, z) == BlockType.AIR) continue
                            setBlockTracked(w, x, y, z, BlockType.AIR)
                            changed = true
                            if (y > maxY) maxY = y
                        }
                    }
                }
                if (changed) {
                    notifyRegion(x0, z0, x1, z1, maxY.coerceAtLeast(cy), BlockType.AIR)
                }
                return
            }
        }
        if (changed) {
            notifyRegion(minX, minZ, maxX, maxZ, maxY, BlockType.DIRT)
        }
    }

    // ------------------------------------------------------------------
    // Tick loop
    // ------------------------------------------------------------------

    /**
     * Advance simulation by wall-clock [dtSeconds]. Element particle physics
     * always runs (even when paused) so create mode stays responsive.
     */
    fun update(dtSeconds: Float) {
        val dt = dtSeconds.coerceIn(0f, 0.05f)
        updateElementPhysics(dt)
        if (isPaused) {
            alpha = 1f
            return
        }
        val scaled = (dt * simSpeed).coerceIn(0f, 0.1f)
        val step = 1f / tickHz.coerceIn(5f, 15f)
        accumulator += scaled
        // Drop excess backlog instead of catching up in a burst (spike guard).
        val maxBacklog = step * 2f
        if (accumulator > maxBacklog) accumulator = maxBacklog
        var guard = 0
        while (accumulator >= step && guard < 2) {
            tickOnce(step)
            accumulator -= step
            guard++
        }
        alpha = (accumulator / step).coerceIn(0f, 1f)
    }

    private fun updateElementPhysics(dt: Float) {
        val w = gen.world
        if (dt > 0f && elementParticles.isNotEmpty()) {
            val it = elementParticles.iterator()
            while (it.hasNext()) {
                val p = it.next()
                p.vy -= ELEMENT_GRAVITY * dt
                if (p.vy < -140f) p.vy = -140f
                p.y += p.vy * dt
                val ix = floor(p.x).toInt()
                val iz = floor(p.z).toInt()
                if (ix < 0 || ix >= w.sizeX || iz < 0 || iz >= w.sizeZ) {
                    if (p.y < 0f) it.remove()
                    continue
                }
                val top = w.surfaceY(ix, iz)
                val groundTop = (top + 1).toFloat()
                if (p.y <= groundTop + 0.5f) {
                    depositElement(w, p.kind, ix, iz, top, p.brush)
                    it.remove()
                }
            }
        }
        if (!isPaused && dt > 0f && acorns.isNotEmpty()) {
            updateAcorns(w, dt)
        }
        // Water flow runs on its own fixed, slower tick (15–30 Hz depending on
        // quality), decoupled from the render frame rate. At most one flow tick
        // executes per rendered frame so a slow frame never cascades into a
        // multi-tick spike; the renderer's shader ripple animates the surface
        // smoothly at display rate between ticks.
        if (waterCells.size > 0 &&
            (activeWaterCells.size > 0 || waterGraceTimer > 0f)
        ) {
            val q = waterQuality
            val period = 1f / q.tickHz
            waterTickAccum += dt
            if (waterTickAccum > period * 2f) waterTickAccum = period
            if (waterTickAccum >= period) {
                waterTickAccum -= period
                // While in the grace window, periodically re-wake every water
                // cell so a settled-looking pool can resume flowing if any
                // latent imbalance remains. After 30 s without a move it
                // truly settles and the flow loop idles again.
                if (activeWaterCells.size == 0 && waterGraceTimer > 0f) {
                    waterRecheckAccum += period
                    if (waterRecheckAccum >= WATER_RECHECK_INTERVAL) {
                        waterRecheckAccum = 0f
                        wakeAllWaterCells()
                    }
                }
                if (activeWaterCells.size > 0) {
                    waterMovedThisStep = false
                    val wt0 = System.nanoTime()
                    stepWaterFlow(q.flowBudget)
                    profWaterNsSum += System.nanoTime() - wt0
                    if (waterMovedThisStep) {
                        waterGraceTimer = WATER_SETTLE_GRACE_SECONDS
                        waterRecheckAccum = 0f
                    }
                }
                waterGraceTimer = (waterGraceTimer - period).coerceAtLeast(0f)
            }
        } else {
            waterTickAccum = 0f
            if (waterCells.size == 0) {
                waterGraceTimer = 0f
                waterRecheckAccum = 0f
            }
        }
    }

    /** Re-activate every water cell for a full settle re-check. */
    private fun wakeAllWaterCells() {
        val n = waterCells.size
        if (n <= 0) return
        if (waterWakeSnapshot.size < n) waterWakeSnapshot = IntArray(n)
        val count = waterCells.snapshotInto(waterWakeSnapshot)
        for (i in 0 until count) activeWaterCells.add(waterWakeSnapshot[i])
    }

    /** Convert a landed particle into terrain blocks at the hit column. */
    private fun depositElement(
        w: TerrainWorld,
        kind: CreateElement,
        ix: Int,
        iz: Int,
        top: Int,
        brush: Int
    ) {
        val y = (top + 1).coerceAtLeast(1)
        if (y >= w.sizeY - 1) return
        val b = brush.coerceIn(CreateElement.MIN_BRUSH, CreateElement.MAX_BRUSH)
        awardXp(1 + b / 4)
        when (kind) {
            CreateElement.SAND -> {
                // Steep dune: taller, narrower pile
                val radius = 4.0f + b * 0.85f
                stampMound(w, ix, iz, radius, slope = 1.0f, type = BlockType.SAND)
            }
            CreateElement.DIRT -> {
                // Broad low mound: builds walkable land terraces
                val radius = 5.0f + b * 1.0f
                stampMound(w, ix, iz, radius, slope = 0.55f, type = BlockType.DIRT)
            }
            CreateElement.WATER -> {
                val radius = 2.5f + b * 0.45f
                val height = (2 + b * 0.8f).toInt().coerceAtLeast(2)
                stampWater(w, ix, iz, y, radius, height)
            }
            else -> Unit
        }
    }

    /** Write a block while keeping the water sets and wakeups consistent. */
    private fun setBlockTracked(w: TerrainWorld, x: Int, y: Int, z: Int, type: BlockType) {
        if (!w.inBounds(x, y, z)) return
        val old = w.getBlock(x, y, z)
        if (old == type) return
        if (old.isLiquid) {
            val idx = w.index(x, y, z)
            waterCells.remove(idx)
            activeWaterCells.remove(idx)
        }
        w.setBlock(x, y, z, type)
        if (old.isLiquid || type.isLiquid) {
            waterGraceTimer = WATER_SETTLE_GRACE_SECONDS
            waterRecheckAccum = 0f
        }
        wakeWaterAround(x, y, z)
    }

    /**
     * One falling-sand water pass over the active (unsettled) cells only:
     * fall down, else spread sideways over a drop or under pressure. Cells
     * that fail to move go to sleep; any move wakes its neighbourhood so
     * water keeps simulating exactly until it is sitting still.
     */
    private fun stepWaterFlow(budget: Int) {
        waterFlowSteps++
        if (waterCells.size == 0) {
            activeWaterCells.clear()
            return
        }
        if (activeWaterCells.size == 0) return
        val w = gen.world
        if (waterSnapshot.size < MAX_WATER_CELLS) waterSnapshot = IntArray(MAX_WATER_CELLS)
        val count = activeWaterCells.snapshotInto(waterSnapshot)
        activeWaterCells.clear()
        val sx = w.sizeX
        val sy = w.sizeY
        val sz = w.sizeZ
        var processed = 0

        for (i in 0 until count) {
            val idx = waterSnapshot[i]
            if (processed >= budget) {
                activeWaterCells.add(idx)
                continue
            }
            processed++
            val x = idx % sx
            val rest = idx / sx
            val z = rest % sz
            val y = rest / sz
            if (w.getBlockId(x, y, z) != BlockType.WATER.id) {
                waterCells.remove(idx)
                continue
            }
            // Fall straight down when there is air below
            if (y > 0 && w.getBlockId(x, y - 1, z) == 0) {
                moveWater(w, x, y, z, x, y - 1, z)
                continue
            }
            // Spread sideways: over an edge it can fall off, under
            // pressure from water stacked above it, or down a gentle
            // staircase slope (see cascade rule below).
            val hasAbove = y + 1 < sy && w.getBlockId(x, y + 1, z) == BlockType.WATER.id
            val start = rng.nextInt(4)
            for (k in 0 until 4) {
                val d = (start + k) and 3
                val nx = x + WATER_DX[d]
                val nz = z + WATER_DZ[d]
                if (nx < 1 || nx >= sx - 1 || nz < 1 || nz >= sz - 1) continue
                if (w.getBlockId(nx, y, nz) != 0) continue
                // Don't slide under a column that already has water above:
                // that cell's own upper water will fall into the gap. Without
                // this, two columns with water above can ping-pong a hole
                // sideways forever (never settling, endless mesh rebuilds).
                val neighborAboveWater = y + 1 < sy &&
                    w.getBlockId(nx, y + 1, nz) == BlockType.WATER.id
                if (hasAbove && neighborAboveWater) continue
                val canFallOff = y > 0 && w.getBlockId(nx, y - 1, nz) == 0
                if (hasAbove || canFallOff) {
                    moveWater(w, x, y, z, nx, y, nz)
                    break
                }
                // Slope levelling: the neighbour column is exactly one
                // block lower (supported water directly below the target
                // cell). Allow the surface cell to hop across terraces when
                // there is a column at least another block lower within a
                // short look-ahead along the same direction. Without the
                // look-ahead, bumps would ping-pong forever between equal
                // terraces or never leave a closed basin; with it, mounds
                // spread out and flatten instead of freezing in a cone.
                if (y > 0 && !neighborAboveWater &&
                    w.getBlockId(nx, y - 1, nz) == BlockType.WATER.id
                ) {
                    var lowerAhead = false
                    var px = nx
                    var pz = nz
                    for (step in 2..WATER_SLOPE_LOOKAHEAD) {
                        px += WATER_DX[d]
                        pz += WATER_DZ[d]
                        if (px < 1 || px >= sx - 1 || pz < 1 || pz >= sz - 1) break
                        // Anything solid/water at this level blocks the path.
                        if (w.getBlockId(px, y, pz) != 0) break
                        // Column top at least two blocks below this cell.
                        if (w.getBlockId(px, y - 1, pz) == 0) {
                            lowerAhead = true
                            break
                        }
                    }
                    if (lowerAhead) {
                        moveWater(w, x, y, z, nx, y, nz)
                        break
                    }
                }
            }
        }
    }

    private fun wakeWaterAround(x: Int, y: Int, z: Int) {
        val w = gen.world
        wakeWaterCell(w, x, y - 1, z)
        wakeWaterCell(w, x, y + 1, z)
        wakeWaterCell(w, x - 1, y, z)
        wakeWaterCell(w, x + 1, y, z)
        wakeWaterCell(w, x, y, z - 1)
        wakeWaterCell(w, x, y, z + 1)
    }

    private fun wakeWaterCell(w: TerrainWorld, x: Int, y: Int, z: Int) {
        if (w.getBlockId(x, y, z) == BlockType.WATER.id) activeWaterCells.add(w.index(x, y, z))
    }

    private fun moveWater(
        w: TerrainWorld,
        x: Int, y: Int, z: Int,
        nx: Int, ny: Int, nz: Int
    ) {
        val oldIdx = w.index(x, y, z)
        w.setBlock(x, y, z, BlockType.AIR)
        w.setBlock(nx, ny, nz, BlockType.WATER)
        waterCells.remove(oldIdx)
        waterCells.add(w.index(nx, ny, nz))
        wakeWaterAround(x, y, z)
        wakeWaterAround(nx, ny, nz)
        waterMovedThisStep = true
        waterGraceTimer = WATER_SETTLE_GRACE_SECONDS
        waterRecheckAccum = 0f
        // Opaque geometry is unaffected by water moving (a solid face is
        // visible against both AIR and WATER), so notify the water mesh only.
        notifyWaterCell(x, z)
        notifyWaterCell(nx, nz)
    }

    private fun notifyWaterCell(x: Int, z: Int) {
        for (i in waterListeners.indices) waterListeners[i](x, z)
    }

    private fun notifyTerrain(x: Int, y: Int, z: Int, block: BlockType, waterOnly: Boolean = false) {
        val m = TerrainMutated(x, y, z, block, waterOnly)
        for (i in terrainListeners.indices) terrainListeners[i](m)
    }

    /** Emit mutations across a rectangular area so every touched chunk rebuilds. */
    private fun notifyRegion(
        x0: Int, z0: Int, x1: Int, z1: Int, y: Int, block: BlockType,
        waterOnly: Boolean = false
    ) {
        val w = gen.world
        val step = 3
        val xs = x0.coerceAtLeast(0)
        val xe = x1.coerceAtMost(w.sizeX - 1)
        val zs = z0.coerceAtLeast(0)
        val ze = z1.coerceAtMost(w.sizeZ - 1)
        var x = xs
        while (x <= xe) {
            var z = zs
            while (z <= ze) {
                notifyTerrain(x, y, z, block, waterOnly)
                z += step
            }
            x += step
        }
    }

    private fun tickOnce(dt: Float) {
        val tickStartNs = System.nanoTime()
        tick++
        timeOfDay = (timeOfDay + dt / DAY_LENGTH_SECONDS) % 1f
        updateDayTint(timeOfDay)

        val w = gen.world
        val cx = w.centerX
        val cz = w.centerZ
        val bounds = minOf(w.sizeX, w.sizeZ) * 0.46f
        val scale = OBJECT_RANGE_SCALE

        if (!gridsConfigured) {
            gridsConfigured = true
            predatorGrid.configure(w.sizeX, w.sizeZ)
            herbivoreGrid.configure(w.sizeX, w.sizeZ)
            threatGrid.configure(w.sizeX, w.sizeZ)
            foodGrid.configure(w.sizeX, w.sizeZ)
            treeGrid.configure(w.sizeX, w.sizeZ)
        }
        predatorGrid.clear()
        herbivoreGrid.clear()
        threatGrid.clear()
        foodGrid.clear()
        treeGrid.clear()
        java.util.Arrays.fill(herdCenterX, 0f)
        java.util.Arrays.fill(herdCenterZ, 0f)
        java.util.Arrays.fill(herdCount, 0)

        // --- Build spatial buckets (one O(N) pass, no allocations) ------
        for (i in 0 until villagers.size) {
            val v = villagers[i]
            if (!v.isAlive) continue
            if (v.state == SimTypes.VillagerState.WANDER ||
                v.state == SimTypes.VillagerState.CHOP_WOOD
            ) {
                threatGrid.add(v.x, v.z, i)
            }
        }
        for (i in 0 until animals.size) {
            val a = animals[i]
            if (!a.isAlive) continue
            if (a.isHerbivore) {
                herbivoreGrid.add(a.x, a.z, i)
            } else {
                predatorGrid.add(a.x, a.z, i)
            }
            val k = a.kind.ordinal
            herdCenterX[k] += a.x
            herdCenterZ[k] += a.z
            herdCount[k]++
        }
        for (k in herdCount.indices) {
            if (herdCount[k] > 0) {
                val inv = 1f / herdCount[k]
                herdCenterX[k] *= inv
                herdCenterZ[k] *= inv
            }
        }
        for (i in 0 until resources.size) {
            val r = resources[i]
            if (!r.alive) continue
            when (r.kind) {
                ResourceKind.BERRY, ResourceKind.CROP -> foodGrid.add(r.x, r.z, i)
                ResourceKind.TREE -> treeGrid.add(r.x, r.z, i)
                else -> {}
            }
        }

        val aiStartNs = System.nanoTime()

        // --- Villagers -------------------------------------------------
        val camp = if (campfires.isEmpty()) null else campfires[0]
        val threatRadius = 20f * scale
        for (i in 0 until villagers.size) {
            val v = villagers[i]
            val threatened = predatorGrid.anyWithin(v.x, v.z, threatRadius)
            v.update(
                dt = dt,
                worldBounds = bounds,
                centerX = cx,
                centerZ = cz,
                resources = resources,
                villagers = villagers,
                predatorsNearby = threatened,
                campfireX = camp?.x,
                campfireZ = camp?.z,
                foodGrid = foodGrid,
                treeGrid = treeGrid
            )
            val harvestNode = v.harvestRequest
            if (harvestNode != null) {
                v.harvestRequest = null
                harvest(harvestNode, v.harvestKind, v.x, v.z)
            }
            if (v.hutRequestX != Int.MIN_VALUE) {
                val hx = v.hutRequestX
                val hz = v.hutRequestZ
                v.hutRequestX = Int.MIN_VALUE
                placeHutBlock(hx, hz)
            }
        }

        // Follow the terrain height so villagers/animals climb player-built piles
        val sxMax = w.sizeX - 1
        val szMax = w.sizeZ - 1
        for (i in 0 until villagers.size) {
            val v = villagers[i]
            if (v.isAlive) {
                v.y = w.walkSurfaceY(
                    v.x.toInt().coerceIn(0, sxMax),
                    v.z.toInt().coerceIn(0, szMax)
                )
            }
        }

        // --- Animals ----------------------------------------------------
        val nAnimals = animals.size
        for (i in 0 until nAnimals) {
            val a = animals[i]
            val k = a.kind.ordinal
            a.update(
                dt = dt,
                centerX = cx,
                centerZ = cz,
                worldBounds = bounds,
                herdCenterX = herdCenterX[k],
                herdCenterZ = herdCenterZ[k],
                herdCount = herdCount[k],
                threatGrid = threatGrid,
                preyGrid = herbivoreGrid,
                animals = animals
            )
        }

        // --- Farm lifecycle matchmaking --------------------------------
        // Well-fed unrelated adults of the same farm species that meet within
        // a few body lengths pair up; one becomes expecting.
        if (animals.size < MAX_ANIMALS) {
            for (i in 0 until nAnimals) {
                if (animals.size >= MAX_ANIMALS) break
                val a = animals[i]
                if (!a.isAlive || !a.kind.isFarm || !a.isAdult || a.isExpecting ||
                    a.breedCooldown > 0f || a.hunger > 0.6f || a.health < 0.5f
                ) continue
                val pi = herbivoreGrid.nearest(a.x, a.z, 46f, i)
                if (pi < 0 || pi >= nAnimals || pi == i) continue
                val b = animals[pi]
                if (b === a || !b.isAlive || b.kind != a.kind || !b.isAdult ||
                    b.isExpecting || b.breedCooldown > 0f || b.hunger > 0.7f || b.health < 0.5f
                ) continue
                a.startGestation()
                b.breedCooldown = a.kind.breedCooldownSeconds
            }
        }

        // --- Births (babies spawn as growth 0.45 juveniles) ------------
        for (i in 0 until nAnimals) {
            val a = animals[i]
            if (!a.isAlive || !a.birthRequest) continue
            a.birthRequest = false
            if (animals.size >= MAX_ANIMALS) continue
            val bx = (a.x + (rng.nextFloat() - 0.5f) * 10f).coerceIn(1f, sxMax - 1f)
            val bz = (a.z + (rng.nextFloat() - 0.5f) * 10f).coerceIn(1f, szMax - 1f)
            val id = nextAnimalId++
            val baby = AnimalAI(
                id, a.kind, bx, bz,
                w.walkSurfaceY(bx.toInt(), bz.toInt()),
                RngLite(seed + 9000L + id * 31L)
            )
            baby.age = 0f
            baby.hunger = 0.2f
            baby.health = 1f
            baby.homeX = a.homeX
            baby.homeZ = a.homeZ
            animals.add(baby)
        }

        for (i in 0 until animals.size) {
            val a = animals[i]
            if (a.isAlive) {
                a.y = w.walkSurfaceY(
                    a.x.toInt().coerceIn(0, sxMax),
                    a.z.toInt().coerceIn(0, szMax)
                )
            }
        }

        // Remove dead animals (predation / old age) so the herd stays valid.
        var ri = animals.size - 1
        while (ri >= 0) {
            if (!animals[ri].isAlive) animals.removeAt(ri)
            ri--
        }

        profAiNsSum += System.nanoTime() - aiStartNs

        // --- Resource regen -------------------------------------------
        if (tick % 200L == 0L) {
            for (i in 0 until resources.size) {
                val r = resources[i]
                if (!r.alive && r.kind == ResourceKind.BERRY) {
                    r.alive = true
                    r.amount = 1f
                    VoxelTerrainGenerator.placeCluster(
                        w, r.x.toInt(), r.y.toInt(), r.z.toInt(), BlockType.BERRY
                    )
                    val s = VoxelTerrainGenerator.RESOLUTION * VoxelTerrainGenerator.OBJECT_SCALE
                    notifyRegion(
                        r.x.toInt(), r.z.toInt(),
                        r.x.toInt() + s - 1, r.z.toInt() + s - 1,
                        r.y.toInt(), BlockType.BERRY
                    )
                }
            }
        }

        // --- Sapling growth (6 stages, species-specific shape) --------
        for (i in 0 until saplings.size) {
            val sp = saplings[i]
            if (sp.stage >= VoxelTerrainGenerator.SAPLING_MAX_STAGE) continue
            sp.age += dt
            if (sp.age >= VoxelTerrainGenerator.saplingStageSeconds(sp.stage)) {
                sp.age = 0f
                sp.stage++
                VoxelTerrainGenerator.placeSaplingStage(
                    w, sp.x, sp.z, sp.baseY, sp.style, sp.stage
                )
                // Growing trees green the surrounding ground as they expand
                val canopyR = VoxelTerrainGenerator.treeCanopyRadius(sp.style, sp.stage)
                spreadGrass(w, sp.x, sp.z, canopyR * 1.15f)
                val canopy = canopyR.toInt() + 4
                val headroom = w.sizeY - 1 - sp.baseY - VoxelTerrainGenerator.TREE_HEADROOM
                val trunkH = VoxelTerrainGenerator.treeTrunkHeight(
                    sp.style, sp.stage, sp.x, sp.z, headroom
                )
                val topY = sp.baseY + trunkH
                notifyRegion(
                    sp.x - canopy, sp.z - canopy,
                    sp.x + canopy, sp.z + canopy,
                    topY, BlockType.LEAVES_OAK
                )
                if (sp.node.alive) {
                    sp.node.amount = trunkH.toFloat()
                }
                if (sp.style == VoxelTerrainGenerator.TREE_OAK &&
                    sp.stage >= VoxelTerrainGenerator.SAPLING_MAX_STAGE
                ) {
                    sp.acornTimer = 4f + rng.nextFloat() * 4f
                }
                awardXp(15)
            }
        }

        // --- Mature oak trees drop acorns ------------------------------
        for (i in 0 until saplings.size) {
            val sp = saplings[i]
            if (sp.style != VoxelTerrainGenerator.TREE_OAK) continue
            if (sp.stage < VoxelTerrainGenerator.SAPLING_MAX_STAGE || !sp.node.alive) continue
            sp.acornTimer -= dt
            if (sp.acornTimer <= 0f) {
                sp.acornTimer = 10f + rng.nextFloat() * 6f
                dropAcorns(w, sp)
            }
        }

        // --- Clouds + fireflies ----------------------------------------
        for (i in 0 until clouds.size) {
            val c = clouds[i]
            c.x += c.speed * dt
            if (c.x > w.sizeX + 8f) c.x = -8f
        }
        for (i in 0 until fireflies.size) {
            val f = fireflies[i]
            f.phase += dt * f.speed * 2.2f
            f.x += sin(f.phase * 0.7f) * dt * 0.6f * scale
            f.z += cos(f.phase * 0.5f) * dt * 0.6f * scale
            f.y += sin(f.phase) * dt * 0.35f * scale
            val ground = w.walkSurfaceY(
                f.x.toInt().coerceIn(0, w.sizeX - 1),
                f.z.toInt().coerceIn(0, w.sizeZ - 1)
            )
            if (f.y < ground + 0.4f * scale || f.y > ground + 3.5f * scale) {
                f.y = ground + (0.8f + rng.nextFloat() * 1.2f) * scale
            }
        }

        captureSnapshot()
        val totalNs = System.nanoTime() - tickStartNs
        profTickCount++
        profTickNsSum += totalNs
        if (totalNs > profTickNsMax) profTickNsMax = totalNs
    }

    // ------------------------------------------------------------------
    // Oak acorns: fall, land on soil with open sky, grow a new oak
    // ------------------------------------------------------------------

    private fun dropAcorns(w: TerrainWorld, sp: Sapling) {
        val slots = MAX_ACORNS - acorns.size
        if (slots <= 0) return
        val count = (1 + rng.nextInt(2)).coerceAtMost(slots)
        val maxR = VoxelTerrainGenerator.treeCanopyRadius(
            VoxelTerrainGenerator.TREE_OAK, VoxelTerrainGenerator.SAPLING_MAX_STAGE
        )
        val acornHeadroom = w.sizeY - 1 - sp.baseY - VoxelTerrainGenerator.TREE_HEADROOM
        val trunkH = VoxelTerrainGenerator.treeTrunkHeight(
            VoxelTerrainGenerator.TREE_OAK,
            VoxelTerrainGenerator.SAPLING_MAX_STAGE,
            sp.x, sp.z, acornHeadroom
        )
        repeat(count) {
            val ang = rng.nextFloat() * 6.2831855f
            // Reach past the crown edge so some acorns land in open ground
            // instead of all dropping underneath the parent canopy.
            val dist = maxR * (0.60f + rng.nextFloat() * 0.60f)
            val ax = (sp.x + cos(ang) * dist).coerceIn(2f, w.sizeX - 3f)
            val az = (sp.z + sin(ang) * dist).coerceIn(2f, w.sizeZ - 3f)
            val ay = (sp.baseY + trunkH * (0.55f + rng.nextFloat() * 0.25f))
                .coerceAtMost((w.sizeY - 2).toFloat())
            acorns += Acorn(
                x = ax, y = ay, z = az,
                vy = 0f,
                vx = (rng.nextFloat() - 0.5f) * 2.5f,
                vz = (rng.nextFloat() - 0.5f) * 2.5f
            )
        }
    }

    private fun updateAcorns(w: TerrainWorld, dt: Float) {
        val it = acorns.iterator()
        while (it.hasNext()) {
            val a = it.next()
            if (!a.landed) {
                a.vy = (a.vy - ACORN_GRAVITY * dt).coerceAtLeast(-90f)
                a.x = (a.x + a.vx * dt).coerceIn(1f, (w.sizeX - 2).toFloat())
                a.z = (a.z + a.vz * dt).coerceIn(1f, (w.sizeZ - 2).toFloat())
                val ix = floor(a.x).toInt().coerceIn(1, w.sizeX - 2)
                val iz = floor(a.z).toInt().coerceIn(1, w.sizeZ - 2)
                val ground = acornGroundY(w, ix, iz, a.y.toInt().coerceAtMost(w.sizeY - 1))
                a.y += a.vy * dt
                if (a.y <= ground) {
                    a.y = ground.toFloat()
                    a.vy = 0f; a.vx = 0f; a.vz = 0f
                    a.landed = true
                    a.life = 0f
                } else {
                    continue
                }
            } else {
                a.life += dt
                if (a.life > ACORN_REST_SECONDS) {
                    it.remove()
                    continue
                }
                val ix = floor(a.x).toInt().coerceIn(1, w.sizeX - 2)
                val iz = floor(a.z).toInt().coerceIn(1, w.sizeZ - 2)
                val ground = acornGroundY(w, ix, iz, a.y.toInt().coerceAtMost(w.sizeY - 1))
                a.y = ground.toFloat()
            }
            val ix = floor(a.x).toInt().coerceIn(1, w.sizeX - 2)
            val iz = floor(a.z).toInt().coerceIn(1, w.sizeZ - 2)
            if (tryGerminateAcorn(w, ix, iz, a.y.toInt())) {
                it.remove()
            }
        }
    }

    /** Drop through foliage/water to the first solid ground surface below. */
    private fun acornGroundY(w: TerrainWorld, x: Int, z: Int, fromY: Int): Int {
        var y = fromY.coerceIn(0, w.sizeY - 1)
        while (y >= 0) {
            val b = w.getBlock(x, y, z)
            if (b != BlockType.AIR && !b.isFoliage && !b.isLiquid) return y + 1
            y--
        }
        return 1
    }

    private fun isAcornSoil(b: BlockType): Boolean = when (b) {
        BlockType.DIRT, BlockType.DIRT_DARK,
        BlockType.GRASS, BlockType.GRASS_LIGHT, BlockType.GRASS_FOREST -> true
        else -> false
    }

    /**
     * Germinate an acorn into a fresh oak sapling when it rests on soil and
     * the column above it is clear of blocks (not under a tree, roof, etc.).
     */
    private fun tryGerminateAcorn(w: TerrainWorld, ix: Int, iz: Int, groundTop: Int): Boolean {
        val soilY = groundTop - 1
        if (soilY < 0 || groundTop >= w.sizeY - 8) return false
        if (!isAcornSoil(w.getBlock(ix, soilY, iz))) return false
        // "Not under something": the whole column above the landing cell
        // must be open air (no canopy, roof, overhang, etc.).
        for (y in groundTop until w.sizeY) {
            if (w.getBlockId(ix, y, iz) != 0) return false
        }
        val style = VoxelTerrainGenerator.TREE_OAK
        VoxelTerrainGenerator.placeSaplingStage(w, ix, iz, groundTop, style, 0)
        spreadGrass(w, ix, iz, 6f)
        val headroom = w.sizeY - 1 - groundTop - VoxelTerrainGenerator.TREE_HEADROOM
        val node = ResourceNode(
            id = nextResourceId++,
            kind = ResourceKind.TREE,
            x = ix.toFloat(),
            y = groundTop.toFloat(),
            z = iz.toFloat(),
            amount = VoxelTerrainGenerator.treeTrunkHeight(
                style, 0, ix, iz, headroom
            ).toFloat()
        )
        resources += node
        saplings += Sapling(ix, iz, groundTop, style, node)
        val r = VoxelTerrainGenerator.treeCanopyRadius(style, 0).toInt() + 4
        notifyRegion(ix - r, iz - r, ix + r, iz + r, groundTop + 8, BlockType.LEAVES_OAK)
        awardXp(12)
        return true
    }

    private fun harvest(node: ResourceNode, kind: ResourceKind, fromX: Float, fromZ: Float) {
        if (!node.alive) return
        val w = gen.world
        val s = VoxelTerrainGenerator.RESOLUTION * VoxelTerrainGenerator.OBJECT_SCALE
        when (kind) {
            ResourceKind.BERRY, ResourceKind.CROP -> {
                node.alive = false
                node.amount = 0f
                val type = if (kind == ResourceKind.BERRY) BlockType.BERRY else BlockType.CROP
                VoxelTerrainGenerator.clearCluster(
                    w, node.x.toInt(), node.y.toInt(), node.z.toInt(), type
                )
                notifyRegion(
                    node.x.toInt(), node.z.toInt(),
                    node.x.toInt() + s - 1, node.z.toInt() + s - 1,
                    node.y.toInt(), BlockType.AIR
                )
            }
            ResourceKind.TREE -> {
                // Chop one block layer from the top of the trunk. The trunk
                // can sway a couple blocks, so cover a wider chop box.
                val half = VoxelTerrainGenerator.TREE_CHOP_HALF
                val tx = node.x.toInt() - half
                val tz = node.z.toInt() - half
                val chopW = half * 2
                val layer = (node.amount.toInt() - 1).coerceAtLeast(0)
                val ty = node.y.toInt() + layer
                node.amount -= 1f
                var chopped = false
                for (dx in 0 until chopW) {
                    for (dz in 0 until chopW) {
                        val bx = tx + dx
                        val bz = tz + dz
                        val b = w.getBlock(bx, ty, bz)
                        if (b == BlockType.WOOD || b == BlockType.WOOD_DARK) {
                            w.setBlock(bx, ty, bz, BlockType.AIR)
                            chopped = true
                        }
                    }
                }
                if (chopped) notifyRegion(tx, tz, tx + chopW - 1, tz + chopW - 1, ty, BlockType.AIR)
                if (node.amount <= 0f) {
                    node.alive = false
                }
            }
            else -> {
                node.amount -= 1f
                if (node.amount <= 0f) node.alive = false
            }
        }
    }

    /** Villager-built shelter: a neat hut placed on clear flat ground. */
    private fun placeHutBlock(x: Int, z: Int) {
        val w = gen.world
        val r = VoxelTerrainGenerator.HUT_HALF
        // Offset the hut beside the builder so nobody ends up inside walls
        val hx = x + r + 3
        val hz = z + r + 3
        if (hx < r + 2 || hx > w.sizeX - r - 3 || hz < r + 2 || hz > w.sizeZ - r - 3) return
        val baseY = w.walkSurfaceY(hx, hz).toInt()
        if (baseY <= 0 || baseY >= w.sizeY - VoxelTerrainGenerator.HUT_HEIGHT) return
        if (!VoxelTerrainGenerator.canPlaceHut(w, hx, baseY, hz)) return
        VoxelTerrainGenerator.placeHut(w, hx, baseY, hz)
        notifyRegion(hx - r, hz - r, hx + r, hz + r, baseY, BlockType.HUT_WALL)
        awardXp(25)
    }

    /** Award experience; level grows with sqrt-style thresholds (100·L(L-1)/2). */
    private fun awardXp(amount: Int) {
        if (amount <= 0) return
        xpValue += amount
        val lvl = ((1.0 + kotlin.math.sqrt(1.0 + 8.0 * xpValue / 100.0)) / 2.0)
            .toInt().coerceAtLeast(1)
        levelValue = lvl
        hudXpValue = xpValue
        hudLevelValue = levelValue
    }

    /** Tap interaction (non-create mode): nudge nearest entity or drop a berry bush. */
    fun interactAt(worldX: Float, worldZ: Float) {
        val w = gen.world
        val scale = OBJECT_RANGE_SCALE
        var bestV: VillagerAI? = null
        var bestD = 2.2f * scale
        villagers.forEach { v ->
            if (!v.isAlive) return@forEach
            val d = dist2(v.x, v.z, worldX, worldZ)
            if (d < bestD * bestD) {
                bestD = kotlin.math.sqrt(d)
                bestV = v
            }
        }
        bestV?.let {
            it.nudge((worldX - it.x) * 0.35f, (worldZ - it.z) * 0.35f)
            return
        }

        var bestA: AnimalAI? = null
        var bestAD = 2.2f * scale
        animals.forEach { a ->
            if (!a.isAlive) return@forEach
            val d = dist2(a.x, a.z, worldX, worldZ)
            if (d < bestAD * bestAD) {
                bestAD = kotlin.math.sqrt(d)
                bestA = a
            }
        }
        bestA?.let {
            it.nudge((worldX - it.x) * 0.4f, (worldZ - it.z) * 0.4f)
            return
        }

        // Drop a berry bush
        val s = VoxelTerrainGenerator.RESOLUTION * VoxelTerrainGenerator.OBJECT_SCALE
        val x = worldX.toInt().coerceIn(1, w.sizeX - 1 - s)
        val z = worldZ.toInt().coerceIn(1, w.sizeZ - 1 - s)
        val y = w.walkSurfaceY(x, z).toInt()
        if (w.isAir(x, y, z)) {
            VoxelTerrainGenerator.placeCluster(w, x, y, z, BlockType.BERRY)
            resources += ResourceNode(
                id = (90_000 + tick).toInt(),
                kind = ResourceKind.BERRY,
                x = x.toFloat(),
                z = z.toFloat(),
                y = y.toFloat()
            )
            notifyRegion(x, z, x + s - 1, z + s - 1, y, BlockType.BERRY)
        }
    }

    // ------------------------------------------------------------------
    // Snapshot + interpolation
    // ------------------------------------------------------------------

    private fun captureSnapshot() {
        // Swap prev/next pools (O(1)) so prev holds the previous tick's state
        // and next reuses the older snapshot objects for this tick.
        val oldPrevV = prevVillagers
        prevVillagers = nextVillagers
        nextVillagers = oldPrevV
        nextVillagers.clearCount()
        for (i in 0 until villagers.size) {
            val v = villagers[i]
            val s = nextVillagers.next()
            s.id = v.id
            s.x = v.x; s.y = v.y; s.z = v.z
            s.yaw = v.yaw
            s.state = v.state
            s.hunger = v.hunger; s.energy = v.energy; s.health = v.health
            s.moving = v.moving
            s.bobPhase = v.bobPhase
        }
        val oldPrevA = prevAnimals
        prevAnimals = nextAnimals
        nextAnimals = oldPrevA
        nextAnimals.clearCount()
        for (i in 0 until animals.size) {
            val a = animals[i]
            val s = nextAnimals.next()
            s.id = a.id
            s.kind = a.kind
            s.x = a.x; s.y = a.y; s.z = a.z
            s.yaw = a.yaw
            s.state = a.state
            s.health = a.health; s.hunger = a.hunger
            s.moving = a.moving
            s.hopPhase = a.hopPhase
            s.growth = a.growth
        }

        var aliveV = 0
        for (i in 0 until villagers.size) if (villagers[i].isAlive) aliveV++
        var aliveA = 0
        for (i in 0 until animals.size) if (animals[i].isAlive) aliveA++
        var trees = 0
        var food = 0f
        for (i in 0 until resources.size) {
            val r = resources[i]
            if (!r.alive) continue
            if (r.kind == ResourceKind.TREE) trees++
            else if (r.kind == ResourceKind.BERRY || r.kind == ResourceKind.CROP) food += r.amount
        }
        cachedFood = food
        hudTimeOfDayValue = timeOfDay
        hudVillagersValue = aliveV
        hudAnimalsValue = aliveA
        hudTreesValue = trees
        hudXpValue = xpValue
        hudLevelValue = levelValue
    }

    /**
     * Visual snapshot with interpolation between the last two ticks.
     * Reuses pooled mutable snapshots — no allocations in steady state.
     */
    fun snapshot(): SimSnapshot {
        val a = alpha
        snapVillagers.clearCount()
        val nv = nextVillagers.size
        val pv = prevVillagers.size
        for (i in 0 until nv) {
            val next = nextVillagers[i]
            val out = snapVillagers.next()
            out.id = next.id
            out.state = next.state
            out.hunger = next.hunger
            out.energy = next.energy
            out.health = next.health
            out.moving = next.moving
            val prev = if (i < pv) prevVillagers[i] else null
            if (prev == null || prev.id != next.id) {
                out.x = next.x; out.y = next.y; out.z = next.z
                out.yaw = next.yaw; out.bobPhase = next.bobPhase
            } else {
                out.x = SimTypes.lerp(prev.x, next.x, a)
                out.y = SimTypes.lerp(prev.y, next.y, a)
                out.z = SimTypes.lerp(prev.z, next.z, a)
                out.yaw = SimTypes.lerpAngle(prev.yaw, next.yaw, a)
                out.bobPhase = SimTypes.lerp(prev.bobPhase, next.bobPhase, a)
            }
        }
        snapAnimals.clearCount()
        val na = nextAnimals.size
        val pa = prevAnimals.size
        for (i in 0 until na) {
            val next = nextAnimals[i]
            val out = snapAnimals.next()
            out.id = next.id
            out.kind = next.kind
            out.state = next.state
            out.health = next.health
            out.hunger = next.hunger
            out.moving = next.moving
            out.growth = next.growth
            val prev = if (i < pa) prevAnimals[i] else null
            if (prev == null || prev.id != next.id) {
                out.x = next.x; out.y = next.y; out.z = next.z
                out.yaw = next.yaw; out.hopPhase = next.hopPhase
            } else {
                out.x = SimTypes.lerp(prev.x, next.x, a)
                out.y = SimTypes.lerp(prev.y, next.y, a)
                out.z = SimTypes.lerp(prev.z, next.z, a)
                out.yaw = SimTypes.lerpAngle(prev.yaw, next.yaw, a)
                out.hopPhase = SimTypes.lerp(prev.hopPhase, next.hopPhase, a)
            }
        }

        snapParticles.clearCount()
        // Falling element particles (create mode)
        for (i in 0 until elementParticles.size) {
            val p = elementParticles[i]
            val col = when (p.kind) {
                CreateElement.SAND -> sandColor
                CreateElement.DIRT -> dirtColor
                else -> waterColor
            }
            val grain = when (p.kind) {
                CreateElement.SAND -> 1.6f + p.brush * 0.55f
                CreateElement.DIRT -> 1.8f + p.brush * 0.62f
                else -> 2.2f + p.brush * 0.75f
            }
            val q = snapParticles.next()
            q.x = p.x; q.y = p.y; q.z = p.z
            q.r = col[0]; q.g = col[1]; q.b = col[2]
            q.a = 1f
            q.size = grain
        }
        // Fallen / falling acorns (mature oak trees)
        for (i in 0 until acorns.size) {
            val a2 = acorns[i]
            val q = snapParticles.next()
            q.x = a2.x; q.y = a2.y + 0.85f; q.z = a2.z
            q.r = 0.56f; q.g = 0.36f; q.b = 0.16f
            q.a = 1f
            q.size = 1.75f
        }
        // Campfire embers — small warm sparks above the fire block
        if (campfires.isNotEmpty()) {
            val now = (System.nanoTime() * 1e-9f)
            for (ci in 0 until campfires.size) {
                val c = campfires[ci]
                for (k in 0 until 4) {
                    val t = (now + k * 0.37f) % 1f
                    val rise = t * 10.8f
                    val flicker = 0.7f + 0.3f * kotlin.math.sin(t * 20f + k)
                    val q = snapParticles.next()
                    q.x = c.x + 0.5f + sin(t * 6f + k) * 0.96f
                    q.y = c.y + 1.1f + rise
                    q.z = c.z + 0.5f + cos(t * 5f + k) * 0.96f
                    q.r = 1f
                    q.g = 0.55f + 0.25f * flicker
                    q.b = 0.2f
                    q.a = (1f - t) * 0.85f
                    q.size = 0.96f + 0.84f * (1f - t)
                }
            }
        }
        // Fireflies (visible at dusk/night)
        val nf = nightFactor(timeOfDay)
        if (nf > 0.15f) {
            for (i in 0 until fireflies.size) {
                val f = fireflies[i]
                val twinkle = 0.5f + 0.5f * sin(f.phase * 3f)
                val q = snapParticles.next()
                q.x = f.x; q.y = f.y; q.z = f.z
                q.r = 0.85f; q.g = 0.95f; q.b = 0.55f
                q.a = nf * twinkle * 0.9f
                q.size = 0.72f + 0.48f * twinkle
            }
        }

        val snap = renderSnapshot
        snap.tick = tick
        snap.timeOfDay = timeOfDay
        snap.dayTint = cachedDayTint
        snap.villagers = snapVillagers
        snap.animals = snapAnimals
        snap.particles = snapParticles
        snap.campfires = campfires
        snap.treesAlive = hudTreesValue
        snap.foodAvailable = cachedFood
        snap.simSpeed = if (isPaused) 0f else simSpeed
        return snap
    }

    /** Direct cloud access for the renderer (GL thread only, no list copy). */
    val cloudCount: Int get() = clouds.size
    fun cloudAt(i: Int): Cloud = clouds[i]

    // ------------------------------------------------------------------
    // Day / night lighting
    // ------------------------------------------------------------------

    /** Jump the day cycle to bright noon (HUD time menu). */
    fun skipToDay() {
        timeOfDay = 0.5f
        updateDayTint(timeOfDay)
        hudTimeOfDayValue = timeOfDay
    }

    /** Jump the day cycle to deep night (HUD time menu). */
    fun skipToNight() {
        timeOfDay = 0.0f
        updateDayTint(timeOfDay)
        hudTimeOfDayValue = timeOfDay
    }

    private fun updateDayTint(phase: Float) {
        // phase 0=midnight 0.25=dawn 0.5=noon 0.75=dusk
        val sunAngle = (phase - 0.25f) * 2f * Math.PI.toFloat()
        val elevation = sin(sunAngle)
        val azimuth = cos(sunAngle)

        val daylight = SimTypes.smoothstep(((elevation + 0.12f) / 0.30f).coerceIn(0f, 1f))

        // Warm morning/evening vs cool noon
        val warm = 1f - kotlin.math.abs(elevation)
        val lightR = SimTypes.lerp(0.55f, 1f, daylight) * SimTypes.lerp(1f, 1.12f, warm)
        val lightG = SimTypes.lerp(0.58f, 0.98f, daylight) * SimTypes.lerp(1f, 0.92f, warm * 0.6f)
        val lightB = SimTypes.lerp(0.72f, 0.92f, daylight) * SimTypes.lerp(1.05f, 0.88f, warm)

        // Light direction: sun arcs across +X
        val lx = azimuth * 0.55f
        val ly = (elevation * 0.85f + 0.35f).coerceAtLeast(0.12f)
        val lz = sin(sunAngle * 0.7f) * 0.35f
        val llen = kotlin.math.sqrt(lx * lx + ly * ly + lz * lz).coerceAtLeast(0.001f)

        val ambient = 0.35f + 0.55f * daylight

        val skyR = SimTypes.lerp(0.08f, 0.72f, daylight) + warm * 0.08f
        val skyG = SimTypes.lerp(0.10f, 0.78f, daylight)
        val skyB = SimTypes.lerp(0.18f, 0.88f, daylight)

        val d = cachedDayTint
        d.lightDirX = lx / llen
        d.lightDirY = ly / llen
        d.lightDirZ = lz / llen
        d.lightColorR = lightR
        d.lightColorG = lightG
        d.lightColorB = lightB
        d.ambient = ambient
        d.dayPhase = phase
        d.skyTintR = skyR
        d.skyTintG = skyG
        d.skyTintB = skyB
    }

    private fun nightFactor(phase: Float): Float {
        val elevation = sin((phase - 0.25f) * 2f * Math.PI.toFloat())
        return SimTypes.smoothstep(((-elevation + 0.10f) / 0.28f).coerceIn(0f, 1f))
    }

    private fun dist2(x0: Float, z0: Float, x1: Float, z1: Float): Float {
        val dx = x1 - x0
        val dz = z1 - z0
        return dx * dx + dz * dz
    }

    // ------------------------------------------------------------------
    // Save / load (full world + ecosystem state)
    // ------------------------------------------------------------------

    /**
     * Serialize the entire simulation (terrain chunks, water cells, time, XP,
     * entities, resources, saplings, particles, clouds/fireflies) to [out].
     * [savedPaused] records the pre-save pause state so it survives loading.
     */
    fun writeStateTo(out: java.io.DataOutputStream, savedPaused: Boolean = isPaused) {
        out.writeInt(3) // payload version (3 = staged trees + acorns + farm lifecycle)
        out.writeLong(seed)
        val w = gen.world
        out.writeInt(w.sizeX)
        out.writeInt(w.sizeY)
        out.writeInt(w.sizeZ)
        out.writeInt(w.waterLevel)
        w.writeChunksTo(out)

        out.writeFloat(timeOfDay)
        out.writeLong(tick)
        out.writeInt(xpValue)
        out.writeInt(levelValue)
        out.writeInt(nextVillagerId)
        out.writeInt(nextAnimalId)
        out.writeInt(nextResourceId)
        out.writeFloat(simSpeed)
        out.writeBoolean(savedPaused)
        out.writeBoolean(ambienceSpawned)
        out.writeLong(rng.exportState())

        // Element particles
        out.writeInt(elementParticles.size)
        for (p in elementParticles) {
            out.writeFloat(p.x); out.writeFloat(p.y); out.writeFloat(p.z)
            out.writeFloat(p.vy)
            out.writeInt(p.kind.ordinal)
            out.writeInt(p.brush)
        }
        // Villagers
        out.writeInt(villagers.size)
        for (v in villagers) v.writeState(out)
        // Animals
        out.writeInt(animals.size)
        for (a in animals) a.writeState(out)
        // Resources
        out.writeInt(resources.size)
        for (r in resources) {
            out.writeInt(r.id)
            out.writeInt(r.kind.ordinal)
            out.writeFloat(r.x); out.writeFloat(r.y); out.writeFloat(r.z)
            out.writeFloat(r.amount)
            out.writeBoolean(r.alive)
        }
        // Saplings (reference resource nodes by id)
        out.writeInt(saplings.size)
        for (s in saplings) {
            out.writeInt(s.x); out.writeInt(s.z); out.writeInt(s.baseY)
            out.writeInt(s.style); out.writeInt(s.stage)
            out.writeFloat(s.age)
            out.writeFloat(s.acornTimer)
            out.writeInt(s.node.id)
        }
        // Acorns
        out.writeInt(acorns.size)
        for (a in acorns) {
            out.writeFloat(a.x); out.writeFloat(a.y); out.writeFloat(a.z)
            out.writeFloat(a.vy); out.writeFloat(a.vx); out.writeFloat(a.vz)
            out.writeBoolean(a.landed)
            out.writeFloat(a.life)
        }
        // Campfires
        out.writeInt(campfires.size)
        for (c in campfires) {
            out.writeFloat(c.x); out.writeFloat(c.y); out.writeFloat(c.z)
        }
        // Clouds
        out.writeInt(clouds.size)
        for (c in clouds) {
            out.writeFloat(c.x); out.writeFloat(c.z); out.writeFloat(c.y)
            out.writeFloat(c.scale); out.writeFloat(c.speed); out.writeFloat(c.seed)
        }
        // Fireflies
        out.writeInt(fireflies.size)
        for (f in fireflies) {
            out.writeFloat(f.x); out.writeFloat(f.y); out.writeFloat(f.z)
            out.writeFloat(f.phase); out.writeFloat(f.speed)
        }
        // Water cell sets
        val cellCount = waterCells.size
        out.writeInt(cellCount)
        if (cellCount > 0) {
            val buf = IntArray(cellCount)
            val n = waterCells.snapshotInto(buf)
            // Set may hash-collide less than size? snapshotInto returns exact count.
            out.writeInt(n)
            for (i in 0 until n) out.writeInt(buf[i])
        } else {
            out.writeInt(0)
        }
        val activeCount = activeWaterCells.size
        out.writeInt(activeCount)
        if (activeCount > 0) {
            val buf = IntArray(activeCount)
            val n = activeWaterCells.snapshotInto(buf)
            out.writeInt(n)
            for (i in 0 until n) out.writeInt(buf[i])
        } else {
            out.writeInt(0)
        }
    }

    /** Replace all current state with the save read from [inp]. */
    fun readStateFrom(inp: java.io.DataInputStream) {
        val version = inp.readInt()
        if (version !in 1..3) throw java.io.IOException("Unsupported save version $version")
        val newSeed = inp.readLong()
        val sx = inp.readInt()
        val sy = inp.readInt()
        val sz = inp.readInt()
        val waterLevel = inp.readInt()
        val w = TerrainWorld(sx, sy, sz)
        w.waterLevel = waterLevel
        w.readChunksFrom(inp)
        seed = newSeed
        gen = VoxelTerrainGenerator.GenerationResult(
            w, waterLevel, w.walkSurfaceY(sx / 2, sz / 2)
        )

        timeOfDay = inp.readFloat()
        tick = inp.readLong()
        xpValue = inp.readInt()
        levelValue = inp.readInt()
        nextVillagerId = inp.readInt()
        nextAnimalId = inp.readInt()
        nextResourceId = inp.readInt()
        simSpeed = inp.readFloat()
        isPaused = inp.readBoolean()
        ambienceSpawned = inp.readBoolean()
        rng.importState(inp.readLong())

        villagers.clear()
        animals.clear()
        resources.clear()
        saplings.clear()
        acorns.clear()
        campfires.clear()
        clouds.clear()
        fireflies.clear()
        elementParticles.clear()
        waterCells.clear()
        activeWaterCells.clear()
        waterTickAccum = 0f
        waterFlowSteps = 0
        waterGraceTimer = if (waterCells.size > 0) WATER_SETTLE_GRACE_SECONDS else 0f
        waterRecheckAccum = 0f
        accumulator = 0f
        alpha = 1f

        // Element particles
        val pCount = inp.readInt()
        repeat(pCount) {
            val x = inp.readFloat(); val y = inp.readFloat(); val z = inp.readFloat()
            val vy = inp.readFloat()
            val kindOrd = inp.readInt()
            val brush = inp.readInt()
            val kind = CreateElement.entries.getOrElse(kindOrd) { CreateElement.SAND }
            elementParticles += ElementParticle(x, y, z, vy, kind, brush)
        }
        // Villagers
        val vCount = inp.readInt()
        repeat(vCount) { villagers += VillagerAI.readState(inp, seed) }
        // Animals
        val aCount = inp.readInt()
        repeat(aCount) { animals += AnimalAI.readState(inp, seed, version) }
        // Resources
        val rCount = inp.readInt()
        val byId = HashMap<Int, ResourceNode>(rCount * 2 + 1)
        repeat(rCount) {
            val id = inp.readInt()
            val kindOrd = inp.readInt()
            val x = inp.readFloat(); val y = inp.readFloat(); val z = inp.readFloat()
            val amount = inp.readFloat()
            val alive = inp.readBoolean()
            val kind = ResourceKind.entries.getOrElse(kindOrd) { ResourceKind.TREE }
            val node = ResourceNode(id, kind, x, z, y, amount, alive)
            resources += node
            byId[id] = node
        }
        // Saplings
        val sCount = inp.readInt()
        repeat(sCount) {
            val x = inp.readInt(); val z = inp.readInt(); val baseY = inp.readInt()
            val style = inp.readInt(); val stage = inp.readInt()
            val age = inp.readFloat()
            val acornTimer = if (version >= 2) inp.readFloat() else 0f
            val nodeId = inp.readInt()
            val node = byId[nodeId]
            if (node != null) {
                val sp = Sapling(x, z, baseY, style, node)
                sp.stage = stage
                sp.age = age
                sp.acornTimer = acornTimer
                saplings += sp
            }
        }
        // Acorns (v2+)
        if (version >= 2) {
            val acCount = inp.readInt()
            repeat(acCount) {
                val x = inp.readFloat(); val y = inp.readFloat(); val z = inp.readFloat()
                val vy = inp.readFloat(); val vx = inp.readFloat(); val vz = inp.readFloat()
                val landed = inp.readBoolean()
                val life = inp.readFloat()
                acorns += Acorn(x, y, z, vy, vx, vz, landed, life)
            }
        }
        // Campfires
        val cCount = inp.readInt()
        repeat(cCount) {
            val x = inp.readFloat(); val y = inp.readFloat(); val z = inp.readFloat()
            campfires += Vec3(x, y, z)
        }
        // Clouds
        val clCount = inp.readInt()
        repeat(clCount) {
            val x = inp.readFloat(); val z = inp.readFloat(); val y = inp.readFloat()
            val scale = inp.readFloat(); val speed = inp.readFloat(); val cseed = inp.readFloat()
            clouds += Cloud(x, z, y, scale, speed, cseed)
        }
        // Fireflies
        val fCount = inp.readInt()
        repeat(fCount) {
            val x = inp.readFloat(); val y = inp.readFloat(); val z = inp.readFloat()
            val phase = inp.readFloat(); val speed = inp.readFloat()
            fireflies += Firefly(x, y, z, phase, speed)
        }
        // Water cells
        inp.readInt() // declared count
        val wc = inp.readInt()
        repeat(wc) { waterCells.add(inp.readInt()) }
        inp.readInt() // declared active count
        val ac = inp.readInt()
        repeat(ac) { activeWaterCells.add(inp.readInt()) }

        gridsConfigured = false
        updateDayTint(timeOfDay)
        captureSnapshot()
    }

    /** Convenience for HUD. */
    val currentTick: Long get() = tick
    val villagerCount: Int get() = villagers.count { it.isAlive }
    val animalCount: Int get() = animals.count { it.isAlive }

    /** Thread-safe HUD reads (safe from the UI thread while the GL thread ticks). */
    val hudTimeOfDay: Float get() = hudTimeOfDayValue
    val hudVillagers: Int get() = hudVillagersValue
    val hudAnimals: Int get() = hudAnimalsValue
    val hudTrees: Int get() = hudTreesValue
    val hudXp: Int get() = hudXpValue
    val hudLevel: Int get() = hudLevelValue
}
