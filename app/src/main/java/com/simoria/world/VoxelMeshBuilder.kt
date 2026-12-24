package com.simoria.world

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Builds a heavily culled terrain mesh from a [TerrainWorld].
 *
 * The world is meshed at true micro-voxel resolution (1056² columns). Every
 * emitted face carries its exact cube normal and per-corner ambient occlusion,
 * so the terrain reads as stacked micro-voxel cubes with crisp stepped edges
 * (no smooth height-field shading or beveled ramps).
 *
 * To keep the mesh small despite the huge cell count, faces with identical
 * attributes are greedy-merged into rectangles. Per-micro-voxel colour
 * variation and seams are added in the fragment shader from the local voxel
 * position, so merged slabs still read as individual micro-voxels up close.
 * Emitted quads are expanded by a tiny overlap so T-junctions and chunk seams
 * can never show cracks / gaps.
 *
 * Vertex layout (10 floats):
 *   position.xyz | normal.xyz | color.rgba
 */
object VoxelMeshBuilder {

    const val FLOATS_PER_VERTEX = 10

    /** Tiny in-plane overlap (blocks) that seals T-junction cracks. */
    private const val FACE_OVERLAP = 0.02f

    /**
     * Downward skirt depth (blocks) hung from a region's perimeter so a
     * coarser LOD partition can never open a visible gap against a finer
     * neighbour whose surface sits at a different height.
     */
    private const val SKIRT_DEPTH = 24

    /**
     * [vertices] / [indices] may be larger than the used range (box batches and
     * reusable writers return their backing arrays without copying); consumers
     * must respect [vertexCount] and [indexCount].
     */
    class MeshData(
        val vertices: FloatArray,
        val indices: IntArray,
        val vertexCount: Int,
        val indexCount: Int = indices.size
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = vertexCount * 31 + indexCount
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

    // ------------------------------------------------------------------
    // Per-face attribute evaluation (crisp micro-voxel cubes)
    // ------------------------------------------------------------------

    /**
     * Fills [out] with 4 corners × (normal xyz, colour rgb, alpha).
     * Normal is the flat cube face normal; colour is the block colour with
     * per-corner ambient occlusion. No height-field smoothing or beveling —
     * every face stays a crisp micro-voxel step.
     */
    private fun computeFaceAttrs(
        world: TerrainWorld,
        type: BlockType,
        x: Int, y: Int, z: Int,
        face: Int,
        rgba: FloatArray,
        out: FloatArray
    ) {
        val corners = FACE_CORNERS[face]
        val n = FACE_NORMALS[face]

        BlockType.unpackRgba(type.rgba, rgba)

        val alpha = if (type.isLiquid) 1f else rgba[3]
        val nxF = n[0].toFloat()
        val nyF = n[1].toFloat()
        val nzF = n[2].toFloat()
        val aoBase = when (face) {
            2 -> 0.86f   // top
            3 -> 0.55f   // bottom
            else -> 0.72f
        }
        val aoSpan = 1f - aoBase

        for (ci in 0 until 4) {
            val c = corners[ci]
            val ao = vertexAo(world, x, y, z, c, n)
            val aoMul = aoBase + aoSpan * ao

            val o = ci * 7
            out[o] = nxF
            out[o + 1] = nyF
            out[o + 2] = nzF
            out[o + 3] = (rgba[0] * aoMul).coerceIn(0f, 1f)
            out[o + 4] = (rgba[1] * aoMul).coerceIn(0f, 1f)
            out[o + 5] = (rgba[2] * aoMul).coerceIn(0f, 1f)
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
    // Distant LOD (coarse uniform-color greedy mesh)
    // ------------------------------------------------------------------

    private var lodGrid = ByteArray(0)

    /**
     * Representative block id for a coarse cell [gx, gy, gz] (stride [step]).
     * Samples the cell's top/mid/bottom so a thin surface layer is never lost.
     */
    private fun lodCellBlock(world: TerrainWorld, gx: Int, gy: Int, gz: Int, step: Int): Int {
        val wx = gx * step + step / 2
        val wz = gz * step + step / 2
        val wy = gy * step
        if (wx < 0 || wz < 0 || wy < 0 || wx >= world.sizeX || wz >= world.sizeZ || wy >= world.sizeY) {
            return 0
        }
        val yTop = (wy + step - 1).coerceAtMost(world.sizeY - 1)
        val topId = world.getBlockId(wx, yTop, wz)
        if (topId != 0) return topId
        val yMid = wy + step / 2
        if (yMid != yTop) {
            val midId = world.getBlockId(wx, yMid, wz)
            if (midId != 0) return midId
        }
        if (wy != yMid) {
            val botId = world.getBlockId(wx, wy, wz)
            if (botId != 0) return botId
        }
        return 0
    }

    /**
     * Largest XZ footprint (blocks per side) that may use exact step=1
     * (full micro-voxel [buildOpaqueRegion]). A single fine chunk (48²)
     * keeps `TerrainSeamTest`'s step=1 identity guarantee. Anything larger
     * (especially a 384² mega) would allocate a ~78 MB greedy mask plus a
     * full-res mesh — the LOD→HD transition OOM.
     */
    private const val MAX_STEP1_REGION = 48

    /** Cap on lod-grid cells; beyond this the step is coarsened, never full-res. */
    private const val LOD_GRID_MAX_CELLS = 8_000_000

    /**
     * Coarse opaque LOD mesh for a distant region: voxels are decimated to
     * [step]-sized cells with flat per-block colours (no per-corner AO), so
     * greedy merging collapses large flat areas into a handful of quads.
     * Water is excluded; overhangs narrower than [step] drop out by design.
     *
     * [step] is clamped up when the region is large: step=1 is only honoured
     * for regions of [MAX_STEP1_REGION]² blocks or less. Oversized lod grids
     * coarsen further instead of falling back to a full-res opaque build.
     */
    fun buildLodRegion(
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int,
        step: Int
    ): MeshData {
        val extentX = maxX - minX
        val extentZ = maxZ - minZ
        if (extentX <= 0 || extentZ <= 0) return EMPTY_MESH
        var stepUse = step.coerceAtLeast(1)
        if (stepUse <= 1) {
            if (maxOf(extentX, extentZ) <= MAX_STEP1_REGION) {
                // Exact micro-voxel lock for fine-chunk-sized regions (seam tests).
                return buildOpaqueRegion(world, minX, minZ, maxX, maxZ)
            }
            // Mega-sized step=1 is a ~78 MB mask + full-res mesh — coarsen.
            stepUse = 2
        }
        val maxY = regionMaxY(world, minX, minZ, maxX, maxZ)

        var gx0 = minX / stepUse
        var gz0 = minZ / stepUse
        var nx = (maxX + stepUse - 1) / stepUse - gx0
        var nz = (maxZ + stepUse - 1) / stepUse - gz0
        var ny = ((maxY + 1) + stepUse - 1) / stepUse
        if (nx <= 0 || nz <= 0 || ny <= 0) return EMPTY_MESH
        var total = nx * ny * nz
        while (total > LOD_GRID_MAX_CELLS && stepUse < 64) {
            stepUse *= 2
            gx0 = minX / stepUse
            gz0 = minZ / stepUse
            nx = (maxX + stepUse - 1) / stepUse - gx0
            nz = (maxZ + stepUse - 1) / stepUse - gz0
            ny = ((maxY + 1) + stepUse - 1) / stepUse
            if (nx <= 0 || nz <= 0 || ny <= 0) return EMPTY_MESH
            total = nx * ny * nz
        }
        if (total > LOD_GRID_MAX_CELLS) return EMPTY_MESH

        if (lodGrid.size < total) lodGrid = ByteArray(total)
        val grid = lodGrid
        var p = 0
        for (gy in 0 until ny) {
            for (gz in 0 until nz) {
                for (gx in 0 until nx) {
                    grid[p++] = lodCellBlock(world, gx0 + gx, gy, gz0 + gz, stepUse).toByte()
                }
            }
        }

        val out = meshWriter
        out.reset()
        val rgba = faceRgbaScratch
        val attr = faceAttrScratch
        var gx = 0
        var gy = 0
        var gz = 0

        for (face in 0..5) {
            val nAxis = F_N_AXIS[face]
            val uAxis = F_U_AXIS[face]
            val vAxis = F_V_AXIS[face]
            val planeOff = F_PLANE_OFF[face]
            val nrm = FACE_NORMALS[face]
            val nrmX = nrm[0]
            val nrmY = nrm[1]
            val nrmZ = nrm[2]
            val dimS = when (nAxis) { 0 -> nx; 1 -> ny; else -> nz }
            val dimU = when (uAxis) { 0 -> nx; 1 -> ny; else -> nz }
            val dimV = when (vAxis) { 0 -> nx; 1 -> ny; else -> nz }
            if (dimS <= 0 || dimU <= 0 || dimV <= 0) continue
            val mask = maskBuffer(dimU * dimV)
            for (slice in 0 until dimS) {
                java.util.Arrays.fill(mask, 0, dimU * dimV, 0)
                // Build face mask.
                for (vi in 0 until dimV) {
                    val maskRow = vi * dimU
                    for (ui in 0 until dimU) {
                        when (nAxis) { 0 -> { gx = slice; gy = 0; gz = 0 }; 1 -> { gy = slice; gx = 0; gz = 0 }; else -> { gz = slice; gx = 0; gy = 0 } }
                        when (uAxis) { 0 -> gx = ui; 1 -> gy = ui; else -> gz = ui }
                        when (vAxis) { 0 -> gx = vi; 1 -> gy = vi; else -> gz = vi }
                        val selfId = cellAt(grid, world, gx0, gz0, nx, ny, nz, gx, gy, gz, stepUse)
                        if (selfId == 0) continue
                        val selfType = BlockType.fromId(selfId)
                        if (selfType.isLiquid) continue
                        val otherId = cellAt(
                            grid, world, gx0, gz0, nx, ny, nz,
                            gx + nrmX, gy + nrmY, gz + nrmZ, stepUse
                        )
                        var visible = otherId == 0
                        if (!visible) {
                            val otherType = BlockType.fromId(otherId)
                            visible = otherType.isLiquid ||
                                (otherType.isTransparent && !selfType.isTransparent)
                        }
                        if (visible) mask[maskRow + ui] = selfId
                    }
                }
                // Greedy merge identical block ids into rectangles.
                for (vi in 0 until dimV) {
                    var ui = 0
                    while (ui < dimU) {
                        val id = mask[vi * dimU + ui]
                        if (id == 0) { ui++; continue }
                        var w = 1
                        while (ui + w < dimU && mask[vi * dimU + ui + w] == id) w++
                        var h = 1
                        var extend = true
                        while (extend && vi + h < dimV) {
                            val base = (vi + h) * dimU + ui
                            for (k in 0 until w) {
                                if (mask[base + k] != id) { extend = false; break }
                            }
                            if (extend) h++
                        }
                        val type = BlockType.fromId(id)
                        BlockType.unpackRgba(type.rgba, rgba)
                        attr[0] = if (nAxis == 0) nrmX.toFloat() else 0f
                        attr[1] = if (nAxis == 1) nrmY.toFloat() else 0f
                        attr[2] = if (nAxis == 2) nrmZ.toFloat() else 0f
                        attr[3] = rgba[0]; attr[4] = rgba[1]; attr[5] = rgba[2]
                        attr[6] = if (type.isLiquid) 1f else rgba[3]
                        val planeCoord = when (nAxis) {
                            0 -> minX + (slice + planeOff) * stepUse
                            1 -> (slice + planeOff) * stepUse
                            else -> minZ + (slice + planeOff) * stepUse
                        }
                        val uBase = when (uAxis) { 0 -> minX; 2 -> minZ; else -> 0 }
                        val vBase = when (vAxis) { 0 -> minX; 2 -> minZ; else -> 0 }
                        emitLodQuad(
                            out, face, planeCoord,
                            uBase + ui * stepUse, uBase + (ui + w) * stepUse,
                            vBase + vi * stepUse, vBase + (vi + h) * stepUse,
                            attr,
                            FACE_OVERLAP
                        )
                        for (hh in 0 until h) {
                            val base = (vi + hh) * dimU + ui
                            for (ww in 0 until w) mask[base + ww] = 0
                        }
                        ui += w
                    }
                }
            }
        }
        // Perimeter apron seals coarse/fine height mismatches at partition edges.
        appendRegionSkirt(out, world, minX, minZ, maxX, maxZ, depth = SKIRT_DEPTH)
        // Copy into pooled arrays so callers can recycle() safely. Returning
        // the shared meshWriter storage (copyArrays=false) and then recycling
        // aliases live writer arrays into floatPool/intPool.
        return out.toMesh(copyArrays = true)
    }

    private fun cellAt(
        grid: ByteArray,
        world: TerrainWorld,
        gx0: Int, gz0: Int,
        nx: Int, ny: Int, nz: Int,
        gx: Int, gy: Int, gz: Int,
        step: Int
    ): Int {
        if (gy < 0 || gy >= ny) return 0
        if (gx in 0 until nx && gz in 0 until nz) {
            return grid[(gy * nz + gz) * nx + gx].toInt() and 0xFF
        }
        return lodCellBlock(world, gx0 + gx, gy, gz0 + gz, step)
    }

    private fun emitLodQuad(
        out: MeshWriter,
        face: Int,
        planeCoord: Int,
        u0: Int, u1: Int,
        v0: Int, v1: Int,
        attr: FloatArray,
        overlap: Float = 0f
    ) {
        val nAxis = F_N_AXIS[face]
        val uAxis = F_U_AXIS[face]
        val vAxis = F_V_AXIS[face]
        val du = F_CORNER_DU[face]
        val dv = F_CORNER_DV[face]
        val base = out.beginQuad()
        for (ci in 0 until 4) {
            val uu = if (du[ci] == 1) u1 + overlap else u0 - overlap
            val vv = if (dv[ci] == 1) v1 + overlap else v0 - overlap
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
            out.vertex(
                px, py, pz,
                attr[0], attr[1], attr[2],
                attr[3], attr[4], attr[5], attr[6]
            )
        }
        out.quadIndices(base)
    }

    /**
     * Vertical apron hung from a region's XZ perimeter. Coarse LOD surfaces
     * and fine voxel surfaces disagree in height along shared partition
     * edges; without this strip the mismatch reads as a bright sky-slit.
     * Columns sample the full world (1-voxel halo), so the apron tracks the
     * true surface rather than the decimated cell height.
     *
     * Appends into [out] so LOD builds can fold the skirt into one upload.
     */
    private fun appendRegionSkirt(
        out: MeshWriter,
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int,
        depth: Int = SKIRT_DEPTH,
        includeWater: Boolean = false
    ) {
        if (maxX <= minX || maxZ <= minZ || depth <= 0) return
        val rgba = faceRgbaScratch

        fun topY(x: Int, z: Int): Int {
            // Prefer the solid cap so the apron hangs from the shoreline,
            // not from mid-lake liquid volume.
            val solid = world.solidHeight(x, z)
            if (solid >= 0) return solid
            return if (includeWater) world.topAnyY(x, z) else -1
        }

        fun emitColumn(x: Int, z: Int, outX: Int, outZ: Int) {
            // outX/outZ is +1/-1/0 pointing outward from the region edge.
            val ty = topY(x, z)
            if (ty < 0) return
            val id = world.getBlockId(x, ty, z)
            if (id == 0) return
            val type = BlockType.fromId(id)
            if (type.isLiquid && !includeWater) return
            BlockType.unpackRgba(type.rgba, rgba)

            val yTop = ty + 1f
            val yBot = (ty + 1 - depth).coerceAtLeast(0).toFloat()
            // Outward push keeps the apron off the neighbour's coplanar strip.
            val push = 0.03f
            val planeX: Float
            val planeZ: Float
            val u0: Float
            val u1: Float
            val nx: Float
            val nz: Float
            when {
                outX > 0 -> {
                    planeX = (x + 1).toFloat() + push; planeZ = 0f
                    u0 = z.toFloat(); u1 = (z + 1).toFloat()
                    nx = 1f; nz = 0f
                }
                outX < 0 -> {
                    planeX = x.toFloat() - push; planeZ = 0f
                    u0 = z.toFloat(); u1 = (z + 1).toFloat()
                    nx = -1f; nz = 0f
                }
                outZ > 0 -> {
                    planeX = 0f; planeZ = (z + 1).toFloat() + push
                    u0 = x.toFloat(); u1 = (x + 1).toFloat()
                    nx = 0f; nz = 1f
                }
                else -> {
                    planeX = 0f; planeZ = z.toFloat() - push
                    u0 = x.toFloat(); u1 = (x + 1).toFloat()
                    nx = 0f; nz = -1f
                }
            }

            // Flat shade matching side faces so the strip blends with terrain.
            val aoMul = 0.72f
            val cr = (rgba[0] * aoMul).coerceIn(0f, 1f)
            val cg = (rgba[1] * aoMul).coerceIn(0f, 1f)
            val cb = (rgba[2] * aoMul).coerceIn(0f, 1f)
            val ca = if (type.isLiquid) 1f else rgba[3]

            // CCW when viewed from outside the region.
            val base = out.beginQuad()
            fun corner(u: Float, y: Float) {
                val px = if (nx != 0f) planeX else u
                val pz = if (nz != 0f) planeZ else u
                out.vertex(px, y, pz, nx, 0f, nz, cr, cg, cb, ca)
            }
            if (nx > 0f || nz > 0f) {
                corner(u0, yTop); corner(u0, yBot); corner(u1, yBot); corner(u1, yTop)
            } else {
                corner(u1, yTop); corner(u1, yBot); corner(u0, yBot); corner(u0, yTop)
            }
            out.quadIndices(base)
        }

        for (x in minX until maxX) {
            emitColumn(x, minZ, 0, -1)
            emitColumn(x, maxZ - 1, 0, 1)
        }
        for (z in minZ + 1 until maxZ - 1) {
            emitColumn(minX, z, -1, 0)
            emitColumn(maxX - 1, z, 1, 0)
        }
    }

    /** Standalone perimeter skirt mesh (debug / water overlays). */
    fun buildRegionSkirt(
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int,
        depth: Int = SKIRT_DEPTH,
        includeWater: Boolean = false
    ): MeshData {
        val skirt = MeshWriter()
        appendRegionSkirt(skirt, world, minX, minZ, maxX, maxZ, depth, includeWater)
        return skirt.toMesh()
    }

    // ------------------------------------------------------------------
    // Greedy mesh writer
    // ------------------------------------------------------------------

    private class MeshWriter(private val pooledArrays: Boolean = false) {
        var verts = FloatArray(16 * 1024)
        var vertSize = 0
        var idx = IntArray(6 * 1024)
        var idxSize = 0

        fun reset() {
            vertSize = 0
            idxSize = 0
        }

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

        fun toMesh(copyArrays: Boolean = true): MeshData {
            val vCount = vertSize / FLOATS_PER_VERTEX
            if (!copyArrays) {
                return MeshData(verts, idx, vCount, idxSize)
            }
            if (vertSize == 0 || idxSize == 0) {
                return VoxelMeshBuilder.EMPTY_MESH
            }
            if (!pooledArrays) {
                return MeshData(
                    vertices = verts.copyOf(vertSize),
                    indices = idx.copyOf(idxSize),
                    vertexCount = vCount,
                    indexCount = idxSize
                )
            }
            // Chunk rebuilds dominate allocation during sculpting: copy the
            // used prefix into recycled storage instead of allocating a few
            // hundred KB on every mesh= (see recycle()).
            val v = VoxelMeshBuilder.acquireFloats(vertSize)
            System.arraycopy(verts, 0, v, 0, vertSize)
            val ix = VoxelMeshBuilder.acquireInts(idxSize)
            System.arraycopy(idx, 0, ix, 0, idxSize)
            return MeshData(v, ix, vCount, idxSize)
        }
    }

    // Reusable per-build scratch (mesh building is single-threaded).
    private var sigVals = FloatArray(7 * 128)
    private var sigHashes = LongArray(128)
    private var sigCount = 0
    private var maskScratch = IntArray(0)
    private val meshWriter = MeshWriter(pooledArrays = true)

    // Per-face attribute rows and the per-slice used map are re-derived on
    // every chunk build, so hoisting them out removes several small
    // allocations from each mesh= rebuild.
    private val faceRgbaScratch = FloatArray(4)
    private val faceAttrScratch = FloatArray(28)
    private var sliceScratch = BooleanArray(0)

    // --- Recycled mesh arrays -------------------------------------------
    // Greedy-meshing a 48³ chunk yields a few hundred KB of vertex/index
    // data; allocating that on every sculpt edit is the main GC spike in the
    // mesh= stage. Retired arrays are pooled (LIFO, capped) and handed back
    // through [recycle] once no consumer holds the MeshData — GL uploads
    // copy into their own staging buffer, so upload-only meshes are safe to
    // recycle immediately after the call that consumed them.
    private const val MESH_POOL_MAX = 12
    private val floatPool = arrayOfNulls<FloatArray>(MESH_POOL_MAX)
    private val intPool = arrayOfNulls<IntArray>(MESH_POOL_MAX)
    private var floatPoolSize = 0
    private var intPoolSize = 0

    private fun acquireFloats(minSize: Int): FloatArray {
        var i = floatPoolSize - 1
        while (i >= 0) {
            val a = floatPool[i]!!
            if (a.size >= minSize) {
                floatPoolSize--
                floatPool[i] = floatPool[floatPoolSize]
                floatPool[floatPoolSize] = null
                return a
            }
            i--
        }
        return FloatArray(minSize)
    }

    private fun acquireInts(minSize: Int): IntArray {
        var i = intPoolSize - 1
        while (i >= 0) {
            val a = intPool[i]!!
            if (a.size >= minSize) {
                intPoolSize--
                intPool[i] = intPool[intPoolSize]
                intPool[intPoolSize] = null
                return a
            }
            i--
        }
        return IntArray(minSize)
    }

    /**
     * Return a mesh produced by the pooled builders (opaque / water / LOD
     * regions) to the array pool. Only call it once nothing references the
     * MeshData any more — the arrays are handed straight to the next build.
     */
    fun recycle(mesh: MeshData) {
        if (mesh.vertexCount <= 0 || mesh.indexCount <= 0) return
        if (floatPoolSize < floatPool.size) floatPool[floatPoolSize++] = mesh.vertices
        if (intPoolSize < intPool.size) intPool[intPoolSize++] = mesh.indices
    }

    private fun maskBuffer(size: Int): IntArray {
        if (maskScratch.size < size) maskScratch = IntArray(size)
        return maskScratch
    }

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
        attr: FloatArray,
        overlap: Float
    ) {
        val corners = FACE_CORNERS[face]
        val n = FACE_NORMALS[face]
        val base = out.beginQuad()
        for (ci in 0 until 4) {
            val c = corners[ci]
            val o = ci * 7
            var px = (bx + c[0]).toFloat()
            var py = (by + c[1]).toFloat()
            var pz = (bz + c[2]).toFloat()
            // Nudge tangential edges out slightly so neighbouring faces overlap
            if (overlap != 0f) {
                if (n[0] == 0) px += if (c[0] == 1) overlap else -overlap
                if (n[1] == 0) py += if (c[1] == 1) overlap else -overlap
                if (n[2] == 0) pz += if (c[2] == 1) overlap else -overlap
            }
            out.vertex(
                px, py, pz,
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
        sigId: Int,
        overlap: Float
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
            val uu = if (du[ci] == 1) u1 + overlap else u0 - overlap
            val vv = if (dv[ci] == 1) v1 + overlap else v0 - overlap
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

    // --- Ground-flora multi-box models ------------------------------------

    /** Deterministic 0..15 hash from cell coords so plants vary per column. */
    private fun plantHash(x: Int, y: Int, z: Int): Int {
        var h = x * 374761393 + y * 668265263 + z * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        return h xor (h ushr 16)
    }

    /** Emit one axis-aligned box as 6 shaded faces. Centre-based sizes. */
    private fun emitBox(
        out: MeshWriter,
        cx: Float, cy: Float, cz: Float,
        sx: Float, sy: Float, sz: Float,
        r: Float, g: Float, b: Float,
        ao: Float = 1f
    ) {
        val x0 = cx - sx * 0.5f; val x1 = cx + sx * 0.5f
        val y0 = cy - sy * 0.5f; val y1 = cy + sy * 0.5f
        val z0 = cz - sz * 0.5f; val z1 = cz + sz * 0.5f
        // (nx,ny,nz) + 4 CCW corners + face shade.
        val faces = arrayOf(
            floatArrayOf(0f, 1f, 0f, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 1f),
            floatArrayOf(0f, -1f, 0f, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0.55f),
            floatArrayOf(1f, 0f, 0f, x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0, 0.78f),
            floatArrayOf(-1f, 0f, 0f, x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1, 0.70f),
            floatArrayOf(0f, 0f, 1f, x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1, 0.86f),
            floatArrayOf(0f, 0f, -1f, x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0, 0.74f)
        )
        for (f in faces) {
            val sh = f[15] * ao
            val cr = (r * sh).coerceIn(0f, 1f)
            val cg = (g * sh).coerceIn(0f, 1f)
            val cb = (b * sh).coerceIn(0f, 1f)
            val nx = f[0]; val ny = f[1]; val nz = f[2]
            val base = out.beginQuad()
            for (ci in 0 until 4) {
                val o = 3 + ci * 3
                out.vertex(f[o], f[o + 1], f[o + 2], nx, ny, nz, cr, cg, cb, 1f)
            }
            out.quadIndices(base)
        }
    }

    /**
     * Multi-box ground-flora models rooted at cell (x, y, z) — the model
     * grows upward from the block's base. Each species has a distinct
     * silhouette; [plantHash] picks per-column jitter so clusters never
     * look stamped.
     */
    private fun emitPlantModel(out: MeshWriter, type: BlockType, x: Int, y: Int, z: Int) {
        val h = plantHash(x, y, z)
        val jx = ((h and 7) - 3.5f) * 0.04f
        val jz = (((h shr 3) and 7) - 3.5f) * 0.04f
        val jh = 0.88f + ((h shr 6) and 7) * 0.04f
        val bx = x + 0.5f + jx
        val bz = z + 0.5f + jz
        val by = y.toFloat()

        when (type) {
            BlockType.FLOWER, BlockType.FLOWER_YELLOW, BlockType.FLOWER_BLUE -> {
                val petal = BlockType.unpackRgba(type.rgba)
                val stemH = 0.42f * jh
                emitBox(out, bx, by + stemH * 0.5f, bz, 0.07f, stemH, 0.07f, 0.28f, 0.55f, 0.24f)
                val py = by + stemH + 0.06f
                val pw = 0.34f + (h and 3) * 0.03f
                emitBox(out, bx, py, bz, pw, 0.10f, 0.14f, petal[0], petal[1], petal[2])
                emitBox(out, bx, py, bz, 0.14f, 0.10f, pw, petal[0], petal[1], petal[2])
                emitBox(out, bx, py + 0.04f, bz, 0.12f, 0.08f, 0.12f, 0.95f, 0.82f, 0.28f)
                if ((h shr 8) and 1 == 1) {
                    val ox = bx + 0.18f; val oz = bz - 0.14f
                    val sh2 = 0.30f * jh
                    emitBox(out, ox, by + sh2 * 0.5f, oz, 0.06f, sh2, 0.06f, 0.28f, 0.55f, 0.24f)
                    emitBox(out, ox, by + sh2 + 0.05f, oz, 0.24f, 0.08f, 0.10f, petal[0], petal[1], petal[2])
                    emitBox(out, ox, by + sh2 + 0.05f, oz, 0.10f, 0.08f, 0.24f, petal[0], petal[1], petal[2])
                }
            }

            BlockType.LEAVES_BUSH -> {
                val leaf = BlockType.unpackRgba(type.rgba)
                val leafD = floatArrayOf(leaf[0] * 0.72f, leaf[1] * 0.72f, leaf[2] * 0.72f)
                val leafL = floatArrayOf(
                    (leaf[0] * 1.18f).coerceAtMost(1f),
                    (leaf[1] * 1.18f).coerceAtMost(1f),
                    (leaf[2] * 1.15f).coerceAtMost(1f)
                )
                val s = jh
                emitBox(out, bx, by + 0.22f * s, bz, 0.78f, 0.40f, 0.78f, leafD[0], leafD[1], leafD[2])
                emitBox(out, bx, by + 0.48f * s, bz, 0.66f, 0.34f, 0.66f, leaf[0], leaf[1], leaf[2])
                emitBox(out, bx, by + 0.72f * s, bz, 0.44f, 0.28f, 0.44f, leafL[0], leafL[1], leafL[2])
                emitBox(out, bx + 0.28f, by + 0.40f * s, bz + 0.12f, 0.34f, 0.30f, 0.34f, leaf[0], leaf[1], leaf[2])
                emitBox(out, bx - 0.26f, by + 0.36f * s, bz - 0.16f, 0.32f, 0.28f, 0.32f, leafD[0], leafD[1], leafD[2])
                if ((h shr 4) and 3 == 0) {
                    emitBox(out, bx + 0.16f, by + 0.58f * s, bz + 0.22f, 0.12f, 0.12f, 0.12f, 0.85f, 0.22f, 0.20f)
                }
            }

            BlockType.FERN -> {
                val frond = BlockType.unpackRgba(type.rgba)
                val frondD = floatArrayOf(frond[0] * 0.65f, frond[1] * 0.70f, frond[2] * 0.65f)
                val s = jh
                emitBox(out, bx, by + 0.18f * s, bz, 0.22f, 0.32f, 0.22f, frondD[0], frondD[1], frondD[2])
                val dirs = arrayOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)
                for (i in dirs.indices) {
                    val dx = dirs[i].first
                    val dz = dirs[i].second
                    val len = 0.55f + ((h shr (i * 2)) and 3) * 0.06f
                    emitBox(out, bx + dx * len * 0.30f, by + (0.30f + i * 0.04f) * s, bz + dz * len * 0.30f,
                        if (dx != 0f) len * 0.55f else 0.10f, 0.09f, if (dz != 0f) len * 0.55f else 0.10f,
                        frond[0], frond[1], frond[2])
                    emitBox(out, bx + dx * len * 0.72f, by + (0.48f + i * 0.05f) * s, bz + dz * len * 0.72f,
                        if (dx != 0f) len * 0.40f else 0.08f, 0.08f, if (dz != 0f) len * 0.40f else 0.08f,
                        (frond[0] * 1.1f).coerceAtMost(1f), (frond[1] * 1.1f).coerceAtMost(1f), frond[2])
                }
                emitBox(out, bx, by + 0.72f * s, bz, 0.10f, 0.28f, 0.10f, frond[0], frond[1], frond[2])
            }

            BlockType.MUSHROOM -> {
                val s = jh
                emitBox(out, bx, by + 0.16f * s, bz, 0.16f, 0.32f, 0.16f, 0.94f, 0.90f, 0.80f)
                emitBox(out, bx, by + 0.36f * s, bz, 0.52f, 0.16f, 0.52f, 0.91f, 0.30f, 0.24f)
                emitBox(out, bx, by + 0.48f * s, bz, 0.36f, 0.12f, 0.36f, 1.00f, 0.35f, 0.28f)
                emitBox(out, bx, by + 0.56f * s, bz, 0.18f, 0.08f, 0.18f, 1.00f, 0.40f, 0.32f)
                emitBox(out, bx + 0.14f, by + 0.46f * s, bz + 0.10f, 0.10f, 0.06f, 0.10f, 0.97f, 0.96f, 0.92f)
                emitBox(out, bx - 0.12f, by + 0.44f * s, bz - 0.12f, 0.09f, 0.06f, 0.09f, 0.97f, 0.96f, 0.92f)
                if ((h shr 5) and 1 == 1) {
                    emitBox(out, bx + 0.08f, by + 0.44f * s, bz - 0.16f, 0.08f, 0.05f, 0.08f, 0.97f, 0.96f, 0.92f)
                }
                if ((h shr 9) and 1 == 1) {
                    val ox = bx + 0.30f; val oz = bz + 0.22f
                    emitBox(out, ox, by + 0.10f, oz, 0.10f, 0.20f, 0.10f, 0.94f, 0.90f, 0.80f)
                    emitBox(out, ox, by + 0.24f, oz, 0.32f, 0.12f, 0.32f, 0.91f, 0.30f, 0.24f)
                    emitBox(out, ox, by + 0.32f, oz, 0.16f, 0.07f, 0.16f, 1.00f, 0.35f, 0.28f)
                }
            }

            BlockType.LAVENDER -> {
                val bud = BlockType.unpackRgba(type.rgba)
                val s = jh
                val spikes = 3 + ((h shr 2) and 1)
                for (i in 0 until spikes) {
                    val ang = ((h + i * 97) and 255) * (PI.toFloat() / 128f)
                    val rad = 0.08f + (i % 3) * 0.07f
                    val sx = bx + cos(ang) * rad
                    val sz = bz + sin(ang) * rad
                    val top = (0.55f + (i % 3) * 0.12f) * s
                    emitBox(out, sx, by + top * 0.45f, sz, 0.05f, top * 0.90f, 0.05f, 0.36f, 0.52f, 0.30f)
                    emitBox(out, sx, by + top, sz, 0.13f, 0.16f, 0.13f, bud[0], bud[1], bud[2])
                    emitBox(out, sx, by + top + 0.14f, sz, 0.11f, 0.12f, 0.11f,
                        (bud[0] * 1.12f).coerceAtMost(1f), (bud[1] * 1.12f).coerceAtMost(1f), bud[2])
                    emitBox(out, sx, by + top + 0.25f, sz, 0.07f, 0.10f, 0.07f,
                        bud[0] * 0.90f, bud[1] * 0.90f, bud[2] * 0.95f)
                }
                emitBox(out, bx, by + 0.08f, bz, 0.30f, 0.08f, 0.10f, 0.36f, 0.52f, 0.30f)
                emitBox(out, bx, by + 0.10f, bz, 0.10f, 0.08f, 0.30f, 0.36f, 0.52f, 0.30f)
            }

            BlockType.CLOVER -> {
                val leaf = BlockType.unpackRgba(type.rgba)
                val leafD = floatArrayOf(leaf[0] * 0.78f, leaf[1] * 0.82f, leaf[2] * 0.78f)
                val s = jh
                val pads = 3 + ((h shr 7) and 1)
                for (i in 0 until pads) {
                    val ang = ((h * 3 + i * 85) and 255) * (PI.toFloat() / 128f)
                    val rad = 0.14f + (i % 2) * 0.10f
                    val px = bx + cos(ang) * rad
                    val pz = bz + sin(ang) * rad
                    val py = by + (0.14f + (i % 3) * 0.06f) * s
                    emitBox(out, px, by + 0.07f * s, pz, 0.05f, 0.14f, 0.05f, leafD[0], leafD[1], leafD[2])
                    emitBox(out, px, py, pz, 0.28f, 0.08f, 0.28f, leaf[0], leaf[1], leaf[2])
                    emitBox(out, px + cos(ang) * 0.12f, py + 0.02f, pz + sin(ang) * 0.12f,
                        0.16f, 0.07f, 0.16f,
                        (leaf[0] * 1.15f).coerceAtMost(1f), (leaf[1] * 1.12f).coerceAtMost(1f), leaf[2])
                }
                if ((h shr 10) and 3 == 0) {
                    emitBox(out, bx + 0.10f, by + 0.34f * s, bz - 0.08f, 0.12f, 0.10f, 0.12f, 0.96f, 0.96f, 0.93f)
                }
            }

            BlockType.CATTAIL -> {
                val s = jh
                val h1 = 0.95f * s
                emitBox(out, bx, by + h1 * 0.45f, bz, 0.07f, h1 * 0.90f, 0.07f, 0.38f, 0.58f, 0.28f)
                emitBox(out, bx, by + h1 * 0.88f, bz, 0.16f, 0.34f, 0.16f, 0.42f, 0.28f, 0.12f)
                emitBox(out, bx, by + h1 * 0.88f + 0.20f, bz, 0.12f, 0.10f, 0.12f, 0.36f, 0.24f, 0.10f)
                emitBox(out, bx + 0.16f, by + 0.35f * s, bz + 0.06f, 0.08f, 0.55f, 0.06f, 0.38f, 0.58f, 0.28f)
                emitBox(out, bx + 0.28f, by + 0.55f * s, bz + 0.10f, 0.07f, 0.35f, 0.06f, 0.42f, 0.64f, 0.31f)
                if ((h shr 4) and 1 == 1) {
                    val ox = bx - 0.22f; val oz = bz - 0.16f
                    val h2 = 0.65f * s
                    emitBox(out, ox, by + h2 * 0.45f, oz, 0.06f, h2 * 0.90f, 0.06f, 0.38f, 0.58f, 0.28f)
                    emitBox(out, ox, by + h2 * 0.86f, oz, 0.13f, 0.26f, 0.13f, 0.42f, 0.28f, 0.12f)
                }
            }

            BlockType.SUNFLOWER -> {
                val petal = BlockType.unpackRgba(type.rgba)
                val s = jh
                val th = 1.05f * s
                emitBox(out, bx, by + th * 0.45f, bz, 0.12f, th * 0.90f, 0.12f, 0.32f, 0.54f, 0.26f)
                emitBox(out, bx + 0.22f, by + th * 0.35f, bz, 0.36f, 0.10f, 0.22f, 0.37f, 0.62f, 0.30f)
                emitBox(out, bx - 0.20f, by + th * 0.55f, bz + 0.06f, 0.32f, 0.09f, 0.20f, 0.32f, 0.54f, 0.26f)
                val hy = by + th + 0.10f
                emitBox(out, bx, hy, bz + 0.06f, 0.72f, 0.72f, 0.12f, petal[0], petal[1], petal[2])
                emitBox(out, bx, hy, bz + 0.12f, 0.44f, 0.44f, 0.10f, 0.36f, 0.24f, 0.10f)
                emitBox(out, bx, hy, bz + 0.16f, 0.28f, 0.28f, 0.06f, 0.45f, 0.30f, 0.12f)
                emitBox(out, bx, hy + 0.40f, bz + 0.06f, 0.22f, 0.18f, 0.10f, petal[0], petal[1], petal[2])
                emitBox(out, bx, hy - 0.40f, bz + 0.06f, 0.22f, 0.18f, 0.10f, petal[0], petal[1], petal[2])
                emitBox(out, bx + 0.40f, hy, bz + 0.06f, 0.18f, 0.22f, 0.10f, petal[0], petal[1], petal[2])
                emitBox(out, bx - 0.40f, hy, bz + 0.06f, 0.18f, 0.22f, 0.10f, petal[0], petal[1], petal[2])
            }

            BlockType.TALL_GRASS -> {
                val blade = BlockType.unpackRgba(type.rgba)
                val bladeD = floatArrayOf(blade[0] * 0.70f, blade[1] * 0.75f, blade[2] * 0.70f)
                val s = jh
                val n = 4 + ((h shr 3) and 3)
                for (i in 0 until n) {
                    val ang = ((h + i * 41) and 255) * (PI.toFloat() / 128f)
                    val rad = 0.06f + (i % 4) * 0.07f
                    val px = bx + cos(ang) * rad
                    val pz = bz + sin(ang) * rad
                    val bh = (0.35f + ((h shr (i * 2)) and 7) * 0.05f) * s
                    val c = if (i % 2 == 0) blade else bladeD
                    emitBox(out, px, by + bh * 0.5f, pz, 0.06f, bh, 0.06f, c[0], c[1], c[2])
                    emitBox(out, px, by + bh + 0.06f, pz, 0.05f, 0.12f, 0.05f,
                        (c[0] * 1.1f).coerceAtMost(1f), (c[1] * 1.1f).coerceAtMost(1f), c[2])
                }
            }

            BlockType.REED -> {
                val reed = BlockType.unpackRgba(type.rgba)
                val reedD = floatArrayOf(reed[0] * 0.70f, reed[1] * 0.72f, reed[2] * 0.65f)
                val s = jh
                val n = 3 + ((h shr 5) and 3)
                for (i in 0 until n) {
                    val ang = ((h * 5 + i * 53) and 255) * (PI.toFloat() / 128f)
                    val rad = 0.05f + (i % 3) * 0.09f
                    val px = bx + cos(ang) * rad
                    val pz = bz + sin(ang) * rad
                    val rh = (0.70f + ((h shr (i * 3)) and 7) * 0.07f) * s
                    val c = if (i % 2 == 0) reed else reedD
                    emitBox(out, px, by + rh * 0.5f, pz, 0.07f, rh, 0.07f, c[0], c[1], c[2])
                    if (i % 2 == 0 && rh > 0.85f) {
                        emitBox(out, px, by + rh + 0.10f, pz, 0.12f, 0.22f, 0.12f, 0.55f, 0.40f, 0.22f)
                    }
                }
            }

            else -> {
                val c = BlockType.unpackRgba(type.rgba)
                emitBox(out, bx, by + 0.25f, bz, 0.40f, 0.50f, 0.40f, c[0], c[1], c[2])
            }
        }
    }

    private fun buildWorld(
        world: TerrainWorld,
        maxY: Int,
        includeWater: Boolean,
        minX: Int,
        maxX: Int,
        minZ: Int,
        maxZ: Int
    ): MeshData {
        val out = meshWriter
        out.reset()
        val rgba = faceRgbaScratch
        val attr = faceAttrScratch
        val overlap = if (includeWater) 0f else FACE_OVERLAP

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
            val sHi = when (nAxis) { 0 -> maxX; 1 -> maxY + 1; else -> maxZ }
            val uLo = when (uAxis) { 0 -> minX; 1 -> 0; else -> minZ }
            val uHi = when (uAxis) { 0 -> maxX; 1 -> maxY + 1; else -> maxZ }
            val vLo = when (vAxis) { 0 -> minX; 1 -> 0; else -> minZ }
            val vHi = when (vAxis) { 0 -> maxX; 1 -> maxY + 1; else -> maxZ }
            val uLen = uHi - uLo
            val vLen = vHi - vLo
            val sCount = sHi - sLo
            if (uLen <= 0 || vLen <= 0 || sCount <= 0) continue

            val maskStride = uLen * vLen
            val masks = maskBuffer(sCount * maskStride)
            // Reused across faces/builds — only [0, sCount) is touched and
            // it is cleared here, so a stale "used" flag can never skip the
            // -1 mask fill for a slice this build reuses.
            if (sliceScratch.size < sCount) sliceScratch = BooleanArray(sCount)
            val sliceUsed = sliceScratch
            java.util.Arrays.fill(sliceUsed, 0, sCount, false)
            sigCount = 0

            // Scan every column once (top-down) instead of every face plane
            // across the whole region volume — skips empty air and water
            // columns entirely, which is far faster on tall generated terrain.
            for (z in minZ until maxZ) {
                for (x in minX until maxX) {
                    var y = world.topAnyY(x, z)
                    if (y < 0) continue
                    if (y > maxY) y = maxY
                    // Water pass: liquid only ever sits above the solid column
                    // top, so skip dry columns and solid interiors entirely.
                    val stopY = if (includeWater) world.solidHeight(x, z) else -1
                    while (y > stopY) {
                        val id = world.getBlockId(x, y, z)
                        if (id != 0) {
                            val type = BlockType.fromId(id)
                            if (type.isPlant) {
                                // Ground flora: one multi-box model per cell on
                                // the first face pass; never cube faces, never
                                // greedy-merged, never occludes neighbours.
                                if (face == 0 && !includeWater) {
                                    emitPlantModel(out, type, x, y, z)
                                }
                            } else if (type.isLiquid == includeWater) {
                                val otherId = world.getBlockId(x + nrmX, y + nrmY, z + nrmZ)
                                val other = if (otherId == 0) BlockType.AIR else BlockType.fromId(otherId)
                                val visible = other == BlockType.AIR ||
                                    other.isPlant ||
                                    (other.isLiquid && !type.isLiquid) ||
                                    (other.isTransparent && !type.isTransparent)
                                if (visible && !(type.isLiquid && other.isSolid)) {
                                    computeFaceAttrs(
                                        world, type, x, y, z, face,
                                        rgba, attr
                                    )
                                    if (isUniformAttr(attr)) {
                                        val slice: Int
                                        val uu: Int
                                        val vv: Int
                                        when (nAxis) {
                                            0 -> { slice = x; uu = when (uAxis) { 1 -> y; 2 -> z; else -> x }; vv = when (vAxis) { 0 -> x; 1 -> y; else -> z } }
                                            1 -> { slice = y; uu = when (uAxis) { 0 -> x; 2 -> z; else -> y }; vv = when (vAxis) { 0 -> x; 1 -> y; else -> z } }
                                            else -> { slice = z; uu = when (uAxis) { 0 -> x; 1 -> y; else -> z }; vv = when (vAxis) { 0 -> x; 1 -> y; else -> z } }
                                        }
                                        val si = slice - sLo
                                        if (si >= 0 && si < sCount) {
                                            val base = si * maskStride
                                            if (!sliceUsed[si]) {
                                                java.util.Arrays.fill(masks, base, base + maskStride, -1)
                                                sliceUsed[si] = true
                                            }
                                            masks[base + (vv - vLo) * uLen + (uu - uLo)] = internUniformSig(attr)
                                        }
                                    } else {
                                        emitSingleFace(out, face, x, y, z, attr, overlap)
                                    }
                                }
                            }
                        }
                        y--
                    }
                }
            }

            // Greedy merge uniform faces per touched plane.
            for (si in 0 until sCount) {
                if (!sliceUsed[si]) continue
                val base = si * maskStride
                val planeCoord = sLo + si + planeOff
                for (vi in 0 until vLen) {
                    var ui = 0
                    val rowBase = base + vi * uLen
                    while (ui < uLen) {
                        val id = masks[rowBase + ui]
                        if (id < 0) {
                            ui++
                            continue
                        }
                        var w = 1
                        while (ui + w < uLen && masks[rowBase + ui + w] == id) w++
                        var h = 1
                        var extend = true
                        while (extend && vi + h < vLen) {
                            val rbase = base + (vi + h) * uLen + ui
                            var k = 0
                            while (k < w) {
                                if (masks[rbase + k] != id) {
                                    extend = false
                                    break
                                }
                                k++
                            }
                            if (extend) h++
                        }
                        emitMergedQuad(
                            out, face, planeCoord,
                            uLo + ui, uLo + ui + w,
                            vLo + vi, vLo + vi + h,
                            id, overlap
                        )
                        for (hh in 0 until h) {
                            val rbase = base + (vi + hh) * uLen + ui
                            for (ww in 0 until w) masks[rbase + ww] = -1
                        }
                        ui += w
                    }
                }
            }
        }
        return out.toMesh()
    }

    /** Exact vertical bounds for a region (liquids included). */
    private fun regionMaxY(
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int
    ): Int {
        var maxY = world.waterLevel.coerceAtLeast(0)
        for (z in minZ until maxZ) {
            for (x in minX until maxX) {
                val top = world.topAnyY(x, z)
                if (top > maxY) maxY = top
            }
        }
        return maxY.coerceIn(0, world.sizeY - 1)
    }

    /** Opaque terrain mesh only — water flow never triggers this pass. */
    fun buildOpaqueRegion(
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int
    ): MeshData {
        val maxY = regionMaxY(world, minX, minZ, maxX, maxZ)
        return buildWorld(world, maxY, includeWater = false, minX, maxX, minZ, maxZ)
    }

    /** Transparent water mesh only (merged/greedy per chunk). */
    fun buildWaterRegion(
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int
    ): MeshData {
        if (world.waterBlocks == 0) return EMPTY_MESH
        // Every opaque edit marks the water bucket dirty too, so most chunks
        // reaching this call are dry. Probe first: the greedy pass below only
        // ever meshes liquid sitting above the solid top of a column, so a
        // region without any can skip regionMaxY + the whole face-plane scan.
        if (!regionHasLiquid(world, minX, minZ, maxX, maxZ)) return EMPTY_MESH
        val maxY = regionMaxY(world, minX, minZ, maxX, maxZ)
        return buildWorld(world, maxY, includeWater = true, minX, maxX, minZ, maxZ)
    }

    /**
     * True when any column in the region holds liquid above its solid top —
     * exactly the set of columns the water pass would emit faces for.
     */
    private fun regionHasLiquid(
        world: TerrainWorld,
        minX: Int,
        minZ: Int,
        maxX: Int,
        maxZ: Int
    ): Boolean {
        for (z in minZ until maxZ) {
            for (x in minX until maxX) {
                if (world.topAnyY(x, z) > world.solidHeight(x, z)) return true
            }
        }
        return false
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
        val maxY = regionMaxY(world, minX, minZ, maxX, maxZ)
        val opaque = buildWorld(world, maxY, includeWater = false, minX, maxX, minZ, maxZ)
        val water = if (world.waterBlocks == 0) {
            EMPTY_MESH
        } else {
            buildWorld(world, maxY, includeWater = true, minX, maxX, minZ, maxZ)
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

        /** Rewind for reuse so per-frame entity rebuilds allocate nothing. */
        fun reset() {
            vertSize = 0
            idxSize = 0
        }

        /**
         * Append another batch's geometry with indices rebased, so a cached
         * sub-bucket (e.g. idle props) folds into a fresh batch without
         * being re-emitted box by box.
         */
        fun appendFrom(other: BoxBatch) {
            if (other.vertSize == 0) return
            val neededVerts = vertSize + other.vertSize
            if (neededVerts > verts.size) {
                verts = verts.copyOf(maxOf(neededVerts, verts.size * 2))
            }
            val neededIdx = idxSize + other.idxSize
            if (neededIdx > indices.size) {
                indices = indices.copyOf(maxOf(neededIdx, indices.size * 2))
            }
            System.arraycopy(other.verts, 0, verts, vertSize, other.vertSize)
            val base = vertSize / FLOATS_PER_VERTEX
            for (i in 0 until other.idxSize) {
                indices[idxSize + i] = other.indices[i] + base
            }
            vertSize += other.vertSize
            idxSize += other.idxSize
        }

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

        /** No-copy view of the batch backing arrays; upload before the next reset. */
        fun toMesh(): MeshData {
            return MeshData(verts, indices, vertSize / FLOATS_PER_VERTEX, idxSize)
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

    /** Merge meshes (indices rebased). Respects used vertex/index counts. */
    fun merge(a: MeshData, b: MeshData): MeshData {
        val av = a.vertexCount * FLOATS_PER_VERTEX
        val bv = b.vertexCount * FLOATS_PER_VERTEX
        if (av == 0) return b
        if (bv == 0) return a
        val v = FloatArray(av + bv)
        System.arraycopy(a.vertices, 0, v, 0, av)
        System.arraycopy(b.vertices, 0, v, av, bv)
        val offset = a.vertexCount
        val ai = a.indexCount
        val bi = b.indexCount
        val idx = IntArray(ai + bi)
        System.arraycopy(a.indices, 0, idx, 0, ai)
        for (i in 0 until bi) {
            idx[ai + i] = b.indices[i] + offset
        }
        return MeshData(v, idx, a.vertexCount + b.vertexCount, ai + bi)
    }
}
