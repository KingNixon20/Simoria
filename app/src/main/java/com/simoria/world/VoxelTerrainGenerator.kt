package com.simoria.world

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * World generator + shared prop builders for the tabletop sandbox.
 *
 * The starting world is a flat rock slab exactly [INITIAL_ROCK_LAYERS] micro
 * voxels deep, covering every column with no gaps — nothing else exists yet.
 * Everything on top of it (sand, dirt, water, saplings, animals, people) is
 * added by the player in create mode.
 *
 * The grid is 2112×96×2112 micro-voxels (4× the land area). Props and
 * entities are scaled by [OBJECT_SCALE] to keep their physical size readable.
 */
class VoxelTerrainGenerator(
    val seed: Long = System.nanoTime()
) {
    data class GenerationResult(
        val world: TerrainWorld,
        val waterLevel: Int,
        /** Walking height of the flat rock layer top (blocks). */
        val surfaceY: Float
    )

    fun generate(
        sizeX: Int = DEFAULT_SIZE,
        sizeY: Int = DEFAULT_HEIGHT,
        sizeZ: Int = DEFAULT_SIZE
    ): GenerationResult {
        val world = TerrainWorld(sizeX, sizeY, sizeZ)
        world.waterLevel = 0

        val layers = INITIAL_ROCK_LAYERS.coerceIn(1, sizeY - 1)
        world.fillFlatBase(layers, BlockType.STONE_DARK, BlockType.STONE)
        return GenerationResult(world, 0, layers.toFloat())
    }

    companion object {
        /** Fine-voxel multiplier per axis over the coarse grid. */
        const val RESOLUTION = 2

        /** Coarse grid per axis — 1056 × 2 = 2112 micro-voxels (4× land). */
        const val COARSE_SIZE = 1056
        const val COARSE_HEIGHT = 48

        const val DEFAULT_SIZE = COARSE_SIZE * RESOLUTION
        const val DEFAULT_HEIGHT = COARSE_HEIGHT * RESOLUTION

        /** Props / entities are 3× larger in blocks to match the finer grid. */
        const val OBJECT_SCALE = 6

        /** Starting flat rock slab: exactly 2 micro-voxel layers deep. */
        const val INITIAL_ROCK_LAYERS = 2
        const val INITIAL_SURFACE_Y = INITIAL_ROCK_LAYERS.toFloat()

        /** Footprint half-width (incl. roof overhang) and height of a hut. */
        const val HUT_HALF = 18
        const val HUT_HEIGHT = 36

        /** Tree species styles (also stored in saves as the sapling style id). */
        const val TREE_PINE = 0
        const val TREE_OLIVE = 1
        const val TREE_AMBER = 2
        const val TREE_OAK = 3
        const val TREE_STYLE_COUNT = 4
        /** Maximum trunk half-width in blocks (used by sim harvest too). */
        const val TREE_TRUNK_HALF = 3

        /** Growth stages: 0 = sprout … 5 = mature tree. */
        const val SAPLING_MAX_STAGE = 5

        /** Trunk height at each growth stage (stage-scaled per species). */
        private val STAGE_TRUNK = intArrayOf(4, 10, 18, 28, 40, 52)
        /** Canopy radius at each growth stage (stage-scaled per species). */
        private val STAGE_CANOPY = floatArrayOf(3.5f, 6.5f, 10f, 14f, 18f, 22f)
        /** Seconds spent in each stage before advancing to the next. */
        private val STAGE_SECONDS = floatArrayOf(4f, 6f, 8f, 12f, 16f)

        fun saplingStageSeconds(stage: Int): Float =
            STAGE_SECONDS[stage.coerceIn(0, STAGE_SECONDS.lastIndex)]

        fun treeTrunkHeight(style: Int, stage: Int): Int {
            val st = stage.coerceIn(0, SAPLING_MAX_STAGE)
            val f = when (style) {
                TREE_PINE -> 1.16f
                TREE_OLIVE -> 0.70f
                TREE_AMBER -> 0.86f
                else -> 1.0f
            }
            return (STAGE_TRUNK[st] * f).toInt().coerceAtLeast(3)
        }

        fun treeCanopyRadius(style: Int, stage: Int): Float {
            val st = stage.coerceIn(0, SAPLING_MAX_STAGE)
            val f = when (style) {
                TREE_PINE -> 0.78f
                TREE_OLIVE -> 1.08f
                TREE_AMBER -> 0.94f
                else -> 1.0f
            }
            return (STAGE_CANOPY[st] * f).coerceAtLeast(2.5f)
        }

        /** Back-compat helper (trunk height of an oak-style default tree). */
        fun saplingTrunkHeight(stage: Int): Int = treeTrunkHeight(TREE_OAK, stage)

        /** Fill an s×s×s cluster of [type], leaving existing blocks intact. */
        fun placeCluster(
            world: TerrainWorld,
            x: Int,
            y: Int,
            z: Int,
            type: BlockType,
            size: Int = RESOLUTION * OBJECT_SCALE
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
            size: Int = RESOLUTION * OBJECT_SCALE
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
         * Compact ring shelter scaled to the finer grid: timber-framed walls
         * with a stepped three-layer roof. Shared by villagers building homes.
         */
        fun placeHut(world: TerrainWorld, hx: Int, baseY: Int, hz: Int) {
            val half = 12
            val wallH = 18
            for (dy in 0 until wallH) {
                for (dx in -half..half) {
                    for (dz in -half..half) {
                        val corner = abs(dx) >= half - 4 && abs(dz) >= half - 4
                        val type = if (corner) BlockType.WOOD_DARK else BlockType.HUT_WALL
                        world.setBlock(hx + dx, baseY + dy, hz + dz, type)
                    }
                }
            }
            val roofLayers = intArrayOf(18, 12, 6)
            for (layer in 0 until 3) {
                val hr = roofLayers[layer]
                val y0 = baseY + wallH + layer * 6
                for (dy in 0 until 6) {
                    for (dx in -hr..hr) {
                        for (dz in -hr..hr) {
                            world.setBlock(hx + dx, y0 + dy, hz + dz, BlockType.HUT_ROOF)
                        }
                    }
                }
            }
        }

        /**
         * True when the hut footprint is clear of existing blocks and the
         * ground under the walls is flat enough to sit on.
         */
        fun canPlaceHut(world: TerrainWorld, hx: Int, baseY: Int, hz: Int): Boolean {
            val r = HUT_HALF
            if (hx - r < 1 || hx + r >= world.sizeX - 1) return false
            if (hz - r < 1 || hz + r >= world.sizeZ - 1) return false
            if (baseY < 1 || baseY + HUT_HEIGHT >= world.sizeY) return false
            for (dx in -12..12) {
                for (dz in -12..12) {
                    val top = world.surfaceY(hx + dx, hz + dz)
                    if (top >= baseY) return false
                }
            }
            for (dy in 0 until HUT_HEIGHT) {
                for (dx in -r..r) {
                    for (dz in -r..r) {
                        if (!world.isAir(hx + dx, baseY + dy, hz + dz)) return false
                    }
                }
            }
            return true
        }

        /**
         * Place (or grow) a tree at [x],[z] on top of [baseY]. Growth is
         * incremental and deterministic from (x, z, style): every call only
         * fills air cells, so later stages extend the same trunk and branches
         * with new limbs and fuller, two-tone canopies.
         *
         * @param style 0 = pine, 1 = olive, 2 = amber, 3 = oak
         * @param stage 0 = sprout … [SAPLING_MAX_STAGE] = mature
         */
        fun placeSaplingStage(
            world: TerrainWorld,
            x: Int,
            z: Int,
            baseY: Int,
            style: Int,
            stage: Int
        ) {
            val st = stage.coerceIn(0, SAPLING_MAX_STAGE)
            val sp = style.coerceIn(0, TREE_STYLE_COUNT - 1)
            val rng = TreeRng(treeSeed(x, z, sp))
            val maxTrunk = treeTrunkHeight(sp, SAPLING_MAX_STAGE)
            val trunkH = treeTrunkHeight(sp, st)
            val canopyR = treeCanopyRadius(sp, st)
            val maxCanopy = treeCanopyRadius(sp, SAPLING_MAX_STAGE)
            val progress = (canopyR / maxCanopy).coerceIn(0.28f, 1f)

            // Organic trunk sway parameters (sampled in fixed order so every
            // stage sees the exact same tree plan).
            val phaseX = rng.nextFloat() * 6.283f
            val phaseZ = rng.nextFloat() * 6.283f
            val leanBase = when (sp) {
                TREE_OLIVE -> 3.6f
                TREE_AMBER -> 2.1f
                TREE_OAK -> 1.5f
                else -> 0.7f
            }
            val leanX = leanBase * (0.7f + rng.nextFloat() * 0.5f)
            val leanZ = leanBase * (0.7f + rng.nextFloat() * 0.5f)
            val maxTrunkF = maxTrunk.toFloat().coerceAtLeast(1f)
            fun trunkOx(y: Int): Int =
                (kotlin.math.sin(phaseX + y * 0.13f) * leanX * (y / maxTrunkF))
                    .roundToInt()
            fun trunkOz(y: Int): Int =
                (kotlin.math.cos(phaseZ + y * 0.11f) * leanZ * (y / maxTrunkF))
                    .roundToInt()

            // Plan all branches up-front (fixed RNG consumption per species).
            val branches = ArrayList<Branch>(8)
            if (sp == TREE_PINE) {
                val tiers = 7
                for (i in 0 until tiers) {
                    val t = i / (tiers - 1f)
                    val attach = (maxTrunk * (0.20f + 0.74f * t)).roundToInt()
                        .coerceAtLeast(2)
                    val len = maxCanopy * (1f - 0.80f * t) *
                        (0.80f + rng.nextFloat() * 0.35f)
                    val ang = rng.nextFloat() * 6.283f
                    branches += Branch(attach, ang, len, -0.10f, 0f, 0.20f)
                }
            } else {
                val count = when (sp) {
                    TREE_OAK -> 7
                    TREE_OLIVE -> 6
                    else -> 6
                }
                val golden = 2.399963f + rng.nextFloat() * 0.5f
                for (i in 0 until count) {
                    val t = i / (count - 1f)
                    val attach = (maxTrunk * (0.34f + 0.52f * t)).roundToInt()
                        .coerceAtLeast(2)
                    val ang = i * golden + (rng.nextFloat() - 0.5f) * 0.6f
                    val lenScale = when (sp) {
                        TREE_OLIVE -> 1.15f
                        TREE_AMBER -> 0.92f
                        else -> 1.0f
                    }
                    val len = maxCanopy * (0.45f + rng.nextFloat() * 0.35f) *
                        (1f - 0.25f * t) * lenScale
                    val rise = when (sp) {
                        TREE_OLIVE -> 0.22f
                        TREE_OAK -> 0.42f
                        else -> 0.48f
                    } * (0.8f + rng.nextFloat() * 0.4f)
                    val cluster = maxCanopy * (0.30f + rng.nextFloat() * 0.16f) *
                        (if (sp == TREE_OLIVE) 0.85f else 1f)
                    val curve = if (sp == TREE_OLIVE) 0.45f else 0.15f
                    branches += Branch(attach, ang, len, rise, cluster, curve)
                }
            }

            // --- Trunk: tapered, slightly swaying, with root flare --------
            for (y in 0 until trunkH) {
                val yy = baseY + y
                if (yy < 0 || yy >= world.sizeY) break
                val ox = trunkOx(y)
                val oz = trunkOz(y)
                val r = when {
                    y == 0 -> TREE_TRUNK_HALF + 1
                    y <= 2 -> TREE_TRUNK_HALF
                    y >= trunkH - 2 -> 1
                    y * 100 / trunkH >= 78 -> 2
                    else -> TREE_TRUNK_HALF
                }
                val type = if (y <= 1) BlockType.WOOD_DARK else BlockType.WOOD
                fillWoodSquare(world, x + ox, z + oz, yy, r, type)
            }
            if (sp == TREE_OAK || sp == TREE_AMBER) {
                val rootReach = if (sp == TREE_OAK) 6 else 4
                for (dir in 0 until 4) {
                    val ang = dir * 1.5708f + 0.78f
                    val dx = kotlin.math.cos(ang)
                    val dz = kotlin.math.sin(ang)
                    for (step in TREE_TRUNK_HALF + 1..rootReach) {
                        val rx = (x + dx * step).roundToInt()
                        val rz = (z + dz * step).roundToInt()
                        val rr = if (step >= rootReach - 1) 1 else 2
                        fillWoodSquare(world, rx, rz, baseY, rr, BlockType.WOOD_DARK)
                        if (step < rootReach - 2) {
                            fillWoodSquare(world, rx, rz, baseY + 1, 1, BlockType.WOOD_DARK)
                        }
                    }
                }
            }

            // --- Branches + limb foliage ---------------------------------
            val leafA = leafPrimary(sp)
            val leafB = leafSecondary(sp)
            for (b in branches) {
                if (b.attachY > trunkH - 1) continue
                val ax = x + trunkOx(b.attachY)
                val ay = baseY + b.attachY
                val az = z + trunkOz(b.attachY)
                if (sp == TREE_PINE) {
                    val len = b.length * (0.42f + 0.58f * progress)
                    for (k in 0 until 4) {
                        val ang = b.angle + k * 1.5708f
                        drawWoodBranch(
                            world, ax.toFloat(), ay.toFloat(), az.toFloat(),
                            ang, len * 0.72f, b.rise, 0.9f + 1.3f * progress, b.curve
                        )
                    }
                    val padR = (len * 0.95f).coerceAtLeast(2.5f)
                    fillLeafEllipsoid(
                        world, ax, ay + 1, az,
                        padR, 1.7f + 1.1f * progress, padR,
                        leafA, leafB
                    )
                } else {
                    val len = b.length * (0.40f + 0.60f * progress)
                    val dx = kotlin.math.cos(b.angle)
                    val dz = kotlin.math.sin(b.angle)
                    drawWoodBranch(
                        world, ax.toFloat(), ay.toFloat(), az.toFloat(),
                        b.angle, len, b.rise, 0.9f + 1.4f * progress, b.curve
                    )
                    val tipX = (ax + dx * len).roundToInt()
                    val tipZ = (az + dz * len).roundToInt()
                    val tipY = (ay + b.rise * len + b.curve * len * 0.25f).roundToInt()
                    val cr = (b.clusterR * (0.45f + 0.55f * progress)).coerceAtLeast(2f)
                    fillLeafEllipsoid(world, tipX, tipY + 1, tipZ, cr, cr * 0.72f, cr, leafA, leafB)
                }
            }

            // --- Crown / spire at the current trunk top -------------------
            val topY = baseY + trunkH - 1
            val topOx = trunkOx(trunkH - 1)
            val topOz = trunkOz(trunkH - 1)
            if (sp == TREE_PINE) {
                val spireH = (4f + canopyR * 0.55f).toInt().coerceAtLeast(3)
                for (i in 0 until spireH) {
                    val t = i / (spireH - 1f).coerceAtLeast(1f)
                    val r = (canopyR * 0.42f * (1f - t)).coerceAtLeast(1.2f)
                    fillLeafEllipsoid(
                        world, x + topOx, topY + i, z + topOz,
                        r, 1.2f, r, leafA, leafB
                    )
                }
            } else {
                val topR = canopyR * (if (sp == TREE_OAK) 0.62f else 0.55f)
                fillLeafEllipsoid(
                    world, x + topOx, topY + (topR * 0.25f).roundToInt(), z + topOz,
                    topR, topR * 0.78f, topR, leafA, leafB
                )
                val lobes = if (sp == TREE_OAK) 4 else 3
                for (i in 0 until lobes) {
                    val ang = i * (6.283f / lobes) + 0.4f
                    val d = topR * 0.55f
                    val lr = (topR * 0.62f).coerceAtLeast(1.8f)
                    fillLeafEllipsoid(
                        world,
                        (x + topOx + kotlin.math.cos(ang) * d).roundToInt(),
                        topY + (topR * 0.1f).roundToInt(),
                        (z + topOz + kotlin.math.sin(ang) * d).roundToInt(),
                        lr, lr * 0.80f, lr, leafA, leafB
                    )
                }
            }
        }

        private data class Branch(
            val attachY: Int,
            val angle: Float,
            val length: Float,
            val rise: Float,
            val clusterR: Float,
            val curve: Float
        )

        private fun leafPrimary(style: Int): BlockType = when (style) {
            TREE_PINE -> BlockType.LEAVES_PINE
            TREE_OLIVE -> BlockType.LEAVES_OLIVE
            TREE_AMBER -> BlockType.LEAVES_AMBER
            else -> BlockType.LEAVES_OAK
        }

        private fun leafSecondary(style: Int): BlockType = when (style) {
            TREE_PINE -> BlockType.LEAVES_PINE
            TREE_OLIVE -> BlockType.LEAVES_OLIVE_LIGHT
            TREE_AMBER -> BlockType.LEAVES_AMBER_LIGHT
            else -> BlockType.LEAVES_OAK_LIGHT
        }

        private fun treeSeed(x: Int, z: Int, style: Int): Long {
            var h = x * 73856093L xor z * 19349663L xor (style + 1) * 83492791L
            h = h xor (h ushr 33)
            h *= -4417276706812531889L
            h = h xor (h ushr 29)
            return h
        }

        private fun cellHash(x: Int, y: Int, z: Int): Int {
            var h = x * 73856093 xor y * 19349663 xor z * 83492791
            h = h xor (h ushr 13)
            h *= 1274126177
            h = h xor (h ushr 16)
            return h
        }

        private class TreeRng(seed: Long) {
            private var s = if (seed == 0L) 0x9E3779B97F4A7C15UL.toLong() else seed
            fun nextFloat(): Float {
                var x = s
                x = x xor (x ushr 12)
                x = x xor (x shl 25)
                x = x xor (x ushr 27)
                s = x
                return ((x ushr 40).toInt() and 0xFFFFFF) / 16777216f
            }
        }

        private fun fillWoodSquare(
            world: TerrainWorld,
            cx: Int, cz: Int, y: Int, half: Int, type: BlockType
        ) {
            if (y < 0 || y >= world.sizeY) return
            for (dz in -half until half) {
                for (dx in -half until half) {
                    val bx = cx + dx
                    val bz = cz + dz
                    if (world.inBounds(bx, y, bz) && world.isAir(bx, y, bz)) {
                        world.setBlock(bx, y, bz, type)
                    }
                }
            }
        }

        private fun fillWoodBall(
            world: TerrainWorld,
            cx: Int, cy: Int, cz: Int,
            radius: Float,
            type: BlockType = BlockType.WOOD
        ) {
            val lim = ceil(radius).toInt().coerceAtLeast(1)
            val r2 = radius * radius
            for (dy in -lim..lim) {
                val y = cy + dy
                if (y < 0 || y >= world.sizeY) continue
                for (dz in -lim..lim) {
                    for (dx in -lim..lim) {
                        if ((dx * dx + dy * dy + dz * dz).toFloat() > r2) continue
                        val bx = cx + dx
                        val bz = cz + dz
                        if (world.inBounds(bx, y, bz) && world.isAir(bx, y, bz)) {
                            world.setBlock(bx, y, bz, type)
                        }
                    }
                }
            }
        }

        private fun drawWoodBranch(
            world: TerrainWorld,
            sx: Float, sy: Float, sz: Float,
            angle: Float, length: Float, rise: Float,
            thickness: Float, curve: Float
        ) {
            val steps = ceil(length * 1.5f).toInt().coerceAtLeast(2)
            val dx = kotlin.math.cos(angle)
            val dz = kotlin.math.sin(angle)
            for (i in 0..steps) {
                val t = i / steps.toFloat()
                val px = sx + dx * length * t
                val pz = sz + dz * length * t
                val py = sy + rise * length * t + curve * length * t * t
                val r = (thickness * (1f - 0.55f * t)).coerceAtLeast(0.8f)
                fillWoodBall(
                    world,
                    px.roundToInt(), py.roundToInt(), pz.roundToInt(),
                    r
                )
            }
        }

        /** Organic two-tone leaf cluster with a ragged hash-jittered edge. */
        private fun fillLeafEllipsoid(
            world: TerrainWorld,
            cx: Int, cy: Int, cz: Int,
            rx: Float, ry: Float, rz: Float,
            leafA: BlockType,
            leafB: BlockType
        ) {
            val limX = ceil(rx).toInt().coerceAtLeast(1)
            val limY = ceil(ry).toInt().coerceAtLeast(1)
            val limZ = ceil(rz).toInt().coerceAtLeast(1)
            val invX = 1f / rx.coerceAtLeast(0.5f)
            val invY = 1f / ry.coerceAtLeast(0.5f)
            val invZ = 1f / rz.coerceAtLeast(0.5f)
            for (dy in -limY..limY) {
                val y = cy + dy
                if (y < 0 || y >= world.sizeY) continue
                val ny = dy * invY
                for (dz in -limZ..limZ) {
                    val nz = dz * invZ
                    val bx = cx
                    val bz = cz + dz
                    for (dx in -limX..limX) {
                        val nx = dx * invX
                        val d2 = nx * nx + ny * ny + nz * nz
                        if (d2 > 1f) continue
                        val gx = bx + dx
                        if (!world.inBounds(gx, y, bz)) continue
                        if (!world.isAir(gx, y, bz)) continue
                        val h = cellHash(gx, y, bz)
                        if (d2 > 0.72f && ((h ushr 8) and 7) < 2) continue
                        // Cluster the alternate leaf tone on a coarse 4³ grid
                        // so greedy meshing still merges large same-tone faces.
                        val ch = cellHash(gx shr 2, y shr 2, bz shr 2)
                        val type = if (((ch ushr 3) and 7) < 2) leafB else leafA
                        world.setBlock(gx, y, bz, type)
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
