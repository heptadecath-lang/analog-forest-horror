package dev.analogforest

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
            listOf(V3(0.20f, -0.36f, -0.04f), V3(0.30f, -0.62f, -0.18f), V3(0.23f, -0.30f, -0.36f)),
            floatArrayOf(0.05f, 0.04f, 0.03f), 10, 1f, 1f
        )
        // left arm: elbow low on the left, forearm reaching across under the grip
        sleeves.tube(
            listOf(V3(-0.20f, -0.36f, -0.04f), V3(-0.14f, -0.66f, -0.20f), V3(0.12f, -0.31f, -0.40f)),
            floatArrayOf(0.05f, 0.04f, 0.03f), 10, 1f, 1f
        )
        val hands = MeshData()
        // right hand wraps the grip (grip centre = HOLD_X/Y/Z)
        hands.tube(listOf(V3(HOLD_X, HOLD_Y + 0.02f, HOLD_Z + 0.02f), V3(HOLD_X, HOLD_Y - 0.02f, HOLD_Z - 0.02f)),
            floatArrayOf(0.04f, 0.04f), 8, 1f, 1f)
        // left hand supports from below and in front of the right
        hands.tube(listOf(V3(0.10f, -0.28f, -0.44f), V3(0.18f, -0.28f, -0.47f)),
            floatArrayOf(0.035f, 0.035f), 8, 1f, 1f)
        return Pair(sleeves, hands)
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
