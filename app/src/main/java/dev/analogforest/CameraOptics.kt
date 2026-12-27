package dev.analogforest

import kotlin.math.*

/** Lens and sun geometry shared by the pipeline (pure Kotlin, unit-tested). */
object CameraOptics {
    /** Vertical FOV of the rectilinear scene render that feeds the lens. */
    const val FOV_Y_DEG = 100f
    const val LENS_K = 0.22f
    /** The video frame is at most 16:9; wider screens get black side bars. */
    const val MAX_ASPECT = 16f / 9f
    /** Lines in the analog picture. */
    const val ANALOG_LINES = 480

    /** Video frame (x, y, w, h) centred on the screen. */
    fun frame(screenW: Int, screenH: Int): IntArray {
        val w = min(screenW, (screenH * MAX_ASPECT).roundToInt()) and 1.inv()
        return intArrayOf((screenW - w) / 2, 0, w, screenH)
    }

    /** Glare 0..1 from the cosine between view and sun. Smooth, no thresholds. */
    fun glare(cosAngle: Float): Float {
        val c = cosAngle.coerceIn(-1f, 1f)
        val a = acos(c)
        val front = max(0f, c)
        return 0.8f * exp(-(a / 0.65f) * (a / 0.65f)) + 0.2f * front * front * front
    }

    /**
     * Sun position: out[0..1] source uv (rectilinear), out[2..3] output uv
     * (after the lens), out[4] on-screen weight 0..1. [basis] is from CameraMath.
     */
    fun sun(basis: FloatArray, fx: Float, fy: Float, fz: Float, sun: FloatArray, aspect: Float, out: FloatArray) {
        val z = sun[0] * fx + sun[1] * fy + sun[2] * fz
        if (z < 0.1f) { out.fill(-10f); out[4] = 0f; return }
        val t = tan(Math.toRadians(FOV_Y_DEG / 2.0)).toFloat()
        val x = (sun[0] * basis[0] + sun[1] * basis[1] + sun[2] * basis[2]) / z / (t * aspect)
        val y = (sun[0] * basis[3] + sun[1] * basis[4] + sun[2] * basis[5]) / z / t
        out[0] = x * 0.5f + 0.5f; out[1] = y * 0.5f + 0.5f
        // invert the lens: solve r (1 + k r^2) / (1 + k R^2) = m by Newton
        val m = hypot(x * aspect, y)
        val norm = 1f + LENS_K * (aspect * aspect + 1f)
        var r = m
        repeat(12) { r -= (r * (1f + LENS_K * r * r) - m * norm) / (1f + 3f * LENS_K * r * r) }
        val s = if (m > 1e-5f) r / m else norm
        out[2] = x * s * 0.5f + 0.5f; out[3] = y * s * 0.5f + 0.5f
        // fade while leaving the frame
        val outside = max(max(-out[2], out[2] - 1f), max(-out[3], out[3] - 1f))
        val k = (1f - (outside + 0.05f) / 0.30f).coerceIn(0f, 1f)
        out[4] = k * k * (3f - 2f * k)
    }
}
