package dev.analogforest

import kotlin.math.*

/**
 * Analog 5.8 GHz video link (pure Kotlin). Snow grows with range and with
 * glare; sync loss comes as short bursts whose rate grows the same way.
 */
class AnalogLink(seed: Long = 21L) {
    /** Continuous snow level 0..1. */
    var noise = 0f
        private set
    /** Current sync-loss burst strength 0..1 (0 between bursts). */
    var sync = 0f
        private set
    var seed01 = 0f
        private set
    private var burstLeft = 0f
    private var burstLen = 1f
    private var burstAmp = 0f
    private val rnd = java.util.Random(seed)

    /** RSSI percent for [rangeM] from the pilot. */
    fun rssi(rangeM: Float): Int = (99f - 80f * rangeK(rangeM).pow(1.3f)).toInt().coerceIn(12, 99)

    private fun rangeK(rangeM: Float) = (rangeM / 520f).coerceIn(0f, 1f)

    fun update(dt: Float, rangeM: Float, glare: Float) {
        val k = rangeK(rangeM)
        val g = glare.coerceIn(0f, 1f)
        noise = (0.07f + 0.55f * k * k + 0.22f * g).coerceIn(0f, 1f)
        if (burstLeft > 0f) {
            burstLeft -= dt
        } else {
            val ratePerS = 0.05f + 1.1f * k * k * k + 0.55f * g * g
            if (rnd.nextFloat() < 1f - exp(-ratePerS * dt)) {
                burstLen = 0.08f + rnd.nextFloat() * (0.10f + 0.25f * k)
                burstLeft = burstLen
                burstAmp = (0.25f + 0.45f * k + 0.25f * g + rnd.nextFloat() * 0.2f).coerceAtMost(1f)
                seed01 = rnd.nextFloat()
            }
        }
        sync = if (burstLeft > 0f) burstAmp * sin(PI.toFloat() * (burstLeft / burstLen).coerceIn(0f, 1f)) else 0f
    }
}
