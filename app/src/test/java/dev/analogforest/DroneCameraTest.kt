package dev.analogforest

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class DroneCameraTest {
    private fun run(f: DroneFlight, s: Float, speed: Float, strafe: Float = 0f) {
        repeat((s * 30).toInt()) { f.step(1f / 30f, speed, strafe, 14f) }
    }

    @Test fun noseDownToAccelerateNoseUpToBrake() {
        val f = DroneFlight()
        run(f, 0.6f, 25f)
        assertTrue("pitch ${f.pitch}", f.pitch < -0.3f)
        run(f, 5f, 25f)
        assertEquals(25f, f.speed, 3f)
        run(f, 0.5f, 0f)
        assertTrue("pitch ${f.pitch}", f.pitch > 0.2f)
    }

    @Test fun yawLagsAndVelocityDrifts() {
        val f = DroneFlight()
        run(f, 4f, 18f)
        val h0 = f.yaw
        f.yawTarget += 1.0f
        f.step(1f / 30f, 18f, 0f, 14f)
        assertTrue(f.yaw - h0 < 0.2f)
        run(f, 0.4f, 18f)
        assertTrue("turning right banks right", f.roll > 0.1f)
        val velYaw = kotlin.math.atan2(f.vz, f.vx)
        assertTrue("velocity lags heading", f.yaw - velYaw > 0.15f)
    }

    @Test fun strafeRightBanksRight() {
        val f = DroneFlight()
        run(f, 1f, 10f, 1f)
        assertTrue(f.roll > 0.2f)
        assertTrue("right of +Z is -X", f.x < -0.5f)
    }

    @Test fun altitudeHeldInWind() {
        val f = DroneFlight()
        repeat(900) {
            f.step(1f / 30f, 18f, 0f, 14f)
            assertTrue(abs(f.y - 14f) < 1.5f)
        }
    }

    @Test fun linkDegradesWithRangeAndGlare() {
        val near = AnalogLink(); val far = AnalogLink(); val sun = AnalogLink()
        var nearSync = 0f; var farSync = 0f
        repeat(3000) {
            near.update(1f / 30f, 30f, 0f); far.update(1f / 30f, 500f, 0f); sun.update(1f / 30f, 30f, 1f)
            nearSync += near.sync; farSync += far.sync
        }
        assertTrue(far.noise > near.noise + 0.3f)
        assertTrue(sun.noise > near.noise + 0.15f)
        assertTrue(farSync > nearSync * 3f)
        assertTrue(far.rssi(500f) < near.rssi(30f) - 50)
    }
}
