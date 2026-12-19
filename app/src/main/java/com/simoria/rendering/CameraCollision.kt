package com.simoria.rendering

import com.simoria.world.BlockType
import com.simoria.world.TerrainWorld
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Spring-arm collision for the free orbit camera.
 *
 * The arm is the segment from the orbit pivot to the desired eye.
 * [firstHit] reports how far along that segment the eye may travel before
 * it would enter solid geometry — tested against the antique table
 * (analytic AABBs in free-render world space) and the voxel map (a DDA
 * walk through the block grid).
 *
 * Clouds, the atmosphere dome and entity meshes are deliberately NOT
 * blockers, so the camera sails through them cleanly. Water and ground
 * cover (grass, flowers, bushes) are not blockers either: the pivot sits
 * on the terrain surface, where those blocks start, so counting them would
 * collapse the arm to nothing at low pitch.
 */
class CameraCollision {

    /** Table AABBs in free-render world space: minX,minY,minZ,maxX,maxY,maxZ. */
    private var boxes = FloatArray(0)

    /** Voxel-local → free-render world: (v - centre) * scale. */
    private var scale = 0f
    private var centerX = 0f
    private var centerZ = 0f

    /** Ray/AABB clip scratch: [enter, exit] in arm-length units. */
    private val clipT = FloatArray(2)

    /**
     * Loads the table's voxel-local AABBs and the island transform that maps
     * them into the free-camera world space (matches buildFreeIslandModel:
     * uniform scale about the map centre, no rotation).
     */
    fun setTableBoxes(voxelBoxes: FloatArray, centerX: Float, centerZ: Float, scale: Float) {
        this.centerX = centerX
        this.centerZ = centerZ
        this.scale = scale
        if (voxelBoxes.isEmpty() || scale <= 0f) {
            boxes = FloatArray(0)
            return
        }
        val out = FloatArray(voxelBoxes.size)
        var i = 0
        while (i < voxelBoxes.size) {
            out[i] = (voxelBoxes[i] - centerX) * scale
            out[i + 1] = voxelBoxes[i + 1] * scale
            out[i + 2] = (voxelBoxes[i + 2] - centerZ) * scale
            out[i + 3] = (voxelBoxes[i + 3] - centerX) * scale
            out[i + 4] = voxelBoxes[i + 4] * scale
            out[i + 5] = (voxelBoxes[i + 5] - centerZ) * scale
            i += 6
        }
        boxes = out
    }

    /**
     * Distance from the pivot to the first blocking surface along
     * pivot → [ex,ey,ez], clamped to [maxLen] (returned when the path is
     * clear). A pivot already buried in geometry does not shorten the arm —
     * the arm is measured from the first surface *after* that burial.
     */
    fun firstHit(
        world: TerrainWorld,
        px: Float, py: Float, pz: Float,
        ex: Float, ey: Float, ez: Float,
        maxLen: Float
    ): Float {
        if (maxLen <= 0f) return 0f
        // Unit direction, so every t below is a distance from the pivot.
        val dx = ex - px
        val dy = ey - py
        val dz = ez - pz
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 1e-6f) return maxLen
        val inv = 1f / len
        var t = tableHit(px, py, pz, dx * inv, dy * inv, dz * inv, maxLen)
        val v = voxelHit(world, px, py, pz, dx * inv, dy * inv, dz * inv, maxLen)
        if (v < t) t = v
        return t
    }

    // ------------------------------------------------------------------
    // Table: slab test over every recorded box
    // ------------------------------------------------------------------

    private fun tableHit(
        px: Float, py: Float, pz: Float,
        dx: Float, dy: Float, dz: Float,
        maxLen: Float
    ): Float {
        var best = maxLen
        var i = 0
        val n = boxes.size
        while (i < n) {
            var t0 = 0f
            var t1 = maxLen
            var miss = false
            var axis = 0
            while (axis < 3 && !miss) {
                val o = if (axis == 0) px else if (axis == 1) py else pz
                val d = if (axis == 0) dx else if (axis == 1) dy else dz
                val lo = boxes[i + axis]
                val hi = boxes[i + 3 + axis]
                if (abs(d) < 1e-7f) {
                    // Parallel: outside this slab means the box is missed.
                    miss = o < lo || o > hi
                } else {
                    var a = (lo - o) / d
                    var b = (hi - o) / d
                    if (a > b) {
                        val sw = a; a = b; b = sw
                    }
                    if (a > t0) t0 = a
                    if (b < t1) t1 = b
                }
                axis++
            }
            // Skip boxes the pivot already sits inside: they cannot shorten
            // the arm without parking the eye inside the geometry as well.
            if (!miss && !(t0 <= 0f && t1 >= 0f) && t0 < t1 && t0 > 0f && t0 < best) {
                best = t0
            }
            i += 6
        }
        return best
    }

    // ------------------------------------------------------------------
    // Map: Amanatides & Woo DDA through the voxel grid
    // ------------------------------------------------------------------

    private fun voxelHit(
        world: TerrainWorld,
        px: Float, py: Float, pz: Float,
        dx: Float, dy: Float, dz: Float,
        maxLen: Float
    ): Float {
        val s = scale
        if (s <= 0f) return maxLen
        // Free-render world → voxel-local: the island model is scale +
        // translate only, so the ray stays a straight line in voxel space.
        val ox = px / s + centerX
        val oy = py / s
        val oz = pz / s + centerZ
        val ux = dx / s
        val uy = dy / s
        val uz = dz / s

        // Clip to the grid first: outside it every cell reads as AIR, and a
        // straight ray never re-enters a box it has already left.
        clipT[0] = 0f
        clipT[1] = maxLen
        if (!clipAxis(ox, ux, world.sizeX.toFloat())) return maxLen
        if (!clipAxis(oy, uy, world.sizeY.toFloat())) return maxLen
        if (!clipAxis(oz, uz, world.sizeZ.toFloat())) return maxLen
        val t0 = clipT[0]
        val t1 = clipT[1]

        // Cell containing the segment start (boundary hits clamp inside).
        var ix = floor(ox + ux * t0).toInt()
        var iy = floor(oy + uy * t0).toInt()
        var iz = floor(oz + uz * t0).toInt()
        ix = ix.coerceIn(0, world.sizeX - 1)
        iy = iy.coerceIn(0, world.sizeY - 1)
        iz = iz.coerceIn(0, world.sizeZ - 1)

        var startedSolid = false
        if (isBlocked(world, ix, iy, iz)) {
            // Entering the map straight into rock is a real hit; a pivot
            // buried in terrain is not — wait until the ray climbs out.
            if (t0 > 0f) return t0
            startedSolid = true
        }

        val stepX = if (ux > 1e-7f) 1 else if (ux < -1e-7f) -1 else 0
        val stepY = if (uy > 1e-7f) 1 else if (uy < -1e-7f) -1 else 0
        val stepZ = if (uz > 1e-7f) 1 else if (uz < -1e-7f) -1 else 0
        var tMaxX = boundaryT(ox, ux, ix, stepX)
        var tMaxY = boundaryT(oy, uy, iy, stepY)
        var tMaxZ = boundaryT(oz, uz, iz, stepZ)
        val tDeltaX = if (stepX != 0) 1f / abs(ux) else Float.MAX_VALUE
        val tDeltaY = if (stepY != 0) 1f / abs(uy) else Float.MAX_VALUE
        val tDeltaZ = if (stepZ != 0) 1f / abs(uz) else Float.MAX_VALUE

        var t = t0
        while (t < t1) {
            var next: Float
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                next = tMaxX
                ix += stepX
                tMaxX += tDeltaX
            } else if (tMaxY <= tMaxZ) {
                next = tMaxY
                iy += stepY
                tMaxY += tDeltaY
            } else {
                next = tMaxZ
                iz += stepZ
                tMaxZ += tDeltaZ
            }
            if (next > t1) break
            t = next
            val blocked = isBlocked(world, ix, iy, iz)
            if (startedSolid) {
                if (!blocked) startedSolid = false
            } else if (blocked) {
                return t
            }
        }
        return maxLen
    }

    /** Absolute arm length at which the ray crosses into the next cell. */
    private fun boundaryT(o: Float, d: Float, cell: Int, step: Int): Float {
        if (step == 0) return Float.MAX_VALUE
        return if (step > 0) (cell + 1f - o) / d else (cell - o) / d
    }

    /** Clips [enter, exit] (clipT) against one world slab; false on a miss. */
    private fun clipAxis(origin: Float, dir: Float, size: Float): Boolean {
        if (abs(dir) < 1e-7f) return origin >= 0f && origin <= size
        var a = -origin / dir
        var b = (size - origin) / dir
        if (a > b) {
            val sw = a; a = b; b = sw
        }
        if (a > clipT[0]) clipT[0] = a
        if (b < clipT[1]) clipT[1] = b
        return clipT[0] <= clipT[1]
    }

    private fun isBlocked(world: TerrainWorld, x: Int, y: Int, z: Int): Boolean {
        if (x < 0 || y < 0 || z < 0 ||
            x >= world.sizeX || y >= world.sizeY || z >= world.sizeZ
        ) return false
        return blocksCamera(world.getBlock(x, y, z))
    }

    private fun blocksCamera(b: BlockType): Boolean {
        if (!b.isSolid) return false // air + water: the camera sails through
        if (b.isFoliage && b !in TREE_LEAVES) return false // ground cover
        return true
    }

    companion object {
        /** Canopies block; grass, flowers, berries, bushes and reeds do not. */
        private val TREE_LEAVES = setOf(
            BlockType.LEAVES_PINE,
            BlockType.LEAVES_OLIVE,
            BlockType.LEAVES_AMBER,
            BlockType.LEAVES_OAK,
            BlockType.LEAVES_OAK_LIGHT,
            BlockType.LEAVES_OLIVE_LIGHT,
            BlockType.LEAVES_AMBER_LIGHT
        )
    }
}
