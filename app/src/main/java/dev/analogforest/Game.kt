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
    private val rnd = java.util.Random(9)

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
        eyeSmooth = world.groundAt(px, pz) + 1.65f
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
        shakeAmount += ((dy / dt.coerceAtLeast(0.001f)) * 0.02f - shakeAmount) * min(1f, dt * 8f)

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
        val moveAmt = (speed / 2.1f).coerceIn(0f, 1f)

        // camera feel
        val ground = world.groundAt(px, pz) + 1.65f
        eyeSmooth += (ground - eyeSmooth) * min(1f, dt * 10f)
        val breathFreq = 1.3f + moveAmt * 0.9f
        val breath = sin(time * breathFreq) * (0.004f + 0.003f * moveAmt)
        val bob = cos(stepPhase * 6.2832f) * 0.035f * moveAmt
        val sway = sin(stepPhase * 3.1416f) * 0.02f * moveAmt
        val shy = (Noise.value(time * 1.7f, 0f) - 0.5f) * 0.006f + (Noise.value(time * 9f, 5f) - 0.5f) * 0.0016f
        val shp = (Noise.value(time * 1.5f, 3f) - 0.5f) * 0.006f + (Noise.value(time * 8f, 9f) - 0.5f) * 0.0016f + breath * 0.5f
        val yy = yaw + shy + sway * 0.03f
        val pp = pitch + shp + bob * 0.04f
        fx = cos(pp) * cos(yy)
        fy = sin(pp)
        fz = cos(pp) * sin(yy)
        val rx = -sin(yy)
        val rz = cos(yy)
        ex = px + rx * sway
        ey = eyeSmooth + bob + breath
        ez = pz + rz * sway
        roll = sway * 0.3f + (Noise.value(time * 1.1f, 7f) - 0.5f) * 0.004f - (shakeAmount * 0.5f).coerceIn(-0.04f, 0.04f)   // lean into a turn

        updateGlitch(dt)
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
