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

        /** Weapon grip and foregrip targets, relative to the chest bone (forward metres, absolute height). */
        const val GRIP_R_FWD = 0.28f
        const val GRIP_R_Y = 1.28f
        const val FOREGRIP_L_FWD = 0.55f
        const val FOREGRIP_L_Y = 1.30f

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
        private val LO = floatArrayOf(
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
        private val HI = floatArrayOf(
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

    fun update(dt: Float, time: Float, bodyYaw: Float, bodyPitch: Float, speed: Float, maxSpeed: Float, stepPhase: Float) {
        if (dt <= 0f) return
        solve()
    }

    private fun set(p: Int, x: Float, y: Float, z: Float) {
        pts[p * 3] = x; pts[p * 3 + 1] = y; pts[p * 3 + 2] = z
    }

    private fun solve() {
        for (i in 0 until J_COUNT) angle[i] = angle[i].coerceIn(LO[i], HI[i])

        set(P_PELVIS, PELVIS_X, Y_PELVIS, 0f)
        // torso is upright in step 1; spring tilt arrives in step 4
        val tilt = 0f
        val upX = sin(tilt)
        val upY = cos(tilt)
        set(P_CHEST, PELVIS_X + L_TORSO * upX, Y_PELVIS + L_TORSO * upY, 0f)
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
}
