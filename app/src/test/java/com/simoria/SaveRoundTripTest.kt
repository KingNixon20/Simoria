package com.simoria

import com.simoria.simulation.CreateElement
import com.simoria.simulation.EcosystemSimulation
import com.simoria.world.BlockType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class SaveRoundTripTest {
    @Test
    fun roundTrip() {
        val sim = EcosystemSimulation(1234L)
        sim.placeCreateObject(CreateElement.HUMAN, 1050f, 1050f, 3f)
        sim.placeCreateObject(CreateElement.ANIMAL, 1080f, 1050f, 3f)
        sim.placeCreateObject(CreateElement.SAPLING, 1020f, 1050f, 3f)
        sim.spawnElementParticle(CreateElement.WATER, 1100f, 1100f, 10f, 1f, 6)
        repeat(120) { sim.update(0.05f) }
        assertEquals(1, sim.villagerCount)
        assertEquals(1, sim.animalCount)
        assertTrue(sim.waterCellCount >= 0)

        val bos = ByteArrayOutputStream()
        val out = DataOutputStream(bos)
        sim.writeStateTo(out, false)
        out.flush()
        val bytes = bos.toByteArray()
        println("payload bytes=${bytes.size} waterCells=${sim.waterCellCount} xp=${sim.hudXp} ticks=${sim.currentTick}")

        val sim2 = EcosystemSimulation(999L)
        sim2.readStateFrom(DataInputStream(ByteArrayInputStream(bytes)))

        assertEquals(sim.seed, sim2.seed)
        assertEquals(sim.currentTick, sim2.currentTick)
        assertEquals(sim.hudXp, sim2.hudXp)
        assertEquals(sim.villagerCount, sim2.villagerCount)
        assertEquals(sim.animalCount, sim2.animalCount)
        assertEquals(sim.hudTrees, sim2.hudTrees)
        assertEquals(sim.waterCellCount, sim2.waterCellCount)
        assertEquals(sim.world.waterBlocks, sim2.world.waterBlocks)
        assertEquals(sim.world.sizeX, sim2.world.sizeX)
        // compare a sample of blocks across the world
        var checked = 0
        for (z in 1000..1120 step 4) {
            for (x in 1000..1120 step 4) {
                for (y in 0..20) {
                    val a = sim.world.getBlock(x, y, z)
                    val b = sim2.world.getBlock(x, y, z)
                    assertEquals("block mismatch at $x,$y,$z", a, b)
                    checked++
                }
            }
        }
        // surface maps agree
        for (z in 1000..1120 step 3) for (x in 1000..1120 step 3) {
            assertEquals(sim.world.surfaceY(x, z), sim2.world.surfaceY(x, z))
            assertEquals(sim.world.topAnyY(x, z), sim2.world.topAnyY(x, z))
        }
        println("checked=$checked sampleBlocks")
    }
}
