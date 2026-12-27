package dev.analogforest

import kotlin.math.*

/**
 * FPV drone simulator v1 (branch fpv-drone). Replaces the bodycam walk:
 * the camera is a drone flying the dirt road (+Z, 0..500 m, map.glb),
 * vehicles are targets along it. Runs on the GL thread.
 *
 * Controls (existing touch layout, adapted):
 *  - left stick: moveY = throttle (forward speed), moveX = strafe/roll
 *  - right drag: yaw/pitch look; first drag or stick input takes manual
 *    control from the autopilot
 *  - quick tap on the right side: trigger explosion on the nearest
 *    vehicle ahead (see [triggerRequested], consumed by the renderer)
 * Autopilot (default at start and after each loop reset) flies the road
 * centre at ~14 m and auto-triggers the T-72 test explosion once, 50 m
 * before it, so the Cosmo test (FUEL_THEN_AMMO at 1.64/120) is visible
 * without input.
 */
class Game {
    val audio = AudioEngine()

    // --- input (written by UI thread) ---
    @Volatile var moveX = 0f
    @Volatile var moveY = 0f
    @Volatile var triggerRequested = false
    private val lookLock = Any()
    private var accYaw = 0f
    private var accPitch = 0f

    fun addLook(dYaw: Float, dPitch: Float) = synchronized(lookLock) { accYaw += dYaw; accPitch += dPitch }
    fun requestTrigger() { triggerRequested = true }

    // --- drone state ---
    var time = 0f
    val flight = DroneFlight()
    val link = AnalogLink()
    val px: Float get() = flight.x
    val py: Float get() = flight.y
    val pz: Float get() = flight.z
    val speed: Float get() = flight.speed
    /** Pilot's aim offset on top of the body attitude (right-side drag). */
    private var aim = AUTO_AIM
    var autopilot = true
    private var autoTriggered = false
    var battery = 100f

    // camera output (same fields the renderer/explosion code already use)
    var ex = 0f; var ey = 0f; var ez = 0f
    var fx = 0f; var fy = 0f; var fz = 1f
    var roll = 0f
    var shakeAmount = 0f
    var fogK = 1f
    /** Analog video interference 0..1 (snow level + sync bursts). */
    var glitch = 0f
    var glitchSeed = 0f
    /** Camera angular velocity rad/s, for motion blur. */
    var camYawRate = 0f
    var camPitchRate = 0f
    /** Set by the renderer before [update]: sun glare 0..1 and blast shake 0..1. */
    var glare = 0f
    var blast = 0f

    fun clockSeconds(): Int = floor(time).toInt()
    fun blink(): Float = if ((time % 1f) < 0.6f) 1f else 0.1f
    fun timecode(): String {
        val s = clockSeconds()
        return String.format("%02d:%02d", s / 60, s % 60)
    }
    fun speedKmh(): Float = speed * 3.6f
    /** Motor load 0..1 for prop blur / current draw. */
    fun throttle(): Float = flight.throttle
    /** 4S pack voltage sagging with charge and load (Betaflight OSD). */
    fun voltage(): Float = 13.2f + battery / 100f * 3.6f - throttle() * 0.7f
    fun currentA(): Float = 4f + throttle() * throttle() * 38f
    fun mahUsed(): Int = ((100f - battery) * 14f).toInt()
    /** Compass heading degrees, 0=N(-Z) 90=E(+X); road run +Z reads 180. */
    fun headingDeg(): Int = ((Math.toDegrees(atan2(cos(flight.yaw).toDouble(), -sin(flight.yaw).toDouble())) + 360) % 360).toInt()
    fun altitudeM(): Float = py
    /** Distance from the pilot (stands at the road start). */
    fun rangeM(): Float = hypot(px, pz - START_Z)
    fun signal(): Int = link.rssi(rangeM())

    private fun roadCenterX(z: Float): Float = 2f * sin(0.008f * z)

    fun update(dt: Float) {
        time += dt
        battery = max(0f, battery - dt * 0.55f)
        val (dy, dp) = synchronized(lookLock) {
            val a = accYaw; val b = accPitch; accYaw = 0f; accPitch = 0f; Pair(a, b)
        }
        val manual = abs(moveX) > 0.05f || abs(moveY) > 0.05f || abs(dy) > 0.0001f || abs(dp) > 0.0001f
        if (manual) autopilot = false

        if (autopilot) {
            // steer towards the road centre; the airframe banks into it by itself
            val err = roadCenterX(pz + 25f) - px
            flight.yawTarget = DroneFlight.HALF_PI - (err * 0.02f).coerceIn(-0.2f, 0.2f)
            aim += (AUTO_AIM - aim) * min(1f, dt * 1.5f)
            flight.step(dt, 18f, 0f, 14f, blast)
            if (!autoTriggered && pz > 70f) {
                autoTriggered = true
                triggerRequested = true // renderer picks T-72 (nearest ahead)
            }
            if (pz > 475f) resetRun()
        } else {
            flight.yawTarget += dy
            aim = (aim + dp).coerceIn(-1.0f, 0.8f)
            val target = (14f + moveY * 16f).coerceIn(0f, 30f)
            flight.step(dt, target, moveX, 14f, blast)
            flight.x = flight.x.coerceIn(-110f, 110f)
            flight.z = flight.z.coerceIn(-60f, 520f)
        }

        ex = px; ey = py; ez = pz
        val camYaw = flight.yaw + flight.jitterYaw
        val camPitch = (flight.pitch + UPTILT + aim + flight.jitterPitch).coerceIn(-1.3f, 1.2f)
        val cp = cos(camPitch)
        fx = cp * cos(camYaw); fy = sin(camPitch); fz = cp * sin(camYaw)
        roll = flight.roll + flight.jitterRoll
        camYawRate = flight.yawRate
        camPitchRate = flight.pitchRate
        shakeAmount = flight.vibration

        link.update(dt, rangeM(), glare)
        glitch = (link.noise * 0.5f + link.sync).coerceIn(0f, 1f)
        glitchSeed = link.seed01
    }

    private fun resetRun() {
        flight.reset(roadCenterX(START_Z), 14f, START_Z, 8f)
        aim = AUTO_AIM
        battery = 100f; autoTriggered = false; autopilot = true
    }

    companion object {
        const val START_Z = -30f
        /** FPV camera uptilt on the frame, rad. */
        const val UPTILT = 0.10f
        private const val AUTO_AIM = -0.04f
    }
}
