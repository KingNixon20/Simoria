package com.simoria.simulation

/**
 * Reusable 2D uniform spatial grid over the XZ plane.
 *
 * Entities are inserted once per AI tick (clear + add, zero allocation in
 * steady state) and queried with allocation-free nearest / any-within
 * lookups, replacing O(N²) list filters and per-tick Pair/list allocations.
 *
 * Payloads are caller-defined integer handles (e.g. index into an entity or
 * resource list). [nearest] exposes the winning entry's position and squared
 * distance through [bestX], [bestZ] and [bestDist2].
 */
class SpatialGrid(private var cellSize: Float = DEFAULT_CELL_SIZE) {

    companion object {
        const val DEFAULT_CELL_SIZE = 96f
    }

    private var cols = 0
    private var rows = 0
    private var worldSizeX = 0f
    private var worldSizeZ = 0f
    private var cellSizeApplied = 0f

    private var heads = IntArray(0)
    private var next = IntArray(256)
    private var px = FloatArray(256)
    private var pz = FloatArray(256)
    private var payload = IntArray(256)
    private var count = 0

    var bestX: Float = 0f
        private set
    var bestZ: Float = 0f
        private set
    var bestDist2: Float = Float.MAX_VALUE
        private set

    /** (Re)size for a world; cheap no-op while dimensions stay unchanged. */
    fun configure(worldSizeX: Int, worldSizeZ: Int, cell: Float = cellSize) {
        val sx = worldSizeX.toFloat()
        val sz = worldSizeZ.toFloat()
        if (cols > 0 && this.worldSizeX == sx && this.worldSizeZ == sz &&
            cellSizeApplied == cell
        ) return
        cellSize = cell.coerceAtLeast(1f)
        cellSizeApplied = cellSize
        this.worldSizeX = sx
        this.worldSizeZ = sz
        cols = (worldSizeX / cellSize).toInt() + 1
        rows = (worldSizeZ / cellSize).toInt() + 1
        heads = IntArray(cols * rows) { -1 }
    }

    fun clear() {
        java.util.Arrays.fill(heads, -1)
        count = 0
    }

    fun add(x: Float, z: Float, handle: Int) {
        if (count == next.size) grow(count + 1)
        val cx = (x / cellSize).toInt().coerceIn(0, cols - 1)
        val cz = (z / cellSize).toInt().coerceIn(0, rows - 1)
        val cell = cz * cols + cx
        px[count] = x
        pz[count] = z
        payload[count] = handle
        next[count] = heads[cell]
        heads[cell] = count
        count++
    }

    private fun grow(minCapacity: Int) {
        val cap = maxOf(minCapacity, next.size * 2)
        next = next.copyOf(cap)
        px = px.copyOf(cap)
        pz = pz.copyOf(cap)
        payload = payload.copyOf(cap)
    }

    /** True when any stored point lies within [radius] of (x, z). */
    fun anyWithin(x: Float, z: Float, radius: Float): Boolean {
        if (count == 0) return false
        val r2 = radius * radius
        val c0x = ((x - radius) / cellSize).toInt().coerceIn(0, cols - 1)
        val c1x = ((x + radius) / cellSize).toInt().coerceIn(0, cols - 1)
        val c0z = ((z - radius) / cellSize).toInt().coerceIn(0, rows - 1)
        val c1z = ((z + radius) / cellSize).toInt().coerceIn(0, rows - 1)
        for (cz in c0z..c1z) {
            val rowBase = cz * cols
            for (cx in c0x..c1x) {
                var e = heads[rowBase + cx]
                while (e != -1) {
                    val dx = px[e] - x
                    val dz = pz[e] - z
                    if (dx * dx + dz * dz <= r2) return true
                    e = next[e]
                }
            }
        }
        return false
    }

    /**
     * Nearest stored point to (x, z) within [maxRadius] (pass Float.MAX_VALUE
     * to search the whole grid). Returns its payload or -1. Results are left
     * in [bestX], [bestZ], [bestDist2].
     */
    fun nearest(x: Float, z: Float, maxRadius: Float, excludeHandle: Int = -1): Int {
        bestX = 0f
        bestZ = 0f
        bestDist2 = Float.MAX_VALUE
        if (count == 0) return -1
        val r = maxRadius
        val r2 = if (r >= 3.4e38f) Float.MAX_VALUE else r * r
        val c0x = if (r >= 3.4e38f) 0 else ((x - r) / cellSize).toInt().coerceIn(0, cols - 1)
        val c1x = if (r >= 3.4e38f) cols - 1 else ((x + r) / cellSize).toInt().coerceIn(0, cols - 1)
        val c0z = if (r >= 3.4e38f) 0 else ((z - r) / cellSize).toInt().coerceIn(0, rows - 1)
        val c1z = if (r >= 3.4e38f) rows - 1 else ((z + r) / cellSize).toInt().coerceIn(0, rows - 1)
        var bestHandle = -1
        var bestD = r2
        for (cz in c0z..c1z) {
            val rowBase = cz * cols
            for (cx in c0x..c1x) {
                var e = heads[rowBase + cx]
                while (e != -1) {
                    if (payload[e] != excludeHandle) {
                        val dx = px[e] - x
                        val dz = pz[e] - z
                        val d2 = dx * dx + dz * dz
                        if (d2 <= bestD) {
                            bestD = d2
                            bestHandle = payload[e]
                            bestX = px[e]
                            bestZ = pz[e]
                        }
                    }
                    e = next[e]
                }
            }
        }
        bestDist2 = bestD
        return bestHandle
    }
}
