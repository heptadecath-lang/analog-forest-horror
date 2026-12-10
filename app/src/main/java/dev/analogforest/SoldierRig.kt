package dev.analogforest

import kotlin.math.*

/**
 * Special-forces soldier skeleton, 1.80 m.
 * Frame: origin on the floor between the feet, Y up, forward = local +X, right = local +Z.
 * Units: metres and radians. All buffers are preallocated; update() does not allocate.
 *
 * Joint sign convention (matches the spec): a limb angle is negative when it swings forward
 * (flexion) and positive when it swings back (extension). The limb direction is (-sin a, -cos a).
 */
class SoldierRig {

    companion object {
        // rest heights, metres (spec)
        const val Y_ANKLE = 0.12f
        const val Y_KNEE = 0.50f
        const val Y_PELVIS = 0.95f
        const val Y_CHEST = 1.42f
        const val Y_SHOULDER = 1.48f
        const val Y_NECK = 1.52f
        const val Y_CROWN = 1.78f
        const val Y_EYE = 1.68f

        // bone lengths, metres (spec)
        const val L_THIGH = 0.45f
        const val L_SHIN = 0.43f
        const val L_FOOT = 0.27f
        const val L_UPPER_ARM = 0.30f
        const val L_FOREARM = 0.28f
        const val L_HAND = 0.18f
        const val L_TORSO = 0.47f          // pelvis -> chest
        const val SHOULDER_WIDTH = 0.44f
        const val PELVIS_WIDTH = 0.36f

        /**
         * Forward offset of the shoulder joints from the chest bone (clavicle).
         * Not in the spec. Needed so the left hand on the foregrip (0.55 m ahead) is inside
         * the arm's reach of 0.58 m. Without it that target is unreachable.
         */
        const val SHOULDER_FWD = 0.12f

        /**
         * Weapon grip and foregrip targets, relative to the chest bone (forward metres, absolute height).
         * Raised to shoulder height for the aiming pose, as in the Unrecord references: the gun sits
         * in front of the face-level camera, not down at the belt.
         */
        const val GRIP_R_FWD = 0.34f
        const val GRIP_R_Y = 1.44f
        const val FOREGRIP_L_FWD = 0.55f
        const val FOREGRIP_L_Y = 1.42f

        /** Relaxed (default) pose: hands hang beside the hips, elbows slightly bent. */
        const val RELAXED_HAND_Y = 0.92f
        const val RELAXED_HAND_OUT = 0.04f

        const val STEP_LENGTH = 0.72f
        const val WEAPON_REF_LEN = 0.95f   // AK-12 reference

        private val PI_F = PI.toFloat()
        private fun radOf(deg: Float) = deg * PI_F / 180f

        /** Knee flex at rest: thigh vertical, shin tilted so the ankle sits at Y_ANKLE. */
        private val REST_KNEE = atan2(sqrt(L_SHIN * L_SHIN - (Y_KNEE - Y_ANKLE) * (Y_KNEE - Y_ANKLE)), Y_KNEE - Y_ANKLE)
        /** Foot pitch at rest: heel-to-toe line lies on the floor. */
        private val FOOT_REST = asin(Y_ANKLE / L_FOOT)
        private val REST_ANKLE_X = -L_SHIN * sin(REST_KNEE)
        private val REST_TOE_X = REST_ANKLE_X + L_FOOT * cos(FOOT_REST)
        /** Pelvis x that puts the midpoint of the two feet on the origin. */
        private val PELVIS_X = -(REST_ANKLE_X + REST_TOE_X) / 2f

        // ---- joint indices ----
        const val J_HIP_L = 0
        const val J_HIP_R = 1
        const val J_KNEE_L = 2
        const val J_KNEE_R = 3
        const val J_ANKLE_L = 4
        const val J_ANKLE_R = 5
        const val J_SPINE = 6            // twist
        const val J_NECK_YAW = 7
        const val J_NECK_PITCH = 8
        const val J_SHOULDER_L = 9
        const val J_SHOULDER_R = 10
        const val J_ELBOW_L = 11
        const val J_ELBOW_R = 12
        const val J_WRIST_L = 13         // flexion
        const val J_WRIST_R = 14
        const val J_WRIST_DEV_L = 15
        const val J_WRIST_DEV_R = 16
        const val J_COUNT = 17

        /** Joint limits in radians, index order as above. Clamped on every update. */
        internal val LO = floatArrayOf(
            radOf(-120f), radOf(-120f),   // hip
            radOf(0f), radOf(0f),         // knee
            radOf(-45f), radOf(-45f),     // ankle
            radOf(-35f),                  // spine twist
            radOf(-70f), radOf(-40f),     // neck yaw, pitch
            radOf(-170f), radOf(-170f),   // shoulder
            radOf(0f), radOf(0f),         // elbow
            radOf(-60f), radOf(-60f),     // wrist flexion
            radOf(-40f), radOf(-40f)      // wrist deviation
        )
        internal val HI = floatArrayOf(
            radOf(30f), radOf(30f),
            radOf(130f), radOf(130f),
            radOf(20f), radOf(20f),
            radOf(35f),
            radOf(70f), radOf(35f),
            radOf(60f), radOf(60f),
            radOf(145f), radOf(145f),
            radOf(60f), radOf(60f),
            radOf(40f), radOf(40f)
        )

        // ---- point indices (3 floats each) ----
        const val P_PELVIS = 0
        const val P_CHEST = 1
        const val P_NECK = 2
        const val P_CROWN = 3
        const val P_EYE = 4
        const val P_SHOULDER_L = 5
        const val P_SHOULDER_R = 6
        const val P_ELBOW_L = 7
        const val P_ELBOW_R = 8
        const val P_WRIST_L = 9
        const val P_WRIST_R = 10
        const val P_HIP_L = 11
        const val P_HIP_R = 12
        const val P_KNEE_L = 13
        const val P_KNEE_R = 14
        const val P_ANKLE_L = 15
        const val P_ANKLE_R = 16
        const val P_TOE_L = 17
        const val P_TOE_R = 18
        const val P_HAND_TIP_L = 19
        const val P_HAND_TIP_R = 20
        const val P_COUNT = 21
    }

    /** Joint angles, radians. Always inside [LO, HI]. */
    val angle = FloatArray(J_COUNT)
    private val pts = FloatArray(P_COUNT * 3)

    fun pointX(p: Int): Float = pts[p * 3]
    fun pointY(p: Int): Float = pts[p * 3 + 1]
    fun pointZ(p: Int): Float = pts[p * 3 + 2]

    /** Chest bone position, the camera base. */
    val chestX: Float get() = pointX(P_CHEST)
    val chestY: Float get() = pointY(P_CHEST)
    val chestZ: Float get() = pointZ(P_CHEST)

    // inertia (spec): torso omega 6 zeta 0.55 (as leanS), arms 9/0.8, head 12/0.9
    private val accS = Spring(14f, 1f)
    private val tiltS = Spring(6f, 0.55f)
    private val armS = Spring(9f, 0.8f)
    private val headYawS = Spring(12f, 0.9f)
    private val headPitchS = Spring(12f, 0.9f)
    private var started = false
    private var lastSpeed = 0f
    private var lastYaw = 0f
    /** Forward lean of the torso, radians. Positive is forward. */
    var torsoTilt = 0f; private set
    private var move = 0f
    private val armGaitS = Spring(9f, 0.8f)
    private val armInertiaS = Spring(9f, 0.8f)
    private var aimBlend = 0f
    private var armGait = 0f
    private var armInertia = 0f

    /** False: relaxed, arms hang. True: weapon-ready pose, blended in over ~0.3 s. */
    var aiming = false

    /** Weapon-ready blend, 0 relaxed .. 1 weapon. Read-only, for tests and debugging. */
    val aimAmount: Float get() = aimBlend
    private var breathPhase = 0f
    private var breathY = 0f
    /** Chest rise from breathing, metres. */
    val breathing: Float get() = breathY

    /** Lateral lag of the hands (metres): arms trail a turn. */
    var armLag = 0f; private set

    /** Column-major 4x4 weapon socket: origin at the right grip, +X along the barrel. */
    val socket = FloatArray(16)

    init {
        restPose()
        solve()
    }

    /** Standing rest pose: knees at their rest flex, everything else neutral. */
    fun restPose() {
        angle.fill(0f)
        angle[J_KNEE_L] = REST_KNEE
        angle[J_KNEE_R] = REST_KNEE
    }

    /** Body orientation and gait as seen by the skeleton; the bodycam takes these as its inputs. */
    var bodyYaw = 0f; private set
    var bodyPitch = 0f; private set
    var speed = 0f; private set
    var phase = 0f; private set

    /**
     * @param speed metres per second, @param maxSpeed used to normalise the gait amplitude,
     * @param stepPhase increases by 1 per footstep (Game.kt).
     */
    fun update(dt: Float, time: Float, bodyYaw: Float, bodyPitch: Float, speed: Float, maxSpeed: Float, stepPhase: Float) {
        if (dt <= 0f) return
        this.bodyYaw = bodyYaw
        this.bodyPitch = bodyPitch
        this.speed = speed
        this.phase = stepPhase
        if (!started) {
            started = true
            lastYaw = bodyYaw
            lastSpeed = speed
        }

        // weight: starting rocks the chest back, stopping pitches it forward (same link as the rig)
        val accRaw = ((speed - lastSpeed) / dt).coerceIn(-12f, 12f)
        lastSpeed = speed
        val acc = accS.step(accRaw, dt)
        torsoTilt = tiltS.step((-acc * 0.016f).coerceIn(-0.07f, 0.07f), dt)

        // turn: arms trail, head lags then comes back
        val yawRate = (bodyYaw - lastYaw) / dt
        lastYaw = bodyYaw
        armLag = armS.step((-yawRate * 0.03f).coerceIn(-0.06f, 0.06f), dt)
        angle[J_NECK_YAW] = headYawS.step((-yawRate * 0.06f).coerceIn(radOf(-70f), radOf(70f)), dt)
        angle[J_NECK_PITCH] = headPitchS.step(bodyPitch.coerceIn(radOf(-40f), radOf(35f)), dt)

        // gait: amplitude follows speed, phase follows footsteps (one step = 1.0 of stepPhase).
        // s is +1 while the left leg swings forward; the right leg is the opposite.
        move = (speed / maxSpeed).coerceIn(0f, 1f)
        val s = sin(PI_F * stepPhase)
        angle[J_HIP_L] = -radOf(28f) * s * move
        angle[J_HIP_R] = radOf(28f) * s * move
        angle[J_KNEE_L] = REST_KNEE + (radOf(55f) - REST_KNEE) * max(0f, s) * move
        angle[J_KNEE_R] = REST_KNEE + (radOf(55f) - REST_KNEE) * max(0f, -s) * move
        // arms counter-swing: right with the left leg, left with the right leg.
        // Walking swing is wide when relaxed, narrow when held on the weapon.
        aimBlend += ((if (aiming) 1f else 0f) - aimBlend) * min(1f, dt * 6f)
        val swingAmp = radOf(22f) + (radOf(8f) - radOf(22f)) * aimBlend
        // the arms follow through springs: when the legs stop they keep swinging, then settle
        armGait = armGaitS.step(swingAmp * s * move, dt)
        // torso inertia: starting throws the arms back, stopping throws them forward
        armInertia = armInertiaS.step((-acc * 0.012f).coerceIn(-0.15f, 0.15f), dt)

        // breathing: 1.5 Hz at rest, 2.6 Hz walking, as in the rig
        breathPhase = (breathPhase + 2f * PI_F * (1.5f + 1.1f * move) * dt) % (2f * PI_F)
        breathY = 0.004f * sin(breathPhase)

        solve()
    }

    private fun set(p: Int, x: Float, y: Float, z: Float) {
        pts[p * 3] = x; pts[p * 3 + 1] = y; pts[p * 3 + 2] = z
    }

    private fun solve() {
        for (i in 0 until J_COUNT) angle[i] = angle[i].coerceIn(LO[i], HI[i])

        set(P_PELVIS, PELVIS_X, Y_PELVIS, 0f)
        val tilt = torsoTilt
        val upX = sin(tilt)
        val upY = cos(tilt)
        set(P_CHEST, PELVIS_X + L_TORSO * upX, Y_PELVIS + L_TORSO * upY + breathY, 0f)
        val cx = pointX(P_CHEST)
        val cy = pointY(P_CHEST)
        set(P_NECK, cx + (Y_NECK - Y_CHEST) * upX, cy + (Y_NECK - Y_CHEST) * upY, 0f)
        set(P_CROWN, pointX(P_NECK) + (Y_CROWN - Y_NECK) * upX, pointY(P_NECK) + (Y_CROWN - Y_NECK) * upY, 0f)
        val headAng = tilt + angle[J_NECK_PITCH]
        val hu = sin(headAng)
        val hv = cos(headAng)
        val nx = pointX(P_NECK)
        val ny = pointY(P_NECK)
        set(P_EYE, nx + (Y_EYE - Y_NECK) * hu + 0.09f * hv, ny + (Y_EYE - Y_NECK) * hv - 0.09f * hu, 0f)

        solveLeg(-PELVIS_WIDTH / 2f, P_HIP_L, P_KNEE_L, P_ANKLE_L, P_TOE_L, J_HIP_L, J_KNEE_L, J_ANKLE_L)
        solveLeg(PELVIS_WIDTH / 2f, P_HIP_R, P_KNEE_R, P_ANKLE_R, P_TOE_R, J_HIP_R, J_KNEE_R, J_ANKLE_R)
        solveArms(armGait, armInertia)
        solveSocket()
    }

    private fun solveLeg(z: Float, pHip: Int, pKnee: Int, pAnkle: Int, pToe: Int, jHip: Int, jKnee: Int, jAnkle: Int) {
        val hx = PELVIS_X
        val hy = Y_PELVIS
        val at = angle[jHip]
        val kx = hx - L_THIGH * sin(at)
        val ky = hy - L_THIGH * cos(at)
        val asi = at + angle[jKnee]
        val ax = kx - L_SHIN * sin(asi)
        val ay = ky - L_SHIN * cos(asi)
        val af = FOOT_REST + angle[jAnkle]
        val tx = ax + L_FOOT * cos(af)
        val ty = ay - L_FOOT * sin(af)
        set(pHip, hx, hy, z)
        set(pKnee, kx, ky, z)
        set(pAnkle, ax, ay, z)
        set(pToe, tx, ty, z)
    }

    /** Weapon pose: both hands solved by two-bone IK. Elbows follow from the reach. */
    private fun solveArms(gait: Float, inertia: Float) {
        val cx = pointX(P_CHEST)
        val cy = pointY(P_CHEST)
        val cz = pointZ(P_CHEST)
        val b = aimBlend
        set(P_SHOULDER_R, cx + SHOULDER_FWD, cy + (Y_SHOULDER - Y_CHEST), cz + SHOULDER_WIDTH / 2f)
        set(P_SHOULDER_L, cx + SHOULDER_FWD, cy + (Y_SHOULDER - Y_CHEST), cz - SHOULDER_WIDTH / 2f)
        // hand targets: relaxed hangs beside the hips, weapon holds the grips; blended by aimBlend
        val rxRelax = cx + SHOULDER_FWD
        val rzRelax = cz + SHOULDER_WIDTH / 2f + RELAXED_HAND_OUT
        val lzRelax = cz - SHOULDER_WIDTH / 2f - RELAXED_HAND_OUT
        val rTx = rxRelax + (cx + GRIP_R_FWD - rxRelax) * b
        val rTy = RELAXED_HAND_Y + (GRIP_R_Y - RELAXED_HAND_Y) * b
        val rTz = rzRelax + (cz - rzRelax) * b + armLag
        val lTx = rxRelax + (cx + FOREGRIP_L_FWD - rxRelax) * b
        val lTy = RELAXED_HAND_Y + (FOREGRIP_L_Y - RELAXED_HAND_Y) * b
        val lTz = lzRelax + (cz - lzRelax) * b + armLag
        ik(P_SHOULDER_R, P_ELBOW_R, P_WRIST_R, J_SHOULDER_R, J_ELBOW_R, rTx, rTy, rTz, gait + inertia)
        ik(P_SHOULDER_L, P_ELBOW_L, P_WRIST_L, J_SHOULDER_L, J_ELBOW_L, lTx, lTy, lTz, -gait + inertia)
        angle[J_WRIST_L] = 0f; angle[J_WRIST_R] = 0f
        angle[J_WRIST_DEV_L] = 0f; angle[J_WRIST_DEV_R] = 0f
    }

    /**
     * Two-bone IK in the shoulder frame. The wrist ends on the target (clamped to reach),
     * the elbow hangs down and back. [swing] rotates the target about the shoulder in the
     * sagittal plane, which gives the counter-swing of the arms during a walk.
     */
    private fun ik(pS: Int, pE: Int, pW: Int, jS: Int, jE: Int, tx0: Float, ty0: Float, tz: Float, swing: Float) {
        val sx = pointX(pS)
        val sy = pointY(pS)
        val sz = pointZ(pS)
        // rotate the shoulder-to-target vector in the x-y plane
        val rx0 = tx0 - sx
        val ry0 = ty0 - sy
        val cs = cos(swing)
        val sn = sin(swing)
        val tx = sx + rx0 * cs - ry0 * sn
        val ty = sy + rx0 * sn + ry0 * cs
        val rz = tz - sz

        val U = L_UPPER_ARM
        val F = L_FOREARM
        val dx = tx - sx
        val dy = ty - sy
        val dist = sqrt(dx * dx + dy * dy + rz * rz).coerceIn(abs(U - F) + 1e-4f, U + F - 1e-4f)
        val ux = dx / dist
        val uy = dy / dist
        val uz = rz / dist

        // elbow: interior angle at the elbow gives the flexion
        val cosPhi = ((U * U + F * F - dist * dist) / (2f * U * F)).coerceIn(-1f, 1f)
        angle[jE] = (PI_F - acos(cosPhi)).coerceIn(LO[jE], HI[jE])

        // upper arm: angle at the shoulder between the arm and the target line
        val cosA = ((U * U + dist * dist - F * F) / (2f * U * dist)).coerceIn(-1f, 1f)
        val alpha = acos(cosA)
        // pole vector: down and back, orthogonalised against the target line
        val px0 = -0.5f
        val py0 = -1f
        val pz0 = 0f
        val dp = px0 * ux + py0 * uy + pz0 * uz
        var nx = px0 - dp * ux
        var ny = py0 - dp * uy
        var nz = pz0 - dp * uz
        val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
        nx /= nl; ny /= nl; nz /= nl
        val ca = cos(alpha)
        val sa = sin(alpha)
        val ex = sx + U * (ca * ux + sa * nx)
        val ey = sy + U * (ca * uy + sa * ny)
        val ez = sz + U * (ca * uz + sa * nz)
        set(pE, ex, ey, ez)
        set(pW, sx + ux * dist, sy + uy * dist, sz + uz * dist)

        // shoulder flexion from the upper-arm direction: a = atan2(-vx, -vy)
        val vx = (ex - sx) / U
        val vy = (ey - sy) / U
        angle[jS] = atan2(-vx, -vy).coerceIn(LO[jS], HI[jS])
    }

    /** Weapon socket: origin at the right grip, +X along the barrel toward the foregrip, +Y up. */
    private fun solveSocket() {
        val rx = pointX(P_WRIST_R)
        val ry = pointY(P_WRIST_R)
        val rz = pointZ(P_WRIST_R)
        var xx = pointX(P_WRIST_L) - rx
        var xy = pointY(P_WRIST_L) - ry
        var xz = pointZ(P_WRIST_L) - rz
        val xl = sqrt(xx * xx + xy * xy + xz * xz).coerceAtLeast(1e-6f)
        xx /= xl; xy /= xl; xz /= xl
        // up, orthogonalised against the barrel
        var yx = -xx * xy
        var yy = 1f - xy * xy
        var yz = -xz * xy
        val yl = sqrt(yx * yx + yy * yy + yz * yz).coerceAtLeast(1e-6f)
        yx /= yl; yy /= yl; yz /= yl
        val zx = xy * yz - xz * yy
        val zy = xz * yx - xx * yz
        val zz = xx * yy - xy * yx
        // column-major: X, Y, Z, origin
        socket[0] = xx; socket[1] = xy; socket[2] = xz; socket[3] = 0f
        socket[4] = yx; socket[5] = yy; socket[6] = yz; socket[7] = 0f
        socket[8] = zx; socket[9] = zy; socket[10] = zz; socket[11] = 0f
        socket[12] = rx; socket[13] = ry; socket[14] = rz; socket[15] = 1f
        // hand segment (wrist to tip) runs along the barrel
        set(P_HAND_TIP_R, rx + xx * L_HAND, ry + xy * L_HAND, rz + xz * L_HAND)
        set(P_HAND_TIP_L, pointX(P_WRIST_L) + xx * L_HAND, pointY(P_WRIST_L) + xy * L_HAND, pointZ(P_WRIST_L) + xz * L_HAND)
    }

    /**
     * Body mesh from the current pose, through [MeshData.tube] from Meshes.kt (6 sides).
     * Allocates (V3 lists), so call it when the mesh is rebuilt, not every frame.
     */
    fun buildMesh(md: MeshData) {
        limb(md, P_HIP_L, P_KNEE_L, P_ANKLE_L, 0.07f, 0.055f, 0.045f)
        limb(md, P_HIP_R, P_KNEE_R, P_ANKLE_R, 0.07f, 0.055f, 0.045f)
        limb(md, P_ANKLE_L, P_TOE_L, 0.04f, 0.035f)
        limb(md, P_ANKLE_R, P_TOE_R, 0.04f, 0.035f)
        limb(md, P_SHOULDER_L, P_ELBOW_L, P_WRIST_L, 0.05f, 0.04f, 0.035f)
        limb(md, P_SHOULDER_R, P_ELBOW_R, P_WRIST_R, 0.05f, 0.04f, 0.035f)
        limb(md, P_WRIST_L, P_HAND_TIP_L, 0.03f, 0.025f)
        limb(md, P_WRIST_R, P_HAND_TIP_R, 0.03f, 0.025f)
        // torso: pelvis to chest to neck, tapered
        md.tube(
            listOf(pt(P_PELVIS), pt(P_CHEST), pt(P_NECK)),
            floatArrayOf(0.16f, 0.15f, 0.06f), 6, 1f, 1f
        )
        // head: neck to crown
        md.tube(listOf(pt(P_NECK), pt(P_CROWN)), floatArrayOf(0.06f, 0.10f), 6, 1f, 1f)
    }

    private fun pt(p: Int) = V3(pointX(p), pointY(p), pointZ(p))

    private fun limb(md: MeshData, a: Int, b: Int, c: Int, r0: Float, r1: Float, r2: Float) {
        md.tube(listOf(pt(a), pt(b), pt(c)), floatArrayOf(r0, r1, r2), 6, 1f, 1f)
    }

    private fun limb(md: MeshData, a: Int, b: Int, r0: Float, r1: Float) {
        md.tube(listOf(pt(a), pt(b)), floatArrayOf(r0, r1), 6, 1f, 1f)
    }
}
