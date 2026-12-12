package dev.analogforest

import java.util.Calendar
import kotlin.math.*

/** All simulation state: player and camera feel, glitch scheduler. Runs on the GL thread.
 *  Snowy taiga: overcast daylight, a trench and a bunker ahead on the trail. */
class Game {
    val world = World()
    val audio = AudioEngine()

    // --- input (written by UI thread) ---
    @Volatile var moveX = 0f
    @Volatile var moveY = 0f
    private val lookLock = Any()
    private var accYaw = 0f
    private var accPitch = 0f

    fun addLook(dYaw: Float, dPitch: Float) = synchronized(lookLock) { accYaw += dYaw; accPitch += dPitch }

    // --- state ---
    var time = 0f
    // trail start, facing along the trail (+X)
    var px = -92f
    var pz = World.pathZ(-92f)
    var yaw = 0f
    var pitch = 0f
    private var speed = 0f
    private var stepPhase = 0f
    private var eyeSmooth = 0f
    /** Walking speed (m/s) and footstep phase, read by the first-person pistol. */
    val moveSpeed: Float get() = speed
    val movePhase: Float get() = stepPhase
    private val rnd = java.util.Random(9)
    private val rig = BodycamRig()
    /** Public so the renderer can draw the arms and the pistol from the same pose. */
    val soldier = SoldierRig()

    // camera output
    var ex = 0f; var ey = 0f; var ez = 0f
    var fx = 1f; var fy = 0f; var fz = 0f
    var roll = 0f
    var shakeAmount = 0f
    /** Fog thickness multiplier. */
    var fogK = 1f

    // glitch
    var glitch = 0f
    var glitchSeed = 0f
    private var nextGlitch = 14f
    private var glitchLeft = 0f
    private var glitchStrength = 0f
    private var nextTiny = 6f

    private val startSeconds = 2 * 3600 + 47 * 60 + 12
    private val cal = Calendar.getInstance()

    init {
        eyeSmooth = world.groundAt(px, pz) + EYE
        rig.reset(yaw, pitch)
        // low-ready with the pistol: right hand on the grip, left hand under it, elbows in
        soldier.aiming = true
    }

    fun clockSeconds(): Int = floor(time).toInt()
    fun blink(): Float = if ((time % 1f) < 0.6f) 1f else 0.1f

    fun timecode(): String {
        val s = 862 + clockSeconds()
        return String.format("%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
    }

    fun dateTime(): String {
        val s = startSeconds + clockSeconds()
        return String.format(
            "%04d/%02d/%02d  %02d:%02d:%02d",
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
            (s / 3600) % 24, (s / 60) % 60, s % 60
        )
    }

    fun update(dt: Float) {
        time += dt

        // look
        val (dy, dp) = synchronized(lookLock) {
            val a = accYaw
            val b = accPitch
            accYaw = 0f
            accPitch = 0f
            Pair(a, b)
        }
        yaw += dy
        pitch = (pitch + dp).coerceIn(-1.2f, 1.2f)

        // move
        val mx = moveX
        val my = moveY
        val mag = min(1f, hypot(mx, my))
        val target = mag * 2.1f
        speed += (target - speed) * min(1f, dt * 6f)
        if (mag > 0.02f && speed > 0.01f) {
            val fwx = cos(yaw)
            val fwz = sin(yaw)
            val rx = -sin(yaw)
            val rz = cos(yaw)
            var vx = fwx * my + rx * mx
            var vz = fwz * my + rz * mx
            val l = hypot(vx, vz).coerceAtLeast(1e-4f)
            vx /= l; vz /= l
            px += vx * speed * dt
            pz += vz * speed * dt
            px = px.coerceIn(-97f, 97f)
            pz = pz.coerceIn(-97f, 97f)
            collide()
            val prev = floor(stepPhase).toInt()
            stepPhase += speed * dt / 0.72f
            if (floor(stepPhase).toInt() != prev) audio.step(speed / 2.1f)
        }

        // camera feel: head-mounted camera, GoPro style (issue #14)
        val ground = world.groundAt(px, pz) + EYE
        eyeSmooth += (ground - eyeSmooth) * min(1f, dt * 10f)
        // skeleton first: the head is the camera base (the head yaw and pitch follow the neck)
        soldier.update(dt, time, yaw, pitch, speed, 2.1f, stepPhase)
        rig.update(dt, time, soldier.bodyYaw, soldier.bodyPitch, soldier.speed, 2.1f, soldier.phase)
        val yy = rig.outYaw
        val pp = rig.camPitch
        fx = cos(pp) * cos(yy)
        fy = sin(pp)
        fz = cos(pp) * sin(yy)
        val rx = -sin(yy)
        val rz = cos(yy)
        val hx = cos(yy); val hz = sin(yy)
        // eye joint in world space: skeleton local (forward X, right Z) rotated by body yaw
        val bx = cos(yaw); val bz = sin(yaw)
        val eyeLx = soldier.pointX(SoldierRig.P_EYE)
        val eyeLz = soldier.pointZ(SoldierRig.P_EYE)
        val headWx = px + bx * eyeLx - bz * eyeLz
        val headWz = pz + bz * eyeLx + bx * eyeLz
        ex = headWx + rx * rig.offRight + hx * rig.offFwd
        ey = eyeSmooth + rig.offUp
        ez = headWz + rz * rig.offRight + hz * rig.offFwd
        roll = rig.roll
        shakeAmount += (rig.yawRate * 0.02f - shakeAmount) * min(1f, dt * 8f)

        updateGlitch(dt)
    }

    companion object {
        /** Old bodycam height on the chest, kept for reference. */
        const val CHEST = 1.42f
        /** Camera height above the ground: the head-mounted camera sits at eye level. */
        const val EYE = 1.66f
    }

    private fun collide() {
        val cx = world.cellOf(px)
        val cz = world.cellOf(pz)
        for (a in -1..1) for (b in -1..1) {
            val ax = cx + a
            val bz = cz + b
            if (ax < 0 || bz < 0 || ax >= World.GC || bz >= World.GC) continue
            for (i in world.treeCells[bz * World.GC + ax]) {
                val t = world.trees[i]
                val dx = px - t.x
                val dz = pz - t.z
                val rr = 0.3f * t.scale + 0.35f
                val d2 = dx * dx + dz * dz
                if (d2 < rr * rr) {
                    val d = sqrt(d2).coerceAtLeast(1e-3f)
                    px = t.x + dx / d * rr
                    pz = t.z + dz / d * rr
                }
            }
        }
        val (bx, bz) = world.trench.collide(px, pz, 0.3f)
        px = bx; pz = bz
        val (fx, fz) = world.collideFallen(px, pz, 0.3f)
        px = fx; pz = fz
    }

    private fun updateGlitch(dt: Float) {
        nextGlitch -= dt
        nextTiny -= dt
        if (glitchLeft > 0f) {
            glitchLeft -= dt
        } else if (nextGlitch <= 0f) {
            glitchLeft = 0.08f + rnd.nextFloat() * 0.22f
            glitchStrength = 0.5f + rnd.nextFloat() * 0.5f
            nextGlitch = 25f + rnd.nextFloat() * 50f
            glitchSeed = rnd.nextFloat()
        } else if (nextTiny <= 0f) {
            glitchLeft = 0.05f
            glitchStrength = 0.15f
            nextTiny = 7f + rnd.nextFloat() * 9f
            glitchSeed = rnd.nextFloat()
        }
        glitch = if (glitchLeft > 0f) glitchStrength * (0.6f + 0.4f * rnd.nextFloat()) else 0f
    }
}
