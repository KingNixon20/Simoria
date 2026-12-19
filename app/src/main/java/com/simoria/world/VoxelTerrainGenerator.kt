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
 * The grid is 2976×128×1536 micro-voxels (a long rectangular diorama table).
 * Props and entities are scaled by [OBJECT_SCALE] to keep their physical size
 * readable.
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
        sizeX: Int = DEFAULT_SIZE_X,
        sizeY: Int = DEFAULT_HEIGHT,
        sizeZ: Int = DEFAULT_SIZE_Z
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

        /** Coarse grid base — 1056 × 2 = 2112 micro-voxels (4× land). */
        const val COARSE_SIZE = 1056
        const val COARSE_HEIGHT = 64

        /** Long rectangular map: 2976 × 1536 micro-voxels (≈2:1 ratio). */
        const val DEFAULT_SIZE_X = 2976
        const val DEFAULT_SIZE_Z = 1536
        const val DEFAULT_SIZE = DEFAULT_SIZE_X

        /**
         * Extra world height for the generated bedrock lift: native
         * `generateTerrainInternal` shifts every column up by this many
         * layers so each grows a fresh stone base (kBedrockLift). Kept in
         * sync with AntiqueTableBuilder.BEDROCK_LIFT, which raises the
         * tray rim by the same amount.
         */
        const val BEDROCK_LIFT = 5
        const val DEFAULT_HEIGHT = COARSE_HEIGHT * RESOLUTION + BEDROCK_LIFT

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
        /** Max trunk half-width for thin trunks (2×2 blocks; base flares to 4×4). */
        const val TREE_TRUNK_HALF = 1
        /** Generous chop box around the swaying trunk when harvesting one layer. */
        const val TREE_CHOP_HALF = 6
        /** Vertical headroom reserved for the crown when clamping tree height. */
        const val TREE_HEADROOM = 14

        /** Growth stages: 0 = sprout … 5 = mature tree. */
        const val SAPLING_MAX_STAGE = 5

        /** Nominal trunk height at each growth stage (taller, varied per tree). */
        private val STAGE_TRUNK = intArrayOf(4, 12, 21, 33, 48, 62)
        /** Canopy reach at each growth stage (branch + leaf tuft extent). */
        private val STAGE_CANOPY = floatArrayOf(3f, 5.5f, 8.5f, 11.5f, 14.5f, 17.5f)
        /** Seconds spent in each stage before advancing to the next. */
        private val STAGE_SECONDS = floatArrayOf(4f, 6f, 8f, 12f, 16f)

        fun saplingStageSeconds(stage: Int): Float =
            STAGE_SECONDS[stage.coerceIn(0, STAGE_SECONDS.lastIndex)]

        fun treeTrunkHeight(style: Int, stage: Int): Int {
            val st = stage.coerceIn(0, SAPLING_MAX_STAGE)
            val f = when (style) {
                TREE_PINE -> 1.12f
                TREE_OLIVE -> 0.78f
                TREE_AMBER -> 0.86f
                else -> 1.0f
            }
            return (STAGE_TRUNK[st] * f).toInt().coerceAtLeast(3)
        }

        /**
         * Deterministic per-tree height variation (constant across growth stages)
         * so neighbouring trees of the same species reach different heights.
         */
        fun treeHeightScale(x: Int, z: Int, style: Int): Float {
            var h = treeSeed(x * 31 + 7, z * 17 - 11, style + 5)
            h = h xor (h ushr 31)
            h *= -4658895280553007687L
            h = h xor (h ushr 27)
            val f = ((h ushr 40).toInt() and 0xFFFFFF) / 16777216f
            return 0.78f + 0.38f * f
        }

        /** Per-tree varied trunk height, optionally capped to available headroom. */
        fun treeTrunkHeight(
            style: Int,
            stage: Int,
            x: Int,
            z: Int,
            maxTrunkHeight: Int = Int.MAX_VALUE
        ): Int {
            val nominal = treeTrunkHeight(style, stage)
            val varied = (nominal * treeHeightScale(x, z, style)).roundToInt()
            val cap = maxTrunkHeight.coerceAtLeast(3)
            return varied.coerceAtLeast(3).coerceAtMost(cap)
        }

        fun treeCanopyRadius(style: Int, stage: Int): Float {
            val st = stage.coerceIn(0, SAPLING_MAX_STAGE)
            val f = when (style) {
                TREE_PINE -> 0.80f
                TREE_OLIVE -> 1.0f
                TREE_AMBER -> 0.92f
                else -> 1.0f
            }
            return (STAGE_CANOPY[st] * f).coerceAtLeast(2.4f)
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
            val headroomCap = (world.sizeY - 1 - baseY - TREE_HEADROOM).coerceAtLeast(6)
            val maxTrunk = treeTrunkHeight(sp, SAPLING_MAX_STAGE, x, z, headroomCap)
            val trunkH = treeTrunkHeight(sp, st, x, z, headroomCap)
            val canopyR = treeCanopyRadius(sp, st)
            val maxCanopy = treeCanopyRadius(sp, SAPLING_MAX_STAGE)
            val progress = (canopyR / maxCanopy).coerceIn(0.28f, 1f)

            // Organic trunk sway parameters (sampled in fixed order so every
            // stage sees the exact same tree plan).
            val phaseX = rng.nextFloat() * 6.283f
            val phaseZ = rng.nextFloat() * 6.283f
            val leanBase = when (sp) {
                TREE_OLIVE -> 2.6f
                TREE_AMBER -> 1.7f
                TREE_OAK -> 1.2f
                else -> 0.5f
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

            // Plan all branches + secondary twigs up-front (fixed RNG
            // consumption per species so every growth stage matches).
            val branches = ArrayList<Branch>(8)
            if (sp == TREE_PINE) {
                val tiers = 7
                for (i in 0 until tiers) {
                    val t = i / (tiers - 1f)
                    val attach = (maxTrunk * (0.18f + 0.74f * t)).roundToInt()
                        .coerceAtLeast(2)
                    val len = maxCanopy * (1f - 0.78f * t) *
                        (0.75f + rng.nextFloat() * 0.32f)
                    val ang = rng.nextFloat() * 6.283f
                    branches += Branch(attach, ang, len, -0.08f, 0f, 0.14f)
                }
            } else {
                val count = when (sp) {
                    TREE_OAK -> 7
                    TREE_OLIVE -> 6
                    else -> 6
                }
                val golden = 2.399963f + rng.nextFloat() * 0.5f
                for (i in 0 until count) {
                    val t = i / (count - 1f).coerceAtLeast(1f)
                    val attach = (maxTrunk * (0.36f + 0.46f * t)).roundToInt()
                        .coerceAtLeast(2)
                    val ang = i * golden + (rng.nextFloat() - 0.5f) * 0.6f
                    val lenScale = when (sp) {
                        TREE_OLIVE -> 1.12f
                        TREE_AMBER -> 0.92f
                        else -> 1.0f
                    }
                    val len = maxCanopy * (0.42f + rng.nextFloat() * 0.28f) *
                        (1f - 0.16f * t) * lenScale
                    val rise = when (sp) {
                        TREE_OLIVE -> 0.24f
                        TREE_OAK -> 0.42f
                        else -> 0.46f
                    } * (0.8f + rng.nextFloat() * 0.4f)
                    val cluster = maxCanopy * (0.17f + rng.nextFloat() * 0.11f) *
                        (if (sp == TREE_OLIVE) 0.92f else 1f)
                    val curve = if (sp == TREE_OLIVE) 0.32f else 0.14f
                    branches += Branch(attach, ang, len, rise, cluster, curve)
                }
            }
            // Secondary twigs fork off broadleaf scaffold branches.
            val twigs = ArrayList<Twig>(12)
            if (sp != TREE_PINE) {
                for (bi in 0 until branches.size) {
                    val baseAng = branches[bi].angle
                    for (ti in 0 until 2) {
                        val side = if (ti == 0) 1f else -1f
                        val frac = 0.48f + 0.30f * ti + rng.nextFloat() * 0.12f
                        val ang = baseAng + side * (0.55f + rng.nextFloat() * 0.45f)
                        val lenFrac = 0.30f + rng.nextFloat() * 0.16f
                        val rise = 0.34f + rng.nextFloat() * 0.26f
                        twigs += Twig(bi, frac, ang, lenFrac, rise)
                    }
                }
            }

            // --- Trunk: thin tapered column + small root collar ----------
            for (y in 0 until trunkH) {
                val yy = baseY + y
                if (yy < 0 || yy >= world.sizeY) break
                val ox = trunkOx(y)
                val oz = trunkOz(y)
                val r = when {
                    y == 0 -> if (trunkH <= 6) 1 else 2      // root collar 4×4
                    trunkH <= 6 -> if (y == trunkH - 1) 0 else 1
                    y < 3 -> 1                                // 2×2 lower trunk
                    y * 100 / trunkH >= 82 -> 0               // 1×1 tip
                    else -> 1                                 // 2×2 main trunk
                }
                val type = if (y <= 1) BlockType.WOOD_DARK else BlockType.WOOD
                fillWoodSquare(world, x + ox, z + oz, yy, r, type)
            }
            if (sp == TREE_OAK || sp == TREE_AMBER) {
                val rootReach = if (sp == TREE_OAK) 4 else 3
                for (dir in 0 until 4) {
                    val ang = dir * 1.5708f + 0.78f
                    val dx = kotlin.math.cos(ang)
                    val dz = kotlin.math.sin(ang)
                    for (step in 2..rootReach) {
                        val rx = (x + dx * step).roundToInt()
                        val rz = (z + dz * step).roundToInt()
                        fillWoodSquare(
                            world, rx, rz, baseY,
                            if (step <= 2) 1 else 0,
                            BlockType.WOOD_DARK
                        )
                    }
                }
            }

            // --- Branches + twigs + leaf tufts ---------------------------
            val leafA = leafPrimary(sp)
            val leafB = leafSecondary(sp)
            for (bi in branches.indices) {
                val b = branches[bi]
                if (b.attachY > trunkH - 1) continue
                val ax = x + trunkOx(b.attachY)
                val ay = baseY + b.attachY
                val az = z + trunkOz(b.attachY)
                if (sp == TREE_PINE) {
                    val len = b.length * (0.40f + 0.60f * progress)
                    if (len < 1.8f) continue
                    for (k in 0 until 4) {
                        val ang = b.angle + k * 1.5708f
                        val dx = kotlin.math.cos(ang)
                        val dz = kotlin.math.sin(ang)
                        drawWoodBranch(
                            world, ax.toFloat(), ay.toFloat(), az.toFloat(),
                            ang, len * 0.82f, b.rise,
                            0.98f + 0.34f * progress, b.curve
                        )
                        val tipX = (ax + dx * len * 0.82f).roundToInt()
                        val tipZ = (az + dz * len * 0.82f).roundToInt()
                        val tipY = (ay + b.rise * len * 0.82f + b.curve * len * 0.25f).roundToInt()
                        val tuftR = (len * 0.42f).coerceIn(1.7f, 4.9f) *
                            (0.55f + 0.45f * progress)
                        fillLeafEllipsoid(
                            world, tipX, tipY + 1, tipZ,
                            tuftR, tuftR * 0.55f, tuftR, leafA, leafB
                        )
                        // Mid-branch needle clump keeps tiers full without
                        // forming a solid blob around the trunk.
                        if (progress > 0.5f) {
                            val midX = (ax + dx * len * 0.55f).roundToInt()
                            val midZ = (az + dz * len * 0.55f).roundToInt()
                            val midY = (ay + b.rise * len * 0.55f + b.curve * len * 0.18f).roundToInt()
                            val mr = (tuftR * 0.62f).coerceAtLeast(1.4f)
                            fillLeafEllipsoid(
                                world, midX, midY + 1, midZ,
                                mr, mr * 0.5f, mr, leafA, leafB
                            )
                        }
                    }
                } else {
                    val len = b.length * (0.38f + 0.62f * progress)
                    if (len < 1.5f) continue
                    val dx = kotlin.math.cos(b.angle)
                    val dz = kotlin.math.sin(b.angle)
                    drawWoodBranch(
                        world, ax.toFloat(), ay.toFloat(), az.toFloat(),
                        b.angle, len, b.rise,
                        1.05f + 0.42f * progress, b.curve
                    )
                    val tipX = (ax + dx * len).roundToInt()
                    val tipZ = (az + dz * len).roundToInt()
                    val tipY = (ay + b.rise * len + b.curve * len * 0.25f).roundToInt()
                    val cr = (b.clusterR * (0.42f + 0.58f * progress)).coerceAtLeast(1.6f)
                    fillLeafEllipsoid(world, tipX, tipY + 1, tipZ, cr, cr * 0.65f, cr, leafA, leafB)
                    // Small mid-branch leaf clump on mature trees.
                    if (progress > 0.45f) {
                        val midFrac = 0.56f
                        val midX = (ax + dx * len * midFrac).roundToInt()
                        val midZ = (az + dz * len * midFrac).roundToInt()
                        val midY = (ay + b.rise * len * midFrac + b.curve * len * 0.3f).roundToInt()
                        val mr = (cr * 0.58f).coerceAtLeast(1.3f)
                        fillLeafEllipsoid(world, midX, midY + 1, midZ, mr, mr * 0.55f, mr, leafA, leafB)
                    }
                    // Secondary twigs forking off this branch.
                    for (ti in 0 until twigs.size) {
                        val tw = twigs[ti]
                        if (tw.branchIndex != bi) continue
                        val sx = ax + dx * len * tw.frac
                        val sz = az + dz * len * tw.frac
                        val sy = ay + b.rise * len * tw.frac + b.curve * len * tw.frac * tw.frac
                        val twLen = len * tw.lenFrac
                        if (twLen < 1.2f) continue
                        val tdx = kotlin.math.cos(tw.angle)
                        val tdz = kotlin.math.sin(tw.angle)
                        drawWoodBranch(
                            world, sx, sy, sz,
                            tw.angle, twLen, tw.rise,
                            0.92f, 0.10f
                        )
                        val tx = (sx + tdx * twLen).roundToInt()
                        val tz = (sz + tdz * twLen).roundToInt()
                        val ty = (sy + tw.rise * twLen + 0.10f * twLen * 0.25f).roundToInt()
                        val tr = (cr * 0.85f).coerceAtLeast(1.4f)
                        fillLeafEllipsoid(world, tx, ty + 1, tz, tr, tr * 0.62f, tr, leafA, leafB)
                    }
                }
            }

            // --- Crown / spire at the current trunk top -------------------
            val topY = baseY + trunkH - 1
            val topOx = trunkOx(trunkH - 1)
            val topOz = trunkOz(trunkH - 1)
            if (sp == TREE_PINE) {
                val spireH = (3f + canopyR * 0.34f).toInt().coerceAtLeast(2)
                for (i in 0 until spireH) {
                    val t = i / (spireH - 1f).coerceAtLeast(1f)
                    val r = (canopyR * 0.24f * (1f - t)).coerceAtLeast(1.1f)
                    fillLeafEllipsoid(
                        world, x + topOx, topY + i, z + topOz,
                        r, 1.0f, r, leafA, leafB
                    )
                }
            } else {
                val crownScale = 0.25f + 0.75f * progress * progress
                val baseTopR = canopyR * (if (sp == TREE_OAK) 0.38f else 0.34f) * crownScale
                val topR = baseTopR.coerceAtLeast(1.7f)
                fillLeafEllipsoid(
                    world, x + topOx, topY + (topR * 0.22f).roundToInt(), z + topOz,
                    topR, topR * 0.72f, topR, leafA, leafB
                )
                val lobes = if (sp == TREE_OAK) 3 else 2
                for (i in 0 until lobes) {
                    val ang = i * (6.283f / lobes) + 0.4f
                    val d = topR * 0.85f
                    val lr = (topR * 0.55f).coerceAtLeast(1.3f)
                    fillLeafEllipsoid(
                        world,
                        (x + topOx + kotlin.math.cos(ang) * d).roundToInt(),
                        topY + (topR * 0.08f).roundToInt(),
                        (z + topOz + kotlin.math.sin(ang) * d).roundToInt(),
                        lr, lr * 0.68f, lr, leafA, leafB
                    )
                }
            }
        }

        private data class Twig(
            val branchIndex: Int,
            val frac: Float,
            val angle: Float,
            val lenFrac: Float,
            val rise: Float
        )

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
            if (half <= 0) {
                if (world.inBounds(cx, y, cz) && world.isAir(cx, y, cz)) {
                    world.setBlock(cx, y, cz, type)
                }
                return
            }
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
                        if (d2 > 0.55f && ((h ushr 8) and 7) < 3) continue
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
