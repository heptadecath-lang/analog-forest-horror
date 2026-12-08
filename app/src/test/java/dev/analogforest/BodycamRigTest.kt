package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BodycamRigTest {
    private val dt = 1f / 30f

    @Test
    fun cameraLagsAFlickAndCatchesUp() {
        val r = BodycamRig(); r.reset(0f, 0f)
        r.update(dt, 0f, 1f, 0f, 0f, 2.1f, 0f)
        assertTrue("must lag behind a sudden turn", r.camYaw < 0.5f)
        var t = 0f
        repeat(60) { t += dt; r.update(dt, t, 1f, 0f, 0f, 2.1f, 0f) }
        assertEquals(1f, r.camYaw, 0.01f)
    }

    @Test
    fun stoppingRocksTheCamera() {
        val r = BodycamRig(); r.reset(0f, 0f)
        var t = 0f
        repeat(60) { t += dt; r.update(dt, t, 0f, 0f, 2.1f, 2.1f, 0f) }
        var maxNod = 0f
        repeat(30) { t += dt; r.update(dt, t, 0f, 0f, 0f, 2.1f, 0f); maxNod = maxOf(maxNod, abs(r.offFwd)) }
        assertTrue("stop must move the body", maxNod > 0.005f)
    }

    @Test
    fun staysFiniteOnHugeFrame() {
        val r = BodycamRig(); r.reset(0f, 0f)
        r.update(2f, 0f, 3f, 1f, 2f, 2.1f, 1.3f)
        assertTrue(r.camYaw.isFinite() && r.camPitch.isFinite() && r.roll.isFinite())
    }
}
