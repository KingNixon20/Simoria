package com.simoria.world

import kotlin.math.abs
import kotlin.math.ceil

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

        /** Sapling growth stages: trunk height and canopy radius in blocks. */
        private val SAPLING_TRUNK = intArrayOf(16, 32, 48)
        private val SAPLING_CANOPY = floatArrayOf(9.0f, 17.0f, 25.0f)
        const val SAPLING_MAX_STAGE = 2

        fun saplingTrunkHeight(stage: Int): Int =
            SAPLING_TRUNK[stage.coerceIn(0, SAPLING_MAX_STAGE)]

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
         * incremental: every call only fills air cells, so later stages add
         * trunk and canopy on top of what already exists.
         *
         * @param style 0 = pine, 1 = olive, 2 = amber
         * @param stage 0 = sapling, 1 = young, 2 = mature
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
            val trunkH = SAPLING_TRUNK[st]
            val canopyR = SAPLING_CANOPY[st]
            val trunkHalf = OBJECT_SCALE // 6-wide trunk → ±3 blocks

            // Trunk: 6×6 column, dark bark at the base
            for (i in 0 until trunkH) {
                val y = baseY + i
                val type = if (i == 0) BlockType.WOOD_DARK else BlockType.WOOD
                for (dx in -trunkHalf until trunkHalf) {
                    for (dz in -trunkHalf until trunkHalf) {
                        val bx = x + dx
                        val bz = z + dz
                        if (world.inBounds(bx, y, bz) && world.isAir(bx, y, bz)) {
                            world.setBlock(bx, y, bz, type)
                        }
                    }
                }
            }

            val top = baseY + trunkH
            if (style == 0) {
                val leaf = BlockType.LEAVES_PINE
                val tiers = 5
                val canopyH = (canopyR * 1.6f).toInt().coerceAtLeast(3)
                val tierBase = top - canopyH / 4
                val thick = if (st == 0) 2 else 4
                for (layer in 0 until tiers) {
                    val t = layer / (tiers - 1f)
                    val r = canopyR * (1f - 0.85f * t)
                    val ly = tierBase + (t * (canopyH - 1)).toInt()
                    for (th in 0 until thick) {
                        fillLeafDisc(world, x, z, ly + th, r, leaf)
                    }
                }
            } else {
                val leaf = if (style == 1) BlockType.LEAVES_OLIVE else BlockType.LEAVES_AMBER
                val ry = (canopyR * 0.85f).coerceAtLeast(1.5f)
                val lim = ceil(canopyR).toInt()
                val dyLim = ceil(ry).toInt()
                val r2 = canopyR * canopyR
                val ry2 = ry * ry
                for (dy in -dyLim..dyLim) {
                    val oy = dy + 0.5f
                    val y = top + dy
                    for (dx in -lim - 1..lim) {
                        val ox = dx + 0.5f
                        for (dz in -lim - 1..lim) {
                            val oz = dz + 0.5f
                            if ((ox * ox + oz * oz) / r2 + (oy * oy) / ry2 > 1f) continue
                            val bx = x + dx
                            val bz = z + dz
                            if (world.inBounds(bx, y, bz) && world.isAir(bx, y, bz)) {
                                world.setBlock(bx, y, bz, leaf)
                            }
                        }
                    }
                }
            }
        }

        private fun fillLeafDisc(
            world: TerrainWorld,
            cx: Int,
            cz: Int,
            y: Int,
            r: Float,
            leaf: BlockType
        ) {
            if (y < 0 || y >= world.sizeY) return
            val lim = ceil(r).toInt()
            val r2 = r * r
            for (dx in -lim - 1..lim) {
                val ox = dx + 0.5f
                for (dz in -lim - 1..lim) {
                    val oz = dz + 0.5f
                    if (ox * ox + oz * oz > r2) continue
                    val bx = cx + dx
                    val bz = cz + dz
                    if (world.inBounds(bx, y, bz) && world.isAir(bx, y, bz)) {
                        world.setBlock(bx, y, bz, leaf)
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
