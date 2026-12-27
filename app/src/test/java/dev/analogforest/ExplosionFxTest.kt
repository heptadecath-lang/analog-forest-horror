package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs

class ExplosionFxTest {
    private val buf: FloatBuffer = ByteBuffer.allocateDirect(ExplosionBudget.POOL_CAP * 48)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun run(seconds: Float): Pair<ExplosionSystem, Int> {
        val e = ExplosionSystem()
        e.trigger(VehicleExplosionParams.T_72B3M, ExplosionProfile.FUEL_THEN_AMMO,
            0f, 0.05f, 0f, 0f, seedValue = 7L)
        repeat((seconds * 30f).toInt()) { e.update(1f / 30f) }
        return e to e.fillInstances(floatArrayOf(30f, 11f, 40f), buf)
    }

    /** Instance layout: x,y,z, sx,sy,rot,alpha, temp,age,tint, seed,type. */
    private fun rows(count: Int) = (0 until count).map { i -> FloatArray(12) { buf.get(i * 12 + it) } }

    @Test fun fireColumnIsTallerThanWide() {
        val (_, n) = run(1.0f)
        val fire = rows(n).filter { it[11] == 0f && it[7] > 0.15f && it[1] > 2f }
        assertTrue(fire.size > 20)
        val height = fire.maxOf { it[1] }
        val width = fire.maxOf { abs(it[0]) } * 2f
        assertTrue("height $height width $width", height > 10f && height > width)
    }

    @Test fun sustainedFireHasSeparateTallTongues() {
        val (_, n) = run(4f)
        val flames = rows(n).filter { it[11] == 2f }
        assertTrue(flames.size >= 10)
        assertTrue(flames.maxOf { it[4] } > VehicleExplosionParams.T_72B3M.heightM * 1.5f)
    }

    @Test fun smokeKeepsRisingAtTenSecondsWithinBudget() {
        val (e, n) = run(10f)
        assertTrue(n < ExplosionBudget.POOL_CAP)
        assertTrue(rows(n).any { it[11] == 0f && it[1] > 12f })
        assertEquals(0.42f, e.lightColor[1], 0.001f)
        assertTrue(e.lightIntensity > 0.9f)
    }
}
