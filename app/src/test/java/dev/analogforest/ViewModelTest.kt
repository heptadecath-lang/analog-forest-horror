package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Weapon sway in the soldier frame (forward +X, up +Y, right +Z), merged from the
 * glock-first-person branch: the branch tested its camera-space swayMatrix; the merged
 * viewmodel applies the same WeaponSway outputs about the grip in the soldier frame,
 * so these tests check the same properties there.
 */
class ViewModelTest {
    // grip in the soldier frame, roughly the aiming pose: 0.34 m ahead, 1.44 m high
    private val gx = 0.34f
    private val gy = 1.44f
    private val gz = 0f

    private fun apply(m: FloatArray, x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        m[0] * x + m[4] * y + m[8] * z + m[12],
        m[1] * x + m[5] * y + m[9] * z + m[13],
        m[2] * x + m[6] * y + m[10] * z + m[14]
    )

    @Test
    fun swayIsIdentityAtRest() {
        val m = FloatArray(16)
        ViewModel.swayMatrix(m, gx, gy, gz, 0f, 0f, 0f, 0f)
        val id = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        for (i in 0 until 16) assertEquals(id[i], m[i], 1e-6f)
    }

    @Test
    fun gripStaysPutUnderRotation() {
        val m = FloatArray(16)
        ViewModel.swayMatrix(m, gx, gy, gz, -0.55f, -0.25f, 0f, 0f)
        val p = apply(m, gx, gy, gz)
        assertEquals(gx, p[0], 1e-6f)
        assertEquals(gy, p[1], 1e-6f)
        assertEquals(gz, p[2], 1e-6f)
    }

    @Test
    fun runPoseDropsTheMuzzle() {
        // a point 10 cm in front of the grip (towards the muzzle, +X) must go down at a run
        val m = FloatArray(16)
        ViewModel.swayMatrix(m, gx, gy, gz, -0.55f, 0f, 0f, 0f)
        val p = apply(m, gx + 0.1f, gy, gz)
        assert(p[1] < gy) { "muzzle should drop: y=${p[1]}" }
    }

    @Test
    fun runPoseSwingsTheMuzzleRight() {
        // the run pose also swings the muzzle out to the right (+Z in the soldier frame)
        val p = FloatArray(16)
        ViewModel.swayMatrix(p, gx, gy, gz, 0f, -0.25f, 0f, 0f)
        val q = apply(p, gx + 0.1f, gy, gz)
        assert(q[2] > gz) { "muzzle should swing right: z=${q[2]}" }
    }
}
