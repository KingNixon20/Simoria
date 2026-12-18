package com.simoria

import com.simoria.simulation.CreateElement
import com.simoria.simulation.EcosystemSimulation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterGraceTest {
    @Test
    fun waterKeepsRecheckingFor30sThenSettles() {
        val sim = EcosystemSimulation(42L)
        sim.waterQuality = com.simoria.simulation.WaterQuality.HIGH
        sim.spawnElementParticle(CreateElement.WATER, 1055f, 1055f, 3f, 1f, 5)
        // Let the particle fall and stamp water
        repeat(200) { sim.update(0.05f) }
        assertTrue("water should be placed", sim.waterCellCount > 0)
        assertTrue("grace should be active after pour", sim.waterGraceRemaining > 0f)

        // Simulate 10s more: water still in grace (or flowing)
        val stepsAt10 = sim.waterFlowStepCount
        repeat(200) { sim.update(0.05f) }
        assertTrue("grace still active at ~10s", sim.waterGraceRemaining > 0f)
        assertTrue("water flow still being rechecked", sim.waterFlowStepCount > stepsAt10)

        // Simulate until well past 30s of no activity
        repeat(1400) { sim.update(0.05f) }
        assertTrue("water should have settled", sim.waterGraceRemaining == 0f)
        assertTrue("no active cells once settled", sim.activeWaterCount == 0)
        val settledSteps = sim.waterFlowStepCount
        repeat(100) { sim.update(0.05f) }
        assertEquals("flow loop idles after settle", settledSteps, sim.waterFlowStepCount)
    }
}
