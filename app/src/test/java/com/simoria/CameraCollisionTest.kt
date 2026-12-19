package com.simoria

import com.simoria.rendering.CameraCollision
import com.simoria.world.BlockType
import com.simoria.world.TerrainWorld
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Spring-arm ray casts: the arm must stop at the table and the map, and
 * must sail through water / ground cover / empty sky.
 */
class CameraCollisionTest {

    /** Flat floor with solid stone at y = 0..3 (surface plane at y = 4). */
    private fun ground(): TerrainWorld {
        val w = TerrainWorld(64, 32, 64)
        w.fillFlatBase(4, BlockType.STONE_DARK, BlockType.STONE)
        return w
    }

    private fun collision(vararg box: Float): CameraCollision {
        val c = CameraCollision()
        c.setTableBoxes(box, 0f, 0f, 1f)
        return c
    }

    @Test
    fun openSkyKeepsTheFullArm() {
        val hit = collision().firstHit(ground(), 10f, 10f, 10f, 10f, 20f, 10f, 10f)
        assertEquals(10f, hit, 1e-4f)
    }

    @Test
    fun downwardRayStopsAtTheTerrainSurface() {
        // Surface plane is y = 4, the pivot hangs at y = 10 → 6 units of arm.
        val hit = collision().firstHit(ground(), 10f, 10f, 10f, 10f, 0f, 10f, 10f)
        assertEquals(6f, hit, 1e-4f)
    }

    @Test
    fun tableSlabStopsTheArm() {
        // Tabletop slab (top face at y = 0) with an empty world around it, so
        // the box is the only thing in the way.
        val w = TerrainWorld(64, 32, 64)
        val c = collision(-4f, -3f, -4f, 12f, 0f, 12f)
        val hit = c.firstHit(w, 4f, 5f, 4f, 4f, -5f, 4f, 10f)
        assertEquals(5f, hit, 1e-4f)
    }

    @Test
    fun waterIsNotABlocker() {
        val w = ground()
        for (y in 4..7) w.setBlock(10, y, 10, BlockType.WATER)
        val hit = collision().firstHit(w, 10f, 20f, 10f, 10f, 0f, 10f, 20f)
        assertEquals(16f, hit, 1e-4f) // sails through water, stops on stone (y = 4)
    }

    @Test
    fun groundCoverIsPassableButTreeCanopyIsNot() {
        val grass = ground()
        grass.setBlock(10, 4, 10, BlockType.TALL_GRASS)
        val hitGrass = collision().firstHit(grass, 10f, 10f, 10f, 10f, 0f, 10f, 10f)
        assertEquals(6f, hitGrass, 1e-4f) // sails over the grass, stops on stone

        val leaves = ground()
        leaves.setBlock(10, 4, 10, BlockType.LEAVES_OAK)
        val hitLeaves = collision().firstHit(leaves, 10f, 10f, 10f, 10f, 0f, 10f, 10f)
        assertEquals(5f, hitLeaves, 1e-4f) // canopy cell at y = 4 blocks first
    }

    @Test
    fun buriedPivotIsPushedOutInsteadOfCollapsingTheArm() {
        // Pivot dropped inside the stone (y = 2): the arm must not snap to 0,
        // it rides out of the burial and stays at full reach above it.
        val hit = collision().firstHit(ground(), 10f, 2f, 10f, 10f, 12f, 10f, 10f)
        assertEquals(10f, hit, 1e-4f)
    }
}
