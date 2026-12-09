package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewModelTest {
    @Test
    fun sunKeepsDirectionWhenLookingDownMinusZ() {
        // camera looks along -Z: right = +X, up = +Y, so camera space equals world space
        val bs = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        val out = FloatArray(3)
        ViewModel.sunInCamera(out, bs, 0f, 0f, -1f, 0.3f, 0.8f, 0.5f)
        assertEquals(0.3f, out[0], 1e-6f)
        assertEquals(0.8f, out[1], 1e-6f)
        assertEquals(0.5f, out[2], 1e-6f)
    }

    @Test
    fun frameMapsForwardToMinusZ() {
        val bs = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        val m = FloatArray(16)
        ViewModel.frame(m, bs, 0f, 0f, -1f, 2f, 3f, 4f)
        // camera -Z axis (column 2) must point along world forward (0,0,-1) negated: back = +Z
        assertEquals(0f, m[8], 1e-6f)
        assertEquals(1f, m[10], 1e-6f)
        assertEquals(2f, m[12], 1e-6f)
        assertEquals(4f, m[14], 1e-6f)
    }

    @Test
    fun swayIsIdentityAtRest() {
        val m = FloatArray(16)
        ViewModel.swayMatrix(m, 0f, 0f, 0f, 0f, 0f)
        val id = floatArrayOf(1f,0f,0f,0f, 0f,1f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)
        for (i in 0 until 16) assertEquals(id[i], m[i], 1e-6f)
    }

    @Test
    fun runPoseDropsTheMuzzle() {
        // a point 10 cm in front of the hold (towards the muzzle, -Z) must go down at a run
        val m = FloatArray(16)
        ViewModel.swayMatrix(m, -0.55f, 0f, 0f, 0f, 0f)
        val y = m[4] * ViewModel.HOLD_X + m[5] * ViewModel.HOLD_Y + m[6] * (ViewModel.HOLD_Z - 0.1f) + m[13]
        assert(y < ViewModel.HOLD_Y) { "muzzle should drop: y=$y" }
    }
}
