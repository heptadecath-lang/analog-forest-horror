package dev.analogforest

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the one-shot gunshot scene: trigger, timeline, particle settling. */
class GunshotSceneTest {
    private val world = World()
    private val b = world.building

    private fun scene() = GunshotScene(b)

    @Test
    fun triggerIsInsideTheHouseAndReachableFromTheDoor() {
        val s = scene()
        assertTrue("zone must be inside the footprint", b.inside(s.zoneX, s.zoneZ))
        // walking straight from the front door to the centre of the zone must not hit a wall
        val (dx, dz) = b.toWorldXZ(0f, -Building.HD + 0.5f)
        for (i in 0..20) {
            val x = dx + (s.zoneX - dx) * i / 20f
            val z = dz + (s.zoneZ - dz) * i / 20f
            val (cx, cz) = b.collide(x, z, 0.3f)
            assertTrue("blocked at step $i", hypot(cx - x, cz - z) < 0.01f)
        }
        // outside the front wall (spawn side) is far enough away not to fire
        val (ox, oz) = b.toWorldXZ(0f, -Building.HD - 0.6f)
        assertTrue(hypot(ox - s.zoneX, oz - s.zoneZ) > GunshotScene.ZONE_R + 0.5f)
    }

    @Test
    fun firesOnceWhenThePlayerEntersTheZone() {
        val s = scene()
        val (sx, sz, _) = b.spawn()
        var fires = 0
        // far away: nothing
        repeat(10) { if (s.update(0.016f, sx, sz)) fires++ }
        assertEquals(0, fires)
        assertFalse(s.fired)
        // step into the zone
        if (s.update(0.016f, s.zoneX + 1.5f, s.zoneZ)) fires++
        assertTrue(s.fired)
        assertEquals(1, fires)
        assertEquals(0f, s.age, 1e-6f)
        // leave and come back many times: never again
        repeat(200) { i -> if (s.update(0.016f, if (i % 2 == 0) sx else s.zoneX, if (i % 2 == 0) sz else s.zoneZ)) fires++ }
        assertEquals(1, fires)
    }

    @Test
    fun flashIsShortAndBright() {
        val s = scene()
        assertEquals(1f, s.flashAt(0f), 1e-6f)
        assertTrue(s.flashAt(0.02f) > 0.95f)
        assertTrue("still visible at 0.1 s", s.flashAt(0.1f) > 0.05f)
        assertEquals(0f, s.flashAt(0.2f), 1e-6f)
        assertEquals(0f, s.flashAt(0.5f), 1e-6f)
        var visible = 0f
        var t = 0f
        while (t < 0.5f) { if (s.flashAt(t) > 0.02f) visible = t; t += 0.001f }
        assertTrue("flash lasts 0.1..0.2 s, was $visible", visible in 0.1f..0.2f)
    }

    @Test
    fun defocusLastsHalfASecondAndShakeDiesOut() {
        val s = scene()
        assertEquals(0f, s.defocusAt(0f), 1e-6f)
        assertTrue(s.defocusAt(0.2f) > 0.99f)
        assertEquals(0f, s.defocusAt(0.55f), 1e-6f)
        assertEquals(0f, s.defocusAt(2f), 1e-6f)
        // drive the scene and check the camera offsets are gone after a second
        val (px, pz) = Pair(s.zoneX, s.zoneZ)
        s.update(0.016f, px, pz)
        var maxEarly = 0f
        var t = 0f
        while (t < 1.2f) {
            s.update(0.016f, px, pz); t += 0.016f
            if (t < 0.3f) maxEarly = maxOf(maxEarly, abs(s.shakePitch) + abs(s.shakeYaw))
        }
        assertTrue("shake should be noticeable early: $maxEarly", maxEarly > 0.01f)
        assertTrue("and light: $maxEarly", maxEarly < 0.12f)
        assertEquals(0f, s.shakePitch, 1e-6f)
        assertEquals(0f, s.shakeYaw, 1e-6f)
        assertEquals(0f, s.shakeRoll, 1e-6f)
        assertEquals(0f, s.defocus, 1e-6f)
    }

    @Test
    fun impactIsOnSolidWallAndMuzzleIsHidden() {
        val s = scene()
        // the back wall is solid between the collapse (x -4.1..-2.4) and the window (1.0..2.2)
        assertTrue(GunshotScene.IMPACT_LX > -2.4f + 0.8f && GunshotScene.IMPACT_LX < 1.0f - 0.8f)
        assertTrue(GunshotScene.IMPACT_LY < Building.WALL_H)
        // the wall normal points into the room (toward the door) and is horizontal
        val (lx, lz) = b.toLocal(s.impact.x + s.wallNormal.x, s.impact.z + s.wallNormal.z)
        val (ix, iz) = b.toLocal(s.impact.x, s.impact.z)
        assertTrue("normal must point to -z in the house frame", lz < iz - 0.9f && abs(lx - ix) < 0.05f)
        // the muzzle is in the right-hand room, beyond the partition: not in the line of sight from the door
        val (mx, _) = b.toLocal(s.muzzle.x, s.muzzle.z)
        assertTrue(mx > 1.0f)
    }

    @Test
    fun plasterFallsToTheFloorAndStaysDustSettlesInUnderFourSeconds() {
        val s = scene()
        s.update(0.016f, s.zoneX, s.zoneZ)
        assertEquals(GunshotScene.BIG + GunshotScene.SMALL, s.shards.size)
        var t = 0f
        var dustAt35 = false
        val buf = FloatArray(8 * 400)
        while (t < 6f) {
            s.update(0.016f, s.zoneX, s.zoneZ); t += 0.016f
            if (t > 3.5f && t < 3.6f && s.cloudData(buf, 0f, 0f, 0f) + s.moteData(buf) > 0) dustAt35 = true
            for (sh in s.shards) assertTrue("shard went through the floor", sh.y >= s.floorY - 1e-3f)
        }
        assertTrue("dust still hangs around at 3.5 s", dustAt35)
        for (sh in s.shards) {
            assertEquals("all chips are at rest on the floor", 2, sh.state)
            assertEquals(s.restY(sh.x, sh.z), sh.y, 1e-4f)
            // lying flat: the quad normal (0,0,1) rotated by q must point up
            val up = 2f * (sh.qy * sh.qz - sh.qx * sh.qw)   // y component of q * (0,0,1)
            assertTrue("shard lies flat: $up", up > 0.99f)
            val (lx, lz) = b.toLocal(sh.x, sh.z)
            assertTrue("shard stays in the house: $lx $lz", abs(lx) < Building.HL && lz < GunshotScene.WALL_Z && lz > -Building.HD)
        }
        assertEquals(0, s.cloudData(buf, 0f, 0f, 0f))
        assertEquals(0, s.moteData(buf))
        assertFalse(s.dustAlive())
        // the very first chips are thrown out, not dropped: some travelled more than 1 m from the wall
        val far = s.shards.count { hypot(it.x - s.impact.x, it.z - s.impact.z) > 1f }
        assertTrue("only $far chips flew > 1 m", far > 3)
    }

    @Test
    fun renderDataIsFiniteAndSorted() {
        val s = scene()
        s.update(0.016f, s.zoneX, s.zoneZ)
        repeat(30) { s.update(0.016f, s.zoneX, s.zoneZ) }
        val big = FloatArray(12 * GunshotScene.BIG)
        val small = FloatArray(12 * GunshotScene.SMALL)
        assertEquals(GunshotScene.BIG, s.shardData(big, true))
        assertEquals(GunshotScene.SMALL, s.shardData(small, false))
        for (f in big + small) assertTrue(f.isFinite())
        val clouds = FloatArray(8 * GunshotScene.CLOUDS)
        val n = s.cloudData(clouds, s.zoneX, s.floorY + 1.6f, s.zoneZ)
        assertTrue(n > 0)
        var prev = Float.MAX_VALUE
        for (i in 0 until n) {
            val dx = clouds[i * 8] - s.zoneX; val dy = clouds[i * 8 + 1] - (s.floorY + 1.6f); val dz = clouds[i * 8 + 2] - s.zoneZ
            val d = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
            assertTrue("clouds must be back to front", d <= prev + 1e-3f); prev = d
            assertTrue(clouds[i * 8 + 5] in 0f..1f)
        }
    }

    @Test
    fun particleBudgetStaysWithinOneHundred() {
        assertTrue(GunshotScene.BIG + GunshotScene.SMALL + GunshotScene.CLOUDS + GunshotScene.MOTES + GunshotScene.DROPS <= 100)
        val s = scene()
        assertEquals(0, s.particleCount())
        s.update(0.016f, s.zoneX, s.zoneZ)
        assertTrue("alive at the shot: ${s.particleCount()}", s.particleCount() in 1..GunshotScene.MAX_PARTICLES)
        var t = 0f
        while (t < 6f) {
            s.update(0.016f, s.zoneX, s.zoneZ); t += 0.016f
            assertTrue(s.particleCount() <= GunshotScene.MAX_PARTICLES)
        }
    }
}
