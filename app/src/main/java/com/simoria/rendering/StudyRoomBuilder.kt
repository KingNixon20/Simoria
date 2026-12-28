package com.simoria.rendering

import com.simoria.world.VoxelMeshBuilder

/**
 * Fancy, refined low-poly study room the World-Table sits in.
 *
 * Geometry lives in free-render world space (origin = island centre,
 * y = 0 = tray floor) so it shares the free camera's view/projection
 * without the island model matrix. Proportions match the antique table:
 * floor at [FLOOR_Y] = -0.75 where the table legs rest, walls tight
 * around the ~3.4-unit tabletop.
 *
 * Everything is axis-aligned boxes — deliberate low-poly craft: layered
 * moldings, muted plaster/sage/walnut palette, book spines, rug, window
 * key, lamp, plant — so the voxel diorama stays the colour focus.
 */
object StudyRoomBuilder {

    class RoomMeshes(
        /** Shell: floor planks, rug, walls, baseboards, ceiling, window, shelf carcass. */
        val shell: VoxelMeshBuilder.MeshData,
        /** Dressing: sofa, lamp, plant, books, art, clock, chandelier. */
        val dressing: VoxelMeshBuilder.MeshData
    )

    // Free-render room bounds (matches the antique table floor).
    const val FLOOR_Y = -0.75f
    const val CEIL_Y = 2.15f
    const val ROOM_RX = 3.2f
    const val ROOM_RZ = 3.2f

    // Muted warm study palette (linear-ish albedo, low chroma).
    private val PLASTER = floatArrayOf(0.86f, 0.82f, 0.73f)
    private val PLASTER_WARM = floatArrayOf(0.88f, 0.83f, 0.72f)
    private val SAGE_WALL = floatArrayOf(0.70f, 0.73f, 0.64f)
    private val BASEBOARD = floatArrayOf(0.88f, 0.85f, 0.78f)
    private val CROWN = floatArrayOf(0.91f, 0.88f, 0.80f)
    private val CEILING = floatArrayOf(0.90f, 0.88f, 0.83f)
    private val CEILING_EDGE = floatArrayOf(0.84f, 0.82f, 0.76f)

    private val OAK = floatArrayOf(0.48f, 0.38f, 0.28f)
    private val OAK_LIGHT = floatArrayOf(0.54f, 0.43f, 0.31f)
    private val OAK_DARK = floatArrayOf(0.40f, 0.31f, 0.22f)
    private val OAK_SEAM = floatArrayOf(0.34f, 0.26f, 0.19f)

    private val WALNUT = floatArrayOf(0.34f, 0.25f, 0.18f)
    private val WALNUT_DK = floatArrayOf(0.26f, 0.19f, 0.13f)
    private val WALNUT_LT = floatArrayOf(0.40f, 0.30f, 0.21f)

    private val LINEN = floatArrayOf(0.84f, 0.79f, 0.68f)
    private val LINEN_DIM = floatArrayOf(0.76f, 0.72f, 0.62f)
    private val CREAM = floatArrayOf(0.92f, 0.89f, 0.82f)
    private val TERRACOTTA = floatArrayOf(0.72f, 0.48f, 0.38f)
    private val FOREST = floatArrayOf(0.32f, 0.44f, 0.32f)
    private val FOREST_LT = floatArrayOf(0.38f, 0.50f, 0.36f)
    private val DUSTY_BLUE = floatArrayOf(0.46f, 0.54f, 0.62f)
    private val RUG_A = floatArrayOf(0.62f, 0.46f, 0.36f)
    private val RUG_B = floatArrayOf(0.82f, 0.76f, 0.64f)
    private val RUG_C = floatArrayOf(0.52f, 0.56f, 0.48f)
    private val SKY_LOW = floatArrayOf(1.00f, 0.92f, 0.78f)
    private val SKY_MID = floatArrayOf(0.72f, 0.82f, 0.92f)
    private val SKY_HIGH = floatArrayOf(0.42f, 0.62f, 0.86f)
    private val HILL = floatArrayOf(0.48f, 0.60f, 0.46f)
    private val CLOCK_FACE = floatArrayOf(0.94f, 0.91f, 0.85f)
    private val INK = floatArrayOf(0.22f, 0.18f, 0.15f)
    private val LAMP_SHADE = floatArrayOf(0.93f, 0.86f, 0.70f)
    private val LAMP_GLOW = floatArrayOf(1.00f, 0.88f, 0.62f)

    private val BOOK_SPINES = arrayOf(
        floatArrayOf(0.80f, 0.76f, 0.66f),
        floatArrayOf(0.44f, 0.52f, 0.62f),
        floatArrayOf(0.66f, 0.44f, 0.36f),
        floatArrayOf(0.32f, 0.44f, 0.34f),
        floatArrayOf(0.52f, 0.38f, 0.28f)
    )

    fun build(): RoomMeshes {
        val shell = VoxelMeshBuilder.BoxBatch(96)
        val dress = VoxelMeshBuilder.BoxBatch(80)

        buildFloorAndRug(shell)
        buildWallsAndTrim(shell)
        buildCeiling(shell)
        buildWindowWall(shell, dress)
        buildBookshelf(shell, dress)
        buildSofa(dress)
        buildFloorLamp(dress)
        buildPlant(dress)
        buildArtAndClock(dress)
        buildChandelier(dress)

        return RoomMeshes(shell = shell.toMesh(), dressing = dress.toMesh())
    }

    // ------------------------------------------------------------------
    // Shell
    // ------------------------------------------------------------------

    private fun buildFloorAndRug(b: VoxelMeshBuilder.BoxBatch) {
        // Floor slab (slightly oversized so wall bases always meet wood).
        b.addBox(0f, FLOOR_Y - 0.04f, 0f, ROOM_RX * 2f + 0.2f, 0.08f, ROOM_RZ * 2f + 0.2f, OAK_DARK)

        // Plank field — staggered rows with gentle tone variation.
        val plankW = 0.28f
        val plankL = 1.55f
        val rows = ((ROOM_RZ * 2f) / plankW).toInt() + 1
        for (rz in 0 until rows) {
            val z = -ROOM_RZ + (rz + 0.5f) * plankW
            if (z > ROOM_RZ) break
            val stagger = if (rz % 2 == 0) 0f else plankL * 0.5f
            var x = -ROOM_RX - stagger
            var col = 0
            while (x < ROOM_RX) {
                val len = minOf(plankL, ROOM_RX - x)
                if (len > 0.08f) {
                    val cx = x + len * 0.5f
                    val tone = when ((col + rz) % 5) {
                        0 -> OAK_LIGHT
                        1 -> OAK
                        2 -> OAK_DARK
                        3 -> OAK
                        else -> OAK_LIGHT
                    }
                    // Slight recessed seam between planks.
                    if (x > -ROOM_RX + 0.02f) {
                        b.addBox(x + 0.012f, FLOOR_Y + 0.002f, z, 0.022f, 0.012f, plankW * 0.92f, OAK_SEAM)
                    }
                    b.addBox(cx, FLOOR_Y + 0.012f, z, len * 0.97f, 0.024f, plankW * 0.92f, tone)
                }
                x += plankL
                col++
            }
        }

        // Low-pile rug under the table: border, field, simple diamond motif.
        val rugY = FLOOR_Y + 0.030f
        val rugHalfX = 2.15f
        val rugHalfZ = 1.55f
        b.addBox(0f, rugY, 0f, rugHalfX * 2f, 0.018f, rugHalfZ * 2f, RUG_A)
        b.addBox(0f, rugY + 0.010f, 0f, rugHalfX * 2f - 0.18f, 0.012f, rugHalfZ * 2f - 0.18f, RUG_B)
        b.addBox(0f, rugY + 0.018f, 0f, rugHalfX * 2f - 0.55f, 0.010f, rugHalfZ * 2f - 0.55f, RUG_A)
        // Centre medallion.
        b.addBox(0f, rugY + 0.026f, 0f, 0.70f, 0.010f, 0.48f, RUG_C)
        b.addBox(0f, rugY + 0.032f, 0f, 0.38f, 0.008f, 0.26f, RUG_B)
        // Corner diamonds.
        for (sx in intArrayOf(-1, 1)) {
            for (sz in intArrayOf(-1, 1)) {
                b.addBox(
                    sx * 1.35f, rugY + 0.026f, sz * 0.95f,
                    0.34f, 0.008f, 0.28f, RUG_C
                )
            }
        }
    }

    private fun buildWallsAndTrim(b: VoxelMeshBuilder.BoxBatch) {
        val wallH = CEIL_Y - FLOOR_Y
        val wallY = FLOOR_Y + wallH * 0.5f
        val t = 0.10f

        // Four walls (inner faces at ±ROOM_RX / ±ROOM_RZ).
        // Back (-Z) and left (-X): warm plaster.
        b.addBox(0f, wallY, -ROOM_RZ - t * 0.5f, ROOM_RX * 2f + t * 2f, wallH, t, PLASTER)
        b.addBox(-ROOM_RX - t * 0.5f, wallY, 0f, t, wallH, ROOM_RZ * 2f + t * 2f, PLASTER_WARM)
        // Right (+X): sage accent behind the bookshelf.
        b.addBox(ROOM_RX + t * 0.5f, wallY, 0f, t, wallH, ROOM_RZ * 2f + t * 2f, SAGE_WALL)
        // Front (+Z): plaster (window is inset into it).
        b.addBox(0f, wallY, ROOM_RZ + t * 0.5f, ROOM_RX * 2f + t * 2f, wallH, t, PLASTER_WARM)

        // Baseboards + shoe line on every wall.
        val baseH = 0.16f
        val baseY = FLOOR_Y + baseH * 0.5f
        val shoeH = 0.045f
        fun baseboard(cx: Float, cz: Float, sx: Float, sz: Float) {
            b.addBox(cx, baseY + 0.02f, cz, sx, baseH, sz, BASEBOARD)
            b.addBox(cx, FLOOR_Y + shoeH * 0.5f + 0.01f, cz, sx * 0.98f, shoeH, sz * 0.98f, LINEN_DIM)
            // Cap highlight.
            b.addBox(cx, FLOOR_Y + baseH + 0.02f, cz, sx * 1.02f, 0.022f, sz * 1.02f, CREAM)
        }
        baseboard(0f, -ROOM_RZ + 0.03f, ROOM_RX * 2f, 0.08f)
        baseboard(0f, ROOM_RZ - 0.03f, ROOM_RX * 2f, 0.08f)
        baseboard(-ROOM_RX + 0.03f, 0f, 0.08f, ROOM_RZ * 2f)
        baseboard(ROOM_RX - 0.03f, 0f, 0.08f, ROOM_RZ * 2f)

        // Crown molding near the ceiling.
        val crownY = CEIL_Y - 0.055f
        b.addBox(0f, crownY, -ROOM_RZ + 0.05f, ROOM_RX * 2f, 0.09f, 0.11f, CROWN)
        b.addBox(0f, crownY, ROOM_RZ - 0.05f, ROOM_RX * 2f, 0.09f, 0.11f, CROWN)
        b.addBox(-ROOM_RX + 0.05f, crownY, 0f, 0.11f, 0.09f, ROOM_RZ * 2f, CROWN)
        b.addBox(ROOM_RX - 0.05f, crownY, 0f, 0.11f, 0.09f, ROOM_RZ * 2f, CROWN)
    }

    private fun buildCeiling(b: VoxelMeshBuilder.BoxBatch) {
        b.addBox(0f, CEIL_Y + 0.05f, 0f, ROOM_RX * 2f + 0.2f, 0.10f, ROOM_RZ * 2f + 0.2f, CEILING)
        // Soft edge coffers — four shallow trays.
        val inset = 0.55f
        b.addBox(0f, CEIL_Y - 0.02f, -ROOM_RZ + inset, ROOM_RX * 2f - 0.4f, 0.04f, 0.5f, CEILING_EDGE)
        b.addBox(0f, CEIL_Y - 0.02f, ROOM_RZ - inset, ROOM_RX * 2f - 0.4f, 0.04f, 0.5f, CEILING_EDGE)
        b.addBox(-ROOM_RX + inset, CEIL_Y - 0.02f, 0f, 0.5f, 0.04f, ROOM_RZ * 2f - 0.4f, CEILING_EDGE)
        b.addBox(ROOM_RX - inset, CEIL_Y - 0.02f, 0f, 0.5f, 0.04f, ROOM_RZ * 2f - 0.4f, CEILING_EDGE)
    }

    // ------------------------------------------------------------------
    // Window wall (+Z)
    // ------------------------------------------------------------------

    private fun buildWindowWall(shell: VoxelMeshBuilder.BoxBatch, dress: VoxelMeshBuilder.BoxBatch) {
        // Window opening: x ∈ [-2.05, 1.05], y ∈ [0.42, 1.92] on z = ROOM_RZ.
        val wx0 = -2.05f
        val wx1 = 1.05f
        val wy0 = 0.42f
        val wy1 = 1.92f
        val zPane = ROOM_RZ - 0.02f

        // Walnut frame (sides, sill, lintel).
        val frame = WALNUT
        val ft = 0.07f
        val fd = 0.12f
        shell.addBox(wx0 - ft * 0.5f, (wy0 + wy1) * 0.5f, zPane, ft, wy1 - wy0 + ft * 2f, fd, frame)
        shell.addBox(wx1 + ft * 0.5f, (wy0 + wy1) * 0.5f, zPane, ft, wy1 - wy0 + ft * 2f, fd, frame)
        shell.addBox((wx0 + wx1) * 0.5f, wy0 - ft * 0.5f, zPane, wx1 - wx0 + ft * 2f, ft, fd + 0.04f, frame)
        shell.addBox((wx0 + wx1) * 0.5f, wy1 + ft * 0.5f, zPane, wx1 - wx0 + ft * 2f, ft, fd, frame)

        // Sky: stacked gradient strips + hill silhouette.
        val paneZ = zPane - 0.04f
        val skyStrips = 6
        for (i in 0 until skyStrips) {
            val t0 = i.toFloat() / skyStrips
            val t1 = (i + 1).toFloat() / skyStrips
            val y = wy0 + (wy1 - wy0) * (t0 + t1) * 0.5f
            val h = (wy1 - wy0) / skyStrips + 0.004f
            val col = when {
                t0 < 0.18f -> SKY_LOW
                t0 < 0.45f -> LINEN
                t0 < 0.70f -> SKY_MID
                else -> SKY_HIGH
            }
            shell.addBox((wx0 + wx1) * 0.5f, y, paneZ, wx1 - wx0 - 0.04f, h, 0.03f, col)
        }
        // Distant hills across the lower sky.
        shell.addBox(-1.20f, wy0 + 0.28f, paneZ + 0.012f, 1.40f, 0.22f, 0.02f, HILL)
        shell.addBox(0.20f, wy0 + 0.22f, paneZ + 0.012f, 1.60f, 0.18f, 0.02f, HILL)

        // Mullion cross.
        val mx = (wx0 + wx1) * 0.5f
        val my = (wy0 + wy1) * 0.5f
        shell.addBox(mx, my, zPane + 0.01f, 0.045f, wy1 - wy0, 0.06f, WALNUT)
        shell.addBox((wx0 + wx1) * 0.5f, my, zPane + 0.01f, wx1 - wx0, 0.045f, 0.06f, WALNUT)

        // Linen curtains + walnut rod.
        val rodY = wy1 + 0.12f
        dress.addBox(0f, rodY, ROOM_RZ - 0.18f, 5.0f, 0.035f, 0.035f, WALNUT_DK)
        // Left / right curtain panels with fold bands.
        for (side in intArrayOf(-1, 1)) {
            val cx = side * 2.55f
            dress.addBox(cx, (FLOOR_Y + 0.20f + rodY) * 0.5f, ROOM_RZ - 0.16f, 0.42f, rodY - FLOOR_Y - 0.18f, 0.10f, LINEN)
            for (k in 0 until 3) {
                val fx = cx + (k - 1) * 0.12f
                dress.addBox(fx, (FLOOR_Y + 0.35f + rodY) * 0.5f, ROOM_RZ - 0.20f, 0.07f, rodY - FLOOR_Y - 0.45f, 0.06f, LINEN_DIM)
            }
        }
    }

    // ------------------------------------------------------------------
    // Bookshelf (+X wall)
    // ------------------------------------------------------------------

    private fun buildBookshelf(shell: VoxelMeshBuilder.BoxBatch, dress: VoxelMeshBuilder.BoxBatch) {
        // Carcass against +X, spanning z ∈ [0.85, 2.95], y from floor to 2.05.
        val x0 = ROOM_RX - 0.36f
        val x1 = ROOM_RX - 0.06f
        val z0 = 0.85f
        val z1 = 2.95f
        val y0 = FLOOR_Y + 0.14f
        val y1 = 2.05f
        val thick = 0.055f

        // Back panel, sides, top, bottom.
        shell.addBox(x1 - 0.02f, (y0 + y1) * 0.5f, (z0 + z1) * 0.5f, 0.04f, y1 - y0, z1 - z0, WALNUT_DK)
        shell.addBox((x0 + x1) * 0.5f, (y0 + y1) * 0.5f, z0 + thick * 0.5f, x1 - x0, y1 - y0, thick, WALNUT)
        shell.addBox((x0 + x1) * 0.5f, (y0 + y1) * 0.5f, z1 - thick * 0.5f, x1 - x0, y1 - y0, thick, WALNUT)
        shell.addBox((x0 + x1) * 0.5f, y1 - thick * 0.5f, (z0 + z1) * 0.5f, x1 - x0, thick, z1 - z0, WALNUT_LT)
        shell.addBox((x0 + x1) * 0.5f, y0 + thick * 0.5f, (z0 + z1) * 0.5f, x1 - x0, thick, z1 - z0, WALNUT_LT)

        // Shelves.
        val shelfYs = floatArrayOf(y0 + 0.08f, y0 + 0.48f, y0 + 0.88f, y0 + 1.28f, y1 - 0.08f)
        for (sy in shelfYs) {
            shell.addBox((x0 + x1) * 0.5f, sy, (z0 + z1) * 0.5f, x1 - x0 - 0.02f, 0.04f, z1 - z0 - 0.04f, WALNUT_LT)
        }

        // Books: short vertical stacks with occasional gaps / horizontal piles.
        var seed = 17
        fun rnd(): Float {
            seed = (seed * 1103515245 + 12345) and 0x7fffffff
            return (seed % 1000) / 1000f
        }
        for (si in 0 until shelfYs.size - 1) {
            val shelfTop = shelfYs[si] + 0.03f
            val shelfBot = shelfYs[si + 1] - 0.03f
            var z = z0 + 0.12f
            while (z < z1 - 0.18f) {
                val r = rnd()
                if (r < 0.10f) {
                    // Gap.
                    z += 0.10f + rnd() * 0.12f
                    continue
                }
                if (r > 0.88f) {
                    // Horizontal pile of 2.
                    val h = 0.055f
                    val bw = 0.14f
                    val bl = 0.22f + rnd() * 0.08f
                    dress.addBox(x0 + 0.16f, shelfTop + h, z + bl * 0.5f, bw, h, bl, BOOK_SPINES[si % BOOK_SPINES.size])
                    dress.addBox(x0 + 0.16f, shelfTop + h * 2.1f, z + bl * 0.5f, bw * 0.92f, h, bl * 0.92f, BOOK_SPINES[(si + 2) % BOOK_SPINES.size])
                    z += bl + 0.06f
                    continue
                }
                val bh = (shelfBot - shelfTop) * (0.55f + 0.40f * rnd())
                val bw = 0.045f + rnd() * 0.035f
                val bl = 0.16f + rnd() * 0.07f
                val col = BOOK_SPINES[(rnd() * BOOK_SPINES.size).toInt().coerceIn(0, BOOK_SPINES.size - 1)]
                // Slight lean.
                dress.addBox(x0 + 0.16f, shelfTop + bh * 0.5f, z + bl * 0.5f, bw, bh, bl, col)
                z += bl + 0.012f
            }
        }

        // Ceramic vase on the third shelf.
        val vaseY = shelfYs[2] + 0.03f
        dress.addBox(x0 + 0.17f, vaseY + 0.10f, 2.70f, 0.12f, 0.18f, 0.12f, CREAM)
        dress.addBox(x0 + 0.17f, vaseY + 0.22f, 2.70f, 0.08f, 0.08f, 0.08f, LINEN)
    }

    // ------------------------------------------------------------------
    // Sofa (left, -X)
    // ------------------------------------------------------------------

    private fun buildSofa(b: VoxelMeshBuilder.BoxBatch) {
        val leg = WALNUT
        val uph = floatArrayOf(0.46f, 0.50f, 0.44f)
        val uphDk = floatArrayOf(0.40f, 0.44f, 0.39f)
        val cush = floatArrayOf(0.52f, 0.56f, 0.49f)

        // Legs.
        for (z in floatArrayOf(-1.85f, 1.45f)) {
            for (x in floatArrayOf(-2.92f, -1.78f)) {
                b.addBox(x, FLOOR_Y + 0.05f, z, 0.08f, 0.10f, 0.08f, leg)
            }
        }
        // Base.
        b.addBox(-2.35f, FLOOR_Y + 0.23f, -0.20f, 1.30f, 0.28f, 3.40f, uph)
        // Seat cushions.
        b.addBox(-2.35f, FLOOR_Y + 0.45f, -1.15f, 1.18f, 0.18f, 1.70f, cush)
        b.addBox(-2.35f, FLOOR_Y + 0.45f, 0.80f, 1.18f, 0.18f, 1.70f, cush)
        // Backrest.
        b.addBox(-2.98f, FLOOR_Y + 0.62f, -0.20f, 0.32f, 0.95f, 3.55f, uphDk)
        // Arms.
        b.addBox(-2.35f, FLOOR_Y + 0.48f, -2.15f, 1.35f, 0.52f, 0.32f, uphDk)
        b.addBox(-2.35f, FLOOR_Y + 0.48f, 1.80f, 1.35f, 0.52f, 0.32f, uphDk)

        // Throw pillows.
        b.addBox(-2.72f, FLOOR_Y + 0.72f, -1.20f, 0.22f, 0.34f, 0.48f, LINEN)
        b.addBox(-2.72f, FLOOR_Y + 0.70f, 0.70f, 0.22f, 0.32f, 0.52f, TERRACOTTA)
    }

    private fun buildFloorLamp(b: VoxelMeshBuilder.BoxBatch) {
        val x = 2.48f
        val z = -2.30f
        b.addBox(x, FLOOR_Y + 0.03f, z, 0.34f, 0.05f, 0.34f, WALNUT_DK)
        b.addBox(x, FLOOR_Y + 0.62f, z, 0.055f, 1.20f, 0.055f, WALNUT)
        // Shade: slightly flared stack.
        b.addBox(x, FLOOR_Y + 1.40f, z, 0.52f, 0.10f, 0.52f, LAMP_SHADE)
        b.addBox(x, FLOOR_Y + 1.52f, z, 0.46f, 0.18f, 0.46f, LAMP_SHADE)
        b.addBox(x, FLOOR_Y + 1.64f, z, 0.38f, 0.08f, 0.38f, LAMP_GLOW)
    }

    private fun buildPlant(b: VoxelMeshBuilder.BoxBatch) {
        val x = -2.68f
        val z = -2.60f
        // Pot.
        b.addBox(x, FLOOR_Y + 0.16f, z, 0.38f, 0.32f, 0.38f, TERRACOTTA)
        b.addBox(x, FLOOR_Y + 0.34f, z, 0.42f, 0.06f, 0.42f, floatArrayOf(0.62f, 0.42f, 0.33f))
        // Trunk.
        b.addBox(x, FLOOR_Y + 0.55f, z, 0.07f, 0.40f, 0.07f, WALNUT_DK)
        // Foliage clusters.
        b.addBox(x - 0.10f, FLOOR_Y + 0.82f, z + 0.05f, 0.36f, 0.28f, 0.34f, FOREST)
        b.addBox(x + 0.14f, FLOOR_Y + 0.95f, z - 0.08f, 0.32f, 0.30f, 0.30f, FOREST_LT)
        b.addBox(x, FLOOR_Y + 1.12f, z + 0.02f, 0.28f, 0.24f, 0.28f, FOREST)
        b.addBox(x - 0.05f, FLOOR_Y + 1.28f, z - 0.04f, 0.18f, 0.16f, 0.18f, FOREST_LT)
    }

    private fun buildArtAndClock(b: VoxelMeshBuilder.BoxBatch) {
        // Framed print on -Z wall.
        val fz = -ROOM_RZ + 0.06f
        b.addBox(0f, 1.35f, fz, 1.55f, 1.20f, 0.05f, WALNUT_DK)
        b.addBox(0f, 1.35f, fz + 0.03f, 1.35f, 1.00f, 0.02f, CREAM)
        // Minimal art: sage field + terracotta sun.
        b.addBox(0f, 1.15f, fz + 0.045f, 1.30f, 0.45f, 0.012f, floatArrayOf(0.56f, 0.60f, 0.50f))
        b.addBox(-0.18f, 1.55f, fz + 0.05f, 0.28f, 0.28f, 0.012f, floatArrayOf(0.78f, 0.52f, 0.42f))
        b.addBox(0f, 1.15f, fz + 0.05f, 1.28f, 0.018f, 0.012f, floatArrayOf(0.42f, 0.46f, 0.40f))

        // Wall clock on -X wall.
        val cx = -ROOM_RX + 0.07f
        b.addBox(cx, 1.78f, 1.95f, 0.05f, 0.58f, 0.58f, WALNUT_DK)
        b.addBox(cx + 0.03f, 1.78f, 1.95f, 0.02f, 0.48f, 0.48f, CLOCK_FACE)
        b.addBox(cx + 0.04f, 1.86f, 1.95f, 0.015f, 0.16f, 0.025f, INK)
        b.addBox(cx + 0.04f, 1.78f, 2.04f, 0.015f, 0.025f, 0.14f, INK)
    }

    private fun buildChandelier(b: VoxelMeshBuilder.BoxBatch) {
        val y = CEIL_Y - 0.38f
        b.addBox(0f, CEIL_Y - 0.12f, 0f, 0.06f, 0.22f, 0.06f, WALNUT_DK)
        b.addBox(0f, y, 0f, 0.48f, 0.05f, 0.48f, WALNUT)
        // Arms + candle cups.
        for (sx in intArrayOf(-1, 1)) {
            for (sz in intArrayOf(-1, 1)) {
                b.addBox(sx * 0.32f, y - 0.02f, sz * 0.32f, 0.22f, 0.04f, 0.08f, WALNUT)
                b.addBox(sx * 0.32f, y + 0.10f, sz * 0.32f, 0.08f, 0.18f, 0.08f, LAMP_SHADE)
                b.addBox(sx * 0.32f, y + 0.22f, sz * 0.32f, 0.05f, 0.08f, 0.05f, LAMP_GLOW)
            }
        }
        b.addBox(0f, y + 0.12f, 0f, 0.10f, 0.22f, 0.10f, LAMP_SHADE)
        b.addBox(0f, y + 0.26f, 0f, 0.06f, 0.10f, 0.06f, LAMP_GLOW)
    }
}
