package dev.analogforest

import java.util.Random
import kotlin.math.*

/**
 * Offline synthesis of one pistol shot fired inside a bare concrete-and-plaster house, plus the envelopes of the
 * temporary hearing loss it causes. Pure DSP (no Android), so it is unit-tested on the JVM.
 *
 * Layers of the dry shot: a 1 ms broadband crack (differentiated noise), a 3 ms mid snap, a 13 ms low-passed
 * blast and a 20 ms pitch-dropping thump. The room adds a flutter echo between parallel walls (12 ms apart, getting
 * duller and quieter), four discrete reflections from the far walls and a 1.7 s noisy tail that loses treble first.
 */
object GunshotSynth {
    class Stereo(val l: FloatArray, val r: FloatArray) { val size get() = l.size }

    const val LENGTH_S = 2.6f
    const val RING_END = 3.4f

    /** 0 = normal hearing, 1 = fully deafened; t = seconds since the shot. */
    fun muffle(t: Float): Float = when {
        t < 0f -> 0f
        t < GunshotTimings.MUFFLE_ATTACK -> smoothstep(0f, GunshotTimings.MUFFLE_ATTACK, t)
        t < GunshotTimings.MUFFLE_HOLD -> 1f
        t < GunshotTimings.MUFFLE_END -> 1f - smoothstep(GunshotTimings.MUFFLE_HOLD, GunshotTimings.MUFFLE_END, t)
        else -> 0f
    }

    /** Amplitude of the ringing in the ears. Starts right after the bang, fades out by RING_END. */
    fun ring(t: Float): Float {
        if (t < 0.03f || t > RING_END) return 0f
        return 0.13f * smoothstep(0.03f, 0.09f, t) * exp(-t / 1.5f) * (1f - smoothstep(2.4f, RING_END, t))
    }

    fun render(sr: Int, seed: Long = 31337L): Stereo {
        val rnd = Random(seed)
        val n = (LENGTH_S * sr).toInt()
        val dn = (0.1f * sr).toInt()
        val dry = FloatArray(dn)
        val trans = FloatArray(dn)   // crack + snap only: this is what the walls throw back as a distinct flutter
        var prevNz = 0f
        var lpSnap = 0f
        var lpBlast = 0f
        var ph = 0f
        for (i in 0 until dn) {
            val t = i / sr.toFloat()
            val nz = rnd.nextFloat() * 2f - 1f
            val crack = (nz - prevNz) * 0.5f * exp(-t / 0.0009f) * 1.7f
            prevNz = nz
            lpSnap += (nz - lpSnap) * 0.45f
            val snap = lpSnap * exp(-t / 0.0035f) * 1.1f
            lpBlast += (nz - lpBlast) * 0.13f
            val blast = lpBlast * exp(-t / 0.013f) * 2.6f
            val f = 60f + 120f * exp(-t / 0.012f)
            ph += 6.2831853f * f / sr
            val thump = sin(ph) * exp(-t / 0.022f) * 0.9f
            trans[i] = crack + snap
            dry[i] = crack + snap + blast + thump
        }
        var pk = 1e-6f
        for (v in dry) pk = max(pk, abs(v))
        var pkT = 1e-6f
        for (v in trans) pkT = max(pkT, abs(v))
        for (i in dn - 1 downTo 0) { dry[i] = tanh(dry[i] / pk * 1.8f); trans[i] = tanh(trans[i] / pkT * 1.6f) }
        // progressively duller copies for the reflections (full shot for the far walls, transient for the flutter)
        val coef = floatArrayOf(1f, 0.55f, 0.28f, 0.12f)
        fun dull(src: FloatArray) = Array(4) { j ->
            val o = FloatArray(dn)
            var y = 0f
            for (i in 0 until dn) { y += (src[i] - y) * coef[j]; o[i] = y }
            o
        }
        val dl = dull(dry)
        val fl = dull(trans)

        val l = FloatArray(n)
        val r = FloatArray(n)
        fun tap(src: FloatArray, delay: Int, gl: Float, gr: Float) {
            for (i in src.indices) {
                val k = i + delay
                if (k >= n) break
                l[k] += src[i] * gl
                r[k] += src[i] * gr
            }
        }
        // direct sound, slightly to the right (the doorway of the next room)
        tap(dl[0], 0, 0.78f, 1.0f)
        // flutter echo between the parallel walls of the corridor
        for (k in 1..28) {
            val d = ((k * 0.0115f + (rnd.nextFloat() - 0.5f) * 0.0016f) * sr).toInt()
            val g = 0.7f * exp(-k * 0.13f)
            val pan = 0.5f + 0.5f * sin(k * 1.9f)
            tap(fl[min(3, k / 6)], d, g * (0.35f + 0.65f * pan), g * (0.35f + 0.65f * (1f - pan)))
        }
        // far-wall reflections
        val echoT = floatArrayOf(0.083f, 0.151f, 0.287f, 0.46f)
        val echoG = floatArrayOf(0.38f, 0.26f, 0.15f, 0.08f)
        for (j in 0..3) {
            val pan = if (j % 2 == 0) 0.7f else 0.3f
            tap(dl[min(3, 1 + j / 2)], (echoT[j] * sr).toInt(), echoG[j] * (1.1f - pan), echoG[j] * (0.4f + pan))
        }
        // late tail: noise, treble dies first
        val t0 = (0.025f * sr).toInt()
        var yl = 0f
        var yr = 0f
        for (i in t0 until n) {
            val tt = (i - t0) / sr.toFloat()
            val env = (1f - exp(-tt / 0.02f)) * exp(-tt / 0.26f)
            val a = lerp(0.55f, 0.06f, 1f - exp(-tt / 0.5f))
            yl += ((rnd.nextFloat() * 2f - 1f) - yl) * a
            yr += ((rnd.nextFloat() * 2f - 1f) - yr) * a
            val gain = 0.9f * env / sqrt(a * 2f)    // keeps the loudness roughly constant as the filter closes
            l[i] += yl * gain * 0.33f
            r[i] += yr * gain * 0.33f
        }
        var peak = 1e-6f
        for (i in 0 until n) peak = max(peak, max(abs(l[i]), abs(r[i])))
        val k = 0.98f / peak
        for (i in 0 until n) { l[i] *= k; r[i] *= k }
        // fade the very end so there is never a click
        val fade = (0.05f * sr).toInt()
        for (i in 0 until fade) { val g = i / fade.toFloat(); l[n - 1 - i] *= g; r[n - 1 - i] *= g }
        return Stereo(l, r)
    }
}
