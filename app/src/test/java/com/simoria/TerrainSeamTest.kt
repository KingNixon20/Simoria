package com.simoria

import com.simoria.world.BlockType
import com.simoria.world.TerrainWorld
import com.simoria.world.VoxelMeshBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Partition / LOD seam guarantees:
 *  - face culling reads neighbour voxels across chunk borders (not empty air)
 *  - adjacent opaque regions emit no interior walls on the shared plane
 *  - step-1 LOD matches the fine region builder
 *  - perimeter skirts exist for coarse LOD partitions
 */
class TerrainSeamTest {

    private fun filledWorld(size: Int, height: Int): TerrainWorld {
        val w = TerrainWorld(size, 64, size)
        for (z in 0 until size) {
            for (x in 0 until size) {
                for (y in 0..height) {
                    w.setBlock(x, y, z, BlockType.STONE)
                }
            }
        }
        return w
    }

    /** Count vertices whose position lies on the shared plane x = seam. */
    private fun countVertsOnPlaneX(mesh: VoxelMeshBuilder.MeshData, seam: Float): Int {
        var n = 0
        for (i in 0 until mesh.vertexCount) {
            val x = mesh.vertices[i * VoxelMeshBuilder.FLOATS_PER_VERTEX]
            if (x == seam) n++
        }
        return n
    }

    @Test
    fun adjacentSolidRegionsEmitNoInteriorSideWalls() {
        val w = filledWorld(32, 8)
        val left = VoxelMeshBuilder.buildOpaqueRegion(w, 0, 0, 16, 32)
        val right = VoxelMeshBuilder.buildOpaqueRegion(w, 16, 0, 32, 32)
        assertTrue(left.vertexCount > 0)
        assertTrue(right.vertexCount > 0)

        // Interior of the shared plane (y strictly inside the solid slab)
        // must not contain side-face vertices from either mesh: both sides
        // are solid, so face culling must sample the neighbour and drop them.
        fun interiorPlaneVerts(mesh: VoxelMeshBuilder.MeshData): Int {
            var n = 0
            val stride = VoxelMeshBuilder.FLOATS_PER_VERTEX
            for (i in 0 until mesh.vertexCount) {
                val o = i * stride
                val x = mesh.vertices[o]
                val y = mesh.vertices[o + 1]
                if (x == 16f && y > 0.5f && y < 8.5f) n++
            }
            return n
        }
        // Top faces sit at y=9; bottoms at y=0. Side walls on x=16 with
        // 0 < y < 9 would be interior faces between two solid columns.
        // Greedy tops at y=9 have vertices with y==9, not in (0.5, 8.5).
        // Allow a small number only if any non-side geometry lands there —
        // for a uniform slab there should be none from ±X faces.
        val leftInterior = interiorPlaneVerts(left)
        val rightInterior = interiorPlaneVerts(right)
        // Side faces would have normals ±X; tops have normal +Y and y=9.
        // Vertices on x=16 with y in (0.5, 8.5) are exclusively side faces.
        assertEquals("left mesh interior wall on seam", 0, leftInterior)
        assertEquals("right mesh interior wall on seam", 0, rightInterior)
    }

    @Test
    fun neighborSamplingCullsWallAgainstAirAcrossBorder() {
        val w = TerrainWorld(32, 32, 32)
        // Solid only on the left of the seam; right stays air.
        for (z in 0 until 32) {
            for (x in 0 until 16) {
                for (y in 0..4) w.setBlock(x, y, z, BlockType.STONE)
            }
        }
        val left = VoxelMeshBuilder.buildOpaqueRegion(w, 0, 0, 16, 32)
        // The +X faces at plane x=16 must exist (neighbour is air).
        var plusX = 0
        val stride = VoxelMeshBuilder.FLOATS_PER_VERTEX
        for (i in 0 until left.vertexCount) {
            val o = i * stride
            val x = left.vertices[o]
            val nx = left.vertices[o + 3]
            if (x == 16f && nx > 0.5f) plusX++
        }
        assertTrue("expected +X wall at border against air, got $plusX", plusX >= 4)
    }

    @Test
    fun stepOneLodMatchesFineRegionVertexCount() {
        val w = filledWorld(48, 6)
        val fine = VoxelMeshBuilder.buildOpaqueRegion(w, 0, 0, 48, 48)
        val lod = VoxelMeshBuilder.buildLodRegion(w, 0, 0, 48, 48, 1)
        assertEquals(
            "step=1 LOD must lock to the fine mesh",
            fine.vertexCount,
            lod.vertexCount
        )
        assertEquals(fine.indexCount, lod.indexCount)
    }

    @Test
    fun largeStepOneLodCoarsensInsteadOfFullRes() {
        // A mega-scale region must not take the full micro-voxel path —
        // that is the LOD→HD OOM. Use a height checkerboard so greedy+AO
        // cannot collapse the fine mesh to a handful of quads.
        val size = 96
        val w = TerrainWorld(size, 32, size)
        for (z in 0 until size) {
            for (x in 0 until size) {
                val h = if ((x + z) % 2 == 0) 4 else 12
                for (y in 0..h) w.setBlock(x, y, z, BlockType.STONE)
            }
        }
        val fine = VoxelMeshBuilder.buildOpaqueRegion(w, 0, 0, size, size)
        val lod = VoxelMeshBuilder.buildLodRegion(w, 0, 0, size, size, 1)
        assertTrue("fine mesh should be large on noisy terrain", fine.vertexCount > 1000)
        assertTrue(
            "large step=1 must coarsen (lod=${lod.vertexCount} fine=${fine.vertexCount})",
            lod.vertexCount * 2 < fine.vertexCount
        )
    }

    @Test
    fun coarseLodEmitsPerimeterSkirt() {
        val w = filledWorld(48, 6)
        val coarse = VoxelMeshBuilder.buildLodRegion(w, 0, 0, 48, 48, 4)
        val fine = VoxelMeshBuilder.buildOpaqueRegion(w, 0, 0, 48, 48)
        assertTrue(coarse.vertexCount > 0)
        // Skirt adds geometry hanging below the surface on the perimeter.
        assertTrue(
            "coarse LOD should include skirt verts (coarse=${coarse.vertexCount} fine=${fine.vertexCount})",
            coarse.vertexCount > fine.vertexCount || coarse.indexCount > fine.indexCount
        )
        // Some skirt vertices must sit strictly below the solid top (y=7).
        var belowTop = 0
        val stride = VoxelMeshBuilder.FLOATS_PER_VERTEX
        for (i in 0 until coarse.vertexCount) {
            val y = coarse.vertices[i * stride + 1]
            if (y < 6.5f) belowTop++
        }
        assertTrue("expected skirt vertices below surface, got $belowTop", belowTop > 0)
    }

    @Test
    fun waterRegionNeighborCullsSharedLiquidFaces() {
        val w = TerrainWorld(32, 32, 32)
        for (z in 0 until 32) {
            for (x in 0 until 32) {
                for (y in 0..3) w.setBlock(x, y, z, BlockType.STONE)
                for (y in 4..6) w.setBlock(x, y, z, BlockType.WATER)
            }
        }
        val left = VoxelMeshBuilder.buildWaterRegion(w, 0, 0, 16, 32)
        val right = VoxelMeshBuilder.buildWaterRegion(w, 16, 0, 32, 32)
        assertTrue(left.vertexCount > 0)
        // Shared vertical plane between two water columns: no side faces.
        fun interiorWaterSideVerts(mesh: VoxelMeshBuilder.MeshData): Int {
            var n = 0
            val stride = VoxelMeshBuilder.FLOATS_PER_VERTEX
            for (i in 0 until mesh.vertexCount) {
                val o = i * stride
                val x = mesh.vertices[o]
                val y = mesh.vertices[o + 1]
                val nx = mesh.vertices[o + 3]
                if (x == 16f && y in 4.5f..6.5f && abs(nx) > 0.5f) n++
            }
            return n
        }
        assertEquals(0, interiorWaterSideVerts(left))
        assertEquals(0, interiorWaterSideVerts(right))
    }

    private fun abs(v: Float): Float = if (v < 0) -v else v
}
