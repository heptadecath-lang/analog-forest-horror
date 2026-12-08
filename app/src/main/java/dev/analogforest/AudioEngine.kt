package dev.analogforest

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.Random
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.*

/** Fully synthesized audio: wind, leaf-litter footsteps, distant branch cracks, silence. No music, no samples. */
class AudioEngine {
    private val sr = 32000
    @Volatile private var running = false
    private var thread: Thread? = null
    private val events = ConcurrentLinkedQueue<FloatArray>() // [type, strength]

    fun step(strength: Float) { events.add(floatArrayOf(0f, strength.coerceIn(0.2f, 1f))) }
    fun click() { events.add(floatArrayOf(1f, 1f)) }

    /** The one-time gunshot in the house: loud shot with room echo, then ringing and muffled hearing for ~3 s. */
    fun gunshot() { events.add(floatArrayOf(2f, 1f)) }

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "audio").also { it.priority = Thread.MAX_PRIORITY; it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private class Voice(val kind: Int, val gain: Float, val pan: Float, seed: Long, sr: Int) {
        val rnd = Random(seed)
        var n = 0
        var lp = 0f
        var lp2 = 0f
        val clicks = IntArray(6) { (rnd.nextFloat() * 0.16f * sr).toInt() }
        val total = when (kind) { 0 -> (0.4f * sr).toInt(); 1 -> (0.05f * sr).toInt(); else -> (1.4f * sr).toInt() }
        val srf = sr.toFloat()
        val done get() = n >= total

        fun next(): Float {
            val t = n / srf
            val nz = rnd.nextFloat() * 2f - 1f
            var out = 0f
            when (kind) {
                0 -> {
                    lp += (nz - lp) * 0.35f
                    out = lp * exp(-t * 20f) * 0.9f + sin(6.2832f * 70f * t) * exp(-t * 35f) * 0.5f
                    for (c in clicks) {
                        val d = n - c
                        if (d in 0..80) out += (rnd.nextFloat() * 2f - 1f) * exp(-d / 12f) * 0.55f
                    }
                }
                1 -> {
                    out = nz * exp(-t * 500f) * 0.5f + sin(6.2832f * 2200f * t) * exp(-t * 300f) * 0.3f
                }
                else -> {
                    // distant crack: sharp transients + resonant wood body, strongly low-passed
                    var tr = 0f
                    val offs = floatArrayOf(0f, 0.022f, 0.071f, 0.19f)
                    val dec = floatArrayOf(900f, 700f, 500f, 300f)
                    val amp = floatArrayOf(1f, 0.7f, 0.45f, 0.25f)
                    for (i in 0..3) {
                        val tt = t - offs[i]
                        if (tt >= 0f) tr += nz * exp(-tt * dec[i]) * amp[i]
                    }
                    val body = sin(6.2832f * 420f * t) * exp(-t * 40f) * 0.25f
                    val x = tr + body
                    lp += (x - lp) * 0.22f
                    lp2 += (lp - lp2) * 0.3f
                    out = lp2 * 1.6f
                }
            }
            n++
            return out * gain
        }
    }

    private fun loop() {
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(max(minBuf, 4096 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()

        val rnd = Random(2024)
        val voices = ArrayList<Voice>()
        // gunshot: pre-rendered once (a few ms), played from the event until its end; hearing loss follows its clock
        val shot = GunshotSynth.render(sr)
        var shotIdx = -1
        var dfL1 = 0f; var dfL2 = 0f; var dfR1 = 0f; var dfR2 = 0f
        var ringP1 = 0f; var ringP2 = 0f
        val block = 512
        val buf = FloatArray(block * 2)

        var l1L = 0f; var l2L = 0f; var m1L = 0f; var m2L = 0f; var hpL = 0f
        var l1R = 0f; var l2R = 0f; var m1R = 0f; var m2R = 0f; var hpR = 0f
        var gust = 0.5f
        var tAbs = 0f
        var quiet = 1f          // 1 = normal, ->0.04 = near-silence
        var quietTarget = 1f
        var nextQuiet = (30 + rnd.nextInt(40)) * sr
        var quietLeft = 0
        var nextCrack = (18 + rnd.nextInt(25)) * sr

        val d1 = FloatArray(1223); val d2 = FloatArray(1693)
        var i1 = 0; var i2 = 0

        while (running) {
            while (true) {
                val e = events.poll() ?: break
                when (e[0].toInt()) {
                    0 -> voices.add(Voice(0, 0.28f * (0.6f + 0.6f * e[1]), (rnd.nextFloat() - 0.5f) * 0.2f, rnd.nextLong(), sr))
                    2 -> shotIdx = 0
                    else -> voices.add(Voice(1, 0.5f, 0f, rnd.nextLong(), sr))
                }
            }
            for (s in 0 until block) {
                tAbs += 1f / sr
                if ((s and 63) == 0) {
                    gust = (0.25f + 0.9f * Noise.value(tAbs * 0.12f, 1f) * (0.6f + 0.4f * Noise.value(tAbs * 0.5f, 9f))).coerceIn(0.1f, 1.2f)
                    quiet += (quietTarget - quiet) * 0.001f
                }
                nextQuiet--
                if (nextQuiet <= 0) {
                    quietTarget = 0.04f
                    quietLeft = ((6 + rnd.nextInt(8)) * sr)
                    nextQuiet = (45 + rnd.nextInt(60)) * sr
                }
                if (quietLeft > 0) { quietLeft--; if (quietLeft == 0) quietTarget = 1f }
                nextCrack--
                if (nextCrack <= 0) {
                    voices.add(Voice(2, 0.5f + 0.3f * rnd.nextFloat(), (rnd.nextFloat() - 0.5f) * 1.6f, rnd.nextLong(), sr))
                    nextCrack = (20 + rnd.nextInt(50)) * sr
                }

                val a1 = 0.004f + 0.02f * gust
                val a2 = 0.05f + 0.09f * gust
                val nL = rnd.nextFloat() * 2f - 1f
                val nR = rnd.nextFloat() * 2f - 1f
                l1L += (nL - l1L) * a1; l2L += (l1L - l2L) * a1
                l1R += (nR - l1R) * a1; l2R += (l1R - l2R) * a1
                m1L += (nL - m1L) * a2; m2L += (m1L - m2L) * a2
                m1R += (nR - m1R) * a2; m2R += (m1R - m2R) * a2
                hpL += (nL - hpL) * 0.25f
                hpR += (nR - hpR) * 0.25f
                val g2 = gust * gust
                var wl = (l2L * 10f + m2L * 1.0f * g2 * 1.4f + (nL - hpL) * 0.05f * g2) * gust
                var wr = (l2R * 10f + m2R * 1.0f * g2 * 1.4f + (nR - hpR) * 0.05f * g2) * gust
                wl *= quiet * 0.55f
                wr *= quiet * 0.55f

                var vl = 0f
                var vr = 0f
                var k = 0
                while (k < voices.size) {
                    val v = voices[k]
                    val x = v.next()
                    val pl = if (v.pan <= 0f) 1f else 1f - v.pan
                    val pr = if (v.pan >= 0f) 1f else 1f + v.pan
                    vl += x * pl
                    vr += x * pr
                    if (v.done) voices.removeAt(k) else k++
                }
                // tiny reverb
                val mono = (vl + vr) * 0.5f
                val o1 = d1[i1]; val o2 = d2[i2]
                d1[i1] = mono + o1 * 0.55f
                d2[i2] = mono + o2 * 0.5f
                i1 = (i1 + 1) % d1.size
                i2 = (i2 + 1) % d2.size
                val rv = (o1 + o2) * 0.22f

                var xl = wl + vl + rv
                var xr = wr + vr + rv
                var sl = 0f
                var sr2 = 0f
                if (shotIdx >= 0) {
                    val ts = shotIdx / sr.toFloat()
                    // everything except the shot itself goes through a closing low-pass and loses level
                    val m = GunshotSynth.muffle(ts)
                    val a = 0.03f.pow(m)
                    dfL1 += (xl - dfL1) * a; dfL2 += (dfL1 - dfL2) * a
                    dfR1 += (xr - dfR1) * a; dfR2 += (dfR1 - dfR2) * a
                    val g = 1f - 0.55f * m
                    xl = dfL2 * g; xr = dfR2 * g
                    // the shot (not muffled: it is what deafens), then ringing in the ears: two slightly detuned tones
                    if (shotIdx < shot.size) { sl = shot.l[shotIdx] * 2.4f; sr2 = shot.r[shotIdx] * 2.4f }
                    val rg = GunshotSynth.ring(ts)
                    if (rg > 0f) {
                        ringP1 += 6.2831853f * (5400f + 40f * sin(ts * 3.1f)) / sr
                        ringP2 += 6.2831853f * (7150f + 25f * sin(ts * 2.3f)) / sr
                        val tone = sin(ringP1) * 0.65f + sin(ringP2) * 0.45f
                        sl += tone * rg
                        sr2 += (sin(ringP1 + 0.9f) * 0.6f + sin(ringP2 + 2f) * 0.5f) * rg
                    }
                    shotIdx++
                    if (ts > GunshotSynth.RING_END) {
                        shotIdx = -1
                        dfL1 = 0f; dfL2 = 0f; dfR1 = 0f; dfR2 = 0f
                    }
                }
                val ol = tanh(xl + sl)
                val or = tanh(xr + sr2)
                buf[s * 2] = ol
                buf[s * 2 + 1] = or
            }
            track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
        }
        track.stop()
        track.release()
    }
}
