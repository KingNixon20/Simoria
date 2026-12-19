package com.simoria.world

/**
 * Dense logical voxel grid with chunked sparse storage.
 *
 * The world can be very large (over 100M logical cells) while only the
 * chunks that actually contain blocks are allocated: a flat world costs a
 * few MB, and memory grows only where the player builds.
 *
 * Layout is XZ columns with Y height. Units are micro-voxel blocks
 * (1.0 = one micro cube). Per-column [heightMap] (highest non-air,
 * non-liquid block) and [topAnyMap] (highest non-air block, liquids
 * included) are kept up to date incrementally on every [setBlock].
 */
class TerrainWorld(
    val sizeX: Int,
    val sizeY: Int,
    val sizeZ: Int
) {
    private companion object {
        const val CHUNK_X_SHIFT = 5
        const val CHUNK_Y_SHIFT = 3
        const val CHUNK_Z_SHIFT = 5
        const val CHUNK_X = 1 shl CHUNK_X_SHIFT   // 32
        const val CHUNK_Y = 1 shl CHUNK_Y_SHIFT   // 8
        const val CHUNK_Z = 1 shl CHUNK_Z_SHIFT   // 32
        const val CHUNK_VOLUME = CHUNK_X * CHUNK_Y * CHUNK_Z
    }

    private val chunksX = (sizeX + CHUNK_X - 1) ushr CHUNK_X_SHIFT
    private val chunksY = (sizeY + CHUNK_Y - 1) ushr CHUNK_Y_SHIFT
    private val chunksZ = (sizeZ + CHUNK_Z - 1) ushr CHUNK_Z_SHIFT
    private val chunks = arrayOfNulls<ByteArray>(chunksX * chunksY * chunksZ)

    /**
     * Optional hook fired for local (non-native-mirror) edits so the native
     * simulation can be kept authoritative for create/terrain commands.
     */
    var onLocalEdit: ((x: Int, y: Int, z: Int, id: Int) -> Unit)? = null

    /** Water surface height in world units (blocks); 0 when there is no sea. */
    var waterLevel: Int = 0

    /** Number of liquid blocks currently in the world (0 = skip water pass). */
    var waterBlocks: Int = 0
        private set

    /**
     * Bumped whenever a non-liquid terrain block changes. Precomputed
     * downscaled masks (see WaterFieldCache) compare against this instead of
     * scanning the grid every frame; water-only moves do NOT bump it.
     */
    var terrainVersion: Long = 0L
        private set

    /** Highest non-air, non-liquid block per column (for placement / AI). */
    private val heightMap: ShortArray = ShortArray(sizeX * sizeZ) { -1 }

    /** Highest non-air block per column, liquids included (for meshing bounds). */
    private val topAnyMap: ShortArray = ShortArray(sizeX * sizeZ) { -1 }

    val volume: Int get() = sizeX * sizeY * sizeZ

    /** Linear cell index used by external cell sets (e.g. water flow). */
    fun index(x: Int, y: Int, z: Int): Int = (y * sizeZ + z) * sizeX + x

    /** Highest non-air, non-liquid block in column (x, z), -1 when empty. */
    fun solidHeight(x: Int, z: Int): Int = heightMap[z * sizeX + x].toInt()

    fun inBounds(x: Int, y: Int, z: Int): Boolean =
        x in 0 until sizeX && y in 0 until sizeY && z in 0 until sizeZ

    private fun chunkIndex(x: Int, y: Int, z: Int): Int =
        (((y ushr CHUNK_Y_SHIFT) * chunksZ + (z ushr CHUNK_Z_SHIFT)) * chunksX) +
            (x ushr CHUNK_X_SHIFT)

    private fun localIndex(x: Int, y: Int, z: Int): Int =
        ((y and (CHUNK_Y - 1)) shl (CHUNK_X_SHIFT + CHUNK_Z_SHIFT)) or
            ((z and (CHUNK_Z - 1)) shl CHUNK_X_SHIFT) or
            (x and (CHUNK_X - 1))

    fun getBlock(x: Int, y: Int, z: Int): BlockType {
        if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) {
            return BlockType.AIR
        }
        val chunk = chunks[chunkIndex(x, y, z)] ?: return BlockType.AIR
        val id = chunk[localIndex(x, y, z)].toInt() and 0xFF
        return BlockType.fromId(id)
    }

    fun getBlockId(x: Int, y: Int, z: Int): Int {
        if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) return 0
        val chunk = chunks[chunkIndex(x, y, z)] ?: return 0
        return chunk[localIndex(x, y, z)].toInt() and 0xFF
    }

    fun setBlock(x: Int, y: Int, z: Int, type: BlockType) {
        if (!inBounds(x, y, z)) return
        val ci = chunkIndex(x, y, z)
        val li = localIndex(x, y, z)
        var chunk = chunks[ci]
        val oldId = if (chunk == null) 0 else chunk[li].toInt() and 0xFF
        val newId = type.id
        if (chunk == null && newId != 0) {
            chunk = ByteArray(CHUNK_VOLUME)
            chunks[ci] = chunk
        }
        if (chunk != null) chunk[li] = newId.toByte()

        if (oldId != newId) {
            val oldLiquid = BlockType.fromId(oldId).isLiquid
            if (oldLiquid != type.isLiquid) {
                waterBlocks += if (type.isLiquid) 1 else -1
            }
            val oldTerrain = oldId != 0 && !oldLiquid
            val newTerrain = newId != 0 && !type.isLiquid
            if (oldTerrain || newTerrain) terrainVersion++
        }

        val col = z * sizeX + x
        val nonAir = newId != 0
        val solid = nonAir && !type.isLiquid

        if (solid) {
            if (y > heightMap[col]) heightMap[col] = y.toShort()
        } else if (y == heightMap[col].toInt()) {
            var ny = y
            while (ny >= 0) {
                val id = getBlockId(x, ny, z)
                if (id != 0 && !BlockType.fromId(id).isLiquid) break
                ny--
            }
            heightMap[col] = ny.toShort()
        }

        if (nonAir) {
            if (y > topAnyMap[col]) topAnyMap[col] = y.toShort()
        } else if (y == topAnyMap[col].toInt()) {
            var ny = y
            while (ny >= 0) {
                if (getBlockId(x, ny, z) != 0) break
                ny--
            }
            topAnyMap[col] = ny.toShort()
        }

        if (oldId != newId) {
            onLocalEdit?.invoke(x, y, z, newId)
        }
    }

    /**
     * Apply a chunk snapshot pushed from the native simulation (render mirror).
     * Only cells that actually changed are written; column height maps are
     * updated incrementally so water flow stays O(changed cells) instead of
     * rescanning every 96-block column.
     */
    fun applyRawChunk(chunkIndex: Int, data: ByteArray, terrainChanged: Boolean) {
        if (chunkIndex < 0 || chunkIndex >= chunks.size) return
        val cx = chunkIndex % chunksX
        val rem = chunkIndex / chunksX
        val cz = rem % chunksZ
        val cy = rem / chunksZ
        var chunk = chunks[chunkIndex]
        if (chunk == null) {
            chunk = ByteArray(CHUNK_VOLUME)
            chunks[chunkIndex] = chunk
        }
        val xStart = cx shl CHUNK_X_SHIFT
        val xEnd = minOf(sizeX, xStart + CHUNK_X)
        val zStart = cz shl CHUNK_Z_SHIFT
        val zEnd = minOf(sizeZ, zStart + CHUNK_Z)
        val yBase = cy shl CHUNK_Y_SHIFT
        val yEnd = minOf(sizeY - 1, yBase + CHUNK_Y - 1)
        val lyShift = CHUNK_X_SHIFT + CHUNK_Z_SHIFT

        for (lz in 0 until CHUNK_Z) {
            val z = zStart + lz
            if (z >= sizeZ) break
            val rowBase = lz shl CHUNK_X_SHIFT
            for (lx in 0 until CHUNK_X) {
                val x = xStart + lx
                if (x >= sizeX) break
                val cellBase = rowBase or lx
                var changed = false
                for (ly in 0 until CHUNK_Y) {
                    val idx = (ly shl lyShift) or cellBase
                    if (chunk[idx] != data[idx]) {
                        changed = true
                        break
                    }
                }
                if (!changed) continue

                var newSolid = -1
                var newAny = -1
                for (ly in 0 until CHUNK_Y) {
                    val idx = (ly shl lyShift) or cellBase
                    val o = chunk[idx].toInt() and 0xFF
                    val n = data[idx].toInt() and 0xFF
                    if (o != n) {
                        if (o == 10 && n != 10) waterBlocks--
                        else if (o != 10 && n == 10) waterBlocks++
                        chunk[idx] = data[idx]
                    }
                    val y = yBase + ly
                    if (y > yEnd) continue
                    if (n != 0) {
                        newAny = y
                        if (n != 10) newSolid = y
                    }
                }

                val col = z * sizeX + x
                val curH = heightMap[col].toInt()
                if (newSolid > curH) {
                    heightMap[col] = newSolid.toShort()
                } else if (curH in yBase..yEnd && newSolid != curH) {
                    var ny = curH - 1
                    while (ny >= 0) {
                        val id = getBlockId(x, ny, z)
                        if (id != 0 && id != 10) break
                        ny--
                    }
                    heightMap[col] = ny.toShort()
                }
                val curTop = topAnyMap[col].toInt()
                if (newAny > curTop) {
                    topAnyMap[col] = newAny.toShort()
                } else if (curTop in yBase..yEnd && newAny != curTop) {
                    var ny = curTop - 1
                    while (ny >= 0) {
                        if (getBlockId(x, ny, z) != 0) break
                        ny--
                    }
                    topAnyMap[col] = ny.toShort()
                }
            }
        }
        if (terrainChanged) terrainVersion++
    }

    /** Total chunk slots (allocated or not) for chunk-index lookups. */
    val chunkSlotCount: Int get() = chunks.size

    /** Drop chunks that no longer exist after a full native terrain resync. */
    fun retainSyncChunks(present: BooleanArray) {
        val n = minOf(present.size, chunks.size)
        for (i in 0 until n) {
            if (chunks[i] != null && !present[i]) chunks[i] = null
        }
    }

    /** Directly install a chunk snapshot during a full native terrain resync. */
    fun acceptSyncChunk(chunkIndex: Int, bytes: ByteArray) {
        if (chunkIndex < 0 || chunkIndex >= chunks.size) return
        val c = chunks[chunkIndex] ?: ByteArray(CHUNK_VOLUME).also { chunks[chunkIndex] = it }
        System.arraycopy(bytes, 0, c, 0, CHUNK_VOLUME)
    }

    /** Apply a slice of the native column height maps during a full resync. */
    fun applySyncColumnMaps(startCol: Int, heights: ShortArray, tops: ShortArray, count: Int) {
        if (count <= 0) return
        System.arraycopy(heights, 0, heightMap, startCol, count)
        System.arraycopy(tops, 0, topAnyMap, startCol, count)
    }

    fun adoptWaterBlockCount(count: Int) {
        waterBlocks = count
    }

    fun markTerrainVersionForSync() {
        terrainVersion++
    }

    /** Iterate all allocated chunk buffers (save/load upload). */
    fun forEachChunk(action: (Int, ByteArray) -> Unit) {
        for (i in chunks.indices) {
            val c = chunks[i] ?: continue
            action(i, c)
        }
    }

    fun setBlockId(x: Int, y: Int, z: Int, id: Int) {
        if (!inBounds(x, y, z)) return
        setBlock(x, y, z, BlockType.fromId(id))
    }

    fun isAir(x: Int, y: Int, z: Int): Boolean = getBlock(x, y, z) == BlockType.AIR

    fun isSolid(x: Int, y: Int, z: Int): Boolean = getBlock(x, y, z).isSolid

    fun isWater(x: Int, y: Int, z: Int): Boolean = getBlock(x, y, z).isLiquid

    /** True when the face between [x,y,z] and its neighbour should be drawn. */
    fun isFaceVisible(x: Int, y: Int, z: Int, nx: Int, ny: Int, nz: Int): Boolean {
        val self = getBlock(x, y, z)
        if (self == BlockType.AIR) return false
        val other = getBlock(nx, ny, nz)
        if (other == BlockType.AIR) return true
        if (other.isLiquid && !self.isLiquid) return true
        if (other.isTransparent && !self.isTransparent) return true
        return false
    }

    /**
     * Fast bulk fill used for the starting flat rock slab: writes every
     * chunk cell in the column with no gaps and initialises the height maps.
     */
    fun fillFlatBase(layerCount: Int, baseType: BlockType, fillType: BlockType) {
        val n = layerCount.coerceIn(1, sizeY)
        val baseId = baseType.id.toByte()
        val fillId = fillType.id.toByte()
        val cyMax = (n - 1) ushr CHUNK_Y_SHIFT
        for (cy in 0..cyMax) {
            val yStart = cy shl CHUNK_Y_SHIFT
            val yEnd = minOf(n - 1, yStart + CHUNK_Y - 1)
            for (cz in 0 until chunksZ) {
                val zStart = cz shl CHUNK_Z_SHIFT
                val zEnd = minOf(sizeZ, zStart + CHUNK_Z)
                for (cx in 0 until chunksX) {
                    val ci = (cy * chunksZ + cz) * chunksX + cx
                    var chunk = chunks[ci]
                    if (chunk == null) {
                        chunk = ByteArray(CHUNK_VOLUME)
                        chunks[ci] = chunk
                    } else {
                        java.util.Arrays.fill(chunk, 0.toByte())
                    }
                    val xStart = cx shl CHUNK_X_SHIFT
                    val xEnd = minOf(sizeX, xStart + CHUNK_X)
                    for (y in yStart..yEnd) {
                        val id = if (y == 0) baseId else fillId
                        val ly = y and (CHUNK_Y - 1)
                        for (z in zStart until zEnd) {
                            val row = (ly shl (CHUNK_X_SHIFT + CHUNK_Z_SHIFT)) or
                                ((z and (CHUNK_Z - 1)) shl CHUNK_X_SHIFT)
                            for (x in xStart until xEnd) {
                                chunk[row or (x and (CHUNK_X - 1))] = id
                            }
                        }
                    }
                }
            }
        }
        val top = (n - 1).toShort()
        for (i in heightMap.indices) {
            heightMap[i] = top
            topAnyMap[i] = top
        }
        waterBlocks = 0
    }

    fun rebuildHeightMap() {
        for (z in 0 until sizeZ) {
            for (x in 0 until sizeX) {
                var h = -1
                var any = -1
                for (y in sizeY - 1 downTo 0) {
                    val t = getBlock(x, y, z)
                    if (t == BlockType.AIR) continue
                    if (any < 0) any = y
                    if (!t.isLiquid) {
                        h = y
                        break
                    }
                }
                heightMap[z * sizeX + x] = h.toShort()
                topAnyMap[z * sizeX + x] = any.toShort()
            }
        }
    }

    /**
     * Fast height-map rebuild from raw chunk bytes: a single linear pass over
     * allocated chunks instead of per-column vertical scans.
     */
    private fun rebuildMapsFromChunks() {
        java.util.Arrays.fill(heightMap, (-1).toShort())
        java.util.Arrays.fill(topAnyMap, (-1).toShort())
        var liquids = 0
        for (ci in chunks.indices) {
            val c = chunks[ci] ?: continue
            val cx = ci % chunksX
            val rem = ci / chunksX
            val cz = rem % chunksZ
            val cy = rem / chunksZ
            val xBase = cx shl CHUNK_X_SHIFT
            val yBase = cy shl CHUNK_Y_SHIFT
            val zBase = cz shl CHUNK_Z_SHIFT
            for (ly in 0 until CHUNK_Y) {
                val y = yBase + ly
                if (y >= sizeY) continue
                val yRow = ly shl (CHUNK_X_SHIFT + CHUNK_Z_SHIFT)
                for (lz in 0 until CHUNK_Z) {
                    val z = zBase + lz
                    if (z >= sizeZ) continue
                    val row = yRow or (lz shl CHUNK_X_SHIFT)
                    val colRow = z * sizeX
                    for (lx in 0 until CHUNK_X) {
                        val x = xBase + lx
                        if (x >= sizeX) break
                        val id = c[row or lx].toInt() and 0xFF
                        if (id == 0) continue
                        val col = colRow + x
                        if (y > topAnyMap[col].toInt()) topAnyMap[col] = y.toShort()
                        if (BlockType.fromId(id).isLiquid) {
                            liquids++
                        } else if (y > heightMap[col].toInt()) {
                            heightMap[col] = y.toShort()
                        }
                    }
                }
            }
        }
        waterBlocks = liquids
    }

    /**
     * Write allocated chunks as [chunkIndex, runCount, (byte value, u16 len-1)*]
     * terminated by -1. Tiny zero-heavy runs keep saves to a few hundred KB.
     */
    fun writeChunksTo(out: java.io.DataOutputStream) {
        val runVals = ByteArray(CHUNK_VOLUME)
        val runLens = ShortArray(CHUNK_VOLUME)
        for (ci in chunks.indices) {
            val c = chunks[ci] ?: continue
            var runs = 0
            var hasData = false
            var i = 0
            while (i < CHUNK_VOLUME) {
                val v = c[i]
                if (v.toInt() != 0) hasData = true
                var j = i + 1
                while (j < CHUNK_VOLUME && c[j] == v) j++
                runVals[runs] = v
                runLens[runs] = (j - i - 1).toShort()
                runs++
                i = j
            }
            if (!hasData) continue
            out.writeInt(ci)
            out.writeInt(runs)
            for (r in 0 until runs) {
                out.writeByte(runVals[r].toInt())
                out.writeShort(runLens[r].toInt())
            }
        }
        out.writeInt(-1)
    }

    fun readChunksFrom(inp: java.io.DataInputStream) {
        java.util.Arrays.fill(chunks, null)
        while (true) {
            val ci = inp.readInt()
            if (ci < 0) break
            if (ci >= chunks.size) throw java.io.IOException("Bad chunk index $ci")
            val runs = inp.readInt()
            val c = ByteArray(CHUNK_VOLUME)
            var pos = 0
            for (r in 0 until runs) {
                val v = inp.readByte()
                val len = (inp.readShort().toInt() and 0xFFFF) + 1
                val end = (pos + len).coerceAtMost(CHUNK_VOLUME)
                java.util.Arrays.fill(c, pos, end, v)
                pos = end
            }
            chunks[ci] = c
        }
        rebuildMapsFromChunks()
        terrainVersion++
    }

    /** Surface height (top solid y) at column, or -1 if empty. */
    fun surfaceY(x: Int, z: Int): Int {
        if (x !in 0 until sizeX || z !in 0 until sizeZ) return -1
        return heightMap[z * sizeX + x].toInt()
    }

    /** Highest non-air block (including liquids) at column, or -1 if empty. */
    fun topAnyY(x: Int, z: Int): Int {
        if (x !in 0 until sizeX || z !in 0 until sizeZ) return -1
        return topAnyMap[z * sizeX + x].toInt()
    }

    /** Walkable surface world Y (top of block + 1) at column. */
    fun walkSurfaceY(x: Int, z: Int): Float {
        val h = surfaceY(x, z)
        return if (h < 0) waterLevel.toFloat() else (h + 1).toFloat()
    }

    /** World-space centre of the world on XZ. */
    val centerX: Float get() = (sizeX - 1) * 0.5f
    val centerZ: Float get() = (sizeZ - 1) * 0.5f

    fun forEachColumn(action: (x: Int, z: Int, surface: Int) -> Unit) {
        for (z in 0 until sizeZ) {
            for (x in 0 until sizeX) {
                action(x, z, surfaceY(x, z))
            }
        }
    }

    fun copy(): TerrainWorld {
        val w = TerrainWorld(sizeX, sizeY, sizeZ)
        w.waterLevel = waterLevel
        w.waterBlocks = waterBlocks
        for (i in chunks.indices) {
            w.chunks[i] = chunks[i]?.copyOf()
        }
        System.arraycopy(heightMap, 0, w.heightMap, 0, heightMap.size)
        System.arraycopy(topAnyMap, 0, w.topAnyMap, 0, topAnyMap.size)
        return w
    }
}
