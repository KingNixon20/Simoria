package com.simoria

import com.simoria.simulation.CreateElement
import com.simoria.simulation.EcosystemSimulation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerrainGeneratorTest {
    @Test
    fun autoTerrainCreatesFullVariedLandscape() {
        val sim = EcosystemSimulation(4242L)
        sim.placeCreateObject(CreateElement.HUMAN, 1056f, 1056f, 3f)
        sim.update(0.05f)
        assertEquals(1, sim.villagerCount)

        sim.generateTerrain()

        assertEquals(0, sim.villagerCount)
        assertEquals(0, sim.animalCount)
        assertEquals(0, sim.waterCellCount)

        val w = sim.world
        var minH = Int.MAX_VALUE
        var maxH = Int.MIN_VALUE
        var grass = 0
        for (z in 0 until w.sizeZ step 48) {
            for (x in 0 until w.sizeX step 48) {
                val h = w.surfaceY(x, z)
                if (h < minH) minH = h
                if (h > maxH) maxH = h
                val b = w.getBlock(x, h, z)
                if (b == com.simoria.world.BlockType.GRASS ||
                    b == com.simoria.world.BlockType.GRASS_LIGHT ||
                    b == com.simoria.world.BlockType.GRASS_FOREST
                ) {
                    grass++
                }
            }
        }
        println("generated terrain h=$minH..$maxH grass=$grass")
        assertTrue("terrain should have varied elevation", maxH - minH >= 4)
        assertTrue("terrain should include grass biomes", grass > 0)
    }
}
