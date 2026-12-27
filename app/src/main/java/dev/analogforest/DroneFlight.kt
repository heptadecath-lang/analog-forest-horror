package dev.analogforest

import kotlin.math.*

/**
 * Quad flight model for the FPV camera (pure Kotlin, unit-tested).
 * The camera is hard-mounted to the airframe: everything the body does is seen.
 *  - thrust comes from tilting: accelerate = nose down, brake = nose up
 *  - attitude follows the stick through an under-damped 2nd order loop (lag + small overshoot)
 *  - velocity lives in world space, so turns skid and drift
 *  - wind is an Ornstein-Uhlenbeck process; motors add high-frequency jitter
 * Integrated with 120 Hz substeps, so behaviour does not depend on frame rate.
 */
class DroneFlight(seed: Long = 9L) {
    var x = 0f; var y = 14f; var z = -30f
    var vx = 0f; var vz = 0f; var vy = 0f
    /** Forward = (cos yaw, 0, sin yaw); increasing yaw turns right. */
    var yaw = HALF_PI
    var yawTarget = HALF_PI
    /** Body pitch, negative = nose down. */
    var pitch = 0f
    /** Positive = banked right. */
    var roll = 0f
    var yawRate = 0f; var pitchRate = 0f; var rollRate = 0f
    var throttle = 0.3f
        private set
    var jitterYaw = 0f; var jitterPitch = 0f; var jitterRoll = 0f
    /** 0..1 vibration level, drives rolling-shutter jello. */
    var vibration = 0f
        private set

    private var windX = 0f; private var windY = 0f; private var windZ = 0f
    private var buffetP = 0f; private var buffetR = 0f
    private val rnd = java.util.Random(seed)

    val speed: Float get() = hypot(vx, vz)

    fun reset(px: Float, py: Float, pz: Float, forwardSpeed: Float) {
        x = px; y = py; z = pz
        yaw = HALF_PI; yawTarget = HALF_PI; pitch = -atan(DRAG * forwardSpeed * forwardSpeed / G); roll = 0f
        vx = 0f; vz = forwardSpeed; vy = 0f
        yawRate = 0f; pitchRate = 0f; rollRate = 0f
    }

    /**
     * [targetSpeed] m/s forward demand, [strafe] -1..1 (right positive),
     * [targetAlt] altitude hold, [shock] 0..1 external blast buffet.
     */
    fun step(dt: Float, targetSpeed: Float, strafe: Float, targetAlt: Float, shock: Float = 0f) {
        var left = dt.coerceIn(0f, 0.1f)
        while (left > 1e-6f) {
            val h = min(left, 1f / 120f)
            sub(h, targetSpeed, strafe, targetAlt, shock)
            left -= h
        }
        val motor = 0.35f + throttle * 0.65f
        vibration = (motor * 0.55f + abs(buffetP + buffetR) * 2.5f + shock).coerceIn(0f, 1f)
        val a = 0.0011f * motor + 0.012f * shock
        jitterYaw = (rnd.nextFloat() - 0.5f) * a
        jitterPitch = (rnd.nextFloat() - 0.5f) * a * 1.6f
        jitterRoll = (rnd.nextFloat() - 0.5f) * a * 2.2f
    }

    private fun ou(v: Float, h: Float, tau: Float, sigma: Float): Float =
        v - v * h / tau + sigma * sqrt(2f * h / tau) * rnd.nextGaussian().toFloat()

    private fun sub(h: Float, targetSpeed: Float, strafe: Float, targetAlt: Float, shock: Float) {
        windX = ou(windX, h, 1.4f, 1.1f); windY = ou(windY, h, 0.9f, 0.55f); windZ = ou(windZ, h, 1.8f, 0.8f)
        buffetP = ou(buffetP, h, 0.12f, 0.010f + 0.05f * shock)
        buffetR = ou(buffetR, h, 0.10f, 0.014f + 0.07f * shock)

        val fwx = cos(yaw); val fwz = sin(yaw)
        val rx = -fwz; val rz = fwx
        val vf = vx * fwx + vz * fwz
        val vr = vx * rx + vz * rz

        // attitude demand: tilt = acceleration wanted + drag to overcome
        val wantF = ((targetSpeed - vf) * 1.3f).coerceIn(-9f, 9f) + DRAG * vf * abs(vf)
        val pitchCmd = (-atan(wantF / G)).coerceIn(-0.85f, 0.6f) + buffetP
        val bankTurn = atan(vf * yawRate / G) * 0.6f
        val rollCmd = (strafe * 0.5f + bankTurn).coerceIn(-0.75f, 0.75f) + buffetR

        pitchRate += (W_TILT * W_TILT * (pitchCmd - pitch) - 2f * Z_TILT * W_TILT * pitchRate) * h
        pitch += pitchRate * h
        rollRate += (W_TILT * W_TILT * (rollCmd - roll) - 2f * Z_TILT * W_TILT * rollRate) * h
        roll += rollRate * h
        yawRate += (W_YAW * W_YAW * (yawTarget - yaw) - 2f * Z_YAW * W_YAW * yawRate) * h
        yaw += yawRate * h

        val aF = G * tan(-pitch.coerceIn(-1f, 1f)) - DRAG * vf * abs(vf)
        val aR = G * tan((roll - bankTurn).coerceIn(-1f, 1f)) - 1.1f * vr
        vx += (fwx * aF + rx * aR + windX) * h
        vz += (fwz * aF + rz * aR + windZ) * h
        vy += ((targetAlt - y) * 3.0f - vy * 2.6f + windY - pitchRate * 1.5f) * h
        x += vx * h; y += vy * h; z += vz * h
        if (y < 1.2f) { y = 1.2f; vy = max(vy, 0f) }

        val demand = 0.28f + abs(aF + DRAG * vf * abs(vf)) / 22f + speed / 90f + max(0f, vy) / 12f
        throttle += (demand.coerceIn(0.15f, 1f) - throttle) * min(1f, h * 8f)
    }

    companion object {
        const val G = 9.81f
        /** Quadratic drag: 32 m/s needs about 45 degrees of tilt. */
        const val DRAG = 0.0096f
        private const val W_TILT = 7.5f
        private const val Z_TILT = 0.68f
        private const val W_YAW = 9f
        private const val Z_YAW = 0.8f
        val HALF_PI = (PI / 2).toFloat()
    }
}
