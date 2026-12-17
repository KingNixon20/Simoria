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
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fixed-tick ecosystem simulation for the floating voxel diorama.
 *
 * - Deterministic tick loop (default 16 Hz) with visual interpolation at 60 FPS
 * - Villager + animal survival AI
 * - Day / night lighting tint
 * - Dynamic resource harvesting (berries, trees, crops)
 * - Campfire embers, drifting clouds, and night fireflies
 *
 * Pure Kotlin — safe to unit-test. Terrain mutation callbacks notify the
 * renderer to rebuild mesh sections.
 */
class EcosystemSimulation(
    seed: Long = System.nanoTime()
) {
    companion object {
        const val DEFAULT_TICK_HZ = 16
        const val DEFAULT_ISLAND = 28
        const val DEFAULT_HEIGHT = 16
        /** Full day length in simulation seconds. */
        const val DAY_LENGTH_SECONDS = 120f
    }

    data class TerrainMutated(val x: Int, val y: Int, val z: Int, val block: BlockType)

    var simSpeed: Float = 1f
    var isPaused: Boolean = false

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

    private val terrainListeners = ArrayList<(TerrainMutated) -> Unit>()

    private var tick: Long = 0
    private var timeOfDay: Float = 0.28f // start mid-morning
    private var accumulator: Float = 0f

    // Interpolation buffers
    private var prevVillagers: List<VillagerSnapshot> = emptyList()
    private var nextVillagers: List<VillagerSnapshot> = emptyList()
    private var prevAnimals: List<AnimalSnapshot> = emptyList()
    private var nextAnimals: List<AnimalSnapshot> = emptyList()
    private var alpha: Float = 1f

    private val rng = RngLite(seed xor 0xA5A5A5A5L)

    data class Cloud(var x: Float, var z: Float, var y: Float, var scale: Float, var speed: Float, var seed: Float)
    data class Firefly(var x: Float, var y: Float, var z: Float, var phase: Float, var speed: Float)

    init {
        populateFromGeneration()
        spawnAmbience()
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
        populateFromGeneration()
        spawnAmbience()
        tick = 0
        captureSnapshot()
        prevVillagers = nextVillagers
        prevAnimals = nextAnimals
    }

    private fun populateFromGeneration() {
        val w = gen.world
        val cx = w.centerX
        val cz = w.centerZ

        // Resources from generation
        gen.resources.forEachIndexed { i, p ->
            resources += ResourceNode(
                id = i,
                kind = when (p.kind) {
                    VoxelTerrainGenerator.ResourcePatch.Kind.BERRY -> ResourceKind.BERRY
                    VoxelTerrainGenerator.ResourcePatch.Kind.CROP -> ResourceKind.CROP
                    VoxelTerrainGenerator.ResourcePatch.Kind.ROCK -> ResourceKind.ROCK
                },
                x = p.x.toFloat(),
                z = p.z.toFloat(),
                y = p.y.toFloat(),
                amount = 1f
            )
        }

        // Trees as harvestable nodes
        gen.trees.forEachIndexed { i, t ->
            resources += ResourceNode(
                id = 10_000 + i,
                kind = ResourceKind.TREE,
                x = t.x.toFloat(),
                z = t.z.toFloat(),
                y = t.baseY.toFloat(),
                amount = t.trunkHeight.toFloat()
            )
        }

        // Campfires from world scan (generation places at least one)
        for (y in 0 until w.sizeY) {
            for (z in 0 until w.sizeZ) {
                for (x in 0 until w.sizeX) {
                    if (w.getBlock(x, y, z) == BlockType.CAMPFIRE) {
                        campfires += Vec3(x.toFloat(), y.toFloat(), z.toFloat())
                    }
                }
            }
        }

        // Villagers
        val villagerCount = 5
        repeat(villagerCount) { i ->
            val ang = i * 2.1f
            val rad = 4f + rng.nextFloat() * 4f
            val vx = cx + cos(ang) * rad
            val vz = cz + sin(ang) * rad
            val vy = w.walkSurfaceY(vx.toInt().coerceIn(0, w.sizeX - 1), vz.toInt().coerceIn(0, w.sizeZ - 1))
            villagers += VillagerAI(i, vx, vz, vy, RngLite(seed + i * 97L))
        }

        // Animals
        val animalSpecs = listOf(
            AnimalKind.SHEEP, AnimalKind.SHEEP, AnimalKind.SHEEP,
            AnimalKind.DEER, AnimalKind.DEER,
            AnimalKind.WOLF,
            AnimalKind.FOX
        )
        animalSpecs.forEachIndexed { i, kind ->
            val ang = i * 1.7f + 0.4f
            val rad = 6f + rng.nextFloat() * 5f
            val ax = cx + cos(ang) * rad
            val az = cz + sin(ang) * rad
            val ay = w.walkSurfaceY(ax.toInt().coerceIn(0, w.sizeX - 1), az.toInt().coerceIn(0, w.sizeZ - 1))
            animals += AnimalAI(i, kind, ax, az, ay, RngLite(seed + 4000L + i * 31L))
        }
    }

    private fun spawnAmbience() {
        clouds.clear()
        fireflies.clear()
        val w = gen.world
        repeat(7) { i ->
            clouds += Cloud(
                x = rng.nextFloat() * w.sizeX,
                z = rng.nextFloat() * w.sizeZ,
                y = w.sizeY * (0.85f + rng.nextFloat() * 0.25f),
                scale = 1.2f + rng.nextFloat() * 2.2f,
                speed = 0.25f + rng.nextFloat() * 0.45f,
                seed = rng.nextFloat() * 100f
            )
        }
        repeat(18) { i ->
            fireflies += Firefly(
                x = rng.nextFloat() * w.sizeX,
                y = w.walkSurfaceY(
                    rng.nextFloat().toInt().coerceIn(0, w.sizeX - 1),
                    0
                ) + 0.5f + rng.nextFloat() * 1.5f,
                z = rng.nextFloat() * w.sizeZ,
                phase = rng.nextFloat() * 6.28f,
                speed = 0.4f + rng.nextFloat() * 0.8f
            )
        }
    }

    fun addTerrainListener(l: (TerrainMutated) -> Unit) {
        terrainListeners += l
    }

    fun clearTerrainListeners() {
        terrainListeners.clear()
    }

    // ------------------------------------------------------------------
    // Tick loop
    // ------------------------------------------------------------------

    /**
     * Advance simulation by wall-clock [dtSeconds] using a fixed timestep.
     * Call from the render loop; safe at 60 FPS.
     */
    fun update(dtSeconds: Float) {
        if (isPaused) {
            alpha = 1f
            return
        }
        val scaled = (dtSeconds * simSpeed).coerceIn(0f, 0.1f)
        val step = 1f / DEFAULT_TICK_HZ
        accumulator += scaled
        var guard = 0
        while (accumulator >= step && guard < 8) {
            tickOnce(step)
            accumulator -= step
            guard++
        }
        alpha = (accumulator / step).coerceIn(0f, 1f)
    }

    private fun tickOnce(dt: Float) {
        tick++
        timeOfDay = (timeOfDay + dt / DAY_LENGTH_SECONDS) % 1f

        val w = gen.world
        val cx = w.centerX
        val cz = w.centerZ
        val bounds = minOf(w.sizeX, w.sizeZ) * 0.46f

        // Predators nearby? (for villager flee)
        val predatorXZ = animals.filter { it.isAlive && !it.isHerbivore }
            .map { it.x to it.z }
        val herbivores = animals.filter { it.isAlive && it.isHerbivore }

        // --- Villagers -------------------------------------------------
        villagers.forEach { v ->
            val threatened = predatorXZ.any { (px, pz) ->
                val dx = px - v.x
                val dz = pz - v.z
                dx * dx + dz * dz < 20f
            }
            val camp = campfires.firstOrNull()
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
                onHarvest = { node, kind ->
                    harvest(node, kind, v.x, v.z)
                },
                onPlaceBlock = { bx, bz ->
                    placeHutBlock(bx, bz)
                }
            )
        }

        // --- Animals ----------------------------------------------------
        val threatPositions = villagers.filter { it.isAlive && it.state == SimTypes.VillagerState.WANDER }
            .map { it.x to it.z } +
            villagers.filter { it.state == SimTypes.VillagerState.CHOP_WOOD }.map { it.x to it.z }

        animals.forEach { a ->
            val mates = animals.filter { it.kind == a.kind && it.isAlive }
            val prey = if (a.isHerbivore) emptyList() else herbivores
            a.update(
                dt = dt,
                centerX = cx,
                centerZ = cz,
                worldBounds = bounds,
                herdMates = mates,
                threatsXZ = if (a.isHerbivore) threatPositions else emptyList(),
                prey = prey,
                onAttack = { victim ->
                    victim.health = (victim.health - 0.45f).coerceAtLeast(0f)
                }
            )
        }

        // --- Resources regen -------------------------------------------
        if (tick % 200L == 0L) {
            resources.forEach { r ->
                if (!r.alive && r.kind == ResourceKind.BERRY) {
                    r.alive = true
                    r.amount = 1f
                    w.setBlock(r.x.toInt(), r.y.toInt(), r.z.toInt(), BlockType.BERRY)
                    terrainListeners.forEach {
                        it(TerrainMutated(r.x.toInt(), r.y.toInt(), r.z.toInt(), BlockType.BERRY))
                    }
                }
            }
        }

        // --- Clouds + fireflies ----------------------------------------
        clouds.forEach { c ->
            c.x += c.speed * dt * 1.6f
            if (c.x > w.sizeX + 4f) c.x = -4f
        }
        val night = nightFactor(timeOfDay)
        fireflies.forEach { f ->
            f.phase += dt * f.speed * 2.2f
            f.x += sin(f.phase * 0.7f) * dt * 0.6f
            f.z += cos(f.phase * 0.5f) * dt * 0.6f
            f.y += sin(f.phase) * dt * 0.35f
            val ground = w.walkSurfaceY(
                f.x.toInt().coerceIn(0, w.sizeX - 1),
                f.z.toInt().coerceIn(0, w.sizeZ - 1)
            )
            if (f.y < ground + 0.4f || f.y > ground + 3.5f) {
                f.y = ground + 0.8f + rng.nextFloat() * 1.2f
            }
        }

        captureSnapshot()
    }

    private fun harvest(node: ResourceNode, kind: ResourceKind, fromX: Float, fromZ: Float) {
        if (!node.alive) return
        val w = gen.world
        when (kind) {
            ResourceKind.BERRY, ResourceKind.CROP -> {
                node.alive = false
                node.amount = 0f
                w.setBlock(node.x.toInt(), node.y.toInt(), node.z.toInt(), BlockType.AIR)
                terrainListeners.forEach {
                    it(TerrainMutated(node.x.toInt(), node.y.toInt(), node.z.toInt(), BlockType.AIR))
                }
            }
            ResourceKind.TREE -> {
                node.amount -= 1f
                // Chop a wood block from the trunk
                val tx = node.x.toInt()
                val tz = node.z.toInt()
                val ty = node.y.toInt() + node.amount.toInt().coerceAtLeast(0)
                if (w.getBlock(tx, ty, tz) == BlockType.WOOD || w.getBlock(tx, ty, tz) == BlockType.WOOD_DARK) {
                    w.setBlock(tx, ty, tz, BlockType.AIR)
                    terrainListeners.forEach { it(TerrainMutated(tx, ty, tz, BlockType.AIR)) }
                }
                if (node.amount <= 0f) {
                    node.alive = false
                    // drop leaves to dirt-ish so the stump remains readable
                }
            }
            else -> {
                node.amount -= 1f
                if (node.amount <= 0f) node.alive = false
            }
        }
    }

    private fun placeHutBlock(x: Int, z: Int) {
        val w = gen.world
        val y = w.walkSurfaceY(x.coerceIn(0, w.sizeX - 1), z.coerceIn(0, w.sizeZ - 1)).toInt()
        if (y <= 0 || y >= w.sizeY - 1) return
        if (!w.isAir(x, y, z)) return
        val block = if (rng.nextFloat() < 0.65f) BlockType.HUT_WALL else BlockType.HUT_ROOF
        w.setBlock(x, y, z, block)
        terrainListeners.forEach { it(TerrainMutated(x, y, z, block)) }
    }

    /** Tap interaction: nudge nearest entity or drop a berry resource. */
    fun interactAt(worldX: Float, worldZ: Float) {
        val w = gen.world
        var bestV: VillagerAI? = null
        var bestD = 2.2f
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
        var bestAD = 2.2f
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
        val x = worldX.toInt().coerceIn(1, w.sizeX - 2)
        val z = worldZ.toInt().coerceIn(1, w.sizeZ - 2)
        val y = w.walkSurfaceY(x, z).toInt()
        if (w.isAir(x, y, z)) {
            w.setBlock(x, y, z, BlockType.BERRY)
            resources += ResourceNode(
                id = (90_000 + tick).toInt(),
                kind = ResourceKind.BERRY,
                x = x.toFloat(),
                z = z.toFloat(),
                y = y.toFloat()
            )
            terrainListeners.forEach { it(TerrainMutated(x, y, z, BlockType.BERRY)) }
        }
    }

    // ------------------------------------------------------------------
    // Snapshot + interpolation
    // ------------------------------------------------------------------

    private fun captureSnapshot() {
        prevVillagers = nextVillagers
        prevAnimals = nextAnimals

        nextVillagers = villagers.map {
            VillagerSnapshot(
                id = it.id,
                x = it.x,
                y = it.y,
                z = it.z,
                yaw = it.yaw,
                state = it.state,
                hunger = it.hunger,
                energy = it.energy,
                health = it.health,
                moving = it.moving,
                bobPhase = it.bobPhase
            )
        }
        nextAnimals = animals.map {
            AnimalSnapshot(
                id = it.id,
                kind = it.kind,
                x = it.x,
                y = it.y,
                z = it.z,
                yaw = it.yaw,
                state = it.state,
                health = it.health,
                hunger = it.hunger,
                moving = it.moving,
                hopPhase = it.hopPhase
            )
        }
    }

    /**
     * Visual snapshot with interpolation between the last two ticks.
     * [alpha] is managed internally; expose via [update].
     */
    fun snapshot(): SimSnapshot {
        val a = alpha
        val vInterp = nextVillagers.mapIndexed { i, next ->
            val prev = prevVillagers.getOrNull(i)
            if (prev == null || prev.id != next.id) next
            else next.copy(
                x = SimTypes.lerp(prev.x, next.x, a),
                y = SimTypes.lerp(prev.y, next.y, a),
                z = SimTypes.lerp(prev.z, next.z, a),
                yaw = SimTypes.lerpAngle(prev.yaw, next.yaw, a),
                bobPhase = SimTypes.lerp(prev.bobPhase, next.bobPhase, a)
            )
        }
        val aInterp = nextAnimals.mapIndexed { i, next ->
            val prev = prevAnimals.getOrNull(i)
            if (prev == null || prev.id != next.id) next
            else next.copy(
                x = SimTypes.lerp(prev.x, next.x, a),
                y = SimTypes.lerp(prev.y, next.y, a),
                z = SimTypes.lerp(prev.z, next.z, a),
                yaw = SimTypes.lerpAngle(prev.yaw, next.yaw, a),
                hopPhase = SimTypes.lerp(prev.hopPhase, next.hopPhase, a)
            )
        }

        val particles = buildList {
            // Campfire embers
            campfires.forEach { c ->
                repeat(4) { i ->
                    val t = (System.nanoTime() * 1e-9f + i * 0.37f) % 1f
                    val rise = t * 1.4f
                    val flicker = 0.7f + 0.3f * kotlin.math.sin(t * 20f + i)
                    add(
                        SimTypes.ParticleSnapshot(
                            x = c.x + 0.5f + sin(t * 6f + i) * 0.18f,
                            y = c.y + 1f + rise,
                            z = c.z + 0.5f + cos(t * 5f + i) * 0.18f,
                            r = 1f,
                            g = 0.55f + 0.25f * flicker,
                            b = 0.2f,
                            a = (1f - t) * 0.85f,
                            size = 0.12f + 0.1f * (1f - t)
                        )
                    )
                }
            }
            // Fireflies (visible at dusk/night)
            val nf = nightFactor(timeOfDay)
            if (nf > 0.15f) {
                fireflies.forEach { f ->
                    val twinkle = 0.5f + 0.5f * sin(f.phase * 3f)
                    add(
                        SimTypes.ParticleSnapshot(
                            x = f.x,
                            y = f.y,
                            z = f.z,
                            r = 0.85f,
                            g = 0.95f,
                            b = 0.55f,
                            a = nf * twinkle * 0.9f,
                            size = 0.1f + 0.05f * twinkle
                        )
                    )
                }
            }
        }

        val food = resources.filter { it.alive && (it.kind == ResourceKind.BERRY || it.kind == ResourceKind.CROP) }
            .sumOf { it.amount.toDouble() }.toFloat()

        return SimSnapshot(
            tick = tick,
            timeOfDay = timeOfDay,
            dayTint = dayTint(timeOfDay),
            villagers = vInterp,
            animals = aInterp,
            particles = particles,
            campfires = campfires.toList(),
            treesAlive = resources.count { it.kind == ResourceKind.TREE && it.alive },
            foodAvailable = food,
            simSpeed = if (isPaused) 0f else simSpeed
        )
    }

    fun cloudList(): List<Cloud> = clouds.toList()

    // ------------------------------------------------------------------
    // Day / night lighting
    // ------------------------------------------------------------------

    fun dayTint(phase: Float): DayTint {
        // phase 0=midnight 0.25=dawn 0.5=noon 0.75=dusk
        val sunAngle = (phase - 0.25f) * 2f * Math.PI.toFloat()
        val elevation = sin(sunAngle)
        val azimuth = cos(sunAngle)

        val daylight = SimTypes.smoothstep(
            SimTypes.lerp(-0.15f, 0.25f, elevation * 0.5f + 0.5f)
        )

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

        return DayTint(
            lightDirX = lx / llen,
            lightDirY = ly / llen,
            lightDirZ = lz / llen,
            lightColorR = lightR,
            lightColorG = lightG,
            lightColorB = lightB,
            ambient = ambient,
            dayPhase = phase,
            skyTintR = skyR,
            skyTintG = skyG,
            skyTintB = skyB
        )
    }

    private fun nightFactor(phase: Float): Float {
        val elevation = sin((phase - 0.25f) * 2f * Math.PI.toFloat())
        return (1f - SimTypes.smoothstep(SimTypes.lerp(-0.1f, 0.2f, elevation))).coerceIn(0f, 1f)
    }

    private fun dist2(x0: Float, z0: Float, x1: Float, z1: Float): Float {
        val dx = x1 - x0
        val dz = z1 - z0
        return dx * dx + dz * dz
    }

    /** Convenience for HUD. */
    val currentTick: Long get() = tick
    val villagerCount: Int get() = villagers.count { it.isAlive }
    val animalCount: Int get() = animals.count { it.isAlive }
}
