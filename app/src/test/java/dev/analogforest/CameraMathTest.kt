package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards against the upside-down camera of issue #7. */
class CameraMathTest {
    private val e = 1e-4f

    @Test
    fun upIsUpAndRightIsRight() {
        val f = CameraMath.forward(0f, 0f)
        assertEquals(1f, f[0], e)
        val b = CameraMath.basis(f[0], f[1], f[2], 0f)
        // looking along +X with Y up, right-handed: right is +Z, up is +Y
        assertEquals(1f, b[2], e)
        assertEquals(1f, b[4], e)
        // looking slightly down still keeps up positive
        val d = CameraMath.forward(1.3f, -0.8f)
        assertTrue(CameraMath.basis(d[0], d[1], d[2], 0f)[4] > 0.5f)
    }

    @Test
    fun yawIncreaseTurnsRight() {
        val r0 = CameraMath.right(0f)
        val f1 = CameraMath.forward(0.1f, 0f)
        assertTrue("positive yaw must move forward toward the old right", f1[0] * r0[0] + f1[2] * r0[2] > 0f)
        // the horizontal right used for movement equals the view basis right
        for (y in listOf(0f, 1f, 2.5f, -2f)) {
            val f = CameraMath.forward(y, 0.3f)
            val b = CameraMath.basis(f[0], f[1], f[2], 0f)
            val r = CameraMath.right(y)
            assertEquals(r[0], b[0], e); assertEquals(r[2], b[2], e)
        }
    }
}
