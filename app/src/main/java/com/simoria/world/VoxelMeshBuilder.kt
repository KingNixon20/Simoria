package com.simoria.world

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Builds a single, heavily culled terrain mesh from a [TerrainWorld].
 *
 * The world is meshed at micro-voxel resolution (1056² columns). Smooth
 * terrain shading is kept: top terrain faces take their normal from the
 * surrounding height field and their colour from neighbouring surface
 * blocks, so adjacent micro-cells read as one continuous sunlit landscape.
 *
 * To keep the mesh small despite the huge cell count, flat uniform faces are
 * greedy-merged into rectangles (a flat rock slab collapses to a handful of
 * quads per chunk), while sloped / colour-transition faces keep their exact
 * per-corner attributes.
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

    private val EMPTY_MESH = MeshData(FloatArray(0), IntArray(0), 0)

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

    // --- Greedy-mesh plane tables (per face) ------------------------------
    // Normal axis, and the two in-plane axes (u fast, v slow).
    private val F_N_AXIS = intArrayOf(0, 0, 1, 1, 2, 2)
    private val F_U_AXIS = intArrayOf(2, 2, 0, 0, 0, 0)
    private val F_V_AXIS = intArrayOf(1, 1, 2, 2, 1, 1)
    private val F_PLANE_OFF = intArrayOf(1, 0, 1, 0, 1, 0)

    // Corner (du, dv) bits matching the CCW corner order above.
    private val F_CORNER_DU = arrayOf(
        intArrayOf(1, 1, 0, 0), // +X
        intArrayOf(0, 0, 1, 1), // -X
        intArrayOf(0, 1, 1, 0), // +Y
        intArrayOf(0, 1, 1, 0), // -Y
        intArrayOf(0, 0, 1, 1), // +Z
        intArrayOf(1, 1, 0, 0)  // -Z
    )
    private val F_CORNER_DV = arrayOf(
        intArrayOf(1, 0, 0, 1), // +X
        intArrayOf(1, 0, 0, 1), // -X
        intArrayOf(1, 1, 0, 0), // +Y
        intArrayOf(0, 0, 1, 1), // -Y
        intArrayOf(1, 0, 0, 1), // +Z
        intArrayOf(1, 0, 0, 1)  // -Z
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
        val colB: FloatArray,
        /** Highest non-empty block row in the region (bounds the face pass). */
        val maxY: Int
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
        var maxColumnTop = 0

        for (z in z0 until z0 + h) {
            for (x in x0 until x0 + w) {
                val hint = world.topAnyY(x, z)
                if (hint < 0) continue
                if (hint > maxColumnTop) maxColumnTop = hint
                val startY = hint.coerceAtMost(world.sizeY - 1)
                for (y in startY downTo 0) {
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
        val maxY = maxOf(maxColumnTop, world.waterLevel).coerceIn(0, world.sizeY - 1)
        return SurfaceFields(x0, z0, w, h, topY, colR, colG, colB, maxY)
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

    // ------------------------------------------------------------------
    // Per-face attribute evaluation
    // ------------------------------------------------------------------

    /**
     * Fills [out] with 4 corners × (normal xyz, colour rgb, alpha).
     * Uses the same smooth terrain shading / bevel / AO rules as before.
     */
    private fun computeFaceAttrs(
        world: TerrainWorld,
        fields: SurfaceFields,
        type: BlockType,
        x: Int, y: Int, z: Int,
        face: Int,
        rgba: FloatArray,
        out: FloatArray,
        scratchN: FloatArray,
        scratchC: FloatArray
    ) {
        val corners = FACE_CORNERS[face]
        val n = FACE_NORMALS[face]

        BlockType.unpackRgba(type.rgba, rgba)

        val alpha = if (type.isLiquid) 1f else rgba[3]
        val isTop = face == 2
        val terrain = type.isTerrain

        var bevelBlend = 0f
        if (terrain && !isTop && face != 3) {
            val ownTop = fields.indexOrNeg(x, z).let { if (it >= 0) fields.topY[it] else Float.NaN }
            val nbTop = fields.indexOrNeg(x + n[0], z + n[2]).let {
                if (it >= 0) fields.topY[it] else Float.NaN
            }
            if (!ownTop.isNaN() && !nbTop.isNaN() && abs(ownTop - nbTop) <= BEVEL_STEP) {
                bevelBlend = 0.6f
            }
        }

        val nxF = n[0].toFloat()
        val nyF = n[1].toFloat()
        val nzF = n[2].toFloat()

        for (ci in 0 until 4) {
            val c = corners[ci]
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
                    scratchN,
                    scratchC
                )
                if (hasShade) {
                    if (isTop) {
                        nx = scratchN[0]
                        ny = scratchN[1]
                        nz = scratchN[2]
                        cr = rgba[0] * 0.42f + scratchC[0] * 0.58f
                        cg = rgba[1] * 0.42f + scratchC[1] * 0.58f
                        cb = rgba[2] * 0.42f + scratchC[2] * 0.58f
                    } else {
                        nx = nxF * (1f - bevelBlend) + scratchN[0] * bevelBlend
                        ny = nyF * (1f - bevelBlend) + scratchN[1] * bevelBlend
                        nz = nzF * (1f - bevelBlend) + scratchN[2] * bevelBlend
                    }
                }
            }

            val ao = vertexAo(world, x, y, z, c, n)
            val aoMul = if (isTop) 0.82f + 0.18f * ao else 0.72f + 0.28f * ao
            val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)

            val o = ci * 7
            out[o] = nx / nLen
            out[o + 1] = ny / nLen
            out[o + 2] = nz / nLen
            out[o + 3] = (cr * aoMul).coerceIn(0f, 1f)
            out[o + 4] = (cg * aoMul).coerceIn(0f, 1f)
            out[o + 5] = (cb * aoMul).coerceIn(0f, 1f)
            out[o + 6] = alpha
        }
    }

    private fun isUniformAttr(attr: FloatArray): Boolean {
        for (ci in 1 until 4) {
            val o = ci * 7
            for (k in 0 until 7) {
                if (attr[o + k].toRawBits() != attr[k].toRawBits()) return false
            }
        }
        return true
    }

    // ------------------------------------------------------------------
    // Greedy mesh writer
    // ------------------------------------------------------------------

    private class MeshWriter {
        var verts = FloatArray(16 * 1024)
        var vertSize = 0
        var idx = IntArray(6 * 1024)
        var idxSize = 0

        fun ensureVerts(additional: Int) {
            if (vertSize + additional > verts.size) {
                verts = verts.copyOf(maxOf(vertSize + additional, verts.size * 2))
            }
        }

        fun ensureIdx(additional: Int) {
            if (idxSize + additional > idx.size) {
                idx = idx.copyOf(maxOf(idxSize + additional, idx.size * 2))
            }
        }

        fun beginQuad(): Int {
            ensureVerts(4 * FLOATS_PER_VERTEX)
            ensureIdx(6)
            return vertSize / FLOATS_PER_VERTEX
        }

        fun vertex(
            vx: Float, vy: Float, vz: Float,
            nx: Float, ny: Float, nz: Float,
            r: Float, g: Float, b: Float, a: Float
        ) {
            var c = vertSize
            verts[c++] = vx
            verts[c++] = vy
            verts[c++] = vz
            verts[c++] = nx
            verts[c++] = ny
            verts[c++] = nz
            verts[c++] = r
            verts[c++] = g
            verts[c++] = b
            verts[c++] = a
            vertSize = c
        }

        fun quadIndices(base: Int) {
            idx[idxSize] = base
            idx[idxSize + 1] = base + 1
            idx[idxSize + 2] = base + 2
            idx[idxSize + 3] = base
            idx[idxSize + 4] = base + 2
            idx[idxSize + 5] = base + 3
            idxSize += 6
        }

        fun toMesh(): MeshData {
            return MeshData(
                vertices = verts.copyOf(vertSize),
                indices = idx.copyOf(idxSize),
                vertexCount = vertSize / FLOATS_PER_VERTEX
            )
        }
    }

    // Reusable per-build scratch (mesh building is single-threaded).
    private var sigVals = FloatArray(7 * 128)
    private var sigHashes = LongArray(128)
    private var sigCount = 0

    private fun internUniformSig(attr: FloatArray): Int {
        var h = -3750763034362895579L
        for (k in 0 until 7) {
            h = (h xor (attr[k].toRawBits().toLong() and 0xFFFFFFFFL)) * 1099511628211L
        }
        for (i in 0 until sigCount) {
            if (sigHashes[i] != h) continue
            val off = i * 7
            var eq = true
            for (k in 0 until 7) {
                if (sigVals[off + k].toRawBits() != attr[k].toRawBits()) {
                    eq = false
                    break
                }
            }
            if (eq) return i
        }
        val need = (sigCount + 1) * 7
        if (need > sigVals.size) {
            sigVals = sigVals.copyOf(maxOf(need, sigVals.size * 2))
        }
        if (sigCount + 1 > sigHashes.size) {
            sigHashes = sigHashes.copyOf(maxOf(sigCount + 1, sigHashes.size * 2))
        }
        val off = sigCount * 7
        for (k in 0 until 7) sigVals[off + k] = attr[k]
        sigHashes[sigCount] = h
        sigCount++
        return sigCount - 1
    }

    private fun emitSingleFace(
        out: MeshWriter,
        face: Int,
        bx: Int, by: Int, bz: Int,
        attr: FloatArray
    ) {
        val corners = FACE_CORNERS[face]
        val base = out.beginQuad()
        for (ci in 0 until 4) {
            val c = corners[ci]
            val o = ci * 7
            out.vertex(
                (bx + c[0]).toFloat(), (by + c[1]).toFloat(), (bz + c[2]).toFloat(),
                attr[o], attr[o + 1], attr[o + 2],
                attr[o + 3], attr[o + 4], attr[o + 5], attr[o + 6]
            )
        }
        out.quadIndices(base)
    }

    private fun emitMergedQuad(
        out: MeshWriter,
        face: Int,
        planeCoord: Int,
        u0: Int, u1: Int,
        v0: Int, v1: Int,
        sigId: Int
    ) {
        val nAxis = F_N_AXIS[face]
        val uAxis = F_U_AXIS[face]
        val vAxis = F_V_AXIS[face]
        val du = F_CORNER_DU[face]
        val dv = F_CORNER_DV[face]
        val sOff = sigId * 7
        val nx = sigVals[sOff]
        val ny = sigVals[sOff + 1]
        val nz = sigVals[sOff + 2]
        val cr = sigVals[sOff + 3]
        val cg = sigVals[sOff + 4]
        val cb = sigVals[sOff + 5]
        val ca = sigVals[sOff + 6]

        val base = out.beginQuad()
        for (ci in 0 until 4) {
            val uu = if (du[ci] == 1) u1 else u0
            val vv = if (dv[ci] == 1) v1 else v0
            var px = 0f
            var py = 0f
            var pz = 0f
            when (nAxis) {
                0 -> px = planeCoord.toFloat()
                1 -> py = planeCoord.toFloat()
                else -> pz = planeCoord.toFloat()
            }
            when (uAxis) {
                0 -> px = uu.toFloat()
                1 -> py = uu.toFloat()
                else -> pz = uu.toFloat()
            }
            when (vAxis) {
                0 -> px = vv.toFloat()
                1 -> py = vv.toFloat()
                else -> pz = vv.toFloat()
            }
            out.vertex(px, py, pz, nx, ny, nz, cr, cg, cb, ca)
        }
        out.quadIndices(base)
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
        val out = MeshWriter()
        val rgba = FloatArray(4)
        val attr = FloatArray(28)
        val scratchN = FloatArray(3)
        val scratchC = FloatArray(3)

        for (face in 0..5) {
            val nAxis = F_N_AXIS[face]
            val uAxis = F_U_AXIS[face]
            val vAxis = F_V_AXIS[face]
            val planeOff = F_PLANE_OFF[face]
            val nrm = FACE_NORMALS[face]
            val nrmX = nrm[0]
            val nrmY = nrm[1]
            val nrmZ = nrm[2]

            val sLo = when (nAxis) { 0 -> minX; 1 -> 0; else -> minZ }
            val sHi = when (nAxis) { 0 -> maxX; 1 -> fields.maxY + 1; else -> maxZ }
            val uLo = when (uAxis) { 0 -> minX; 1 -> 0; else -> minZ }
            val uHi = when (uAxis) { 0 -> maxX; 1 -> fields.maxY + 1; else -> maxZ }
            val vLo = when (vAxis) { 0 -> minX; 1 -> 0; else -> minZ }
            val vHi = when (vAxis) { 0 -> maxX; 1 -> fields.maxY + 1; else -> maxZ }
            val uLen = uHi - uLo
            val vLen = vHi - vLo
            if (uLen <= 0 || vLen <= 0) continue
            val mask = IntArray(uLen * vLen)

            for (slice in sLo until sHi) {
                java.util.Arrays.fill(mask, -1)
                sigCount = 0

                // --- Build the face mask; emit non-uniform faces directly ---
                for (vi in 0 until vLen) {
                    val V = vLo + vi
                    val maskRow = vi * uLen
                    for (ui in 0 until uLen) {
                        val U = uLo + ui
                        var bx = 0
                        var by = 0
                        var bz = 0
                        when (nAxis) {
                            0 -> bx = slice
                            1 -> by = slice
                            else -> bz = slice
                        }
                        when (uAxis) {
                            0 -> bx = U
                            1 -> by = U
                            else -> bz = U
                        }
                        when (vAxis) {
                            0 -> bx = V
                            1 -> by = V
                            else -> bz = V
                        }

                        val type = world.getBlock(bx, by, bz)
                        if (type == BlockType.AIR) continue
                        if (type.isLiquid != includeWater) continue
                        // World-floor bottom faces are hidden under the slab
                        if (face == 3 && by == 0) continue

                        val other = world.getBlock(bx + nrmX, by + nrmY, bz + nrmZ)
                        val visible = other == BlockType.AIR ||
                            (other.isLiquid && !type.isLiquid) ||
                            (other.isTransparent && !type.isTransparent)
                        if (!visible) continue
                        if (type.isLiquid && other.isSolid) continue

                        computeFaceAttrs(
                            world, fields, type, bx, by, bz, face,
                            rgba, attr, scratchN, scratchC
                        )
                        if (isUniformAttr(attr)) {
                            val id = internUniformSig(attr)
                            mask[maskRow + ui] = id
                        } else {
                            emitSingleFace(out, face, bx, by, bz, attr)
                        }
                    }
                }

                // --- Greedy merge uniform faces into rectangles -------------
                val planeCoord = slice + planeOff
                for (vi in 0 until vLen) {
                    var ui = 0
                    while (ui < uLen) {
                        val id = mask[vi * uLen + ui]
                        if (id < 0) {
                            ui++
                            continue
                        }
                        var w = 1
                        while (ui + w < uLen && mask[vi * uLen + ui + w] == id) w++
                        var h = 1
                        var extend = true
                        while (extend && vi + h < vLen) {
                            val base = (vi + h) * uLen + ui
                            for (k in 0 until w) {
                                if (mask[base + k] != id) {
                                    extend = false
                                    break
                                }
                            }
                            if (extend) h++
                        }
                        emitMergedQuad(
                            out, face, planeCoord,
                            uLo + ui, uLo + ui + w,
                            vLo + vi, vLo + vi + h,
                            id
                        )
                        for (hh in 0 until h) {
                            val base = (vi + hh) * uLen + ui
                            for (ww in 0 until w) mask[base + ww] = -1
                        }
                        ui += w
                    }
                }
            }
        }
        return out.toMesh()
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
        val opaque = buildWorld(world, fields, includeWater = false, minX, maxX, minZ, maxZ)
        val water = if (world.waterBlocks == 0) {
            EMPTY_MESH
        } else {
            buildWorld(world, fields, includeWater = true, minX, maxX, minZ, maxZ)
        }
        return WorldMeshes(opaque = opaque, water = water)
    }

    /** Build the whole world as one pair of meshes (small worlds / tests). */
    fun build(world: TerrainWorld): WorldMeshes {
        return buildRegion(world, 0, 0, world.sizeX, world.sizeZ)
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

        val tx: Int
        val ty: Int
        val tz: Int
        if (ny == 0) {
            tx = 0; ty = 1; tz = 0
        } else {
            tx = 1; ty = 0; tz = 0
        }
        val bx = ny * tz - nz * ty
        val by = nz * tx - nx * tz
        val bz = nx * ty - ny * tx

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
        val id = world.getBlockId(x, y, z)
        if (id == 0) return false
        val t = BlockType.fromId(id)
        return t.isSolid && !t.isFoliage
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
            val a = if (color.size > 3) color[3] else 1f
            addBox(cx, cy, cz, sx, sy, sz, color[0], color[1], color[2], a, ao)
        }

        fun addBox(
            cx: Float, cy: Float, cz: Float,
            sx: Float, sy: Float, sz: Float,
            r: Float, g: Float, b: Float,
            a: Float = 1f,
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
