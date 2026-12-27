package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
    fun fpsArmsModelKeepsOnlyArmsAndBakesGripPose() {
        // unit tests run in the app/ directory; the FN pistol lives inside this same file
        val file = File("../assets/effects/models/body/fps_animations_fn_502_tactical.glb")
        assertTrue("model file missing: ${file.absolutePath}", file.exists())
        val raw = Glb.parse(file.readBytes())
        assertEquals(2, raw.prims.size)
        assertEquals(1, raw.skins.size)
        assertEquals(63, raw.skins[0].joints.size)
        // arms diffuse comes from KHR_materials_pbrSpecularGlossiness, image 0
        val armsPrim = raw.prims.single { ViewModel.isArmPrimitive(it) }
        assertEquals(0, armsPrim.image)
        assertTrue(raw.prims.any { ViewModel.isFpsGunPrimitive(it) })

        val prepared = ViewModel.prepareArms(raw)
        assertEquals("FN pistol must be cut out at load", 1, prepared.prims.size)
        assertEquals(8181, prepared.prims[0].vertexCount)
        assertEquals("arms diffuse + normal map are kept, pistol textures are not", 2, prepared.images.size)
        assertEquals(0, prepared.prims[0].image)
        // skin-baked grip pose bounds (metres): without skinning this was the spread bind mesh
        val b = GlbConvert.bounds(prepared)
        assertEquals(0.514f, b[3] - b[0], 0.01f)
        assertEquals(0.322f, b[4] - b[1], 0.01f)
        assertEquals(0.591f, b[5] - b[2], 0.01f)
    }

    @Test
    fun armsPlacementPutsHandsOnTheGlockGrip() {
        val file = File("../assets/effects/models/body/fps_animations_fn_502_tactical.glb")
        val prepared = ViewModel.prepareArms(Glb.parse(file.readBytes()))
        val chunks = GlbConvert.toChunks(prepared, ViewModel.armsPlacement())
        var mn = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        var mx = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (ch in chunks) for (i in 0 until ch.md.vertexCount) for (c in 0..2) {
            val v = ch.md.v.a[i * 8 + c]
            if (v < mn[c]) mn[c] = v
            if (v > mx[c]) mx[c] = v
        }
        // part frame: forearms trail behind the grip (-X), fingers reach past it, hands span the grip
        assertEquals(-0.349f, mn[0], 0.01f)
        assertEquals(0.095f, mx[0], 0.01f)
        assertEquals(-0.131f, mn[1], 0.01f)
        assertEquals(0.111f, mx[1], 0.01f)
        assertTrue("hands must span both sides of the grip", mn[2] < -0.15f && mx[2] > 0.15f)
    }

    @Test
    fun groupMatrixAnchorsPartFrameAtGrip() {
        val m = FloatArray(16)
        ViewModel.groupMatrix(m, 0.48f, 1.36f, 0.03f)
        val p = apply(m, 0f, 0f, 0f)
        assertEquals(0.48f, p[0], 1e-6f)
        assertEquals(1.36f, p[1], 1e-6f)
        assertEquals(0.03f, p[2], 1e-6f)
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
