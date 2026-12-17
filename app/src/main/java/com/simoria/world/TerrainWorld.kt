package com.simoria.world

/**
 * Dense voxel grid for the floating tabletop island.
 * Layout is XZ columns with Y height. Units are voxel blocks (1.0 = one cube).
 */
class TerrainWorld(
    val sizeX: Int,
    val sizeY: Int,
    val sizeZ: Int
) {
    private val blocks: ByteArray = ByteArray(sizeX * sizeY * sizeZ)

    /** Water surface height in world units (blocks). */
    var waterLevel: Int = 0

    /** Highest non-air block per column (for placement / AI). */
    private val heightMap: IntArray = IntArray(sizeX * sizeZ)

    val volume: Int get() = sizeX * sizeY * sizeZ

    fun index(x: Int, y: Int, z: Int): Int = (y * sizeZ + z) * sizeX + x

    fun inBounds(x: Int, y: Int, z: Int): Boolean =
        x in 0 until sizeX && y in 0 until sizeY && z in 0 until sizeZ

    fun getBlock(x: Int, y: Int, z: Int): BlockType {
        if (!inBounds(x, y, z)) return BlockType.AIR
        return BlockType.fromId(blocks[index(x, y, z)].toInt() and 0xFF)
    }

    fun getBlockId(x: Int, y: Int, z: Int): Int {
        if (!inBounds(x, y, z)) return 0
        return blocks[index(x, y, z)].toInt() and 0xFF
    }

    fun setBlock(x: Int, y: Int, z: Int, type: BlockType) {
        if (!inBounds(x, y, z)) return
        blocks[index(x, y, z)] = type.id.toByte()
    }

    fun setBlockId(x: Int, y: Int, z: Int, id: Int) {
        if (!inBounds(x, y, z)) return
        blocks[index(x, y, z)] = (id and 0xFF).toByte()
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

    fun rebuildHeightMap() {
        for (z in 0 until sizeZ) {
            for (x in 0 until sizeX) {
                var h = -1
                for (y in sizeY - 1 downTo 0) {
                    val t = getBlock(x, y, z)
                    if (t != BlockType.AIR && !t.isLiquid) {
                        h = y
                        break
                    }
                }
                heightMap[z * sizeX + x] = h
            }
        }
    }

    /** Surface height (top solid y) at column, or -1 if empty. */
    fun surfaceY(x: Int, z: Int): Int {
        if (x !in 0 until sizeX || z !in 0 until sizeZ) return -1
        return heightMap[z * sizeX + x]
    }

    /** Walkable surface world Y (top of block + 1) at column. */
    fun walkSurfaceY(x: Int, z: Int): Float {
        val h = surfaceY(x, z)
        return if (h < 0) waterLevel.toFloat() else (h + 1).toFloat()
    }

    /** World-space centre of the island on XZ. */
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
        System.arraycopy(blocks, 0, w.blocks, 0, blocks.size)
        w.rebuildHeightMap()
        return w
    }
}
