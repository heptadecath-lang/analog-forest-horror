package dev.analogforest

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the synthesized shot and the hearing-loss envelopes. */
class GunshotSynthTest {
    private val sr = 32000

    private fun rms(a: FloatArray, t0: Float, t1: Float): Float {
        var s = 0.0
        val i0 = (t0 * sr).toInt(); val i1 = (t1 * sr).toInt()
        for (i in i0 until i1) s += a[i] * a[i]
        return sqrt(s / (i1 - i0)).toFloat()
    }

    @Test
    fun shotIsLoudFiniteAndRendersFast() {
        val t0 = System.nanoTime()
        val s = GunshotSynth.render(sr)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("render took $ms ms", ms < 1500)
        assertEquals((GunshotSynth.LENGTH_S * sr).toInt(), s.size)
        var peak = 0f
        for (i in 0 until s.size) {
            assertTrue(s.l[i].isFinite() && s.r[i].isFinite())
            peak = maxOf(peak, abs(s.l[i]), abs(s.r[i]))
        }
        assertTrue("peak $peak", peak > 0.9f && peak <= 1.0f)
        assertEquals(0f, s.l[s.size - 1], 1e-6f)
    }

    @Test
    fun shotIsAnImpulseWithAnEchoTail() {
        val s = GunshotSynth.render(sr)
        val bang = rms(s.r, 0f, 0.01f)
        val flutter = rms(s.r, 0.05f, 0.15f)
        val tailEarly = rms(s.r, 0.4f, 0.6f)
        val tailLate = rms(s.r, 2.0f, 2.4f)
        assertTrue("bang $bang must dominate the flutter $flutter", bang > flutter * 2.5f)
        assertTrue("there must be an audible echo: $flutter", flutter > 0.02f)
        assertTrue("the tail decays: $tailEarly -> $tailLate", tailLate < tailEarly * 0.35f && tailEarly > 0.003f)
        // stereo: the direct sound comes slightly from the right
        assertTrue(rms(s.r, 0f, 0.006f) > rms(s.l, 0f, 0.006f))
        // the flutter echo between the walls: energy comes back in pulses ~12 ms apart, not a flat smear
        var hits = 0
        for (k in 1..6) if (rms(s.r, k * 0.0115f - 0.002f, k * 0.0115f + 0.002f) > rms(s.r, k * 0.0115f + 0.003f, k * 0.0115f + 0.006f)) hits++
        assertTrue("flutter pulses found: $hits", hits >= 3)
    }

    @Test
    fun hearingLossLastsTwoToThreeSecondsThenRecovers() {
        assertEquals(0f, GunshotSynth.muffle(-1f), 1e-6f)
        assertTrue(GunshotSynth.muffle(0.05f) > 0.99f)
        assertEquals(1f, GunshotSynth.muffle(1.0f), 1e-6f)
        assertEquals(1f, GunshotSynth.muffle(2.0f), 1e-6f)
        assertTrue(GunshotSynth.muffle(2.6f) in 0.01f..0.99f)
        assertEquals(0f, GunshotSynth.muffle(3.1f), 1e-6f)
        var t = 0f
        var last = -1f
        while (t < 4f) { if (GunshotSynth.muffle(t) > 0.5f) last = t; t += 0.01f }
        assertTrue("deaf for $last s", last in 2.0f..3.0f)
        // ringing starts right after the bang, is audible at 1 s, gone before it ends
        assertEquals(0f, GunshotSynth.ring(0.01f), 1e-6f)
        assertTrue(GunshotSynth.ring(0.2f) > 0.05f)
        assertTrue(GunshotSynth.ring(1.0f) > 0.03f)
        assertEquals(0f, GunshotSynth.ring(GunshotSynth.RING_END + 0.01f), 1e-6f)
        for (i in 0..400) assertTrue(GunshotSynth.ring(i * 0.01f) in 0f..0.2f)
    }
}
