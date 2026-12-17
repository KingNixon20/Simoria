package com.simoria.world

import kotlin.math.max

/**
 * Builds a single, heavily culled terrain mesh from a [TerrainWorld].
 *
 * Only faces that border air / water / transparent blocks are emitted.
 * Vertex colours bake block palette + corner ambient occlusion so the
 * diorama reads as soft matte voxels with slightly darkened crevices.
 *
 * Vertex layout (10 floats):
 *   position.xyz | normal.xyz | color.rgba
 */
object VoxelMeshBuilder {

    const val FLOATS_PER_VERTEX = 10

    data class MeshData(
        val vertices: FloatArray,
        val indices: IntArray,
        val vertexCount: Int
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = vertexCount * 31 + indices.size
    }

    /** Optional transparent water layer (own draw pass). */
    data class WorldMeshes(
        val opaque: MeshData,
        val water: MeshData
    )

    // Face directions: +X, -X, +Y, -Y, +Z, -Z
    private val FACE_NORMALS = arrayOf(
        intArrayOf(1, 0, 0),
        intArrayOf(-1, 0, 0),
        intArrayOf(0, 1, 0),
        intArrayOf(0, -1, 0),
        intArrayOf(0, 0, 1),
        intArrayOf(0, 0, -1)
    )

    // Corner offsets for each face, CCW when viewed from outside.
    // 4 corners × 3 components.
    private val FACE_CORNERS = arrayOf(
        // +X
        arrayOf(
            intArrayOf(1, 1, 1), intArrayOf(1, 0, 1), intArrayOf(1, 0, 0), intArrayOf(1, 1, 0)
        ),
        // -X
        arrayOf(
            intArrayOf(0, 1, 0), intArrayOf(0, 0, 0), intArrayOf(0, 0, 1), intArrayOf(0, 1, 1)
        ),
        // +Y
        arrayOf(
            intArrayOf(0, 1, 1), intArrayOf(1, 1, 1), intArrayOf(1, 1, 0), intArrayOf(0, 1, 0)
        ),
        // -Y
        arrayOf(
            intArrayOf(0, 0, 0), intArrayOf(1, 0, 0), intArrayOf(1, 0, 1), intArrayOf(0, 0, 1)
        ),
        // +Z
        arrayOf(
            intArrayOf(0, 1, 1), intArrayOf(0, 0, 1), intArrayOf(1, 0, 1), intArrayOf(1, 1, 1)
        ),
        // -Z
        arrayOf(
            intArrayOf(1, 1, 0), intArrayOf(1, 0, 0), intArrayOf(0, 0, 0), intArrayOf(0, 1, 0)
        )
    )

    // Tangents used for AO sampling around each face corner.
    // For each face, for each of 4 corners: two neighbour offsets in the face plane.
    private fun buildWorld(
        world: TerrainWorld,
        includeWater: Boolean
    ): MeshData {
        val verts = ArrayList<Float>(64 * 1024)
        val idx = ArrayList<Int>(64 * 1024)
        val rgba = FloatArray(4)

        for (y in 0 until world.sizeY) {
            for (z in 0 until world.sizeZ) {
                for (x in 0 until world.sizeX) {
                    val type = world.getBlock(x, y, z)
                    if (type == BlockType.AIR) continue
                    if (type.isLiquid != includeWater) continue
                    // Foliage / tiny props are drawn as full cubes here;
                    // entity props handle their own detail.

                    for (face in 0 until 5 + 1) {
                        val n = FACE_NORMALS[face]
                        val nx = x + n[0]
                        val ny = y + n[1]
                        val nz = z + n[2]
                        if (!world.isFaceVisible(x, y, z, nx, ny, nz)) continue
                        // Don't emit water faces against solid that already covers
                        if (type.isLiquid && world.isSolid(nx, ny, nz)) continue

                        emitFace(
                            verts, idx, world, type, x, y, z, face, rgba
                        )
                    }
                }
            }
        }

        return MeshData(
            vertices = verts.toFloatArray(),
            indices = idx.toIntArray(),
            vertexCount = verts.size / FLOATS_PER_VERTEX
        )
    }

    fun build(world: TerrainWorld): WorldMeshes {
        return WorldMeshes(
            opaque = buildWorld(world, includeWater = false),
            water = buildWorld(world, includeWater = true)
        )
    }

    private fun emitFace(
        verts: MutableList<Float>,
        idx: MutableList<Int>,
        world: TerrainWorld,
        type: BlockType,
        x: Int,
        y: Int,
        z: Int,
        face: Int,
        rgba: FloatArray
    ) {
        val base = verts.size / FLOATS_PER_VERTEX
        val corners = FACE_CORNERS[face]
        val n = FACE_NORMALS[face]

        BlockType.unpackRgba(type.rgba, rgba)

        // Slight per-face brightness so cubes read as crisp matte blocks
        val faceShade = when (face) {
            2 -> 1.06f      // top
            3 -> 0.78f      // bottom
            0, 4 -> 0.94f   // +X / +Z
            else -> 0.88f   // -X / -Z
        }

        for (ci in 0 until 4) {
            val c = corners[ci]
            val vx = (x + c[0]).toFloat()
            val vy = (y + c[1]).toFloat()
            val vz = (z + c[2]).toFloat()

            val ao = vertexAo(world, x, y, z, face, c, n)
            val aoMul = 0.55f + 0.45f * ao

            val r = (rgba[0] * faceShade * aoMul).coerceIn(0f, 1f)
            val g = (rgba[1] * faceShade * aoMul).coerceIn(0f, 1f)
            val b = (rgba[2] * faceShade * aoMul).coerceIn(0f, 1f)
            val a = if (type.isLiquid) 0.72f else rgba[3]

            verts += vx; verts += vy; verts += vz
            verts += n[0].toFloat(); verts += n[1].toFloat(); verts += n[2].toFloat()
            verts += r; verts += g; verts += b; verts += a
        }

        // Two triangles (0,1,2) (0,2,3)
        idx += base; idx += base + 1; idx += base + 2
        idx += base; idx += base + 2; idx += base + 3
    }

    /**
     * Classic 0..1 voxel AO: sample side1, side2 and corner occluders
     * around each vertex in the face plane.
     */
    private fun vertexAo(
        world: TerrainWorld,
        x: Int,
        y: Int,
        z: Int,
        face: Int,
        corner: IntArray,
        normal: IntArray
    ): Float {
        // Build two tangent axes orthogonal to the normal
        val n = floatArrayOf(normal[0].toFloat(), normal[1].toFloat(), normal[2].toFloat())
        var tx: Float
        var ty: Float
        var tz: Float
        if (normal[1] == 0) {
            tx = 0f; ty = 1f; tz = 0f
        } else {
            tx = 1f; ty = 0f; tz = 0f
        }
        // bitangent = n × t
        val bx = n[1] * tz - n[2] * ty
        val by = n[2] * tx - n[0] * tz
        val bz = n[0] * ty - n[1] * tx

        // Corner sign in tangent/bitangent plane based on corner position on the unit cube
        // Project corner offset onto axes
        val cx = corner[0].toFloat() - 0.5f
        val cy = corner[1].toFloat() - 0.5f
        val cz = corner[2].toFloat() - 0.5f

        val sT = signOf(cx * tx + cy * ty + cz * tz)
        val sB = signOf(cx * bx + cy * by + cz * bz)

        // Neighbour sample positions relative to the block
        val dx = normal[0]
        val dy = normal[1]
        val dz = normal[2]

        val tOff = floatArrayOf(tx * sT, ty * sT, tz * sT)
        val bOff = floatArrayOf(bx * sB, by * sB, bz * sB)

        val side1 = occluded(
            world,
            x + dx + tOff[0].toInt(),
            y + dy + tOff[1].toInt(),
            z + dz + tOff[2].toInt()
        )
        val side2 = occluded(
            world,
            x + dx + bOff[0].toInt(),
            y + dy + bOff[1].toInt(),
            z + dz + bOff[2].toInt()
        )
        val cornerOcc = occluded(
            world,
            x + dx + tOff[0].toInt() + bOff[0].toInt(),
            y + dy + tOff[1].toInt() + bOff[1].toInt(),
            z + dz + tOff[2].toInt() + bOff[2].toInt()
        )

        return when {
            side1 && side2 -> 0f
            else -> {
                val occ = (if (side1) 1 else 0) + (if (side2) 1 else 0) + (if (cornerOcc) 1 else 0)
                1f - occ * 0.22f
            }
        }
    }

    private fun occluded(world: TerrainWorld, x: Int, y: Int, z: Int): Boolean {
        val t = world.getBlock(x, y, z)
        return t.isSolid && !t.isFoliage && t != BlockType.AIR
    }

    private fun signOf(v: Float): Float = if (v >= 0f) 1f else -1f

    /**
     * Build a simple axis-aligned box mesh for entities / props.
     * [color] is linear float RGB (a=1).
     */
    fun buildBox(
        cx: Float, cy: Float, cz: Float,
        sx: Float, sy: Float, sz: Float,
        color: FloatArray,
        ao: Float = 1f
    ): MeshData {
        val verts = ArrayList<Float>(6 * 4 * FLOATS_PER_VERTEX)
        val idx = ArrayList<Int>(36)
        val hx = sx * 0.5f
        val hy = sy * 0.5f
        val hz = sz * 0.5f

        fun pushFace(
            nx: Float, ny: Float, nz: Float,
            c0: FloatArray, c1: FloatArray, c2: FloatArray, c3: FloatArray
        ) {
            val base = verts.size / FLOATS_PER_VERTEX
            val shade = 0.82f + 0.18f * max(ny, 0f) + 0.08f * max(nx, 0f) + 0.04f * max(nz, 0f)
            for (c in listOf(c0, c1, c2, c3)) {
                verts += c[0]; verts += c[1]; verts += c[2]
                verts += nx; verts += ny; verts += nz
                verts += (color[0] * shade * ao).coerceIn(0f, 1f)
                verts += (color[1] * shade * ao).coerceIn(0f, 1f)
                verts += (color[2] * shade * ao).coerceIn(0f, 1f)
                verts += if (color.size > 3) color[3] else 1f
            }
            idx += base; idx += base + 1; idx += base + 2
            idx += base; idx += base + 2; idx += base + 3
        }

        val x0 = cx - hx; val x1 = cx + hx
        val y0 = cy - hy; val y1 = cy + hy
        val z0 = cz - hz; val z1 = cz + hz

        // +Y
        pushFace(0f, 1f, 0f, floatArrayOf(x0, y1, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x1, y1, z0), floatArrayOf(x0, y1, z0))
        // -Y
        pushFace(0f, -1f, 0f, floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y0, z1), floatArrayOf(x0, y0, z1))
        // +X
        pushFace(1f, 0f, 0f, floatArrayOf(x1, y1, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y1, z0))
        // -X
        pushFace(-1f, 0f, 0f, floatArrayOf(x0, y1, z0), floatArrayOf(x0, y0, z0), floatArrayOf(x0, y0, z1), floatArrayOf(x0, y1, z1))
        // +Z
        pushFace(0f, 0f, 1f, floatArrayOf(x0, y1, z1), floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y1, z1))
        // -Z
        pushFace(0f, 0f, -1f, floatArrayOf(x1, y1, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x0, y0, z0), floatArrayOf(x0, y1, z0))

        return MeshData(verts.toFloatArray(), idx.toIntArray(), verts.size / FLOATS_PER_VERTEX)
    }

    /** Merge meshes (indices rebased). */
    fun merge(a: MeshData, b: MeshData): MeshData {
        if (a.vertices.isEmpty()) return b
        if (b.vertices.isEmpty()) return a
        val v = FloatArray(a.vertices.size + b.vertices.size)
        System.arraycopy(a.vertices, 0, v, 0, a.vertices.size)
        System.arraycopy(b.vertices, 0, v, a.vertices.size, b.vertices.size)
        val offset = a.vertexCount
        val idx = IntArray(a.indices.size + b.indices.size)
        System.arraycopy(a.indices, 0, idx, 0, a.indices.size)
        for (i in b.indices.indices) {
            idx[a.indices.size + i] = b.indices[i] + offset
        }
        return MeshData(v, idx, a.vertexCount + b.vertexCount)
    }
}
