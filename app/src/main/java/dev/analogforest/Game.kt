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
    var px = 0f
    var py = 14f
    var pz = -30f
    /** Heading: forward = (cos yaw, 0, sin yaw); PI/2 = +Z along the road. */
    var yaw = PI.toFloat() / 2f
    var pitch = -0.28f
    var speed = 0f
    var autopilot = true
    private var autoTriggered = false
    var battery = 100f

    // camera output (same fields the renderer/explosion code already use)
    var ex = 0f; var ey = 0f; var ez = 0f
    var fx = 0f; var fy = 0f; var fz = 1f
    var roll = 0f
    var shakeAmount = 0f
    var fogK = 1f
    /** Analog video interference 0..1, grows with distance from start. */
    var glitch = 0f
    var glitchSeed = 0f
    private val rnd = java.util.Random(9)

    fun clockSeconds(): Int = floor(time).toInt()
    fun blink(): Float = if ((time % 1f) < 0.6f) 1f else 0.1f
    fun timecode(): String {
        val s = clockSeconds()
        return String.format("%02d:%02d", s / 60, s % 60)
    }
    fun speedKmh(): Float = speed * 3.6f
    /** Throttle 0..1 for prop blur / current draw, from airspeed demand. */
    fun throttle(): Float = (0.25f + speed / 32f * 0.75f).coerceIn(0f, 1f)
    /** 4S pack voltage sagging with charge and load (Betaflight OSD). */
    fun voltage(): Float = 13.2f + battery / 100f * 3.6f - throttle() * 0.7f
    fun currentA(): Float = 4f + throttle() * throttle() * 38f
    fun mahUsed(): Int = ((100f - battery) * 14f).toInt()
    /** Compass heading degrees, 0=N(-Z) 90=E(+X); road run +Z reads 180. */
    fun headingDeg(): Int = ((Math.toDegrees(atan2(cos(yaw).toDouble(), -sin(yaw).toDouble())) + 360) % 360).toInt()
    fun altitudeM(): Float = py
    /** RSSI-like signal 0..100, fades with range down the road. */
    fun signal(): Int = (100f - max(0f, pz) * 0.11f).toInt().coerceIn(18, 100)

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
            val targetSpeed = 18f
            speed += (targetSpeed - speed) * min(1f, dt * 0.8f)
            pz += speed * dt
            val cx = roadCenterX(pz + 25f)
            px += (cx - px) * min(1f, dt * 0.7f)
            py += (14f - py) * min(1f, dt * 0.7f)
            yaw = PI.toFloat() / 2f + (cx - px) * 0.01f
            pitch = -0.28f
            roll = ((roadCenterX(pz + 25f) - px) * -0.02f).coerceIn(-0.12f, 0.12f)
            if (!autoTriggered && pz > 70f) {
                autoTriggered = true
                triggerRequested = true // renderer picks T-72 (nearest ahead)
            }
            if (pz > 475f) resetRun()
        } else {
            yaw += dy
            pitch = (pitch + dp).coerceIn(-1.1f, 0.9f)
            val target = (14f + moveY * 16f).coerceIn(0f, 32f)
            speed += (target - speed) * min(1f, dt * 1.6f)
            val fwx = cos(yaw); val fwz = sin(yaw)
            val rx = -sin(yaw); val rz = cos(yaw)
            px += (fwx * speed + rx * moveX * 8f) * dt
            pz += (fwz * speed + rz * moveX * 8f) * dt
            py = (py - moveY * 0f * dt).coerceIn(1.2f, 60f) // altitude holds in v1
            roll += ((-moveX * 0.45f) - roll) * min(1f, dt * 5f)
            px = px.coerceIn(-110f, 110f)
            pz = pz.coerceIn(-60f, 520f)
        }

        // FPV camera: fixed to the airframe, motor vibration, no stabilisation
        val vib = 0.012f + speed * 0.0006f
        ex = px + sin(time * 47f) * vib * 0.15f
        ey = py + sin(time * 53f + 1.3f) * vib * 0.15f
        ez = pz
        val cp = cos(pitch)
        fx = cp * cos(yaw); fy = sin(pitch); fz = cp * sin(yaw)
        shakeAmount = vib

        // analog link: light noise always, worse with range, occasional tear
        val rangeK = (max(0f, pz) / 500f).coerceIn(0f, 1f)
        glitch = 0.05f + rangeK * 0.16f +
            if (rnd.nextFloat() < dt * (0.25f + rangeK)) 0.35f else 0f
        if (glitch > 0.3f) glitchSeed = rnd.nextFloat()
    }

    private fun resetRun() {
        pz = -30f; px = roadCenterX(pz); py = 14f
        yaw = PI.toFloat() / 2f; pitch = -0.28f; speed = 8f
        battery = 100f; autoTriggered = false; autopilot = true
    }
}
