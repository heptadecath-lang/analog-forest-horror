package dev.analogforest

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class FpvDroneTest {
    @Test fun autopilotFliesRoadAndTriggersT72Test() {
        val g = Game()
        var triggeredAt = -1f
        var t = 0f
        while (t < 30f && triggeredAt < 0f) {
            g.update(1f / 30f); t += 1f / 30f
            if (g.triggerRequested) triggeredAt = g.pz
        }
        assertTrue("autopilot should trigger before T-72 z=120, at $triggeredAt",
            triggeredAt in 65f..90f)
        assertTrue(g.speed > 10f)
        assertTrue(abs(g.py - 14f) < 1f)
        assertTrue(g.fz > 0.8f) // looking down the road +Z
    }

    @Test fun manualInputTakesControl() {
        val g = Game()
        g.moveY = 1f
        repeat(60) { g.update(1f / 30f) }
        assertFalse(g.autopilot)
        assertTrue(g.speed > 14f)
    }

    @Test fun explosionParamsPerVehicle() {
        assertEquals(8, VehicleExplosionParams.T_72B3M.cookOffBursts)
        assertTrue(VehicleExplosionParams.T_72B3M.turretEvent)
        assertFalse(VehicleExplosionParams.MT_LBM.turretEvent)
        assertTrue(VehicleExplosionParams.T_72B3M.fireballRadiusM >
            VehicleExplosionParams.MT_LBM.fireballRadiusM)
        assertEquals(2.45f, VehicleExplosionParams.BMP_2.heightM, 0.001f)
        assertEquals(5, VehicleExplosionParams.ALL.size)
    }
}
