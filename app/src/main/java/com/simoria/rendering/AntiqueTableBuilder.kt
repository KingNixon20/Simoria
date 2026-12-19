package com.simoria.rendering

import com.simoria.world.VoxelMeshBuilder

/**
 * Procedural antique wooden table that frames the diorama map.
 *
 * Geometry is built in the same local voxel space as the terrain mesh
 * (x: 0..sizeX, z: 0..sizeZ, y: 0 = terrain base) so it shares the island
 * model matrix in both AR and free-orbit modes. All proportions are derived
 * from the map span, so the table always wraps the map edges regardless of
 * world size. In free mode 1 render unit = 1.7 / span voxels, which puts the
 * leg bottoms exactly on the living-room floor at y = -0.75.
 */
object AntiqueTableBuilder {

    class TableMeshes(
        /** Tabletop slab, raised rim lip, molding and apron (both modes). */
        val body: VoxelMeshBuilder.MeshData,
        /** Four turned legs + stretchers (free-orbit mode only). */
        val legs: VoxelMeshBuilder.MeshData,
        /** Floor height in free-mode render units. */
        val floorY: Float,
        /** Outer table half-extents in free-mode render units (for the room). */
        val halfExtentX: Float,
        val halfExtentZ: Float
    )

    // Antique dark walnut / oak palette (linear-ish albedo).
    private val WOOD_BASE = floatArrayOf(0.30f, 0.195f, 0.115f)
    private val WOOD_RIM = floatArrayOf(0.35f, 0.225f, 0.13f)
    private val WOOD_CAP = floatArrayOf(0.45f, 0.305f, 0.175f)
    private val WOOD_DARK = floatArrayOf(0.21f, 0.135f, 0.082f)
    private val WOOD_ACCENT = floatArrayOf(0.25f, 0.16f, 0.095f)
    private val WOOD_LEG = floatArrayOf(0.31f, 0.20f, 0.12f)
    private val WOOD_LEG_TOP = floatArrayOf(0.37f, 0.245f, 0.15f)
    private val WOOD_FOOT = floatArrayOf(0.19f, 0.125f, 0.075f)

    /** Free-mode render size of the map span (matches FREE_ISLAND_SIZE). */
    private const val RENDER_SPAN = 1.7f

    fun build(sizeX: Int, sizeZ: Int): TableMeshes {
        val span = maxOf(sizeX, sizeZ).toFloat().coerceAtLeast(1f)
        val u = span / RENDER_SPAN // voxels per free-mode render unit
        fun r(v: Float) = v * u

        val rimW = r(0.055f)
        val minX = -rimW
        val maxX = sizeX + rimW
        val minZ = -rimW
        val maxZ = sizeZ + rimW

        val rimTop = r(0.020f)
        val bandOut = r(0.006f)
        val lipOut = r(0.012f)
        val lipIn = r(0.010f)
        val capBottom = rimTop + r(0.003f)
        val capTop = capBottom + r(0.008f)
        val slabBottom = -r(0.060f)
        val apronBottom = -r(0.115f)
        val apronInset = r(0.050f)
        val apronThick = r(0.030f)
        val floorY = -r(0.750f)

        val body = VoxelMeshBuilder.BoxBatch(48)
        fun box(
            batch: VoxelMeshBuilder.BoxBatch,
            x0: Float, x1: Float,
            y0: Float, y1: Float,
            z0: Float, z1: Float,
            color: FloatArray
        ) {
            batch.addBox(
                (x0 + x1) * 0.5f, (y0 + y1) * 0.5f, (z0 + z1) * 0.5f,
                x1 - x0, y1 - y0, z1 - z0,
                color
            )
        }

        // Tabletop board under the map (seals the tray floor at y = 0).
        box(body, minX, maxX, slabBottom, 0f, minZ, maxZ, WOOD_BASE)

        // Raised rim walls around the map edges.
        box(body, minX, 0f, 0f, rimTop, minZ, maxZ, WOOD_RIM)
        box(body, sizeX.toFloat(), maxX, 0f, rimTop, minZ, maxZ, WOOD_RIM)
        box(body, 0f, sizeX.toFloat(), 0f, rimTop, minZ, 0f, WOOD_RIM)
        box(body, 0f, sizeX.toFloat(), 0f, rimTop, sizeZ.toFloat(), maxZ, WOOD_RIM)

        // Dark molding band just under the lip, protruding slightly outside.
        val bandTop = rimTop + r(0.003f)
        val bandBottom = rimTop - r(0.010f)
        box(body, minX - bandOut, 0f, bandBottom, bandTop, minZ - bandOut, maxZ + bandOut, WOOD_DARK)
        box(body, sizeX.toFloat(), maxX + bandOut, bandBottom, bandTop, minZ - bandOut, maxZ + bandOut, WOOD_DARK)
        box(body, 0f, sizeX.toFloat(), bandBottom, bandTop, minZ - bandOut, 0f, WOOD_DARK)
        box(body, 0f, sizeX.toFloat(), bandBottom, bandTop, sizeZ.toFloat(), maxZ + bandOut, WOOD_DARK)

        // Raised cap lip: overhangs outward AND slightly inward over the map,
        // so the map reads as inset inside the table.
        box(body, minX - lipOut, lipIn, capBottom, capTop, minZ - lipOut, maxZ + lipOut, WOOD_CAP)
        box(body, sizeX - lipIn, maxX + lipOut, capBottom, capTop, minZ - lipOut, maxZ + lipOut, WOOD_CAP)
        box(body, lipIn, sizeX - lipIn, capBottom, capTop, minZ - lipOut, lipIn, WOOD_CAP)
        box(body, lipIn, sizeX - lipIn, capBottom, capTop, sizeZ - lipIn, maxZ + lipOut, WOOD_CAP)

        // Dark antique corner joint caps on the lip.
        val corner = r(0.075f)
        val capCornerTop = capTop + r(0.005f)
        box(body, minX - lipOut, minX - lipOut + corner, capBottom, capCornerTop, minZ - lipOut, minZ - lipOut + corner, WOOD_ACCENT)
        box(body, maxX + lipOut - corner, maxX + lipOut, capBottom, capCornerTop, minZ - lipOut, minZ - lipOut + corner, WOOD_ACCENT)
        box(body, minX - lipOut, minX - lipOut + corner, capBottom, capCornerTop, maxZ + lipOut - corner, maxZ + lipOut, WOOD_ACCENT)
        box(body, maxX + lipOut - corner, maxX + lipOut, capBottom, capCornerTop, maxZ + lipOut - corner, maxZ + lipOut, WOOD_ACCENT)

        // Apron skirt around the perimeter under the tabletop.
        val apX0 = minX + apronInset
        val apX1 = maxX - apronInset
        val apZ0 = minZ + apronInset
        val apZ1 = maxZ - apronInset
        box(body, apX0, apX0 + apronThick, apronBottom, slabBottom, apZ0, apZ1, WOOD_DARK)
        box(body, apX1 - apronThick, apX1, apronBottom, slabBottom, apZ0, apZ1, WOOD_DARK)
        box(body, apX0 + apronThick, apX1 - apronThick, apronBottom, slabBottom, apZ0, apZ0 + apronThick, WOOD_DARK)
        box(body, apX0 + apronThick, apX1 - apronThick, apronBottom, slabBottom, apZ1 - apronThick, apZ1, WOOD_DARK)

        // --- Four turned legs + stretchers -----------------------------------
        val legs = VoxelMeshBuilder.BoxBatch(40)
        val legInset = r(0.062f)
        val cxL = minX + legInset
        val cxR = maxX - legInset
        val czB = minZ + legInset
        val czF = maxZ - legInset
        val legTopY = apronBottom + r(0.020f)

        fun addLeg(cx: Float, cz: Float) {
            var y = legTopY
            fun seg(width: Float, height: Float, color: FloatArray) {
                legs.addBox(cx, y - height * 0.5f, cz, width, height, width, color)
                y -= height
            }
            seg(r(0.074f), r(0.105f), WOOD_LEG_TOP)  // square block under apron
            seg(r(0.090f), r(0.030f), WOOD_ACCENT)   // turned collar bead
            seg(r(0.060f), r(0.150f), WOOD_LEG)      // upper shaft
            seg(r(0.078f), r(0.026f), WOOD_ACCENT)   // ring
            seg(r(0.052f), r(0.120f), WOOD_LEG)      // middle shaft
            seg(r(0.066f), r(0.022f), WOOD_DARK)     // lower ring
            val footH = r(0.032f)
            val remaining = (y - floorY) - footH
            if (remaining > r(0.02f)) seg(r(0.048f), remaining, WOOD_LEG)
            // Foot resting on the room floor.
            val foot = y - floorY
            if (foot > 0f) {
                legs.addBox(cx, floorY + foot * 0.5f, cz, r(0.064f), foot, r(0.064f), WOOD_FOOT)
            }
        }

        addLeg(cxL, czB)
        addLeg(cxR, czB)
        addLeg(cxL, czF)
        addLeg(cxR, czF)

        // H-stretcher frame low between the legs.
        val stretcherY = floorY + r(0.160f)
        val stretcherThick = r(0.028f)
        legs.addBox(
            (cxL + cxR) * 0.5f, stretcherY, czB,
            (cxR - cxL), stretcherThick, stretcherThick, WOOD_LEG
        )
        legs.addBox(
            (cxL + cxR) * 0.5f, stretcherY, czF,
            (cxR - cxL), stretcherThick, stretcherThick, WOOD_LEG
        )
        legs.addBox(
            cxL, stretcherY, (czB + czF) * 0.5f,
            stretcherThick, stretcherThick, (czF - czB), WOOD_LEG
        )
        legs.addBox(
            cxR, stretcherY, (czB + czF) * 0.5f,
            stretcherThick, stretcherThick, (czF - czB), WOOD_LEG
        )

        return TableMeshes(
            body = body.toMesh(),
            legs = legs.toMesh(),
            floorY = floorY * (RENDER_SPAN / span),
            halfExtentX = ((maxX - minX) * 0.5f) * (RENDER_SPAN / span),
            halfExtentZ = ((maxZ - minZ) * 0.5f) * (RENDER_SPAN / span)
        )
    }
}
