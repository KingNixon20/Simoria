package com.simoria.world

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Seeded procedural voxel terrain generator.
 *
 * Builds a compact floating-island diorama:
 *  - Multi-octave value noise hills + valleys
 *  - Soft circular island falloff (cut-away sides)
 *  - Recessed pond / river basin with water fill
 *  - Layered strata (bedrock → stone → dirt → grass / sand / snow)
 *  - Scattered trees, rocks, berry bushes, flowers
 *
 * Everything is deterministic for a given [seed].
 */
class VoxelTerrainGenerator(
    val seed: Long = System.nanoTime()
) {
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
        val waterLevel: Int
    )

    fun generate(
        sizeX: Int = 28,
        sizeY: Int = 16,
        sizeZ: Int = 28,
        islandRadius: Float = min(sizeX, sizeZ) * 0.46f
    ): GenerationResult {
        val world = TerrainWorld(sizeX, sizeY, sizeZ)
        val noise = SeededNoise(seed)
        val waterLevel = (sizeY * 0.28f).toInt().coerceIn(3, sizeY - 4)
        world.waterLevel = waterLevel

        val heights = Array(sizeZ) { IntArray(sizeX) }
        val biome = Array(sizeZ) { Array(sizeX) { Biome.PLAIN } }

        val cx = (sizeX - 1) * 0.5f
        val cz = (sizeZ - 1) * 0.5f

        // --- Height field + island falloff --------------------------------
        for (z in 0 until sizeZ) {
            for (x in 0 until sizeX) {
                val dx = x - cx
                val dz = z - cz
                val dist = sqrt(dx * dx + dz * dz)
                val falloff = smoothstep(islandRadius, islandRadius * 0.55f, dist)

                val base = noise.fbm(x * 0.075f, z * 0.075f, octaves = 4) // 0..1
                val ridges = 1f - abs(noise.fbm(x * 0.05f + 40f, z * 0.05f - 17f, 3) * 2f - 1f)
                val hill = base * 0.72f + ridges * 0.28f

                // Recessed pond basin near a wandering noise field
                val pondField = noise.fbm(x * 0.09f - 12f, z * 0.09f + 8f, 2)
                val pondMask = smoothstep(0.42f, 0.58f, pondField)

                var h = (waterLevel - 1) + (hill * 9f * falloff + pondMask * -3.2f * falloff).toInt()
                if (falloff < 0.22f) {
                    // Steep cut-away rim → low cliffs into bedrock
                    h = min(h, waterLevel - 2 + (falloff * 8f).toInt())
                }
                h = h.coerceIn(1, sizeY - 3)
                heights[z][x] = h

                biome[z][x] = when {
                    h <= waterLevel -> Biome.SHORE
                    h >= sizeY - 6 && hill > 0.72f -> Biome.PEAK
                    hill > 0.62f -> Biome.HILL
                    pondMask > 0.55f && h <= waterLevel + 2 -> Biome.MEADOW
                    else -> Biome.PLAIN
                }
            }
        }

        // --- Fill columns with strata ------------------------------------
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
                        y < h - 3 -> if (noise.hash(x, y, z) < 0.08f) BlockType.STONE_DARK else BlockType.STONE
                        y < h -> if (b == Biome.SHORE) BlockType.DIRT_DARK else BlockType.DIRT
                        y == h -> when (b) {
                            Biome.SHORE -> if (h < waterLevel) BlockType.DIRT_DARK else BlockType.SAND
                            Biome.PEAK -> if (h >= sizeY - 7) BlockType.SNOW else BlockType.STONE
                            Biome.HILL -> if (h >= sizeY - 5) BlockType.STONE else BlockType.GRASS
                            else -> if (noise.hash(x, 99, z) < 0.22f) BlockType.GRASS_LIGHT else BlockType.GRASS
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

        // --- Vegetation & props ------------------------------------------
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
                val isGrass = surface == BlockType.GRASS || surface == BlockType.GRASS_LIGHT

                when {
                    isGrass && r < 0.035f && h < sizeY - 8 -> {
                        val style = when {
                            b == Biome.HILL -> TreeSpec.Style.PINE
                            rng.nextFloat() < 0.55f -> TreeSpec.Style.OLIVE
                            else -> TreeSpec.Style.AMBER
                        }
                        val trunk = 3 + rng.nextInt(3)
                        placeTree(world, x, h + 1, z, trunk, style)
                        trees += TreeSpec(x, z, h + 1, trunk, style)
                    }
                    isGrass && r < 0.055f -> {
                        world.setBlock(x, h + 1, z, BlockType.BERRY)
                        resources += ResourcePatch(x, h + 1, z, ResourcePatch.Kind.BERRY)
                    }
                    isGrass && r < 0.070f -> {
                        world.setBlock(x, h + 1, z, BlockType.TALL_GRASS)
                    }
                    isGrass && r < 0.078f -> {
                        world.setBlock(x, h + 1, z, BlockType.FLOWER)
                    }
                    (surface == BlockType.SAND || surface == BlockType.STONE) && r < 0.02f -> {
                        world.setBlock(x, h + 1, z, BlockType.ROCK)
                        resources += ResourcePatch(x, h + 1, z, ResourcePatch.Kind.ROCK)
                    }
                    isGrass && r > 0.97f -> {
                        world.setBlock(x, h + 1, z, BlockType.CROP)
                        resources += ResourcePatch(x, h + 1, z, ResourcePatch.Kind.CROP)
                    }
                }
            }
        }

        // --- Small starting camp ------------------------------------------
        val campX = cx.toInt()
        val campZ = cz.toInt()
        val campY = world.walkSurfaceY(campX, campZ).toInt()
        if (campY in 2 until sizeY - 4) {
            // Clear a tiny pad
            for (ox in -1..1) {
                for (oz in -1..1) {
                    if (world.isSolid(campX + ox, campY - 1, campZ + oz)) continue
                }
            }
            world.setBlock(campX, campY, campZ, BlockType.CAMPFIRE)
            world.setBlock(campX, campY + 1, campZ, BlockType.EMBER)
            // Hut corner
            val hx = campX + 3
            val hz = campZ + 2
            val hy = world.walkSurfaceY(hx, hz).toInt()
            if (hy in 1 until sizeY - 5) {
                for (dx in 0..1) {
                    for (dz in 0..1) {
                        world.setBlock(hx + dx, hy, hz + dz, BlockType.HUT_WALL)
                        world.setBlock(hx + dx, hy + 1, hz + dz, BlockType.HUT_WALL)
                    }
                }
                for (dx in -1..2) {
                    for (dz in -1..2) {
                        world.setBlock(hx + dx, hy + 2, hz + dz, BlockType.HUT_ROOF)
                    }
                }
            }
        }

        world.rebuildHeightMap()
        return GenerationResult(world, trees, resources, waterLevel)
    }

    private fun placeTree(
        world: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        trunkHeight: Int,
        style: TreeSpec.Style
    ) {
        for (i in 0 until trunkHeight) {
            world.setBlock(x, y + i, z, if (i == 0) BlockType.WOOD_DARK else BlockType.WOOD)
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
                    val ly = top - 1 + layer
                    for (dx in -r..r) {
                        for (dz in -r..r) {
                            if (abs(dx) + abs(dz) <= r + 1) {
                                if (world.isAir(x + dx, ly, z + dz)) {
                                    world.setBlock(x + dx, ly, z + dz, leaf)
                                }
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
                            if (d2 <= 6.2f && world.isAir(x + dx, top + dy - 1, z + dz)) {
                                world.setBlock(x + dx, top + dy - 1, z + dz, leaf)
                            }
                        }
                    }
                }
            }
        }
    }

    private enum class Biome { SHORE, MEADOW, PLAIN, HILL, PEAK }

    companion object {
        fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val denom = (edge1 - edge0).takeIf { it != 0f } ?: 1f
            val t = ((x - edge0) / denom).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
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
