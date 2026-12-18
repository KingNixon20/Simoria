package com.simoria.world

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Seeded procedural voxel terrain generator for a large sunlit tabletop island.
 *
 *  - World is [COARSE_SIZE] coarse cells per axis at [RESOLUTION] fine blocks
 *    per cell → 176×48×176 fine blocks.
 *  - Three biomes driven by a low-frequency climate field:
 *      DESERT — warm sand, sandstone strata, cacti, desert blooms, rare acacia trees
 *      MEADOW — lush grass, flowers, tall grass, berry bushes, crops, olive/amber trees
 *      FOREST — rich dark grass, compact pines, berry bushes, flowers
 *    plus SHORE and PEAK (rock / snow) elevation bands.
 *  - A flattened circular settlement is carved into the best central meadow
 *    spot: dark stone keep at the centre, plaza ring + radial paths, campfire
 *    pit, and a ring of small huts around it.
 *  - Trees are compact tiered pines / small rounded canopies with fine-block
 *    foliage, plus low rounded bushes — no oversized cube canopies.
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
        val biomes: Array<Array<Biome>>,
        /** Centre of the settlement plaza (fine block coordinates). */
        val settlementCenterX: Int,
        val settlementCenterZ: Int,
        /** Which hut ring slots already hold a hut. */
        val hutSlots: BooleanArray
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

        // --- Settlement site: flatten a circular plaza around the camp ----
        val margin = (SETTLEMENT_RADIUS + FLATTEN_FALLOFF).toInt() + 2
        val campSpot = findCampSpot(
            heights, biome, sizeX, sizeZ, cx.toInt(), cz.toInt(), waterLevel, margin
        )
        val campX = campSpot[0]
        val campZ = campSpot[1]
        val settleX = campX + s / 2
        val settleZ = campZ + s / 2
        val campH = heights[campZ][campX]
        val hasSettlement = campH > waterLevel + 2 &&
            campH <= sizeY - (KEEP_WALL_HEIGHT + 8)

        if (hasSettlement) {
            val fadeEnd = SETTLEMENT_RADIUS + FLATTEN_FALLOFF
            for (z in 0 until sizeZ) {
                for (x in 0 until sizeX) {
                    val dx = (x - settleX).toFloat()
                    val dz = (z - settleZ).toFloat()
                    val d = sqrt(dx * dx + dz * dz)
                    if (d <= SETTLEMENT_RADIUS) {
                        heights[z][x] = campH
                        biome[z][x] = Biome.MEADOW
                    } else if (d < fadeEnd) {
                        val t = smoothstep(fadeEnd, SETTLEMENT_RADIUS, d)
                        val h0 = heights[z][x]
                        heights[z][x] = round(h0 + (campH - h0) * t)
                            .toInt()
                            .coerceIn(1, sizeY - 3)
                        if (t > 0.45f) biome[z][x] = Biome.MEADOW
                    }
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

                val dxS = (x - settleX).toFloat()
                val dzS = (z - settleZ).toFloat()
                val distSettle = sqrt(dxS * dxS + dzS * dzS)
                val inSettlement = hasSettlement && distSettle <= SETTLEMENT_RADIUS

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
                        y < h -> when {
                            inSettlement -> BlockType.DIRT
                            b == Biome.SHORE -> BlockType.DIRT_DARK
                            b == Biome.DESERT -> BlockType.SAND
                            else -> BlockType.DIRT
                        }
                        y == h -> when {
                            inSettlement -> settlementSurface(distSettle, dxS, dzS)
                            b == Biome.SHORE -> if (h < waterLevel) BlockType.DIRT_DARK else BlockType.SAND
                            b == Biome.DESERT -> BlockType.SAND
                            b == Biome.FOREST -> BlockType.GRASS_FOREST
                            b == Biome.PEAK -> if (h >= snowLine) BlockType.SNOW else BlockType.STONE
                            b == Biome.MEADOW ->
                                if (noise.hash(x, 99, z) < 0.22f) BlockType.GRASS_LIGHT else BlockType.GRASS
                            else -> BlockType.GRASS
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
                if (hasSettlement) {
                    val dxS = (x - settleX).toFloat()
                    val dzS = (z - settleZ).toFloat()
                    if (sqrt(dxS * dxS + dzS * dzS) < SETTLEMENT_RADIUS + 2f) continue
                }
                val h = heights[z][x]
                val b = biome[z][x]
                val surface = world.getBlock(x, h, z)
                if (surface == BlockType.AIR || surface == BlockType.WATER) continue

                val r = rng.nextFloat()
                when (b) {
                    Biome.FOREST -> when {
                        r < 0.020f && h < sizeY - 12 -> {
                            val style = if (rng.nextFloat() < 0.78f) {
                                TreeSpec.Style.PINE
                            } else {
                                TreeSpec.Style.OLIVE
                            }
                            placeTreeAt(world, trees, x, h + 1, z, style, s, rng)
                        }
                        r < 0.034f -> placeBush(world, x, h + 1, z, rng)
                        r < 0.037f -> plantBerry(world, resources, x, h + 1, z, s)
                        r < 0.052f -> placeCluster(world, x, h + 1, z, BlockType.TALL_GRASS, 1)
                        r < 0.060f -> plantFlower(world, x, h + 1, z, rng)
                    }
                    Biome.MEADOW -> when {
                        r < 0.006f && h < sizeY - 12 -> {
                            val style = if (rng.nextFloat() < 0.45f) {
                                TreeSpec.Style.OLIVE
                            } else {
                                TreeSpec.Style.AMBER
                            }
                            placeTreeAt(world, trees, x, h + 1, z, style, s, rng)
                        }
                        r < 0.016f -> placeBush(world, x, h + 1, z, rng)
                        r < 0.019f -> plantBerry(world, resources, x, h + 1, z, s)
                        r < 0.030f -> placeCluster(world, x, h + 1, z, BlockType.TALL_GRASS, 1)
                        r < 0.042f -> plantFlower(world, x, h + 1, z, rng)
                        r < 0.045f -> plantCrop(world, resources, x, h + 1, z, s)
                    }
                    Biome.DESERT -> when {
                        r < 0.010f && h < sizeY - 10 -> placeCactus(world, x, h + 1, z, s, rng)
                        r < 0.016f -> plantRock(world, resources, x, h + 1, z, s)
                        r < 0.022f -> plantFlower(world, x, h + 1, z, rng) // desert bloom
                        r < 0.0228f && h < sizeY - 12 ->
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

        // --- Settlement structures: keep, plaza campfire, ring of huts -----
        val hutSlots = BooleanArray(HUT_SLOT_COUNT)
        if (hasSettlement) {
            val baseY = campH + 1
            placeKeep(world, settleX, baseY, settleZ)

            // Campfire pit on the plaza in front of the keep
            val fx = settleX
            val fz = settleZ + 6
            for (dx in -1..1) {
                for (dz in -1..1) {
                    if (dx == 0 && dz == 0) {
                        world.setBlock(fx, baseY, fz, BlockType.CAMPFIRE)
                    } else {
                        world.setBlock(fx + dx, baseY, fz + dz, BlockType.STONE_DARK)
                    }
                }
            }

            // Ring of shelters around the keep (last two slots stay open for
            // villagers to expand into during BUILD_SHELTER)
            for (slot in 0 until HUT_SLOT_COUNT - 2) {
                val ang = slot * (2.0 * Math.PI / HUT_SLOT_COUNT).toFloat()
                val hx = settleX + round(cos(ang) * HUT_RING_RADIUS).toInt()
                val hz = settleZ + round(sin(ang) * HUT_RING_RADIUS).toInt()
                placeHut(world, hx, baseY, hz)
                hutSlots[slot] = true
            }
        }

        world.rebuildHeightMap()
        return GenerationResult(
            world, trees, resources, waterLevel, biome,
            settleX, settleZ, hutSlots
        )
    }

    /**
     * Ground surface inside the settlement disc: stone plaza with a path ring,
     * radial spokes out to the hut ring and a perimeter border ring.
     */
    private fun settlementSurface(dist: Float, dx: Float, dz: Float): BlockType {
        if (dist <= PLAZA_RADIUS) {
            if (dist > 9.2f) return BlockType.PATH
            if (dist in 6.3f..7.1f) return BlockType.PATH
            return BlockType.PLAZA
        }
        val step = (2.0 * Math.PI / HUT_SLOT_COUNT).toFloat()
        for (i in 0 until HUT_SLOT_COUNT) {
            val a = i * step
            val ca = cos(a)
            val sa = sin(a)
            val proj = dx * ca + dz * sa
            if (proj < 8.8f || proj > 13.6f) continue
            val perp = abs(-dx * sa + dz * ca)
            if (perp <= 0.95f) return BlockType.PATH
        }
        if (dist in 19.4f..20.6f) return BlockType.PATH
        return if (((dx.toInt() + dz.toInt()) and 1) == 0) {
            BlockType.GRASS
        } else {
            BlockType.GRASS_LIGHT
        }
    }

    private fun placeKeep(world: TerrainWorld, cx: Int, baseY: Int, cz: Int) {
        val half = KEEP_HALF
        val wallH = KEEP_WALL_HEIGHT
        for (dy in 0 until wallH) {
            for (dx in -half..half) {
                for (dz in -half..half) {
                    world.setBlock(cx + dx, baseY + dy, cz + dz, BlockType.KEEP_STONE)
                }
            }
        }
        // Roof deck with crenellated parapet (alternating merlons)
        for (dx in -half..half) {
            for (dz in -half..half) {
                val edge = abs(dx) == half || abs(dz) == half
                if (edge) {
                    if (((dx + dz) and 1) == 0) {
                        world.setBlock(cx + dx, baseY + wallH, cz + dz, BlockType.KEEP_STONE)
                    }
                } else {
                    world.setBlock(cx + dx, baseY + wallH, cz + dz, BlockType.KEEP_ROOF)
                }
            }
        }
        // Slate spire
        world.setBlock(cx, baseY + wallH + 1, cz, BlockType.KEEP_ROOF)
        world.setBlock(cx, baseY + wallH + 2, cz, BlockType.KEEP_ROOF)
        // Timber doorway facing +Z (toward the campfire)
        world.setBlock(cx, baseY, cz + half, BlockType.WOOD_DARK)
        world.setBlock(cx, baseY + 1, cz + half, BlockType.WOOD_DARK)
    }

    private fun findCampSpot(
        heights: Array<IntArray>,
        biome: Array<Array<Biome>>,
        sizeX: Int,
        sizeZ: Int,
        cx: Int,
        cz: Int,
        waterLevel: Int,
        margin: Int
    ): IntArray {
        val lo = margin.coerceAtLeast(2)
        var bestX = cx.coerceIn(lo, (sizeX - lo - 1).coerceAtLeast(lo))
        var bestZ = cz.coerceIn(lo, (sizeZ - lo - 1).coerceAtLeast(lo))
        var bestScore = Float.MAX_VALUE
        for (z in lo until sizeZ - lo step 2) {
            for (x in lo until sizeX - lo step 2) {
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
        val trunk = if (style == TreeSpec.Style.PINE) {
            4 + rng.nextInt(3)
        } else {
            3 + rng.nextInt(2)
        }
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

    /** Flowers are single fine blocks — intentional colour accents, not cubes. */
    private fun plantFlower(
        world: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        rng: Rng
    ) {
        val type = when (rng.nextInt(3)) {
            0 -> BlockType.FLOWER
            1 -> BlockType.FLOWER_YELLOW
            else -> BlockType.FLOWER_BLUE
        }
        placeCluster(world, x, y, z, type, 1)
    }

    private fun placeBush(world: TerrainWorld, x: Int, y: Int, z: Int, rng: Rng) {
        val radius = 1.15f + rng.nextFloat() * 0.55f
        val r2 = radius * radius
        for (dy in 0..1) {
            val layerR2 = if (dy == 1) r2 * 0.45f else r2
            for (dx in -2..2) {
                for (dz in -2..2) {
                    if (dx * dx + dz * dz > layerR2) continue
                    fillBoxIfAir(world, x + dx, y + dy, z + dz, 1, 1, 1, BlockType.LEAVES_BUSH)
                }
            }
        }
    }

    private fun placeCactus(
        world: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        s: Int,
        rng: Rng
    ) {
        val height = 3 + rng.nextInt(3)
        fillBox(world, x, y, z, s, height, s, BlockType.CACTUS)
        if (rng.nextFloat() < 0.6f) {
            val armY = y + 1 + rng.nextInt((height - 1).coerceAtLeast(1))
            val ax: Int
            val az: Int
            when (rng.nextInt(4)) {
                0 -> { ax = x + s; az = z }
                1 -> { ax = x - 1; az = z }
                2 -> { ax = x; az = z + s }
                else -> { ax = x; az = z - 1 }
            }
            fillBoxIfAir(world, ax, armY, az, 1, 2, 1, BlockType.CACTUS)
        }
    }

    /**
     * Compact tree at fine-block resolution: 2×2 trunk plus either tapered
     * pine tiers or a small rounded canopy centred on the trunk.
     */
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
            val trunkType = if (i == 0) BlockType.WOOD_DARK else BlockType.WOOD
            for (dx in 0 until s) {
                for (dz in 0 until s) {
                    world.setBlock(x + dx, y + i, z + dz, trunkType)
                }
            }
        }
        val top = y + trunkHeight
        val half = s * 0.5f

        when (style) {
            TreeSpec.Style.PINE -> {
                // Tapered tiers, widest at the bottom and narrowing to a tip
                val radii = floatArrayOf(3.1f, 2.4f, 1.7f, 1.05f, 0.5f)
                val base = top - 2
                for (layer in radii.indices) {
                    val r = radii[layer]
                    val limit = ceil(r).toInt()
                    val ly = base + layer
                    for (dx in -limit..limit + 1) {
                        val ox = dx + 0.5f - half
                        for (dz in -limit..limit + 1) {
                            val oz = dz + 0.5f - half
                            if (ox * ox + oz * oz > r * r) continue
                            fillBoxIfAir(world, x + dx, ly, z + dz, 1, 1, 1, BlockType.LEAVES_PINE)
                        }
                    }
                }
            }
            else -> {
                // Small rounded canopy
                val leaf = if (style == TreeSpec.Style.OLIVE) {
                    BlockType.LEAVES_OLIVE
                } else {
                    BlockType.LEAVES_AMBER
                }
                val r = 2.5f
                val r2 = r * r
                for (dy in -2..2) {
                    val oy = dy * 1.15f
                    for (dx in -3..4) {
                        val ox = dx + 0.5f - half
                        for (dz in -3..4) {
                            val oz = dz + 0.5f - half
                            if (ox * ox + oy * oy + oz * oz > r2) continue
                            fillBoxIfAir(world, x + dx, top + dy, z + dz, 1, 1, 1, leaf)
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** Fine-voxel multiplier per axis over the coarse grid. */
        const val RESOLUTION = 2

        /** Coarse grid per axis — 88 × 2 = 176 fine blocks. */
        const val COARSE_SIZE = 88
        const val COARSE_HEIGHT = 24

        const val DEFAULT_SIZE = COARSE_SIZE * RESOLUTION
        const val DEFAULT_HEIGHT = COARSE_HEIGHT * RESOLUTION

        /** Terrain relief in coarse cells above the water line. */
        private const val HILL_AMPLITUDE = 12f

        // --- Settlement layout (fine blocks, relative to plaza centre) -----
        const val HUT_SLOT_COUNT = 8
        const val HUT_RING_RADIUS = 14.5f
        const val SETTLEMENT_RADIUS = 21f
        private const val FLATTEN_FALLOFF = 6f
        private const val PLAZA_RADIUS = 10.5f
        private const val KEEP_HALF = 3
        private const val KEEP_WALL_HEIGHT = 8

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

        /**
         * Compact ring shelter: 5×5 timber-framed walls with a stepped
         * three-layer roof. Shared by world generation and villager building.
         */
        fun placeHut(world: TerrainWorld, hx: Int, baseY: Int, hz: Int) {
            for (dy in 0 until 3) {
                for (dx in -2..2) {
                    for (dz in -2..2) {
                        val corner = abs(dx) == 2 && abs(dz) == 2 && dy < 2
                        val type = if (corner) BlockType.WOOD_DARK else BlockType.HUT_WALL
                        world.setBlock(hx + dx, baseY + dy, hz + dz, type)
                    }
                }
            }
            for (dx in -3..3) {
                for (dz in -3..3) {
                    world.setBlock(hx + dx, baseY + 3, hz + dz, BlockType.HUT_ROOF)
                }
            }
            for (dx in -2..2) {
                for (dz in -2..2) {
                    world.setBlock(hx + dx, baseY + 4, hz + dz, BlockType.HUT_ROOF)
                }
            }
            for (dx in -1..1) {
                for (dz in -1..1) {
                    world.setBlock(hx + dx, baseY + 5, hz + dz, BlockType.HUT_ROOF)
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
