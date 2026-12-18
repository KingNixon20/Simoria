package com.simoria.world

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Seeded procedural voxel terrain generator for a large floating island.
 *
 *  - World is [COARSE_SIZE] coarse cells per axis at [RESOLUTION] fine blocks
 *    per cell → 176×48×176 fine blocks (~10× the previous area).
 *  - Three biomes driven by a low-frequency climate field:
 *      DESERT — sand, sandstone strata, cacti, desert blooms, rare acacia trees
 *      MEADOW — lush grass, flowers, tall grass, berry bushes, crops, olive/amber trees
 *      FOREST — dark grass, dense pines, berry bushes, flowers
 *    plus SHORE and PEAK (rock / snow) elevation bands.
 *  - Multi-octave value noise hills + wandering lake basins.
 *  - Soft circular island falloff (steep cut-away rim).
 *  - Layered strata (bedrock → stone/sandstone → dirt/sand → surface block).
 *
 * Everything is deterministic for a given [seed].
 */
class VoxelTerrainGenerator(
    val seed: Long = System.nanoTime()
) {
    enum class Biome { SHORE, MEADOW, FOREST, DESERT, PEAK }

    data class TreeSpec(
        val x: Int,
        val z: Int,
        val baseY: Int,
        val trunkHeight: Int,
        val style: Style
    ) {
        enum class Style { PINE, OLIVE, AMBER }
    }

    data class ResourcePatch(
        val x: Int,
        val y: Int,
        val z: Int,
        val kind: Kind
    ) {
        enum class Kind { BERRY, CROP, ROCK }
    }

    data class GenerationResult(
        val world: TerrainWorld,
        val trees: List<TreeSpec>,
        val resources: List<ResourcePatch>,
        val waterLevel: Int,
        /** Per-column biome map, indexed [z][x] at fine-block resolution. */
        val biomes: Array<Array<Biome>>
    ) {
        fun biomeAt(x: Float, z: Float): Biome {
            val ix = x.toInt().coerceIn(0, world.sizeX - 1)
            val iz = z.toInt().coerceIn(0, world.sizeZ - 1)
            return biomes[iz][ix]
        }
    }

    fun generate(
        sizeX: Int = DEFAULT_SIZE,
        sizeY: Int = DEFAULT_HEIGHT,
        sizeZ: Int = DEFAULT_SIZE,
        islandRadius: Float = min(sizeX, sizeZ) * 0.46f
    ): GenerationResult {
        val world = TerrainWorld(sizeX, sizeY, sizeZ)
        val noise = SeededNoise(seed)
        val s = RESOLUTION
        val sf = s.toFloat()
        val waterLevel = (sizeY * 0.17f).toInt().coerceIn(3, sizeY - 4)
        world.waterLevel = waterLevel

        val heights = Array(sizeZ) { IntArray(sizeX) }
        val hills = Array(sizeZ) { FloatArray(sizeX) }
        val climate = Array(sizeZ) { FloatArray(sizeX) }
        val biome = Array(sizeZ) { Array(sizeX) { Biome.MEADOW } }

        val cx = (sizeX - 1) * 0.5f
        val cz = (sizeZ - 1) * 0.5f

        // Relief above the water line at full falloff, in fine blocks.
        val hillAmp = HILL_AMPLITUDE * sf
        val peakLine = waterLevel + (hillAmp * 0.62f).toInt()
        val snowLine = waterLevel + (hillAmp * 0.72f).toInt()

        // --- Height field + climate + island falloff -----------------------
        for (z in 0 until sizeZ) {
            for (x in 0 until sizeX) {
                val dx = x - cx
                val dz = z - cz
                val dist = sqrt(dx * dx + dz * dz)
                val falloff = smoothstep(islandRadius, islandRadius * 0.55f, dist)

                val nx = x / sf
                val nz = z / sf
                val base = noise.fbm(nx * 0.06f, nz * 0.06f, octaves = 4) // 0..1
                val ridges = 1f - abs(noise.fbm(nx * 0.045f + 40f, nz * 0.045f - 17f, 3) * 2f - 1f)
                val hill = base * 0.72f + ridges * 0.28f

                // Rolling lake / pond basins
                val lakeField = noise.fbm(nx * 0.07f - 12f, nz * 0.07f + 8f, 2)
                val lakeMask = smoothstep(0.45f, 0.60f, lakeField)

                var h = (waterLevel - 1) +
                    (hill * hillAmp * falloff - lakeMask * 3.2f * sf * falloff).toInt()
                if (falloff < 0.22f) {
                    // Steep cut-away rim → low cliffs into bedrock
                    h = min(h, waterLevel - 2 * s + (falloff * 8f * sf).toInt())
                }
                h = h.coerceIn(1, sizeY - 3)
                heights[z][x] = h
                hills[z][x] = hill
                // Low-frequency climate field → three broad biome regions
                climate[z][x] = noise.fbm(nx * 0.034f + 31f, nz * 0.034f - 57f, 2)
            }
        }

        // Split the climate field into equal thirds by value (over land columns
        // only) so every seed gets balanced desert / meadow / forest regions.
        var landCount = 0
        for (z in 0 until sizeZ) for (x in 0 until sizeX) {
            if (heights[z][x] > waterLevel) landCount++
        }
        val sortedClimate = FloatArray(landCount)
        var ci = 0
        for (z in 0 until sizeZ) for (x in 0 until sizeX) {
            if (heights[z][x] > waterLevel) sortedClimate[ci++] = climate[z][x]
        }
        sortedClimate.sort()
        val climateLo = if (landCount >= 3) sortedClimate[landCount / 3] else 0.4f
        val climateHi = if (landCount >= 3) sortedClimate[(landCount * 2) / 3] else 0.6f

        for (z in 0 until sizeZ) {
            for (x in 0 until sizeX) {
                val h = heights[z][x]
                val hill = hills[z][x]
                val region = when {
                    climate[z][x] < climateLo -> Biome.DESERT
                    climate[z][x] > climateHi -> Biome.FOREST
                    else -> Biome.MEADOW
                }
                biome[z][x] = when {
                    h <= waterLevel -> Biome.SHORE
                    h >= peakLine && hill > 0.6f -> Biome.PEAK
                    else -> region
                }
            }
        }

        // --- Fill columns with strata --------------------------------------
        for (z in 0 until sizeZ) {
            for (x in 0 until sizeX) {
                val dx = x - cx
                val dz = z - cz
                val dist = sqrt(dx * dx + dz * dz)
                if (dist > islandRadius * 1.08f) continue // outside island → air

                val h = heights[z][x]
                val b = biome[z][x]
                for (y in 0..h) {
                    val type = when {
                        y == 0 -> BlockType.BEDROCK
                        y < h - 3 * s -> when {
                            b == Biome.DESERT && y > h - 7 * s -> BlockType.SANDSTONE
                            noise.hash(x, y, z) < 0.08f -> BlockType.STONE_DARK
                            else -> BlockType.STONE
                        }
                        y < h -> when (b) {
                            Biome.SHORE -> BlockType.DIRT_DARK
                            Biome.DESERT -> BlockType.SAND
                            else -> BlockType.DIRT
                        }
                        y == h -> when (b) {
                            Biome.SHORE -> if (h < waterLevel) BlockType.DIRT_DARK else BlockType.SAND
                            Biome.DESERT -> BlockType.SAND
                            Biome.FOREST -> BlockType.GRASS_FOREST
                            Biome.PEAK -> if (h >= snowLine) BlockType.SNOW else BlockType.STONE
                            Biome.MEADOW ->
                                if (noise.hash(x, 99, z) < 0.22f) BlockType.GRASS_LIGHT else BlockType.GRASS
                        }
                        else -> BlockType.AIR
                    }
                    world.setBlock(x, y, z, type)
                }

                // Water fill up to waterLevel in basins
                if (h < waterLevel) {
                    for (y in (h + 1)..waterLevel) {
                        world.setBlock(x, y, z, BlockType.WATER)
                    }
                }
            }
        }

        // --- Vegetation & props --------------------------------------------
        val trees = mutableListOf<TreeSpec>()
        val resources = mutableListOf<ResourcePatch>()
        val rng = Rng(seed xor 0x5DEECE66DL)

        for (z in 1 until sizeZ - 1) {
            for (x in 1 until sizeX - 1) {
                val h = heights[z][x]
                val b = biome[z][x]
                val surface = world.getBlock(x, h, z)
                if (surface == BlockType.AIR || surface == BlockType.WATER) continue

                val r = rng.nextFloat()
                when (b) {
                    Biome.FOREST -> when {
                        r < 0.024f && h < sizeY - 10 * s -> {
                            val style = if (rng.nextFloat() < 0.78f) {
                                TreeSpec.Style.PINE
                            } else {
                                TreeSpec.Style.OLIVE
                            }
                            placeTreeAt(world, trees, x, h + 1, z, style, s, rng)
                        }
                        r < 0.028f -> plantBerry(world, resources, x, h + 1, z, s)
                        r < 0.040f -> placeCluster(world, x, h + 1, z, BlockType.TALL_GRASS, s)
                        r < 0.046f -> plantFlower(world, x, h + 1, z, s, rng)
                    }
                    Biome.MEADOW -> when {
                        r < 0.006f && h < sizeY - 10 * s -> {
                            val style = if (rng.nextFloat() < 0.45f) {
                                TreeSpec.Style.OLIVE
                            } else {
                                TreeSpec.Style.AMBER
                            }
                            placeTreeAt(world, trees, x, h + 1, z, style, s, rng)
                        }
                        r < 0.010f -> plantBerry(world, resources, x, h + 1, z, s)
                        r < 0.030f -> placeCluster(world, x, h + 1, z, BlockType.TALL_GRASS, s)
                        r < 0.050f -> plantFlower(world, x, h + 1, z, s, rng)
                        r < 0.053f -> plantCrop(world, resources, x, h + 1, z, s)
                    }
                    Biome.DESERT -> when {
                        r < 0.012f && h < sizeY - 8 * s -> placeCactus(world, x, h + 1, z, s, rng)
                        r < 0.018f -> plantRock(world, resources, x, h + 1, z, s)
                        r < 0.019f -> plantFlower(world, x, h + 1, z, s, rng) // desert bloom
                        r < 0.0196f && h < sizeY - 10 * s ->
                            placeTreeAt(world, trees, x, h + 1, z, TreeSpec.Style.AMBER, s, rng)
                    }
                    Biome.PEAK -> if (surface == BlockType.STONE && r < 0.006f) {
                        plantRock(world, resources, x, h + 1, z, s)
                    }
                    Biome.SHORE -> if (surface == BlockType.SAND && r < 0.006f) {
                        plantRock(world, resources, x, h + 1, z, s)
                    }
                }
            }
        }

        // --- Small starting camp on a flat meadow / forest spot ------------
        val campSpot = findCampSpot(heights, biome, sizeX, sizeZ, cx.toInt(), cz.toInt(), waterLevel)
        val campX = campSpot[0]
        val campZ = campSpot[1]
        val campY = heights[campZ][campX] + 1
        if (campY in 2 * s until sizeY - 5 * s) {
            // Campfire: s×s×s base (one lit block + stone) with a matching
            // ember column above — same silhouette, many more blocks.
            for (dx in 0 until s) {
                for (dy in 0 until s) {
                    for (dz in 0 until s) {
                        val bx = campX + dx
                        val by = campY + dy
                        val bz = campZ + dz
                        val type = if (dx == 0 && dy == 0 && dz == 0) BlockType.CAMPFIRE else BlockType.STONE_DARK
                        world.setBlock(bx, by, bz, type)
                    }
                }
            }
            for (dx in 0 until s) {
                for (dy in 0 until s) {
                    for (dz in 0 until s) {
                        val bx = campX + dx
                        val by = campY + s + dy
                        val bz = campZ + dz
                        world.setBlock(bx, by, bz, BlockType.EMBER)
                    }
                }
            }

            // Hut: 2×2 coarse footprint (2s × 2s), 2s tall walls, 4s × 4s roof.
            val hx = campX + 3 * s
            val hz = campZ + 2 * s
            val hy = if (hx in 0 until sizeX && hz in 0 until sizeZ) {
                val hh = heights[hz][hx] + 1
                if (hh in 1 until sizeY - 5 * s && hh > waterLevel) hh else -1
            } else {
                -1
            }
            if (hy > 0) {
                for (cdx in 0..1) {
                    for (cdz in 0..1) {
                        fillBox(world, hx + cdx * s, hy, hz + cdz * s, s, 2 * s, s, BlockType.HUT_WALL)
                    }
                }
                for (cdx in -1..2) {
                    for (cdz in -1..2) {
                        fillBox(world, hx + cdx * s, hy + 2 * s, hz + cdz * s, s, s, s, BlockType.HUT_ROOF)
                    }
                }
            }
        }

        world.rebuildHeightMap()
        return GenerationResult(world, trees, resources, waterLevel, biome)
    }

    private fun findCampSpot(
        heights: Array<IntArray>,
        biome: Array<Array<Biome>>,
        sizeX: Int,
        sizeZ: Int,
        cx: Int,
        cz: Int,
        waterLevel: Int
    ): IntArray {
        var bestX = cx.coerceIn(2, sizeX - 3)
        var bestZ = cz.coerceIn(2, sizeZ - 3)
        var bestScore = Float.MAX_VALUE
        for (z in 2 until sizeZ - 2 step 2) {
            for (x in 2 until sizeX - 2 step 2) {
                val b = biome[z][x]
                if (b != Biome.MEADOW && b != Biome.FOREST) continue
                val h = heights[z][x]
                if (h <= waterLevel + 1) continue
                val slope = abs(h - heights[z][x + 1]) + abs(h - heights[z][x - 1]) +
                    abs(h - heights[z + 1][x]) + abs(h - heights[z - 1][x])
                val ddx = (x - cx).toFloat()
                val ddz = (z - cz).toFloat()
                val dist = sqrt(ddx * ddx + ddz * ddz)
                val score = dist + slope * 4f
                if (score < bestScore) {
                    bestScore = score
                    bestX = x
                    bestZ = z
                }
            }
        }
        return intArrayOf(bestX, bestZ)
    }

    private fun placeTreeAt(
        world: TerrainWorld,
        trees: MutableList<TreeSpec>,
        x: Int,
        y: Int,
        z: Int,
        style: TreeSpec.Style,
        s: Int,
        rng: Rng
    ) {
        val trunk = (3 + rng.nextInt(3)) * s
        placeTree(world, x, y, z, trunk, style, s)
        trees += TreeSpec(x, z, y, trunk, style)
    }

    private fun plantBerry(
        world: TerrainWorld,
        resources: MutableList<ResourcePatch>,
        x: Int,
        y: Int,
        z: Int,
        s: Int
    ) {
        placeCluster(world, x, y, z, BlockType.BERRY, s)
        if (world.getBlock(x, y, z) == BlockType.BERRY) {
            resources += ResourcePatch(x, y, z, ResourcePatch.Kind.BERRY)
        }
    }

    private fun plantCrop(
        world: TerrainWorld,
        resources: MutableList<ResourcePatch>,
        x: Int,
        y: Int,
        z: Int,
        s: Int
    ) {
        placeCluster(world, x, y, z, BlockType.CROP, s)
        if (world.getBlock(x, y, z) == BlockType.CROP) {
            resources += ResourcePatch(x, y, z, ResourcePatch.Kind.CROP)
        }
    }

    private fun plantRock(
        world: TerrainWorld,
        resources: MutableList<ResourcePatch>,
        x: Int,
        y: Int,
        z: Int,
        s: Int
    ) {
        placeCluster(world, x, y, z, BlockType.ROCK, s)
        if (world.getBlock(x, y, z) == BlockType.ROCK) {
            resources += ResourcePatch(x, y, z, ResourcePatch.Kind.ROCK)
        }
    }

    private fun plantFlower(
        world: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        s: Int,
        rng: Rng
    ) {
        val type = when (rng.nextInt(3)) {
            0 -> BlockType.FLOWER
            1 -> BlockType.FLOWER_YELLOW
            else -> BlockType.FLOWER_BLUE
        }
        placeCluster(world, x, y, z, type, s)
    }

    private fun placeCactus(
        world: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        s: Int,
        rng: Rng
    ) {
        val height = (2 + rng.nextInt(3)) * s
        fillBox(world, x, y, z, s, height, s, BlockType.CACTUS)
        if (rng.nextFloat() < 0.55f) {
            val armY = y + ((height / 2) / s) * s
            when (rng.nextInt(4)) {
                0 -> {
                    fillBox(world, x + s, armY, z, s, s, s, BlockType.CACTUS)
                    fillBox(world, x + s, armY + s, z, s, s, s, BlockType.CACTUS)
                }
                1 -> {
                    fillBox(world, x - s, armY, z, s, s, s, BlockType.CACTUS)
                    fillBox(world, x - s, armY + s, z, s, s, s, BlockType.CACTUS)
                }
                2 -> {
                    fillBox(world, x, armY, z + s, s, s, s, BlockType.CACTUS)
                    fillBox(world, x, armY + s, z + s, s, s, s, BlockType.CACTUS)
                }
                else -> {
                    fillBox(world, x, armY, z - s, s, s, s, BlockType.CACTUS)
                    fillBox(world, x, armY + s, z - s, s, s, s, BlockType.CACTUS)
                }
            }
        }
    }

    private fun placeTree(
        world: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        trunkHeight: Int,
        style: TreeSpec.Style,
        s: Int
    ) {
        for (i in 0 until trunkHeight) {
            fillBox(
                world, x, y + i, z,
                s, 1, s,
                if (i == 0) BlockType.WOOD_DARK else BlockType.WOOD
            )
        }
        val top = y + trunkHeight
        val leaf = when (style) {
            TreeSpec.Style.PINE -> BlockType.LEAVES_PINE
            TreeSpec.Style.OLIVE -> BlockType.LEAVES_OLIVE
            TreeSpec.Style.AMBER -> BlockType.LEAVES_AMBER
        }
        when (style) {
            TreeSpec.Style.PINE -> {
                for (layer in 0..3) {
                    val r = 2 - layer / 2
                    val ly = top - s + layer * s
                    for (dx in -r..r) {
                        for (dz in -r..r) {
                            if (abs(dx) + abs(dz) <= r + 1) {
                                fillBoxIfAir(world, x + dx * s, ly, z + dz * s, s, s, s, leaf)
                            }
                        }
                    }
                }
            }
            else -> {
                for (dx in -2..2) {
                    for (dy in -1..2) {
                        for (dz in -2..2) {
                            val d2 = dx * dx + dy * dy * 1.4f + dz * dz
                            if (d2 <= 6.2f) {
                                fillBoxIfAir(world, x + dx * s, top + (dy - 1) * s, z + dz * s, s, s, s, leaf)
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** Fine-voxel multiplier per axis over the coarse grid. */
        const val RESOLUTION = 2

        /** Coarse grid per axis — 88 × 2 = 176 fine blocks (~10× the old area). */
        const val COARSE_SIZE = 88
        const val COARSE_HEIGHT = 24

        const val DEFAULT_SIZE = COARSE_SIZE * RESOLUTION
        const val DEFAULT_HEIGHT = COARSE_HEIGHT * RESOLUTION

        /** Terrain relief in coarse cells above the water line. */
        private const val HILL_AMPLITUDE = 12f

        fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val denom = (edge1 - edge0).takeIf { it != 0f } ?: 1f
            val t = ((x - edge0) / denom).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /** Fill an s×s×s cluster of [type], leaving existing blocks intact. */
        fun placeCluster(
            world: TerrainWorld,
            x: Int,
            y: Int,
            z: Int,
            type: BlockType,
            size: Int = RESOLUTION
        ) {
            fillBoxIfAir(world, x, y, z, size, size, size, type)
        }

        /** Remove an s×s×s cluster of [type] (used when harvesting). */
        fun clearCluster(
            world: TerrainWorld,
            x: Int,
            y: Int,
            z: Int,
            type: BlockType,
            size: Int = RESOLUTION
        ) {
            for (dy in 0 until size) {
                for (dz in 0 until size) {
                    for (dx in 0 until size) {
                        val bx = x + dx
                        val by = y + dy
                        val bz = z + dz
                        if (world.inBounds(bx, by, bz) && world.getBlock(bx, by, bz) == type) {
                            world.setBlock(bx, by, bz, BlockType.AIR)
                        }
                    }
                }
            }
        }

        fun fillBox(
            world: TerrainWorld,
            x: Int,
            y: Int,
            z: Int,
            sx: Int,
            sy: Int,
            sz: Int,
            type: BlockType
        ) {
            for (dy in 0 until sy) {
                for (dz in 0 until sz) {
                    for (dx in 0 until sx) {
                        world.setBlock(x + dx, y + dy, z + dz, type)
                    }
                }
            }
        }

        fun fillBoxIfAir(
            world: TerrainWorld,
            x: Int,
            y: Int,
            z: Int,
            sx: Int,
            sy: Int,
            sz: Int,
            type: BlockType
        ) {
            for (dy in 0 until sy) {
                for (dz in 0 until sz) {
                    for (dx in 0 until sx) {
                        val bx = x + dx
                        val by = y + dy
                        val bz = z + dz
                        if (world.inBounds(bx, by, bz) && world.isAir(bx, by, bz)) {
                            world.setBlock(bx, by, bz, type)
                        }
                    }
                }
            }
        }
    }
}

/** Lightweight deterministic RNG (xorshift64*). */
internal class Rng(seed: Long) {
    private var state = if (seed == 0L) 0x9E3779B97F4A7C15UL.toLong() else seed

    fun nextLong(): Long {
        var x = state
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        state = x
        return x * 0x2545F4914F6CDD1DUL.toLong()
    }

    fun nextInt(bound: Int): Int {
        if (bound <= 0) return 0
        return (nextLong().toULong() % bound.toULong()).toInt() and 0x7FFFFFFF
    }

    fun nextFloat(): Float = ((nextLong() ushr 40).toInt() and 0xFFFFFF) / 16777216f
}

/**
 * Seeded 2D value noise with fBm — no external libs, fully deterministic.
 */
internal class SeededNoise(seed: Long) {
    private val seed0 = seed * 6364136223846793005L + 1442695040888963407L

    fun hash(x: Int, y: Int, z: Int = 0): Float {
        var h = seed0
        h = h xor (x.toLong() * 374761393L)
        h = h xor (y.toLong() * 668265263L)
        h = h xor (z.toLong() * 2147483647L)
        h = (h xor (h ushr 33)) * 0xFF51AFD7ED558CCDUL.toLong()
        h = (h xor (h ushr 33)) * 0xC4CEB9FE1A85EC53UL.toLong()
        h = h xor (h ushr 33)
        return ((h ushr 40).toInt() and 0xFFFFFF) / 16777216f
    }

    private fun smooth(t: Float) = t * t * (3f - 2f * t)

    fun value(x: Float, z: Float): Float {
        val x0 = floor(x)
        val z0 = floor(z)
        val fx = smooth(x - x0)
        val fz = smooth(z - z0)
        val ix = x0.toInt()
        val iz = z0.toInt()
        val v00 = hash(ix, iz)
        val v10 = hash(ix + 1, iz)
        val v01 = hash(ix, iz + 1)
        val v11 = hash(ix + 1, iz + 1)
        val a = v00 + (v10 - v00) * fx
        val b = v01 + (v11 - v01) * fx
        return a + (b - a) * fz
    }

    fun fbm(x: Float, z: Float, octaves: Int = 4): Float {
        var amp = 0.5f
        var freq = 1f
        var sum = 0f
        var norm = 0f
        repeat(octaves.coerceIn(1, 6)) {
            sum += value(x * freq, z * freq) * amp
            norm += amp
            amp *= 0.5f
            freq *= 2f
        }
        return if (norm <= 0f) 0f else sum / norm
    }
}
