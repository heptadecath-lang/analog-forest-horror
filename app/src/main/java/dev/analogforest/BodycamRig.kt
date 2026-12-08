package dev.analogforest

import kotlin.math.*

/** Damped spring integrated in small fixed substeps (stable at 30 FPS and on frame spikes). */
class Spring(private val omega: Float, private val zeta: Float) {
    var x = 0f
    var v = 0f
    fun snap(to: Float) { x = to; v = 0f }
    fun step(target: Float, dt: Float): Float {
        var t = dt.coerceAtMost(0.1f)
        while (t > 1e-6f) {
            val h = min(t, 1f / 240f)
            v += (omega * omega * (target - x) - 2f * zeta * omega * v) * h
            x += v * h
            t -= h
        }
        return x
    }
}

/**
 * Chest-mounted bodycam: the camera is not the eyes, it is a box strapped to a torso.
 * Look input moves the body; the camera follows through springs (inertia), the torso
 * bounces on footsteps, breathes, leans into turns and nods with body mass on start/stop.
 * Pure CPU math, no allocation per frame. Issue #14.
 */
class BodycamRig {
    // inertia: near-critical, the camera lags a fast flick and settles without wobble
    private val yawS = Spring(10f, 0.92f)
    private val pitchS = Spring(11f, 0.92f)
    // body mass: underdamped, so a start/stop rocks a couple of times
    private val nodS = Spring(7.5f, 0.38f)
    private val surgeS = Spring(6.5f, 0.42f)
    private val leanS = Spring(6f, 0.55f)
    private val accS = Spring(14f, 1f)

    var camYaw = 0f; private set
    var camPitch = 0f; private set
    var roll = 0f; private set
    /** Offsets in camera space: right, up, forward (metres). */
    var offRight = 0f; private set
    var offUp = 0f; private set
    var offFwd = 0f; private set
    /** Signed yaw rate of the camera, rad/s (used for rolling-shutter skew). */
    var yawRate = 0f; private set

    private var lastSpeed = 0f

    fun reset(yaw: Float, pitch: Float) {
        yawS.snap(yaw); pitchS.snap(pitch)
        nodS.snap(0f); surgeS.snap(0f); leanS.snap(0f); accS.snap(0f)
        camYaw = yaw; camPitch = pitch; lastSpeed = 0f
    }

    /**
     * @param speed metres/second, @param maxSpeed for normalising,
     * @param stepPhase increases by 1 per footstep.
     */
    fun update(dt: Float, time: Float, bodyYaw: Float, bodyPitch: Float, speed: Float, maxSpeed: Float, stepPhase: Float) {
        if (dt <= 0f) return
        val move = (speed / maxSpeed).coerceIn(0f, 1f)

        // ---- weight: acceleration drives the torso nod and surge ----
        val accRaw = ((speed - lastSpeed) / dt).coerceIn(-12f, 12f)
        lastSpeed = speed
        val acc = accS.step(accRaw, dt)
        // starting: chest rocks back (camera tilts up) and lags; stopping: momentum pitches it forward/down
        val nod = nodS.step((acc * 0.016f).coerceIn(-0.07f, 0.07f), dt)
        val surge = surgeS.step((-acc * 0.012f).coerceIn(-0.05f, 0.05f), dt)

        // ---- inertia ----
        val prevYaw = camYaw
        camYaw = yawS.step(bodyYaw, dt)
        val py = pitchS.step(bodyPitch, dt)
        yawRate = (camYaw - prevYaw) / dt

        // ---- gait: footfall impact, side sway, twist ----
        val s = sin(PI.toFloat() * stepPhase)
        val a = abs(s)
        val impact = (1f - a).pow(6)                  // sharp spike at each foot strike
        val bobY = (a - 0.64f) * 0.05f * move - impact * 0.012f * move
        val sway = s * 0.022f * move                    // left-right, one cycle per two steps
        val twist = s * 0.012f * move                   // shoulders twist the chest
        // breathing: slower at rest, faster and deeper when walking
        val bf = 1.5f + move * 1.1f
        val breath = sin(time * bf)
        // micro tremor of a body that is never perfectly still
        val ty = (Noise.value(time * 2.1f, 0f) - 0.5f) * 0.005f + (Noise.value(time * 11f, 5f) - 0.5f) * 0.0012f
        val tp = (Noise.value(time * 1.9f, 3f) - 0.5f) * 0.005f + (Noise.value(time * 10f, 9f) - 0.5f) * 0.0012f

        // ---- lean into turns ----
        val lean = leanS.step((-yawRate * 0.028f).coerceIn(-0.08f, 0.08f), dt)

        camPitch = (py + nod + impact * 0.014f * move + breath * (0.004f + 0.003f * move) + tp).coerceIn(-1.35f, 1.35f)
        val yawOut = camYaw + twist + ty
        roll = lean + sway * 0.45f + (Noise.value(time * 1.3f, 7f) - 0.5f) * 0.005f
        offRight = sway
        offUp = bobY + breath * (0.004f + 0.004f * move)
        offFwd = surge
        outYaw = yawOut
    }

    /** Final yaw including gait twist and tremor. */
    var outYaw = 0f; private set
}
