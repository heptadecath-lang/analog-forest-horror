package dev.analogforest

import kotlin.math.*

/**
 * First-person pistol placement (Glock от первого лица, step 2). Pure math, no Android.
 *
 * The GLB is turned once, at load, into camera space: x right, y up, -z forward.
 * Every frame the camera basis moves that space into the world ([frame]). The scene
 * shader reads world-space vertices, so the gun pass gets its own matrices: the gun's
 * uVP and uLightVP are the scene ones multiplied by the frame, uCam is the eye at the
 * origin of camera space and the sun is rotated into camera space. The frame is rigid,
 * so distances, fog and lighting stay correct.
 *
 * Orientation: GLB +z is the barrel, GLB +y is up (checked on the baked vertices, see placement).
 */
object ViewModel {
    /** Gun length along the barrel, metres (9 mm pistol, about 0.20 m). */
    const val LENGTH_M = 0.20f
    /** Grip centre in camera space, metres: right, up, forward. Right hand side, low. */
    const val HOLD_X = 0.22f
    const val HOLD_Y = -0.22f
    const val HOLD_Z = -0.42f

    // Checked on the baked vertices of glock17.glb: barrel = GLB +z (muzzle at high +z), top = GLB +y, width = GLB +x.
    // An earlier guess (barrel +y, top +z) was wrong.
    /**
     * Column-major placement, model space -> camera space. Scales the model so its length along
     * GLB +z is [LENGTH_M], maps GLB +z to camera -z (muzzle forward), GLB +y to camera +y (up)
     * and GLB +x to camera -x, and puts the bounding-box centre at the hold point.
     * A proper rotation (determinant s^3 > 0) with uniform scale.
     */
    fun placement(model: GlbModel): FloatArray {
        val b = GlbConvert.bounds(model)
        val len = b[5] - b[2]          // barrel length along GLB +z
        require(len > 1e-6f) { "gun has no length" }
        val s = LENGTH_M / len
        val cx = (b[0] + b[3]) / 2f
        val cy = (b[1] + b[4]) / 2f
        val cz = (b[2] + b[5]) / 2f
        // M * centre = (-s*cx, s*cy, -s*cz)
        val tx = HOLD_X + s * cx
        val ty = HOLD_Y - s * cy
        val tz = HOLD_Z + s * cz
        // columns: M e_x = (-s,0,0), M e_y = (0,s,0), M e_z = (0,0,-s)
        return floatArrayOf(-s, 0f, 0f, 0f, 0f, s, 0f, 0f, 0f, 0f, -s, 0f, tx, ty, tz, 1f)
    }

    /**
     * Camera space -> world, column-major: right, up, back (= -forward) and eye position.
     * [bs] is the output of [CameraMath.basis]: right in 0..2, up in 3..5.
     */
    fun frame(out: FloatArray, bs: FloatArray, fx: Float, fy: Float, fz: Float, ex: Float, ey: Float, ez: Float) {
        out[0] = bs[0]; out[1] = bs[1]; out[2] = bs[2]; out[3] = 0f
        out[4] = bs[3]; out[5] = bs[4]; out[6] = bs[5]; out[7] = 0f
        out[8] = -fx; out[9] = -fy; out[10] = -fz; out[11] = 0f
        out[12] = ex; out[13] = ey; out[14] = ez; out[15] = 1f
    }

    /**
     * Simple arms in camera space (built once; they follow the camera through the same frame as the gun):
     * sleeves from the shoulders through the elbows to the wrists, and two hand stubs, the right on the
     * grip and the left under it. Returns (sleeves, hands). Shoulder and hand points are estimates and
     * need tuning on a phone.
     */
    fun arms(): Pair<MeshData, MeshData> {
        val sleeves = MeshData()
        // right arm: bent, elbow low, forearm up to the grip
        sleeves.tube(
            listOf(V3(0.16f, -0.22f, -0.04f), V3(0.26f, -0.52f, -0.16f), V3(0.22f, -0.25f, -0.34f)),
            floatArrayOf(0.05f, 0.04f, 0.03f), 10, 1f, 1f
        )
        // left arm: elbow low on the left, forearm reaching across under the grip
        sleeves.tube(
            listOf(V3(-0.16f, -0.22f, -0.04f), V3(-0.02f, -0.56f, -0.20f), V3(0.12f, -0.27f, -0.40f)),
            floatArrayOf(0.05f, 0.04f, 0.03f), 10, 1f, 1f
        )
        val hands = MeshData()
        // right hand wraps the grip (grip centre = HOLD_X/Y/Z)
        hands.tube(listOf(V3(HOLD_X, HOLD_Y + 0.02f, HOLD_Z + 0.02f), V3(HOLD_X, HOLD_Y - 0.02f, HOLD_Z - 0.02f)),
            floatArrayOf(0.04f, 0.04f), 8, 1f, 1f)
        // left hand supports from below and in front of the right
        hands.tube(listOf(V3(0.10f, -0.25f, -0.43f), V3(0.18f, -0.25f, -0.46f)),
            floatArrayOf(0.035f, 0.035f), 8, 1f, 1f)
        return Pair(sleeves, hands)
    }

    /**
     * Column-major 4x4 for the gun's sway: rotation R = Rx * Ry about the hold point, then the offset.
     * Rotation about the hold keeps the grip in place while the muzzle moves.
     */
    fun swayMatrix(out: FloatArray, rotX: Float, rotY: Float, offX: Float, offY: Float, offZ: Float) {
        val cx = cos(rotX); val sx = sin(rotX); val cy = cos(rotY); val sy = sin(rotY)
        val r00 = cy;  val r01 = 0f;  val r02 = sy
        val r10 = sx * sy; val r11 = cx; val r12 = -sx * cy
        val r20 = -cx * sy; val r21 = sx; val r22 = cx * cy
        val tx = HOLD_X + offX - (r00 * HOLD_X + r01 * HOLD_Y + r02 * HOLD_Z)
        val ty = HOLD_Y + offY - (r10 * HOLD_X + r11 * HOLD_Y + r12 * HOLD_Z)
        val tz = HOLD_Z + offZ - (r20 * HOLD_X + r21 * HOLD_Y + r22 * HOLD_Z)
        out[0] = r00; out[1] = r10; out[2] = r20; out[3] = 0f
        out[4] = r01; out[5] = r11; out[6] = r21; out[7] = 0f
        out[8] = r02; out[9] = r12; out[10] = r22; out[11] = 0f
        out[12] = tx; out[13] = ty; out[14] = tz; out[15] = 1f
    }

    /**
     * The sun direction (unit, towards the sun, world space) written in camera space,
     * so the gun is lit by the same light as the world.
     */
    fun sunInCamera(out: FloatArray, bs: FloatArray, fx: Float, fy: Float, fz: Float, sx: Float, sy: Float, sz: Float) {
        out[0] = bs[0] * sx + bs[1] * sy + bs[2] * sz
        out[1] = bs[3] * sx + bs[4] * sy + bs[5] * sz
        out[2] = -(fx * sx + fy * sy + fz * sz)
    }
}

/**
 * Weight of the pistol (step 3) and the run and cover poses (steps 4-5). Every part is a spring:
 * the gun trails a turn of the head, dips on each footfall and comes back, breathes at rest and
 * droops slightly when still; at a run it drops and swings out to the right; near a wall it is
 * pulled in and down. Each output is smoothed by its spring, so nothing jumps.
 */
class WeaponSway {
    private val yawS = Spring(5.5f, 0.75f)     // heavy gun lags the head
    private val pitchS = Spring(5.5f, 0.75f)
    private val sagS = Spring(6f, 0.45f)       // footfall dip, springs back
    private val runS = Spring(2.6f, 1f)        // run blend, slow return when the run stops
    private val coverS = Spring(6f, 0.9f)      // pulled in at walls

    private var prevYaw = 0f
    private var prevPitch = 0f
    private var inited = false

    /** Gun rotation about the hold point, radians, and offset in metres, camera space. */
    var rotX = 0f; private set
    var rotY = 0f; private set
    var offX = 0f; private set
    var offY = 0f; private set

    /**
     * @param yaw, pitch the look angles (rad), @param speed walking speed, @param maxSpeed for normalising,
     * @param phase footstep phase, @param time seconds, @param cover 0 in the open, 1 pressed to a wall.
     */
    fun update(dt: Float, yaw: Float, pitch: Float, speed: Float, maxSpeed: Float, phase: Float, time: Float, cover: Float) {
        if (dt <= 0f) return
        if (!inited) { prevYaw = yaw; prevPitch = pitch; inited = true }
        val yawRate = ((yaw - prevYaw) / dt).coerceIn(-8f, 8f)
        val pitchRate = ((pitch - prevPitch) / dt).coerceIn(-8f, 8f)
        prevYaw = yaw; prevPitch = pitch

        val move = (speed / maxSpeed).coerceIn(0f, 1f)
        val run = runS.step(((move - 0.7f) / 0.3f).coerceIn(0f, 1f), dt)
        val boost = 1f + run                    // the weight shows more at a run

        // lag behind the look: trails the turn, settles with a small overshoot
        val lagY = yawS.step((-yawRate * 0.03f).coerceIn(-0.12f, 0.12f) * boost, dt)
        val lagP = pitchS.step((-pitchRate * 0.03f).coerceIn(-0.10f, 0.10f) * boost, dt)
        // footfall: each strike dips the gun, the spring brings it back
        val s = sin(PI.toFloat() * phase)
        val impact = (1f - abs(s)).pow(6)
        val sag = sagS.step(-impact * 0.015f * move * boost, dt)
        // breathing at rest, a slow droop when still
        val rest = 1f - move
        val breath = sin(time * 1.6f)
        // cover: pulled in (left, towards the body) and down
        val c = coverS.step(cover, dt)

        rotY = lagY - 0.25f * run + 0.10f * c
        rotX = lagP - 0.55f * run - 0.20f * c
        offX = s * 0.012f * move * boost + 0.03f * run - 0.06f * c
        offY = sag - 0.02f * run - 0.05f * c - 0.008f * rest + breath * 0.003f * (0.4f + 0.6f * rest)
    }
}
