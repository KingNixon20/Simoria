package com.simoria.world

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Builds a single, heavily culled terrain mesh from a [TerrainWorld].
 *
 * Only faces that border air / water / transparent blocks are emitted.
 * Top terrain faces are smooth-shaded: each grid corner derives its normal
 * from the surrounding terrain height field and its colour from the
 * neighbouring surface blocks, so adjacent tiles read as one continuous
 * sunlit landscape instead of disconnected bricks. Small cliff steps get a
 * soft bevel blend and crevices keep a gentle ambient occlusion.
 *
 * Vertex layout (10 floats):
 *   position.xyz | normal.xyz | color.rgba
 */
object VoxelMeshBuilder {

    const val FLOATS_PER_VERTEX = 10

    /** How strongly the height field tilts the smoothed terrain normals. */
    private const val SLOPE_STRENGTH = 0.85f

    /** Max height step that still reads as a gentle slope (beveled side faces). */
    private const val BEVEL_STEP = 2.5f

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

    /**
     * Per-column terrain lookup used for smooth-shading. The terrain surface
     * is the highest [BlockType.isTerrain] block, so trees, huts and other
     * props never bend the ground normals.
     */
    private class SurfaceFields(
        val minX: Int,
        val minZ: Int,
        val width: Int,
        val height: Int,
        val topY: FloatArray,
        val colR: FloatArray,
        val colG: FloatArray,
        val colB: FloatArray
    ) {
        fun indexOrNeg(x: Int, z: Int): Int {
            if (x < minX || x >= minX + width) return -1
            if (z < minZ || z >= minZ + height) return -1
            return (z - minZ) * width + (x - minX)
        }
    }

    private fun buildSurfaceFields(
        world: TerrainWorld,
        minX: Int,
        maxX: Int,
        minZ: Int,
        maxZ: Int
    ): SurfaceFields {
        val margin = 2
        val x0 = minX - margin
        val z0 = minZ - margin
        val w = (maxX + margin) - x0
        val h = (maxZ + margin) - z0
        val topY = FloatArray(w * h) { Float.NaN }
        val colR = FloatArray(w * h)
        val colG = FloatArray(w * h)
        val colB = FloatArray(w * h)
        val rgba = FloatArray(4)

        for (z in z0 until z0 + h) {
            for (x in x0 until x0 + w) {
                for (y in world.sizeY - 1 downTo 0) {
                    val t = world.getBlock(x, y, z)
                    if (!t.isTerrain) continue
                    val i = (z - z0) * w + (x - x0)
                    topY[i] = (y + 1).toFloat()
                    BlockType.unpackRgba(t.rgba, rgba)
                    colR[i] = rgba[0]
                    colG[i] = rgba[1]
                    colB[i] = rgba[2]
                    break
                }
            }
        }
        return SurfaceFields(x0, z0, w, h, topY, colR, colG, colB)
    }

    /**
     * Smoothed normal + averaged surface colour at the grid corner (gx, gz).
     * Returns false when no terrain column touches that corner.
     */
    private fun cornerShade(
        fields: SurfaceFields,
        gx: Int,
        gz: Int,
        outNormal: FloatArray,
        outColor: FloatArray
    ): Boolean {
        var hlSum = 0f; var hlN = 0
        var hrSum = 0f; var hrN = 0
        var hbSum = 0f; var hbN = 0
        var hfSum = 0f; var hfN = 0
        var crSum = 0f; var cgSum = 0f; var cbSum = 0f; var cN = 0

        for (k in 0 until 4) {
            val cx = if (k == 0 || k == 2) gx - 1 else gx
            val cz = if (k < 2) gz - 1 else gz
            val i = fields.indexOrNeg(cx, cz)
            if (i < 0) continue
            val top = fields.topY[i]
            if (top.isNaN()) continue
            val left = (k == 0 || k == 2)
            val back = (k < 2)
            if (left) { hlSum += top; hlN++ } else { hrSum += top; hrN++ }
            if (back) { hbSum += top; hbN++ } else { hfSum += top; hfN++ }
            crSum += fields.colR[i]
            cgSum += fields.colG[i]
            cbSum += fields.colB[i]
            cN++
        }
        if (cN == 0) return false

        val hl = if (hlN > 0) hlSum / hlN else if (hrN > 0) hrSum / hrN else 0f
        val hr = if (hrN > 0) hrSum / hrN else hl
        val hb = if (hbN > 0) hbSum / hbN else if (hfN > 0) hfSum / hfN else 0f
        val hf = if (hfN > 0) hfSum / hfN else hb

        val dx = (hl - hr) * SLOPE_STRENGTH
        val dz = (hb - hf) * SLOPE_STRENGTH
        val len = sqrt(dx * dx + 1f + dz * dz).coerceAtLeast(1e-4f)
        outNormal[0] = dx / len
        outNormal[1] = 1f / len
        outNormal[2] = dz / len
        outColor[0] = crSum / cN
        outColor[1] = cgSum / cN
        outColor[2] = cbSum / cN
        return true
    }

    private fun buildWorld(
        world: TerrainWorld,
        fields: SurfaceFields,
        includeWater: Boolean,
        minX: Int,
        maxX: Int,
        minZ: Int,
        maxZ: Int
    ): MeshData {
        // Primitive growable buffers — no boxing/allocation per vertex.
        var verts = FloatArray(16 * 1024)
        var vertSize = 0
        var idx = IntArray(6 * 1024)
        var idxSize = 0
        val rgba = FloatArray(4)
        val cornerNormal = FloatArray(3)
        val cornerColor = FloatArray(3)

        for (y in 0 until world.sizeY) {
            for (z in minZ until maxZ) {
                for (x in minX until maxX) {
                    val type = world.getBlock(x, y, z)
                    if (type == BlockType.AIR) continue
                    if (type.isLiquid != includeWater) continue

                    for (face in 0..5) {
                        val n = FACE_NORMALS[face]
                        val nx = x + n[0]
                        val ny = y + n[1]
                        val nz = z + n[2]
                        if (!world.isFaceVisible(x, y, z, nx, ny, nz)) continue
                        // Don't emit water faces against solid that already covers
                        if (type.isLiquid && world.isSolid(nx, ny, nz)) continue

                        val neededVerts = vertSize + 4 * FLOATS_PER_VERTEX
                        if (neededVerts > verts.size) {
                            verts = verts.copyOf(maxOf(neededVerts, verts.size * 2))
                        }
                        if (idxSize + 6 > idx.size) {
                            idx = idx.copyOf(maxOf(idxSize + 6, idx.size * 2))
                        }
                        emitFace(
                            verts, idx, vertSize, idxSize, world, fields, type,
                            x, y, z, face, rgba, cornerNormal, cornerColor
                        )
                        vertSize = neededVerts
                        idxSize += 6
                    }
                }
            }
        }

        return MeshData(
            vertices = verts.copyOf(vertSize),
            indices = idx.copyOf(idxSize),
            vertexCount = vertSize / FLOATS_PER_VERTEX
        )
    }

    /**
     * Build opaque + water meshes for the XZ region [minX, maxX) × [minZ, maxZ).
     * Neighbour lookups still see the full [world], so chunk seams stay closed.
     */
    fun buildRegion(
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int
    ): WorldMeshes {
        val fields = buildSurfaceFields(world, minX, maxX, minZ, maxZ)
        return WorldMeshes(
            opaque = buildWorld(world, fields, includeWater = false, minX, maxX, minZ, maxZ),
            water = buildWorld(world, fields, includeWater = true, minX, maxX, minZ, maxZ)
        )
    }

    /** Build the whole world as one pair of meshes (small worlds / tests). */
    fun build(world: TerrainWorld): WorldMeshes {
        return buildRegion(world, 0, 0, world.sizeX, world.sizeZ)
    }

    private fun emitFace(
        verts: FloatArray,
        idx: IntArray,
        vertSize: Int,
        idxSize: Int,
        world: TerrainWorld,
        fields: SurfaceFields,
        type: BlockType,
        x: Int,
        y: Int,
        z: Int,
        face: Int,
        rgba: FloatArray,
        cornerNormal: FloatArray,
        cornerColor: FloatArray
    ) {
        val base = vertSize / FLOATS_PER_VERTEX
        val corners = FACE_CORNERS[face]
        val n = FACE_NORMALS[face]

        BlockType.unpackRgba(type.rgba, rgba)

        val alpha = if (type.isLiquid) 1f else rgba[3]
        val isTop = face == 2
        val terrain = type.isTerrain

        // Side faces of small terrain steps blend toward the smooth height-field
        // normal, giving slopes a soft bevel instead of hard brick edges.
        var bevelBlend = 0f
        if (terrain && !isTop && face != 3) {
            val ownTop = fields.indexOrNeg(x, z).let { if (it >= 0) fields.topY[it] else Float.NaN }
            val nbTop = fields.indexOrNeg(x + n[0], z + n[2]).let {
                if (it >= 0) fields.topY[it] else Float.NaN
            }
            if (!ownTop.isNaN() && !nbTop.isNaN() &&
                abs(ownTop - nbTop) <= BEVEL_STEP
            ) {
                bevelBlend = 0.6f
            }
        }

        var cursor = vertSize
        val nxF = n[0].toFloat()
        val nyF = n[1].toFloat()
        val nzF = n[2].toFloat()

        for (ci in 0 until 4) {
            val c = corners[ci]
            val vx = (x + c[0]).toFloat()
            val vy = (y + c[1]).toFloat()
            val vz = (z + c[2]).toFloat()

            var nx = nxF
            var ny = nyF
            var nz = nzF
            var cr = rgba[0]
            var cg = rgba[1]
            var cb = rgba[2]

            if (terrain && (isTop || bevelBlend > 0f)) {
                val hasShade = cornerShade(
                    fields,
                    x + c[0],
                    z + c[2],
                    cornerNormal,
                    cornerColor
                )
                if (hasShade) {
                    if (isTop) {
                        nx = cornerNormal[0]
                        ny = cornerNormal[1]
                        nz = cornerNormal[2]
                        // Blend toward the averaged neighbourhood colour so
                        // tile boundaries fade into one continuous surface.
                        cr = rgba[0] * 0.42f + cornerColor[0] * 0.58f
                        cg = rgba[1] * 0.42f + cornerColor[1] * 0.58f
                        cb = rgba[2] * 0.42f + cornerColor[2] * 0.58f
                    } else {
                        nx = nxF * (1f - bevelBlend) + cornerNormal[0] * bevelBlend
                        ny = nyF * (1f - bevelBlend) + cornerNormal[1] * bevelBlend
                        nz = nzF * (1f - bevelBlend) + cornerNormal[2] * bevelBlend
                    }
                }
            }

            val ao = vertexAo(world, x, y, z, c, n)
            val aoMul = if (isTop) 0.82f + 0.18f * ao else 0.72f + 0.28f * ao

            val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
            verts[cursor++] = vx
            verts[cursor++] = vy
            verts[cursor++] = vz
            verts[cursor++] = nx / nLen
            verts[cursor++] = ny / nLen
            verts[cursor++] = nz / nLen
            verts[cursor++] = (cr * aoMul).coerceIn(0f, 1f)
            verts[cursor++] = (cg * aoMul).coerceIn(0f, 1f)
            verts[cursor++] = (cb * aoMul).coerceIn(0f, 1f)
            verts[cursor++] = alpha
        }

        // Two triangles (0,1,2) (0,2,3)
        idx[idxSize] = base
        idx[idxSize + 1] = base + 1
        idx[idxSize + 2] = base + 2
        idx[idxSize + 3] = base
        idx[idxSize + 4] = base + 2
        idx[idxSize + 5] = base + 3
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
        corner: IntArray,
        normal: IntArray
    ): Float {
        val nx = normal[0]
        val ny = normal[1]
        val nz = normal[2]

        // Two tangent axes orthogonal to the normal
        val tx: Int
        val ty: Int
        val tz: Int
        if (ny == 0) {
            tx = 0; ty = 1; tz = 0
        } else {
            tx = 1; ty = 0; tz = 0
        }
        // bitangent = n × t
        val bx = ny * tz - nz * ty
        val by = nz * tx - nx * tz
        val bz = nx * ty - ny * tx

        // Corner sign in tangent/bitangent plane
        val cx = corner[0] - 0.5f
        val cy = corner[1] - 0.5f
        val cz = corner[2] - 0.5f

        val st = if (cx * tx + cy * ty + cz * tz >= 0f) 1 else -1
        val sb = if (cx * bx + cy * by + cz * bz >= 0f) 1 else -1

        val tox = tx * st
        val toy = ty * st
        val toz = tz * st
        val box = bx * sb
        val boy = by * sb
        val boz = bz * sb

        val side1 = occluded(world, x + nx + tox, y + ny + toy, z + nz + toz)
        val side2 = occluded(world, x + nx + box, y + ny + boy, z + nz + boz)
        val cornerOcc = occluded(
            world,
            x + nx + tox + box,
            y + ny + toy + boy,
            z + nz + toz + boz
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

    /**
     * Fast append-only box batcher for entities / props.
     * Avoids repeated [merge] calls, which copy the whole mesh per box.
     */
    class BoxBatch(initialBoxes: Int = 64) {
        private var verts = FloatArray(maxOf(1, initialBoxes) * 24 * FLOATS_PER_VERTEX)
        private var indices = IntArray(maxOf(1, initialBoxes) * 36)
        private var vertSize = 0
        private var idxSize = 0

        fun isEmpty(): Boolean = vertSize == 0

        fun addBox(
            cx: Float, cy: Float, cz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray,
            ao: Float = 1f
        ) {
            val neededVerts = vertSize + 24 * FLOATS_PER_VERTEX
            if (neededVerts > verts.size) {
                verts = verts.copyOf(maxOf(neededVerts, verts.size * 2))
            }
            val neededIdx = idxSize + 36
            if (neededIdx > indices.size) {
                indices = indices.copyOf(maxOf(neededIdx, indices.size * 2))
            }

            val hx = sx * 0.5f
            val hy = sy * 0.5f
            val hz = sz * 0.5f
            val x0 = cx - hx; val x1 = cx + hx
            val y0 = cy - hy; val y1 = cy + hy
            val z0 = cz - hz; val z1 = cz + hz
            val r = color[0]; val g = color[1]; val b = color[2]
            val a = if (color.size > 3) color[3] else 1f

            // +Y
            addFace(0f, 1f, 0f, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, r, g, b, a, ao)
            // -Y
            addFace(0f, -1f, 0f, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, r, g, b, a, ao)
            // +X
            addFace(1f, 0f, 0f, x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0, r, g, b, a, ao)
            // -X
            addFace(-1f, 0f, 0f, x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1, r, g, b, a, ao)
            // +Z
            addFace(0f, 0f, 1f, x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1, r, g, b, a, ao)
            // -Z
            addFace(0f, 0f, -1f, x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0, r, g, b, a, ao)
        }

        private fun addFace(
            nx: Float, ny: Float, nz: Float,
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            cx: Float, cy: Float, cz: Float,
            dx: Float, dy: Float, dz: Float,
            r: Float, g: Float, b: Float, a: Float,
            ao: Float
        ) {
            val base = vertSize / FLOATS_PER_VERTEX
            // Light baked top-lift only — the scene shader applies real sun + shadows.
            val shade = 0.93f + 0.07f * max(ny, 0f)
            val cr = (r * shade * ao).coerceIn(0f, 1f)
            val cg = (g * shade * ao).coerceIn(0f, 1f)
            val cb = (b * shade * ao).coerceIn(0f, 1f)

            var c = vertSize
            fun vertex(vx: Float, vy: Float, vz: Float) {
                verts[c++] = vx; verts[c++] = vy; verts[c++] = vz
                verts[c++] = nx; verts[c++] = ny; verts[c++] = nz
                verts[c++] = cr; verts[c++] = cg; verts[c++] = cb; verts[c++] = a
            }
            vertex(ax, ay, az)
            vertex(bx, by, bz)
            vertex(cx, cy, cz)
            vertex(dx, dy, dz)
            vertSize = c

            indices[idxSize] = base
            indices[idxSize + 1] = base + 1
            indices[idxSize + 2] = base + 2
            indices[idxSize + 3] = base
            indices[idxSize + 4] = base + 2
            indices[idxSize + 5] = base + 3
            idxSize += 6
        }

        fun toMesh(): MeshData {
            return MeshData(
                vertices = verts.copyOf(vertSize),
                indices = indices.copyOf(idxSize),
                vertexCount = vertSize / FLOATS_PER_VERTEX
            )
        }
    }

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
        val batch = BoxBatch(1)
        batch.addBox(cx, cy, cz, sx, sy, sz, color, ao)
        return batch.toMesh()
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
