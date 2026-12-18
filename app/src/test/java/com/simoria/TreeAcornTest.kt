package com.simoria

import com.simoria.simulation.CreateElement
import com.simoria.simulation.EcosystemSimulation
import com.simoria.world.BlockType
import com.simoria.world.TerrainWorld
import com.simoria.world.VoxelTerrainGenerator
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeAcornTest {
    private fun isWood(b: BlockType) = b == BlockType.WOOD || b == BlockType.WOOD_DARK
    private fun isLeaf(b: BlockType) = b == BlockType.LEAVES_PINE || b == BlockType.LEAVES_OLIVE ||
        b == BlockType.LEAVES_AMBER || b == BlockType.LEAVES_OAK ||
        b == BlockType.LEAVES_OAK_LIGHT || b == BlockType.LEAVES_OLIVE_LIGHT ||
        b == BlockType.LEAVES_AMBER_LIGHT

    @Test fun stagedTreesGrowBranchesAndLeaves() {
        for (style in 0 until VoxelTerrainGenerator.TREE_STYLE_COUNT) {
            val w = TerrainWorld(512, 96, 512)
            w.fillFlatBase(2, BlockType.STONE_DARK, BlockType.STONE)
            val cx = 256; val cz = 256; val baseY = 2
            var lastWood = 0; var lastLeaf = 0
            for (stage in 0..VoxelTerrainGenerator.SAPLING_MAX_STAGE) {
                VoxelTerrainGenerator.placeSaplingStage(w, cx, cz, baseY, style, stage)
                var wood = 0; var leaf = 0
                for (y in 0 until 96) for (z in cz - 34..cz + 34) for (x in cx - 34..cx + 34) {
                    val b = w.getBlock(x, y, z)
                    if (isWood(b)) wood++
                    if (isLeaf(b)) leaf++
                }
                println("style=$style stage=$stage wood=$wood leaf=$leaf")
                assertTrue("wood should grow (style $style stage $stage)", wood >= lastWood)
                assertTrue("leaf should grow (style $style stage $stage)", leaf >= lastLeaf)
                lastWood = wood; lastLeaf = leaf
            }
            assertTrue("mature wood (style $style)", lastWood > 300)
            assertTrue("mature leaves (style $style)", lastLeaf > 1500)
        }
    }

    @Test fun matureOakDropsAcornsThatGrowOnDirt() {
        val sim = EcosystemSimulation(777L)
        val w = sim.world
        // Replace the top slab layer with dirt around the planting field
        for (z in 980..1130) for (x in 980..1130) {
            if (w.getBlock(x, 1, z) == BlockType.STONE) w.setBlock(x, 1, z, BlockType.DIRT)
        }
        val spots = ArrayList<Pair<Float, Float>>()
        for (z in 1000..1100 step 29) for (x in 1000..1100 step 29) spots += x.toFloat() to z.toFloat()
        spots.forEach { (x, z) -> sim.placeCreateObject(CreateElement.SAPLING, x, z, 2f) }
        val plantedTrees = sim.hudTrees
        assertTrue("planted ${spots.size} saplings", plantedTrees == spots.size)
        // Grow to maturity (46s total stage durations) + acorn drops/germination
        repeat(1100) { sim.update(0.05f) }
        println("after55s trees=${sim.hudTrees} planted=$plantedTrees")
        repeat(2400) { sim.update(0.05f) }
        println("after175s trees=${sim.hudTrees} planted=$plantedTrees")
        assertTrue("acorns should grow new oak trees", sim.hudTrees > plantedTrees)
    }
}
