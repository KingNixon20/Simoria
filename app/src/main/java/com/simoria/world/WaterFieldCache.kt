package com.simoria.world

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Downscaled (4×) 2D terrain field precomputed once per world/terrain version:
 *  - basinDepth: how far a column sits below its local rim (0 = flat/peak)
 *  - shoreProximity: 1 at shoreline/height-step cells, fading with chamfer
 *    distance into open water (precomputed diffusion, not scanned per frame)
 *  - basinMask: candidate water-holding depressions
 *
 * Packed into RGBA8 (R=basinDepth, G=shoreProximity, B=basinMask, A=255) so the
 * water shader can get shallow/deep/shore shading from one mediump texture
 * lookup instead of per-fragment neighbor scanning. Rebuilt lazily only when
 * TerrainWorld.terrainVersion changes (throttled), never every frame.
 */
class WaterFieldCache(private val stride: Int = 4) {

    var cols = 0
        private set
    var rows = 0
        private set

    /** Direct RGBA8 pixels (cols × rows × 4), reused across rebuilds. */
    var pixels: ByteBuffer = ByteBuffer.allocateDirect(0)
        private set

    private var heights = ShortArray(0)
    private var depth = ByteArray(0)
    private var shoreDist = ByteArray(0)
    private var mask = ByteArray(0)

    private var builtWorld: TerrainWorld? = null
    private var builtVersion = -1L
    private var lastBuildNanos = 0L

    /** True when the cached field differs from the world's current terrain. */
    fun isStale(world: TerrainWorld): Boolean =
        builtWorld !== world || builtVersion != world.terrainVersion || cols == 0

    /**
     * Rebuild the field if [world] changed. Terrain edits are debounced by
     * [minIntervalNanos] so sculpting never rebuilds the field per frame;
     * a brand-new world/seed rebuilds immediately. Returns true if rebuilt.
     */
    fun ensureFresh(world: TerrainWorld, minIntervalNanos: Long = 400_000_000L): Boolean {
        if (!isStale(world)) return false
        val now = System.nanoTime()
        val newWorld = builtWorld !== world
        if (!newWorld && now - lastBuildNanos < minIntervalNanos) return false
        rebuild(world)
        lastBuildNanos = now
        return true
    }

    private fun rebuild(world: TerrainWorld) {
        val c = (world.sizeX + stride - 1) / stride
        val r = (world.sizeZ + stride - 1) / stride
        if (c != cols || r != rows) {
            cols = c
            rows = r
            heights = ShortArray(cols * rows)
            depth = ByteArray(cols * rows)
            shoreDist = ByteArray(cols * rows)
            mask = ByteArray(cols * rows)
            pixels = ByteBuffer.allocateDirect(cols * rows * 4).order(ByteOrder.nativeOrder())
        }
        val n = cols * rows
        // 1) Downscaled terrain heightfield (stride-sampled centre column).
        for (gz in 0 until rows) {
            val z = (gz * stride + stride / 2).coerceAtMost(world.sizeZ - 1)
            val row = gz * cols
            for (gx in 0 until cols) {
                val x = (gx * stride + stride / 2).coerceAtMost(world.sizeX - 1)
                heights[row + gx] = world.solidHeight(x, z).toShort()
            }
        }
        // 2) Basin depth + shoreline mask from the 2D field only.
        for (gz in 0 until rows) {
            val row = gz * cols
            for (gx in 0 until cols) {
                val h = heights[row + gx].toInt()
                var maxN = h
                var minN = h
                var diff = 0
                if (gx > 0) {
                    val v = heights[row + gx - 1].toInt()
                    if (v > maxN) maxN = v
                    if (v < minN) minN = v
                    if (v != h) diff = 1
                }
                if (gx + 1 < cols) {
                    val v = heights[row + gx + 1].toInt()
                    if (v > maxN) maxN = v
                    if (v < minN) minN = v
                    if (v != h) diff = 1
                }
                if (gz > 0) {
                    val v = heights[row - cols + gx].toInt()
                    if (v > maxN) maxN = v
                    if (v < minN) minN = v
                    if (v != h) diff = 1
                }
                if (gz + 1 < rows) {
                    val v = heights[row + cols + gx].toInt()
                    if (v > maxN) maxN = v
                    if (v < minN) minN = v
                    if (v != h) diff = 1
                }
                val d = (maxN - h).coerceIn(0, 15)
                depth[row + gx] = d.toByte()
                val isBasin = if (h < 0 || d > 0) 1 else 0
                mask[row + gx] = isBasin.toByte()
                // Seed of the distance transform: height-step / shoreline cells.
                shoreDist[row + gx] = if (diff == 1) 0 else 15
            }
        }
        // 3) Two-pass chamfer distance to shoreline (in downscaled cells).
        for (gz in 0 until rows) {
            val row = gz * cols
            for (gx in 0 until cols) {
                var d = shoreDist[row + gx].toInt() and 0xFF
                if (gx > 0) d = minOf(d, (shoreDist[row + gx - 1].toInt() and 0xFF) + 2)
                if (gz > 0) d = minOf(d, (shoreDist[row - cols + gx].toInt() and 0xFF) + 2)
                if (gx > 0 && gz > 0) {
                    d = minOf(d, (shoreDist[row - cols + gx - 1].toInt() and 0xFF) + 3)
                }
                shoreDist[row + gx] = d.coerceAtMost(15).toByte()
            }
        }
        for (gz in rows - 1 downTo 0) {
            val row = gz * cols
            for (gx in cols - 1 downTo 0) {
                var d = shoreDist[row + gx].toInt() and 0xFF
                if (gx + 1 < cols) d = minOf(d, (shoreDist[row + gx + 1].toInt() and 0xFF) + 2)
                if (gz + 1 < rows) d = minOf(d, (shoreDist[row + cols + gx].toInt() and 0xFF) + 2)
                if (gx + 1 < cols && gz + 1 < rows) {
                    d = minOf(d, (shoreDist[row + cols + gx + 1].toInt() and 0xFF) + 3)
                }
                shoreDist[row + gx] = d.coerceAtMost(15).toByte()
            }
        }
        // 4) Pack RGBA8: R=depth/15, G=shore proximity (1 at shore), B=mask.
        val px = pixels
        px.position(0)
        for (i in 0 until n) {
            val d = (depth[i].toInt() and 0xFF)
            val sd = shoreDist[i].toInt() and 0xFF
            val shoreProx = (15 - sd).coerceIn(0, 15)
            px.put((d * 255 / 15).toByte())
            px.put((shoreProx * 255 / 15).toByte())
            px.put(((mask[i].toInt() and 0xFF) * 255).toByte())
            px.put(0xFF.toByte())
        }
        px.position(0)
        builtWorld = world
        builtVersion = world.terrainVersion
    }
}
