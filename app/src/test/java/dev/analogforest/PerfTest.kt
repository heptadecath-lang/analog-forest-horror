package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Test

class PerfTest {
    @Test
    fun stepsDownWhenSlow() {
        val d = DynRes()
        assertEquals(0.70f, d.step(50f, 0.75f), 1e-6f)
        assertEquals(0.65f, d.step(50f, 0.70f), 1e-6f)
    }

    @Test
    fun clampsAtMin() {
        val d = DynRes()
        assertEquals(0.62f, d.step(50f, 0.62f), 1e-6f)
        assertEquals(0.62f, d.step(90f, 0.64f), 1e-6f)
    }

    @Test
    fun stepsUpWhenFast() {
        val d = DynRes()
        assertEquals(0.75f, d.step(20f, 0.70f), 1e-6f)
        assertEquals(0.75f, d.step(10f, 0.75f), 1e-6f)
    }

    @Test
    fun deadZoneHoldsScale() {
        val d = DynRes()
        assertEquals(0.70f, d.step(35f, 0.70f), 1e-6f)
        assertEquals(0.70f, d.step(28f, 0.70f), 1e-6f)
        assertEquals(0.70f, d.step(40f, 0.70f), 1e-6f)
    }
}
