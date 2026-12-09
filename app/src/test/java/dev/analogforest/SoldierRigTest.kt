package dev.analogforest

import dev.analogforest.SoldierRig.Companion.LO
import dev.analogforest.SoldierRig.Companion.HI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sin

class SoldierRigTest {
    private val dt = 1f / 30f

    @Test
    fun restHeightsMatchSpec() {
        val r = SoldierRig()
        assertEquals(SoldierRig.Y_CHEST, r.chestY, 0.005f)
        assertEquals(SoldierRig.Y_CROWN, r.pointY(SoldierRig.P_CROWN), 0.005f)
        assertEquals(SoldierRig.Y_EYE, r.pointY(SoldierRig.P_EYE), 0.01f)
        assertEquals(SoldierRig.Y_KNEE, r.pointY(SoldierRig.P_KNEE_R), 0.005f)
        assertEquals(SoldierRig.Y_ANKLE, r.pointY(SoldierRig.P_ANKLE_R), 0.005f)
        assertEquals(0f, r.pointY(SoldierRig.P_TOE_R), 0.005f)
    }

    @Test
    fun jointLimitsNeverExceeded() {
        val r = SoldierRig()
        val rnd = Random(7)
        var t = 0f
        var phase = 0f
        repeat(3000) {
            t += dt
            phase += 0.3f + rnd.nextFloat()
            val yaw = (rnd.nextFloat() - 0.5f) * 8f
            val pitch = (rnd.nextFloat() - 0.5f) * 4f
            val speed = rnd.nextFloat() * 4f
            r.update(dt, t, yaw, pitch, speed, 2.1f, phase)
            for (j in 0 until SoldierRig.J_COUNT) {
                assertTrue("joint $j = ${r.angle[j]}", r.angle[j] >= LO[j] - 1e-5f && r.angle[j] <= HI[j] + 1e-5f)
            }
        }
    }

    @Test
    fun weaponPoseWithinTwoCentimetres() {
        val r = SoldierRig()
        r.aiming = true
        var t = 0f
        repeat(60) { t += dt; r.update(dt, t, 0f, 0f, 0f, 2.1f, 0f) }
        val cx = r.chestX
        assertEquals(cx + SoldierRig.GRIP_R_FWD, r.pointX(SoldierRig.P_WRIST_R), 0.02f)
        assertEquals(SoldierRig.GRIP_R_Y, r.pointY(SoldierRig.P_WRIST_R), 0.02f)
        assertEquals(0f, r.pointZ(SoldierRig.P_WRIST_R), 0.02f)
        assertEquals(cx + SoldierRig.FOREGRIP_L_FWD, r.pointX(SoldierRig.P_WRIST_L), 0.02f)
        assertEquals(SoldierRig.FOREGRIP_L_Y, r.pointY(SoldierRig.P_WRIST_L), 0.02f)
        assertEquals(0f, r.pointZ(SoldierRig.P_WRIST_L), 0.02f)
    }

    @Test
    fun socketPointsAlongBarrel() {
        val r = SoldierRig()
        // the socket is only defined in the weapon pose: aim first and let it blend in
        r.aiming = true
        var t = 0f
        repeat(60) { t += dt; r.update(dt, t, 0f, 0f, 0f, 2.1f, 0f) }
        // X axis column of the socket matrix must point from the grip toward the foregrip
        val ax = r.socket[0]
        val ay = r.socket[1]
        val az = r.socket[2]
        assertEquals(1f, ax * ax + ay * ay + az * az, 1e-4f)
        assertTrue(ax > 0.9f)
    }

    @Test
    fun chestRocksBackOnStartAndForwardOnStop() {
        val r = SoldierRig()
        var t = 0f
        r.update(dt, t, 0f, 0f, 0f, 2.1f, 0f)
        val restX = r.chestX
        repeat(6) { t += dt; r.update(dt, t, 0f, 0f, 2.1f, 2.1f, 0f) }
        assertTrue("chest must move back on start", r.chestX < restX - 0.001f)
        repeat(90) { t += dt; r.update(dt, t, 0f, 0f, 2.1f, 2.1f, 0f) }
        repeat(6) { t += dt; r.update(dt, t, 0f, 0f, 0f, 2.1f, 0f) }
        assertTrue("chest must move forward on stop", r.chestX > restX - 0.001f)
    }

    @Test
    fun springsSettleWithinOneSecond() {
        val torso = Spring(6f, 0.55f)
        val arm = Spring(9f, 0.8f)
        val head = Spring(12f, 0.9f)
        var a = 0f
        var b = 0f
        var c = 0f
        repeat(30) { a = torso.step(1f, dt); b = arm.step(1f, dt); c = head.step(1f, dt) }
        assertTrue("torso err $a", abs(a - 1f) < 0.05f)
        assertTrue("arm err $b", abs(b - 1f) < 0.02f)
        assertTrue("head err $c", abs(c - 1f) < 0.02f)
    }

    @Test
    fun meshFitsTriangleBudget() {
        val md = MeshData()
        SoldierRig().buildMesh(md)
        assertFalse(md.isEmpty())
        assertTrue("triangles ${md.idx.n / 3}", md.idx.n / 3 <= 3000)
    }

    @Test
    fun relaxedArmsHangBesideHips() {
        val r = SoldierRig()
        var t = 0f
        repeat(60) { t += dt; r.update(dt, t, 0f, 0f, 0f, 2.1f, 0f) }
        assertEquals(0f, r.aimAmount, 1e-4f)
        assertEquals(SoldierRig.RELAXED_HAND_Y, r.pointY(SoldierRig.P_WRIST_R), 0.02f)
        assertEquals(SoldierRig.RELAXED_HAND_Y, r.pointY(SoldierRig.P_WRIST_L), 0.02f)
        assertTrue(r.pointZ(SoldierRig.P_WRIST_R) > 0.2f)
        assertTrue(r.pointZ(SoldierRig.P_WRIST_L) < -0.2f)
    }

    @Test
    fun armsKeepSwingingAfterStop() {
        val r = SoldierRig()
        var t = 0f
        r.update(dt, t, 0f, 0f, 0f, 2.1f, 0f)
        // hand offset from the chest bone, measured against the resting offset
        val rest = r.pointX(SoldierRig.P_WRIST_R) - r.chestX
        fun swing(): Float = abs((r.pointX(SoldierRig.P_WRIST_R) - r.chestX) - rest)
        var phase = 0f
        var peak = 0f
        // realistic step rate, as in Game.kt: stepPhase += speed * dt / 0.72
        repeat(120) {
            t += dt; phase += 2.1f * dt / 0.72f
            r.update(dt, t, 0f, 0f, 2.1f, 2.1f, phase)
            peak = maxOf(peak, swing())
        }
        assertTrue("arms must swing while walking", peak > 0.05f)
        // stop: the legs stop, the arms carry on for a moment, then settle
        repeat(3) { t += dt; r.update(dt, t, 0f, 0f, 0f, 2.1f, phase) }
        assertTrue("arms must keep moving after stop", swing() > 0.01f)
        repeat(90) { t += dt; r.update(dt, t, 0f, 0f, 0f, 2.1f, phase) }
        assertTrue("arms must settle", swing() < 0.02f)
    }
}
