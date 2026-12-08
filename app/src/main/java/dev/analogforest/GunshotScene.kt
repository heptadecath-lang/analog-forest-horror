package dev.analogforest

import java.util.Random
import kotlin.math.*

/** Timings shared by the simulation, the renderer and the audio thread (seconds after the shot). */
object GunshotTimings {
    const val FLASH_HOLD = 0.045f      // full brightness
    const val FLASH_TAU = 0.03f        // exponential decay after the hold
    const val FLASH_END = 0.2f         // light is off after this
    const val DEFOCUS_START = 0.02f
    const val DEFOCUS_HOLD_END = 0.30f
    const val DEFOCUS_END = 0.55f      // camera is back to normal
    const val MUFFLE_ATTACK = 0.03f    // hearing is knocked out almost instantly
    const val MUFFLE_HOLD = 2.2f
    const val MUFFLE_END = 3.1f        // sound is fully back
    const val DUST_LIFE = 4.0f         // everything has settled
    const val BLOOD_FLOW_MAX = 16f     // drips stop running
}

/**
 * One-shot mini scene in the abandoned house (a gunshot nobody sees). Pure simulation, no GL, runs on the JVM in tests.
 *
 * Layout in the building frame (x along the front wall, y up, z from the front door to the back wall):
 * the player walks in through the front door and looks down the 7 m room at the back wall; the invisible zone is
 * ~1 m inside the door. The shot is fired from the dark doorway to the right-hand room, the bullet hits something
 * (nobody) against the back wall. Only sound, light, blood, plaster and dust are ever shown.
 */
class GunshotScene(
    private val b: Building,
    seed: Long = 20261208L,
    private val bigCells: IntArray = IntArray(16) { it },
    private val smallCells: IntArray = IntArray(64) { it },
) {
    companion object {
        const val ZONE_LX = -0.3f
        const val ZONE_LZ = -0.4f
        const val ZONE_R = 2.0f
        /** Inner face of the back wall. */
        val WALL_Z = Building.HD - Building.THICK / 2f
        const val IMPACT_LX = -0.45f
        const val IMPACT_LY = 1.45f
        const val MUZZLE_LX = 2.4f
        const val MUZZLE_LY = 1.45f
        const val MUZZLE_LZ = 1.4f
        // Particle budget for a mid-range phone (Adreno 618): everything that exists at once stays within 100.
        const val BIG = 10
        const val SMALL = 28
        const val CLOUDS = 8
        const val MOTES = 24
        const val DROPS = 30
        const val MAX_PARTICLES = 100
        const val G = 9.81f
    }

    private val rnd = Random(seed)

    // building frame axes (exX, exZ, ezX, ezZ): the simulation converts world <-> local inline, without Pair garbage
    private val ax = b.localAxes()
    private var cx = 0f
    private var cz = 0f

    /** Trigger centre (world XZ). */
    val zoneX: Float
    val zoneZ: Float
    /** Bullet impact on the back wall (world) and the wall normal pointing into the room. */
    val impact: V3
    val wallNormal: V3
    /** Where the muzzle flash is (world). Nothing else is drawn there. */
    val muzzle: V3
    val floorY = b.floorY

    var fired = false
        private set
    /** Seconds since the shot, -1 before it. */
    var age = -1f
        private set
    var muzzleFrame = 0
        private set

    // --- outputs for the camera / post (valid every frame) ---
    var flash = 0f; private set
    var defocus = 0f; private set
    var shakeYaw = 0f; private set
    var shakePitch = 0f; private set
    var shakeRoll = 0f; private set
    var shakePost = 0f; private set
    var jolt = 0f; private set

    // --- particles ---
    class Shard(val big: Boolean, val cell: Int, val size: Float, val seed: Float) {
        var x = 0f; var y = 0f; var z = 0f
        var vx = 0f; var vy = 0f; var vz = 0f
        var qx = 0f; var qy = 0f; var qz = 0f; var qw = 1f
        var wx = 0f; var wy = 0f; var wz = 0f
        var fqx = 0f; var fqy = 0f; var fqz = 0f; var fqw = 1f   // lying-flat target
        var state = 0   // 0 flying, 1 settling on the floor, 2 at rest
    }

    class Puff(val size0: Float, val size1: Float, val a0: Float, val life: Float, val angle: Float, val spin: Float, val cell: Int) {
        var x = 0f; var y = 0f; var z = 0f
        var vx = 0f; var vy = 0f; var vz = 0f
    }

    class Mote(val size: Float, val life: Float, val phase: Float) {
        var x = 0f; var y = 0f; var z = 0f
        var vx = 0f; var vy = 0f; var vz = 0f
    }

    val shards = ArrayList<Shard>()
    val puffs = ArrayList<Puff>()
    val motes = ArrayList<Mote>()

    init {
        check(BIG + SMALL + CLOUDS + MOTES + DROPS <= MAX_PARTICLES) { "particle budget exceeded" }
        val (zx, zz) = b.toWorldXZ(ZONE_LX, ZONE_LZ)
        zoneX = zx; zoneZ = zz
        impact = b.worldPos(IMPACT_LX, IMPACT_LY, WALL_Z)
        val n = b.worldPos(0f, 0f, 0f)
        val nn = b.worldPos(0f, 0f, -1f)
        wallNormal = V3(nn.x - n.x, 0f, nn.z - n.z).norm()
        muzzle = b.worldPos(MUZZLE_LX, MUZZLE_LY, MUZZLE_LZ)
    }

    /** Advances the scene. Returns true on the one frame the trigger fires. */
    fun update(dt: Float, px: Float, pz: Float): Boolean {
        var justFired = false
        if (!fired && hypot(px - zoneX, pz - zoneZ) < ZONE_R) {
            fire()
            justFired = true
            age = 0f
        } else if (fired) {
            age += dt
        }
        if (!fired) return false
        evaluate(age)
        if (!justFired) step(dt)
        return justFired
    }

    private fun fire() {
        fired = true
        muzzleFrame = rnd.nextInt(4)
        spawnShards()
        spawnDust()
    }

    // ---------------------------------------------------------------- timeline

    private fun evaluate(t: Float) {
        flash = flashAt(t)
        defocus = defocusAt(t)
        val a = shakeAmp(t)
        // a startle kick (up and back) plus a fast tremor that dies out in under a second
        val kick = if (t < 0.4f) exp(-t * 9f) * 0.035f else 0f
        shakePitch = a * (Noise.value(t * 31f, 1f) - 0.5f) * 0.03f + kick
        shakeYaw = a * (Noise.value(t * 27f, 5f) - 0.5f) * 0.042f
        shakeRoll = a * (Noise.value(t * 23f, 9f) - 0.5f) * 0.03f
        shakePost = a * (Noise.value(t * 19f, 3f) - 0.5f) * 1.6f
        jolt = -a * 0.02f * (0.5f + 0.5f * Noise.value(t * 37f, 7f))
    }

    private fun shakeAmp(t: Float): Float = when {
        t < 0f -> 0f
        t < 0.05f -> 1f
        t < 1.0f -> exp(-(t - 0.05f) / 0.28f) * (1f - smoothstep(0.7f, 1.0f, t))
        else -> 0f
    }

    fun flashAt(t: Float): Float = when {
        t < 0f -> 0f
        t < GunshotTimings.FLASH_HOLD -> 1f
        t < GunshotTimings.FLASH_END -> exp(-(t - GunshotTimings.FLASH_HOLD) / GunshotTimings.FLASH_TAU) *
            (0.9f + 0.1f * Noise.value(t * 120f, 2f))
        else -> 0f
    }

    fun defocusAt(t: Float): Float = when {
        t < GunshotTimings.DEFOCUS_START -> 0f
        t < GunshotTimings.DEFOCUS_START + 0.04f -> smoothstep(GunshotTimings.DEFOCUS_START, GunshotTimings.DEFOCUS_START + 0.04f, t)
        t < GunshotTimings.DEFOCUS_HOLD_END -> 1f
        t < GunshotTimings.DEFOCUS_END -> 1f - smoothstep(GunshotTimings.DEFOCUS_HOLD_END, GunshotTimings.DEFOCUS_END, t)
        else -> 0f
    }

    // ---------------------------------------------------------------- spawning

    /** Random direction in a cone around the wall normal; cosine-weighted so most pieces go straight out. */
    private fun coneDir(maxDeg: Float): V3 {
        val u = rnd.nextFloat()
        val phi = rnd.nextFloat() * 6.2831853f
        val cMax = cos(Math.toRadians(maxDeg.toDouble())).toFloat()
        val ct = 1f - u * (1f - cMax)
        val st = sqrt(1f - ct * ct)
        val n = wallNormal
        val t1 = V3(0f, 1f, 0f)
        val t2 = n.cross(t1).norm()
        val t3 = t2.cross(n)
        return (n * ct + t2 * (st * cos(phi)) + t3 * (st * sin(phi))).norm()
    }

    private fun spawnShards() {
        for (i in 0 until BIG + SMALL) {
            val big = i < BIG
            val cells = if (big) bigCells else smallCells
            val size = if (big) 0.07f + rnd.nextFloat() * 0.12f else 0.018f + rnd.nextFloat() * 0.03f
            val s = Shard(big, cells[rnd.nextInt(cells.size)], size, rnd.nextFloat())
            // chips come off a patch of wall about 30 cm around the hit
            val ox = (rnd.nextFloat() - 0.5f) * 0.4f
            val oy = (rnd.nextFloat() - 0.5f) * 0.4f
            val p = b.worldPos(IMPACT_LX + ox, IMPACT_LY + oy, WALL_Z - 0.02f)
            s.x = p.x; s.y = p.y; s.z = p.z
            val d = coneDir(if (big) 55f else 70f)
            val sp = (if (big) 0.9f + rnd.nextFloat() * 2.6f else 1.2f + rnd.nextFloat() * 3.6f)
            s.vx = d.x * sp; s.vy = d.y * sp + (rnd.nextFloat() - 0.2f) * 0.8f; s.vz = d.z * sp
            val spin = if (big) 9f else 16f
            s.wx = (rnd.nextFloat() - 0.5f) * spin; s.wy = (rnd.nextFloat() - 0.5f) * spin; s.wz = (rnd.nextFloat() - 0.5f) * spin
            // random start orientation
            val ax = rnd.nextFloat() - 0.5f; val ay = rnd.nextFloat() - 0.5f; val az = rnd.nextFloat() - 0.5f
            val al = sqrt(ax * ax + ay * ay + az * az).coerceAtLeast(1e-3f)
            val ang = rnd.nextFloat() * 6.2831853f
            s.qx = ax / al * sin(ang / 2); s.qy = ay / al * sin(ang / 2); s.qz = az / al * sin(ang / 2); s.qw = cos(ang / 2)
            // flat on the floor: the quad's normal (+z) must point up, i.e. rotate -90 deg about x, then a random yaw
            val yaw = rnd.nextFloat() * 6.2831853f
            val h = -0.7071068f; val cw = 0.7071068f   // -90 deg about x: (sin(-45), cos(-45))
            val sy = sin(yaw / 2); val cy = cos(yaw / 2)
            // q = qYaw * qX
            s.fqw = cy * cw; s.fqx = cy * h; s.fqy = sy * cw; s.fqz = -sy * h
            shards.add(s)
        }
    }

    private fun spawnDust() {
        for (i in 0 until CLOUDS) {
            val life = GunshotTimings.DUST_LIFE * (0.82f + 0.18f * rnd.nextFloat())
            val c = Puff(0.32f + rnd.nextFloat() * 0.3f, 1.3f + rnd.nextFloat() * 1.1f, 0.5f + rnd.nextFloat() * 0.3f, life,
                rnd.nextFloat() * 6.2831853f, (rnd.nextFloat() - 0.5f) * 0.6f, rnd.nextInt(3))
            val o = b.worldPos(IMPACT_LX + (rnd.nextFloat() - 0.5f) * 0.6f, IMPACT_LY + (rnd.nextFloat() - 0.5f) * 0.6f, WALL_Z - 0.05f)
            c.x = o.x; c.y = o.y; c.z = o.z
            val d = coneDir(80f)
            val sp = 0.6f + rnd.nextFloat() * 1.6f
            c.vx = d.x * sp; c.vy = d.y * sp * 0.6f + 0.12f; c.vz = d.z * sp
            puffs.add(c)
        }
        for (i in 0 until MOTES) {
            val m = Mote(0.02f + rnd.nextFloat() * 0.05f, GunshotTimings.DUST_LIFE * (0.6f + 0.4f * rnd.nextFloat()), rnd.nextFloat() * 50f)
            val o = b.worldPos(IMPACT_LX + (rnd.nextFloat() - 0.5f) * 0.9f, IMPACT_LY + (rnd.nextFloat() - 0.5f) * 0.9f, WALL_Z - 0.05f)
            m.x = o.x; m.y = o.y; m.z = o.z
            val d = coneDir(100f)
            val sp = 0.25f + rnd.nextFloat() * 1.7f
            m.vx = d.x * sp; m.vy = d.y * sp * 0.7f; m.vz = d.z * sp
            motes.add(m)
        }
    }

    // ---------------------------------------------------------------- simulation

    private fun step(dt: Float) {
        for (i in 0 until shards.size) stepShard(shards[i], dt)
        val t = age
        if (t >= GunshotTimings.DUST_LIFE) return   // clouds and motes have faded out, nothing left to move
        val dr = exp(-dt * 2.0f)
        for (i in 0 until puffs.size) {
            val c = puffs[i]
            c.vx *= dr; c.vz *= dr; c.vy = c.vy * dr + 0.03f * dt
            c.x += c.vx * dt; c.y += c.vy * dt; c.z += c.vz * dt
            if (confine(c.x, c.z)) { c.x = cx; c.z = cz }
        }
        val dm = exp(-dt * 1.4f)
        for (i in 0 until motes.size) {
            val m = motes[i]
            m.vx *= dm; m.vz *= dm; m.vy *= dm
            // slow turbulence, then a gentle sinking as the air calms
            val k = t * 0.9f + m.phase
            m.vx += (Noise.value(k, 1f) - 0.5f) * 0.5f * dt
            m.vz += (Noise.value(k, 6f) - 0.5f) * 0.5f * dt
            m.vy += (Noise.value(k, 3f) - 0.5f) * 0.3f * dt - 0.012f * dt * min(t, 3f)
            m.x += m.vx * dt; m.y += m.vy * dt; m.z += m.vz * dt
            val ry = restY(m.x, m.z) + 0.006f
            if (m.y < ry) { m.y = ry; m.vy = 0f }
            if (confine(m.x, m.z)) { m.x = cx; m.z = cz }
        }
    }

    /** Height of whatever lies on the floor at (wx, wz): the left room has floor planks 3.5 cm proud of the slab. */
    fun restY(wx: Float, wz: Float): Float {
        val dx = wx - b.ox; val dz = wz - b.oz
        val lx = dx * ax[0] + dz * ax[1]
        val lz = dx * ax[2] + dz * ax[3]
        val planks = lx < 0.85f && lx > -Building.HL + 0.2f && lz > -Building.HD + 0.15f && lz < Building.HD - 0.15f
        return floorY + (if (planks) 0.039f else 0.004f)
    }

    /**
     * Keeps particles inside the room they were born in: back wall and the partition on the right. Returns true and
     * leaves the corrected world position in (cx, cz) when the point had to move.
     */
    private fun confine(wx: Float, wz: Float): Boolean {
        val dx = wx - b.ox; val dz = wz - b.oz
        val lx = dx * ax[0] + dz * ax[1]
        val lz = dx * ax[2] + dz * ax[3]
        var x = lx; var z = lz
        if (z > WALL_Z - 0.01f) z = WALL_Z - 0.01f
        if (x > 0.86f && x < 1.2f && (z > 1.85f || z < 0.85f)) x = 0.86f
        if (x < -Building.HL + 0.15f) x = -Building.HL + 0.15f
        if (x == lx && z == lz) return false
        cx = b.ox + ax[0] * x + ax[2] * z
        cz = b.oz + ax[1] * x + ax[3] * z
        return true
    }

    private fun stepShard(s: Shard, dt: Float) {
        if (s.state == 2) return
        s.vy -= G * dt
        val drag = exp(-dt * (if (s.big) 0.25f else 0.9f))
        s.vx *= drag; s.vz *= drag
        s.x += s.vx * dt; s.y += s.vy * dt; s.z += s.vz * dt
        if (confine(s.x, s.z)) { s.vx *= -0.3f; s.vz *= -0.3f; s.x = cx; s.z = cz }
        val rest = restY(s.x, s.z)
        if (s.y <= rest) {
            s.y = rest
            if (s.state == 0) {
                if (abs(s.vy) > 0.7f) {
                    s.vy = -s.vy * 0.28f; s.vx *= 0.6f; s.vz *= 0.6f
                    s.wx *= 0.5f; s.wy *= 0.5f; s.wz *= 0.5f
                } else {
                    s.vy = 0f; s.state = 1
                }
            } else {
                s.vy = 0f
            }
        }
        if (s.state == 1) {
            val f = exp(-dt * 7f)
            s.vx *= f; s.vz *= f
            val k = 1f - exp(-dt * 12f)
            nlerpTo(s, k)
            s.wx = 0f; s.wy = 0f; s.wz = 0f
            val dot = abs(s.qx * s.fqx + s.qy * s.fqy + s.qz * s.fqz + s.qw * s.fqw)
            if (hypot(s.vx, s.vz) < 0.02f && dot > 0.9995f) {
                s.vx = 0f; s.vz = 0f; s.qx = s.fqx; s.qy = s.fqy; s.qz = s.fqz; s.qw = s.fqw
                s.state = 2
            }
        } else {
            // q += 0.5 * (0, w) * q * dt
            val hw = 0.5f * dt
            val nx = s.qx + hw * (s.wx * s.qw + s.wy * s.qz - s.wz * s.qy)
            val ny = s.qy + hw * (s.wy * s.qw + s.wz * s.qx - s.wx * s.qz)
            val nz = s.qz + hw * (s.wz * s.qw + s.wx * s.qy - s.wy * s.qx)
            val nw = s.qw + hw * (-s.wx * s.qx - s.wy * s.qy - s.wz * s.qz)
            val l = sqrt(nx * nx + ny * ny + nz * nz + nw * nw).coerceAtLeast(1e-6f)
            s.qx = nx / l; s.qy = ny / l; s.qz = nz / l; s.qw = nw / l
        }
    }

    private fun nlerpTo(s: Shard, k: Float) {
        val sign = if (s.qx * s.fqx + s.qy * s.fqy + s.qz * s.fqz + s.qw * s.fqw < 0f) -1f else 1f
        val x = s.qx + (s.fqx * sign - s.qx) * k
        val y = s.qy + (s.fqy * sign - s.qy) * k
        val z = s.qz + (s.fqz * sign - s.qz) * k
        val w = s.qw + (s.fqw * sign - s.qw) * k
        val l = sqrt(x * x + y * y + z * z + w * w).coerceAtLeast(1e-6f)
        s.qx = x / l; s.qy = y / l; s.qz = z / l; s.qw = w / l
    }

    // ---------------------------------------------------------------- render data

    /** Everything that is simulated at the same time; never above MAX_PARTICLES. */
    fun particleCount(): Int = shards.size + puffs.size + motes.size

    /** True while there is anything left to draw besides the permanent blood and plaster. */
    fun dustAlive(): Boolean = fired && age < GunshotTimings.DUST_LIFE

    /** Shard instances: 12 floats each: pos.xyz size | quat xyzw | cell seed 0 0. Returns the count. */
    fun shardData(out: FloatArray, big: Boolean): Int {
        var n = 0
        for (i in 0 until shards.size) {
            val s = shards[i]
            if (s.big != big) continue
            val o = n * 12
            if (o + 12 > out.size) break
            out[o] = s.x; out[o + 1] = s.y; out[o + 2] = s.z; out[o + 3] = s.size
            out[o + 4] = s.qx; out[o + 5] = s.qy; out[o + 6] = s.qz; out[o + 7] = s.qw
            out[o + 8] = s.cell.toFloat(); out[o + 9] = s.seed; out[o + 10] = 0f; out[o + 11] = 0f
            n++
        }
        return n
    }

    private val sortIdx = IntArray(CLOUDS)
    private val sortD = FloatArray(CLOUDS)

    /** Billboard instances: 8 floats each: pos.xyz size | angle alpha cell seed. Clouds are sorted back to front. */
    fun cloudData(out: FloatArray, camX: Float, camY: Float, camZ: Float): Int {
        if (!dustAlive()) return 0
        val cnt = puffs.size
        for (i in 0 until cnt) {
            val c = puffs[i]
            sortIdx[i] = i
            sortD[i] = (c.x - camX) * (c.x - camX) + (c.y - camY) * (c.y - camY) + (c.z - camZ) * (c.z - camZ)
        }
        // insertion sort, farthest first (8 elements, no allocation)
        for (i in 1 until cnt) {
            val ki = sortIdx[i]; val kd = sortD[i]
            var j = i - 1
            while (j >= 0 && sortD[j] < kd) { sortD[j + 1] = sortD[j]; sortIdx[j + 1] = sortIdx[j]; j-- }
            sortD[j + 1] = kd; sortIdx[j + 1] = ki
        }
        var n = 0
        for (k in 0 until cnt) {
            val i = sortIdx[k]
            val c = puffs[i]
            val u = (age / c.life).coerceIn(0f, 1f)
            val grow = 1f - (1f - u) * (1f - u)
            val size = lerp(c.size0, c.size1, grow)
            val fadeIn = smoothstep(0f, 0.06f, age)
            val fadeOut = 1f - smoothstep(0.35f, 1f, u)
            val a = c.a0 * fadeIn * fadeOut
            if (a <= 0.002f) continue
            val o = n * 8
            out[o] = c.x; out[o + 1] = c.y; out[o + 2] = c.z; out[o + 3] = size
            out[o + 4] = c.angle + c.spin * age; out[o + 5] = a; out[o + 6] = c.cell.toFloat(); out[o + 7] = i * 0.137f
            n++
        }
        return n
    }

    fun moteData(out: FloatArray): Int {
        if (!dustAlive()) return 0
        var n = 0
        for (i in 0 until motes.size) {
            val m = motes[i]
            val u = (age / m.life).coerceIn(0f, 1f)
            val a = smoothstep(0f, 0.04f, age) * (1f - smoothstep(0.5f, 1f, u))
            if (a <= 0.002f) continue
            val o = n * 8
            out[o] = m.x; out[o + 1] = m.y; out[o + 2] = m.z; out[o + 3] = m.size
            out[o + 4] = 0f; out[o + 5] = a; out[o + 6] = 0f; out[o + 7] = i * 0.071f
            n++
        }
        return n
    }
}
