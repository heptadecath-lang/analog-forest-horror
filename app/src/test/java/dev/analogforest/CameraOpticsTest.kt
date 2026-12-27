package dev.analogforest

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class CameraOpticsTest {
    @Test fun glareIsSmoothAndMonotonic() {
        var prev = CameraOptics.glare(1f)
        assertEquals(1f, prev, 0.001f)
        for (deg in 1..180) {
            val v = CameraOptics.glare(cos(Math.toRadians(deg.toDouble())).toFloat())
            assertTrue(v <= prev + 1e-6f)
            assertTrue("step at $deg", prev - v < 0.03f)
            prev = v
        }
        assertTrue(prev < 0.001f)
    }

    @Test fun sunStraightAheadIsCentredAndLensInverts() {
        val out = FloatArray(5)
        val b = CameraMath.basis(1f, 0f, 0f, 0f)
        CameraOptics.sun(b, 1f, 0f, 0f, floatArrayOf(1f, 0f, 0f), 16f / 9f, out)
        assertEquals(0.5f, out[2], 1e-4f); assertEquals(1f, out[4], 1e-4f)
        val a = 16f / 9f
        val s = floatArrayOf(0.8f, 0.3f, 0.52f).also { v -> val l = sqrt(v.map { it * it }.sum()); for (i in 0..2) v[i] /= l }
        CameraOptics.sun(b, 1f, 0f, 0f, s, a, out)
        // forward lens mapping of the output uv must give the source uv
        val px = (out[2] * 2 - 1) * a; val py = out[3] * 2 - 1
        val f = (1 + CameraOptics.LENS_K * (px * px + py * py)) / (1 + CameraOptics.LENS_K * (a * a + 1))
        assertEquals(out[0], px * f / a * 0.5f + 0.5f, 1e-4f)
        assertEquals(out[1], py * f * 0.5f + 0.5f, 1e-4f)
    }

    @Test fun sunBehindIsOff() {
        val out = FloatArray(5)
        CameraOptics.sun(CameraMath.basis(1f, 0f, 0f, 0f), 1f, 0f, 0f, floatArrayOf(-1f, 0f, 0f), 1.7f, out)
        assertEquals(0f, out[4], 0f)
    }

    @Test fun wideScreenIsPillarboxed() {
        assertArrayEquals(intArrayOf(240, 0, 1920, 1080), CameraOptics.frame(2400, 1080))
    }
}
