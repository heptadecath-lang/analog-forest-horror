package dev.analogforest

import android.content.res.AssetManager
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Greenfield explosion module: CPU particles, instanced billboards,
 * pooled buffers, no per-frame allocation in update/draw.
 *
 * Engine contract (analog-forest-horror main 7ae5460):
 *  - Draw at the END of the HDR scene pass, like snow (VS_SNOW/FS_SNOW):
 *    blending on, depth test on, depth write OFF. Restore state after.
 *  - Camera: pass view-projection plus camera right/up world vectors
 *    (derive from Game.ex/ey/ez, fx/fy/fz, roll on the integration side).
 *  - No binary atlases: puff atlas and noise are baked on the GPU at
 *    startup (FxGl.bake). One particle model cools from fire into smoke.
 *  - Dynamic light: read [lightPos]/[lightColor]/[lightIntensity] after
 *    update() and feed FS_LIT lightUniforms on the integration side.
 *  - Camera feel: [shakeAmount] and [exposureBoost] are 0..1 hooks for
 *    Game camera/post; this module does not move the camera itself.
 */
class ExplosionSystem(private val cap: Int = ExplosionBudget.POOL_CAP) {

    // ---- particle pool (structure of arrays, allocated once) ----
    private val px = FloatArray(cap); private val py = FloatArray(cap); private val pz = FloatArray(cap)
    private val vx = FloatArray(cap); private val vy = FloatArray(cap); private val vz = FloatArray(cap)
    private val age = FloatArray(cap); private val life = FloatArray(cap)
    private val size0 = FloatArray(cap); private val size1 = FloatArray(cap)
    private val cr = FloatArray(cap) // albedo / tint
    private val alpha0 = FloatArray(cap)
    private val rot = FloatArray(cap); private val rotSpeed = FloatArray(cap)
    private val drag = FloatArray(cap); private val grav = FloatArray(cap) // +down, -buoyant
    private val seed = FloatArray(cap)
    private val kind = IntArray(cap) // 0 additive, 1 alpha, 2 debris(alpha+bounce)
    private val ptype = IntArray(cap) // 0 flash 1 fire 2 smoke 3 dust 4 spark 5 debris 6 sustained
    private val stretch = FloatArray(cap) // sizeY / sizeX
    private val temp0 = FloatArray(cap) // initial temperature, 0 = cold
    private val cool = FloatArray(cap) // temperature decay rate 1/s
    private val wind = FloatArray(cap) // how fast wind takes over, 1/s
    private var timeS = 0f
    /** Engine animates the turret node when this fires (x,y,z,vx,vy,vz,spin). */
    var onTurretEvent: ((Float,Float,Float,Float,Float,Float,Float)->Unit)? = null
    private var alive = 0

    // ---- active explosion scheduling (trigger-time allocation only) ----
    private class Active(
        val params: VehicleExplosionParams,
        val profile: ExplosionProfile,
        val x: Float, val y: Float, val z: Float, val yaw: Float,
        val surface: SurfaceType,
        val rng: Random,
    ) {
        var t = 0f
        var burstsLeft = 0
        var nextBurstAt = Float.MAX_VALUE
        var turretDone = false
        var turretAtStart = false
        var emberAcc = 0f
        var scorchAge = 0f
        var smokeAcc = 0f
        var deckAcc = 0f
        var emberFireAcc = 0f
        var flamesLit = false
        // flight of the tossed turret, mirrors ForestRenderer.updateTurret
        var trail = false
        var ox = 0f; var oy = 0f; var oz = 0f
        var tvx = 0f; var tvy = 0f; var tvz = 0f
        var trailAge = 0f
        var trailAcc = 0f
    }
    private val actives = ArrayList<Active>(4)

    // ---- integration hooks, refreshed in update() ----
    val lightPos = FloatArray(3)
    val lightColor = floatArrayOf(1f, 0.55f, 0.25f)
    var lightIntensity = 0f; private set
    /** Physical-ish falloff radius (m): attenuation = 1/(1+(d/r)^2). */
    var lightRadius = 18f; private set
    private var lightAge = 99f
    private var lightPeak = 0f
    var shakeAmount = 0f; private set
    var exposureBoost = 0f; private set

    // ---- GL ----
    private var program = 0
    private var vao = 0
    private var cornerVbo = 0
    private var instanceVbo = 0
    private val heat = FxHeat()
    private var uViewProj = 0; private var uRight = 0; private var uUp = 0; private var uTime = 0
    private var uCamPos = 0; private var uGroundY = 0
    /** Kept for the renderer contract; the atlas is now generated, not loaded. */
    var fireAtlasCols = 4; var fireAtlasRows = 4
    var smokeAtlasCols = 4; var smokeAtlasRows = 4
    private var groundY = 0f
    private var uLightPos = 0; private var uLightColor = 0; private var uLightI = 0; private var uLightR = 0
    private var puffTex = 0; private var noiseTex = 0
    private val instanceData: FloatBuffer =
        ByteBuffer.allocateDirect(cap * FLOATS_PER_INSTANCE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val sortKeys = LongArray(cap)

    fun init() {
        program = FxGl.program(FxShaders.PARTICLE_VS, FxShaders.PARTICLE_FS)
        uViewProj = GLES30.glGetUniformLocation(program, "uViewProj")
        uRight = GLES30.glGetUniformLocation(program, "uCamRight")
        uUp = GLES30.glGetUniformLocation(program, "uCamUp")
        uTime = GLES30.glGetUniformLocation(program, "uTime")
        uCamPos = GLES30.glGetUniformLocation(program, "uCamPos")
        uGroundY = GLES30.glGetUniformLocation(program, "uGroundY")
        uLightPos = GLES30.glGetUniformLocation(program, "uLightPos")
        uLightColor = GLES30.glGetUniformLocation(program, "uLightColor")
        uLightI = GLES30.glGetUniformLocation(program, "uLightIntensity")
        uLightR = GLES30.glGetUniformLocation(program, "uLightRadius")
        GLES30.glUseProgram(program)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uPuff"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uNoise"), 1)
        GLES30.glUseProgram(0)
        heat.init()

        val ids = IntArray(3)
        GLES30.glGenVertexArrays(1, ids, 0); vao = ids[0]
        GLES30.glGenBuffers(2, ids, 1); cornerVbo = ids[1]; instanceVbo = ids[2]

        GLES30.glBindVertexArray(vao)
        // location 0: quad corner (-0.5..0.5), two triangles
        val corners = floatArrayOf(
            -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f,
            -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f,
        )
        val cornerBuf = ByteBuffer.allocateDirect(corners.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        cornerBuf.put(corners).position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cornerVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, corners.size * 4, cornerBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)

        // instanced attributes, stride FLOATS_PER_INSTANCE
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, cap * FLOATS_PER_INSTANCE * 4, null, GLES30.GL_DYNAMIC_DRAW,
        )
        val stride = FLOATS_PER_INSTANCE * 4
        // loc1 center xyz; loc2 sizeX,sizeY,rot,alpha; loc3 temp,age,tint; loc4 seed,type
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 3, GLES30.GL_FLOAT, false, stride, 28)
        GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glEnableVertexAttribArray(4)
        GLES30.glVertexAttribPointer(4, 2, GLES30.GL_FLOAT, false, stride, 40)
        GLES30.glVertexAttribDivisor(4, 1)

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** Generates the FX textures on the GPU (no files needed in assets). */
    fun loadAtlases(assets: AssetManager) {
        val (puff, noise) = FxGl.bake()
        puffTex = puff
        noiseTex = noise
    }

    fun release() {
        if (program != 0) GLES30.glDeleteProgram(program)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(2, intArrayOf(cornerVbo, instanceVbo), 0)
        GLES30.glDeleteTextures(2, intArrayOf(puffTex, noiseTex), 0)
        heat.release()
        program = 0; vao = 0
    }

    /** Trigger at vehicle world position; yaw = vehicle heading, nose -Z at yaw 0. */
    fun trigger(
        params: VehicleExplosionParams,
        profile: ExplosionProfile,
        x: Float, y: Float, z: Float, yawRad: Float,
        surface: SurfaceType = SurfaceType.DRY_PACKED_DIRT,
        seedValue: Long = System.nanoTime(),
    ) {
        val a = Active(params, profile, x, y, z, yawRad, surface, Random(seedValue))
        actives.add(a)
        groundY = y
        a.turretAtStart = profile != ExplosionProfile.FUEL
        when (profile) {
            ExplosionProfile.FUEL -> spawnFuel(a)
            ExplosionProfile.AMMO -> scheduleCookOff(a, firstDelay = 0.15f)
            ExplosionProfile.FUEL_THEN_AMMO -> {
                spawnFuel(a)
                scheduleCookOff(
                    a,
                    firstDelay = lerp(
                        ExplosionTiming.COOK_OFF_FIRST_DELAY_MIN,
                        ExplosionTiming.COOK_OFF_FIRST_DELAY_MAX,
                        a.rng.nextFloat(),
                    ),
                )
            }
        }
        shakeAmount = 1f
        exposureBoost = 1f
    }

    private fun scheduleCookOff(a: Active, firstDelay: Float) {
        a.burstsLeft = a.params.cookOffBursts
        a.nextBurstAt = if (a.burstsLeft > 0) firstDelay else Float.MAX_VALUE
    }

    fun update(dtRaw: Float) {
        val dt = dtRaw.coerceIn(0f, 0.05f)
        timeS += dt
        // scheduled cook-off bursts
        var i = actives.size - 1
        while (i >= 0) {
            val a = actives[i]
            a.t += dt; a.scorchAge += dt
            if (a.t >= a.nextBurstAt && a.burstsLeft > 0) {
                spawnAmmoBurst(a)
                a.burstsLeft--
                shakeAmount = maxOf(shakeAmount, 0.45f)
                exposureBoost = maxOf(exposureBoost, 0.6f)
                a.nextBurstAt = if (a.burstsLeft > 0) {
                    a.t + lerp(
                        ExplosionTiming.COOK_OFF_INTERVAL_MIN,
                        ExplosionTiming.COOK_OFF_INTERVAL_MAX,
                        a.rng.nextFloat(),
                    )
                } else Float.MAX_VALUE
            }
            if (a.turretAtStart && a.params.turretEvent && !a.turretDone && a.t >= 0.05f) {
                a.turretDone = true
                val (tx, ty, tz) = anchorWorld(a, a.params.ammoAnchor)
                val r = a.rng
                tossTurret(a, tx, ty + 0.6f, tz, (r.nextFloat() - 0.5f) * 6f,
                    17f + r.nextFloat() * 4f, (r.nextFloat() - 0.5f) * 6f, 2.5f + r.nextFloat() * 2f)
            }
            updateTrail(a, dt)
            emitContinuous(a, dt)
            if (a.t > ExplosionTiming.FUEL_FIRE_LIFE && a.burstsLeft == 0) actives.removeAt(i)
            i--
        }
        // particles, swap-remove dead
        var n = 0
        while (n < alive) {
            age[n] += dt
            if (age[n] >= life[n]) {
                alive--
                copyParticle(alive, n)
                continue
            }
            if (age[n] < 0f) { n++; continue } // delayed birth
            val damp = expDamp(drag[n], dt)
            vx[n] *= damp; vz[n] *= damp
            vy[n] = vy[n] * damp - grav[n] * dt
            if (wind[n] > 0f) {
                // wind takes over with height, gusts give the column structure
                val k = wind[n] * dt
                val gust = sin(timeS * 0.9f + py[n] * 0.35f + seed[n] * 6f)
                vx[n] += (WIND_X + gust * 0.9f - vx[n]) * k
                vz[n] += (WIND_Z + gust * 0.5f - vz[n]) * k
            }
            px[n] += vx[n] * dt; py[n] += vy[n] * dt; pz[n] += vz[n] * dt
            if (kind[n] == KIND_DEBRIS && py[n] < 0.06f && vy[n] < 0f) {
                py[n] = 0.06f; vy[n] = -vy[n] * 0.35f // packed-dirt bounce
                vx[n] *= 0.6f; vz[n] *= 0.6f
            }
            rot[n] += rotSpeed[n] * dt
            n++
        }
        // hooks decay
        updateLight(dt)
        shakeAmount *= expDamp(7.0f, dt)
        exposureBoost *= expDamp(9.0f, dt)
    }

    /**
     * Heat haze first (distorts what is already in the buffer), then every
     * particle back to front. Call at the end of the HDR scene pass.
     */
    fun draw(viewProj: FloatArray, camRight: FloatArray, camUp: FloatArray, camPos: FloatArray) {
        if (program == 0) return
        updateHeat()
        heat.draw(viewProj, camPos, noiseTex, timeS)
        if (alive == 0) return
        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uViewProj, 1, false, viewProj, 0)
        GLES30.glUniform3fv(uRight, 1, camRight, 0)
        GLES30.glUniform3fv(uUp, 1, camUp, 0)
        GLES30.glUniform1f(uTime, timeS % 600f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, noiseTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, puffTex)
        GLES30.glUniform3fv(uCamPos, 1, camPos, 0)
        GLES30.glUniform1f(uGroundY, groundY)
        GLES30.glUniform3fv(uLightPos, 1, lightPos, 0)
        GLES30.glUniform3fv(uLightColor, 1, lightColor, 0)
        GLES30.glUniform1f(uLightI, lightIntensity)
        GLES30.glUniform1f(uLightR, lightRadius)
        GLES30.glBindVertexArray(vao)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDepthMask(false)
        // premultiplied "over": alpha=0 in the shader output means additive,
        // so fire and smoke sort together in ONE draw call
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawAll(camPos)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
        GLES30.glUseProgram(0)
    }

    /** Fills the instance buffer back to front; returns the instance count. */
    internal fun fillInstances(camPos: FloatArray, out: FloatBuffer): Int {
        var count = 0
        for (n in 0 until alive) {
            if (age[n] < 0f) continue
            val dx = px[n] - camPos[0]; val dy = py[n] - camPos[1]; val dz = pz[n] - camPos[2]
            val d = dx * dx + dy * dy + dz * dz
            // positive floats keep their order as raw bits
            sortKeys[count++] = (d.toRawBits().toLong() shl 32) or n.toLong()
        }
        java.util.Arrays.sort(sortKeys, 0, count)
        out.position(0)
        for (k in count - 1 downTo 0) {
            val n = sortKeys[k].toInt()
            val t = age[n]
            val f = t / life[n]
            var sx = lerp(size0[n], size1[n], easeOut(f))
            var sy = sx * stretch[n]
            var fade = 1f - ((f - 0.55f) / 0.45f).coerceIn(0f, 1f)
            val type = ptype[n]
            if (type == PT_FLAME) {
                // persistent tongue: grows in, breathes, leans, burns out
                val grow = (t / 1.1f).coerceAtMost(1f)
                val breathe = 1f + 0.13f * sin(timeS * (3.1f + seed[n] * 2.3f) + seed[n] * 20f) +
                    0.09f * sin(timeS * (7.7f + seed[n] * 3f))
                fade = ((life[n] - t) / 4f).coerceIn(0f, 1f)
                sx = size0[n] * (0.6f + 0.4f * grow)
                sy = size1[n] * grow * breathe * (0.45f + 0.55f * fade)
            } else if (type == PT_PUFF || type == PT_DUST) {
                if (temp0[n] < 0.6f) fade *= (t / 0.5f).coerceAtMost(1f)
            }
            out.put(px[n]); out.put(py[n]); out.put(pz[n])
            out.put(sx); out.put(sy); out.put(rot[n]); out.put(alpha0[n] * fade)
            out.put(temp0[n] * expDamp(cool[n], t)); out.put(f); out.put(cr[n])
            out.put(seed[n]); out.put(type.toFloat())
        }
        out.position(0)
        return count
    }

    private fun drawAll(camPos: FloatArray) {
        val count = fillInstances(camPos, instanceData)
        if (count == 0) return
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * FLOATS_PER_INSTANCE * 4, instanceData)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLES, 0, 6, count)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** Heat plumes of the newest actives; strength follows the burn phase. */
    private fun updateHeat() {
        var c = 0
        var i = actives.size - 1
        while (i >= 0 && c < FxHeat.MAX) {
            val a = actives[i--]
            val p = a.params
            if (a.profile == ExplosionProfile.AMMO && a.t < 0.15f) continue
            val burn = fireDuration(p)
            if (a.t >= burn) continue
            val s = heat.sources[c++]
            s.x = a.x; s.z = a.z
            if (a.t < 1.8f) {
                // flash and fireball: wide, violent distortion around the ball
                val k = 1f - a.t / 1.8f
                s.y = a.y + 0.5f
                s.width = p.fireballRadiusM * (1.8f + a.t)
                s.height = p.fireballRadiusM * (2.2f + a.t * 1.2f)
                s.amp = 0.22f + 0.55f * k
            } else {
                val k = ((burn - a.t) / 4f).coerceIn(0f, 1f)
                s.y = a.y + p.heightM * 0.7f
                s.width = p.widthM * 1.6f
                s.height = p.heightM * 3.2f
                s.amp = 0.22f * k
            }
        }
        heat.count = c
    }

    // ---- spawning ----

    private fun spawnFuel(a: Active) {
        val p = a.params; val r = a.rng
        val (fx, fy, fz) = anchorWorld(a, p.fuelAnchor)
        val radius = p.fireballRadiusM
        setLight(fx, fy + radius * 0.4f, fz, 6f + 6f * p.fuelWeight)
        // flash + white-yellow core for the first 0.15 s (additive glow)
        spawn(a.x, a.y + radius * 0.45f, a.z, 0f, 0f, 0f, ExplosionTiming.FLASH_LIFE,
            radius * 1.1f, radius * 2.3f, 0f, 0.82f, drag = 0f, grav = 0f,
            kind = KIND_ADDITIVE, rng = r, ptype = PT_GLOW, temp = 1f)
        spawn(a.x, a.y + radius * 0.55f, a.z, 0f, 9f, 0f, 0.32f,
            radius * 0.9f, radius * 1.5f, 0f, 0.9f, drag = 2f, grav = 0f,
            kind = KIND_ADDITIVE, rng = r, ptype = PT_GLOW, temp = 0.8f, stretch = 1.4f)
        // big white-yellow heart of the blast, low over the turret ring
        repeat(7) {
            val (dx, dy, dz) = randomDir(r, upBias = 0.6f)
            spawn(a.x + dx * 1.2f, a.y + radius * 0.35f + dy, a.z + dz * 1.2f,
                dx * 5f, 6f + dy * 6f, dz * 5f, 1.6f + r.nextFloat(),
                radius * 0.75f, radius * 1.15f, 0.04f, 0.92f, drag = 2.6f, grav = -1.5f,
                kind = KIND_ALPHA, rng = r, ptype = PT_PUFF, temp = 1.5f, cool = 1.5f)
        }
        spawnColumn(a, radius)
        spawnDustRing(a, strength = 1f)
        spawnSparks(a, fx, fy, fz, count = 90, speed = 16f)
        spawnDebris(a, fx, fy, fz, count = 46, speed = 15f)
        // sustained fire + smoke: see emitContinuous()
    }

    /**
     * Vertical fireball column, about 2.6 radii tall and under 1.3 wide: many
     * puffs whose travel (v0 / drag) spreads them evenly over the height.
     * Edge puffs start colder, so the rim reads orange and turns to smoke first.
     */
    private fun spawnColumn(a: Active, radius: Float) {
        val r = a.rng
        val top = radius * 2.6f
        val drag = 2.4f
        for (k in 0 until COLUMN_PUFFS) {
            val u = (k + r.nextFloat()) / COLUMN_PUFFS
            val edge = r.nextFloat()
            val ang = r.nextFloat() * 6.28318f
            val spread = radius * (0.10f + 0.46f * edge) * (0.55f + 0.7f * u)
            val dx = cos(ang) * spread; val dz = sin(ang) * spread
            val rise = 0.6f + u * top
            val s1 = radius * (0.50f + 0.34f * r.nextFloat()) * (0.75f + 0.45f * u)
            spawn(a.x + dx * 0.35f, a.y + 0.9f, a.z + dz * 0.35f,
                dx * 0.65f * drag, rise * drag, dz * 0.65f * drag,
                3.0f + r.nextFloat() * 3.2f,
                s1 * 0.35f, s1 * 1.25f, 0.035f + r.nextFloat() * 0.075f, 0.95f,
                drag = drag, grav = -0.9f - u * 1.6f, kind = KIND_ALPHA, rng = r, ptype = PT_PUFF,
                temp = 1.45f - 0.62f * edge - 0.12f * u,
                cool = 0.55f + edge * 0.9f + r.nextFloat() * 0.35f, wind = 0.22f * u,
                delay = u * 0.07f)
        }
    }

    /** Low expanding ring of soil dust around the hull. */
    private fun spawnDustRing(a: Active, strength: Float) {
        val r = a.rng; val s = a.surface
        val count = (ExplosionBudget.DUST * strength * s.dustAmount).toInt()
        val start = a.params.widthM * 0.6f
        for (k in 0 until count) {
            val ang = (k + r.nextFloat() * 0.8f) / count * 6.28318f
            val speed = 13f + r.nextFloat() * 6f
            spawn(a.x + cos(ang) * start, a.y + 0.55f, a.z + sin(ang) * start,
                cos(ang) * speed, 0.5f + r.nextFloat() * 0.9f, sin(ang) * speed,
                2.4f + r.nextFloat() * 2.2f, 1.8f, 5.4f + r.nextFloat() * 2.6f,
                0.2f, 0.85f * s.dustAmount.coerceAtLeast(0.6f),
                drag = 1.9f, grav = 0f, kind = KIND_ALPHA, rng = r, ptype = PT_DUST,
                stretch = 0.55f, wind = 0.12f)
        }
    }

    private fun spawnAmmoBurst(a: Active) {
        val p = a.params; val r = a.rng
        val (ax, ay, az) = anchorWorld(a, p.ammoAnchor)
        setLight(ax, ay + 1f, az, 4f + 5f * p.ammoWeight)
        spawn(ax, ay + 0.8f, az, 0f, 0f, 0f, 0.09f,
            p.widthM * 0.9f, p.widthM * 1.6f, 0f, 0.95f, drag = 0f, grav = 0f,
            kind = KIND_ADDITIVE, rng = r, ptype = PT_GLOW, temp = 1f)
        // hatch jet: narrow hot cone that breaks into dark clubs
        repeat(16) {
            val spread = 2.0f
            spawn(ax, ay + 0.3f, az,
                (r.nextFloat() - 0.5f) * 2f * spread, 9f + r.nextFloat() * 14f,
                (r.nextFloat() - 0.5f) * 2f * spread,
                0.7f + r.nextFloat() * 1.3f,
                0.6f + r.nextFloat() * 0.5f, 1.8f + r.nextFloat() * 1.6f,
                0.04f + r.nextFloat() * 0.05f, 0.9f, drag = 1.6f, grav = -1.6f, kind = KIND_ALPHA,
                rng = r, ptype = PT_PUFF, temp = 1.0f + r.nextFloat() * 0.35f,
                cool = 1.4f + r.nextFloat(), stretch = 1.25f)
        }
        spawnSparks(a, ax, ay, az, count = 115, speed = 27f, upCone = true)
        spawnDebris(a, ax, ay, az, count = 28, speed = 21f)
        if (p.turretEvent && !a.turretDone && a.burstsLeft <= p.cookOffBursts / 2) {
            a.turretDone = true
            tossTurret(a, ax, ay + 0.6f, az, (r.nextFloat() - 0.5f) * 6f,
                13f + r.nextFloat() * 5f, (r.nextFloat() - 0.5f) * 6f, 2.5f + r.nextFloat() * 2f)
            spawnDebris(a, ax, ay + 0.6f, az, count = 30, speed = 22f)
        }
    }

    private fun tossTurret(
        a: Active, x: Float, y: Float, z: Float,
        vx0: Float, vy0: Float, vz0: Float, spin: Float,
    ) {
        onTurretEvent?.invoke(x, y, z, vx0, vy0, vz0, spin)
        // the engine tosses a given turret only once; trail only the first toss
        if (actives.any { it !== a && it.trail && it.x == a.x && it.z == a.z }) return
        a.trail = true; a.trailAge = 0f
        a.ox = 0f; a.oy = 0f; a.oz = 0f
        a.tvx = vx0; a.tvy = vy0; a.tvz = vz0
    }

    /** Smoke and fire shed by the flying turret. */
    private fun updateTrail(a: Active, dt: Float) {
        if (!a.trail || a.trailAge > TRAIL_TIME) return
        a.trailAge += dt
        a.tvy -= 9.81f * dt
        val px0 = a.ox; val py0 = a.oy; val pz0 = a.oz
        a.ox += a.tvx * dt; a.oy += a.tvy * dt; a.oz += a.tvz * dt
        if (a.oy < -1.2f && a.tvy < 0f) { a.trailAge = TRAIL_TIME + 1f; return }
        a.trailAcc += dt * 34f
        val count = a.trailAcc.toInt()
        a.trailAcc -= count
        val r = a.rng
        for (k in 0 until count) {
            val f = (k + 1f) / count
            val x = a.x + lerp(px0, a.ox, f)
            val y = a.y + TURRET_PIVOT + lerp(py0, a.oy, f)
            val z = a.z + lerp(pz0, a.oz, f)
            spawn(x + (r.nextFloat() - 0.5f) * 0.5f, y, z + (r.nextFloat() - 0.5f) * 0.5f,
                (r.nextFloat() - 0.5f) * 0.8f, 0.5f + r.nextFloat(), (r.nextFloat() - 0.5f) * 0.8f,
                2.2f + r.nextFloat() * 1.6f, 0.7f, 2.2f + r.nextFloat(),
                0.05f + r.nextFloat() * 0.06f, 0.72f, drag = 1f, grav = -0.5f, kind = KIND_ALPHA,
                rng = r, ptype = PT_PUFF, temp = 0.95f, cool = 3.2f, wind = 0.3f)
        }
    }

    private fun spawnSparks(a: Active, x: Float, y: Float, z: Float, count: Int, speed: Float, upCone: Boolean = false) {
        val r = a.rng
        repeat(count) {
            val (dx, dy, dz) = randomDir(r, upBias = if (upCone) 1.4f else 0.35f)
            val sp = speed * (0.35f + r.nextFloat() * 0.85f)
            spawn(x, y, z, dx * sp, dy * sp + 3f, dz * sp,
                0.35f + r.nextFloat() * (ExplosionTiming.SPARK_LIFE - 0.35f),
                0.10f + r.nextFloat() * 0.10f, 0.03f, 0f, 1f, drag = 0.9f, grav = 9.81f, kind = KIND_ADDITIVE, rng = r, ptype = PT_SPARK)
        }
    }

    private fun spawnDebris(a: Active, x: Float, y: Float, z: Float, count: Int, speed: Float) {
        val r = a.rng
        repeat(count) {
            val (dx, dy, dz) = randomDir(r, upBias = 0.75f)
            val sp = speed * (0.3f + r.nextFloat() * 0.9f)
            val shade = 0.02f + r.nextFloat() * 0.06f
            spawn(x, y, z, dx * sp, dy * sp + 4f, dz * sp,
                1.2f + r.nextFloat() * (ExplosionTiming.DEBRIS_LIFE - 1.2f),
                0.16f + r.nextFloat() * 0.38f, 0.16f + r.nextFloat() * 0.38f,
                shade, 1f,
                drag = 0.22f, grav = 9.81f, kind = KIND_DEBRIS, rng = r, ptype = PT_DEBRIS)
        }
    }

    private fun fireDuration(p: VehicleExplosionParams) =
        ExplosionTiming.FUEL_FIRE_LIFE * (0.30f + 0.70f * p.fuelWeight)

    /** Spawn relative to the hull: dx to the side, dz along the length. */
    private fun hull(a: Active, dx: Float, dz: Float, out: FloatArray) {
        val c = cos(a.yaw); val s = sin(a.yaw)
        out[0] = a.x + dx * c - dz * s
        out[1] = a.z + dx * s + dz * c
    }

    private val hullPos = FloatArray(2)

    /** One tongue of flame; [height] in metres, lives as long as the fuel fire. */
    private fun flame(a: Active, dx: Float, y: Float, dz: Float, width: Float, height: Float, temp: Float) {
        hull(a, dx, dz, hullPos)
        spawn(hullPos[0], a.y + y, hullPos[1], 0f, 0f, 0f, fireDuration(a.params) - a.t,
            width * 1.35f, height * 1.5f, 0f, 0.92f, drag = 0f, grav = 0f, kind = KIND_ALPHA, rng = a.rng,
            ptype = PT_FLAME, temp = temp, delay = a.rng.nextFloat() * 0.35f)
    }

    /** Separate fire seats: turret ring, engine deck, hatch, burning fuel on the ground. */
    private fun lightFlames(a: Active) {
        val p = a.params; val r = a.rng
        val h = p.heightM; val l = p.lengthM; val w = p.widthM
        // turret ring: the tall tongues, 1.5-2 hull heights
        flame(a, 0.0f, h * 0.62f, -l * 0.05f, w * 0.52f, h * 2.0f, 1.05f)
        flame(a, -w * 0.20f, h * 0.60f, 0.0f, w * 0.36f, h * 1.55f, 1.0f)
        flame(a, w * 0.22f, h * 0.60f, -l * 0.09f, w * 0.34f, h * 1.65f, 0.98f)
        flame(a, 0.1f, h * 0.60f, -l * 0.02f, w * 0.75f, h * 0.9f, 1.1f)
        // engine deck
        for (i in -1..1) {
            flame(a, i * w * 0.24f, h * 0.55f, l * (0.29f + r.nextFloat() * 0.06f),
                w * 0.30f, h * (0.65f + r.nextFloat() * 0.45f), 0.95f)
        }
        // driver hatch
        flame(a, -w * 0.12f, h * 0.55f, -l * 0.30f, w * 0.20f, h * 0.55f, 0.9f)
        // separate puddles of burning fuel beside the hull
        val pools = floatArrayOf(0.72f, 0.18f, -0.78f, 0.34f, 0.90f, -0.33f)
        for (i in 0 until 3) {
            val dx = pools[i * 2] * w
            val dz = pools[i * 2 + 1] * l
            flame(a, dx, 0.02f, dz, 0.9f, 1.0f + r.nextFloat() * 0.7f, 0.95f)
            flame(a, dx + 0.45f, 0.02f, dz + 0.3f, 0.6f, 0.55f + r.nextFloat() * 0.4f, 0.9f)
        }
    }

    /** Grey-black billow from the fire; wind shears it, shades vary puff to puff. */
    private fun sootPuff(a: Active, x: Float, y: Float, z: Float, size: Float, alpha: Float) {
        val r = a.rng
        spawn(x + (r.nextFloat() - 0.5f) * 1.4f, y + r.nextFloat(), z + (r.nextFloat() - 0.5f) * 1.4f,
            (r.nextFloat() - 0.5f) * 1.6f, 3.0f + r.nextFloat() * 1.8f, (r.nextFloat() - 0.5f) * 1.6f,
            7.5f + r.nextFloat() * 4f, size * (0.45f + r.nextFloat() * 0.3f),
            size * (2.1f + r.nextFloat() * 1.3f),
            0.022f + r.nextFloat() * r.nextFloat() * 0.13f, alpha * (0.75f + r.nextFloat() * 0.35f),
            drag = 0.22f, grav = -0.5f, kind = KIND_ALPHA, rng = r, ptype = PT_PUFF,
            temp = 0.34f, cool = 2.4f, wind = 0.28f)
    }

    /** Continuous emission: fire seats once, then smoke, embers, hatch sparks. */
    private fun emitContinuous(a: Active, dt: Float) {
        if (a.burstsLeft > 0) {
            // hatch embers/flame licks between bursts so cook-off never
            // reads empty between secondary explosions
            a.emberAcc += dt * 14f
            val (ax, ay, az) = anchorWorld(a, a.params.ammoAnchor)
            while (a.emberAcc >= 1f) {
                a.emberAcc -= 1f
                spawnSparks(a, ax, ay, az, count = 3, speed = 13f, upCone = true)
            }
        }
        val p = a.params; val r = a.rng
        if (a.t < 0.3f || a.t > fireDuration(p)) return
        if (a.profile == ExplosionProfile.AMMO && a.burstsLeft == p.cookOffBursts) return
        if (!a.flamesLit) { a.flamesLit = true; lightFlames(a) }
        val strength = ((fireDuration(p) - a.t) / 4f).coerceIn(0f, 1f) * (0.5f + 0.5f * p.fuelWeight)
        a.smokeAcc += dt * 7.5f * strength
        while (a.smokeAcc >= 1f) {
            a.smokeAcc -= 1f
            hull(a, 0f, -p.lengthM * 0.05f, hullPos)
            sootPuff(a, hullPos[0], a.y + p.heightM * 1.9f, hullPos[1], p.widthM * 0.72f, 0.50f)
        }
        a.deckAcc += dt * 3.0f * strength
        while (a.deckAcc >= 1f) {
            a.deckAcc -= 1f
            hull(a, 0f, p.lengthM * 0.32f, hullPos)
            sootPuff(a, hullPos[0], a.y + p.heightM * 1.1f, hullPos[1], p.widthM * 0.5f, 0.36f)
        }
        a.emberFireAcc += dt * 7f * strength
        while (a.emberFireAcc >= 1f) {
            a.emberFireAcc -= 1f
            spawn(a.x + (r.nextFloat() - 0.5f) * p.widthM, a.y + p.heightM,
                a.z + (r.nextFloat() - 0.5f) * p.widthM,
                (r.nextFloat() - 0.5f) * 2f, 3f + r.nextFloat() * 4f, (r.nextFloat() - 0.5f) * 2f,
                0.8f + r.nextFloat(), 0.09f, 0.04f, 0f, 1f, drag = 0.8f, grav = -0.6f,
                kind = KIND_ADDITIVE, rng = r, ptype = PT_SPARK, wind = 0.4f)
        }
    }

    // ---- helpers ----

    private fun spawn(
        x: Float, y: Float, z: Float, vx0: Float, vy0: Float, vz0: Float,
        lifeS: Float, s0: Float, s1: Float,
        tint: Float, a0: Float,
        drag: Float, grav: Float, kind: Int, rng: Random,
        ptype: Int, stretch: Float = 1f,
        temp: Float = 0f, cool: Float = 0f, wind: Float = 0f, delay: Float = 0f,
    ) {
        if (alive >= cap) return
        val n = alive++
        px[n] = x; py[n] = y; pz[n] = z
        vx[n] = vx0; vy[n] = vy0; vz[n] = vz0
        age[n] = -delay; life[n] = lifeS
        size0[n] = s0; size1[n] = s1
        cr[n] = tint; alpha0[n] = a0
        rot[n] = rng.nextFloat() * 6.28318f
        rotSpeed[n] = (rng.nextFloat() - 0.5f) * 1.6f
        this.drag[n] = drag; this.grav[n] = grav
        seed[n] = rng.nextFloat()
        this.kind[n] = kind; this.ptype[n] = ptype; this.stretch[n] = stretch
        temp0[n] = temp; this.cool[n] = cool; this.wind[n] = wind
    }

    private fun copyParticle(from: Int, to: Int) {
        if (from == to) return
        px[to] = px[from]; py[to] = py[from]; pz[to] = pz[from]
        vx[to] = vx[from]; vy[to] = vy[from]; vz[to] = vz[from]
        age[to] = age[from]; life[to] = life[from]
        size0[to] = size0[from]; size1[to] = size1[from]
        cr[to] = cr[from]
        alpha0[to] = alpha0[from]; rot[to] = rot[from]; rotSpeed[to] = rotSpeed[from]
        drag[to] = drag[from]; grav[to] = grav[from]; seed[to] = seed[from]
        kind[to] = kind[from]; ptype[to] = ptype[from]; stretch[to] = stretch[from]
        temp0[to] = temp0[from]; cool[to] = cool[from]; wind[to] = wind[from]
    }

    private fun anchorWorld(a: Active, anchor: FloatArray): Triple<Float, Float, Float> {
        val c = cos(a.yaw); val s = sin(a.yaw)
        val lx = anchor[0]; val lz = anchor[2]
        return Triple(a.x + lx * c - lz * s, a.y + anchor[1], a.z + lx * s + lz * c)
    }

    private fun setLight(x: Float, y: Float, z: Float, intensity: Float) {
        lightPos[0] = x; lightPos[1] = y; lightPos[2] = z
        lightPeak = maxOf(lightPeak, intensity)
        lightIntensity = lightPeak
        lightAge = 0f
        lightRadius = 14f + intensity * 1.6f
    }

    /**
     * Explosion light model (Harry: realism through light).
     * Phase color: white flash (0-0.09s) -> yellow-orange fireball
     * (0.09-0.8s) -> deep orange/red burning (>0.8s, flickering).
     * Intensity: fast attack, exp decay to a burning floor while any
     * fuel fire / cook-off is active, then out. Flicker is value noise
     * on time, stronger in the burning phase.
     */
    private fun updateLight(dt: Float) {
        lightAge += dt
        val burning = actives.any {
            it.t > 0.7f && it.t < ExplosionTiming.FUEL_FIRE_LIFE *
                (0.30f + 0.70f * it.params.fuelWeight)
        }
        val floor = if (burning) 1.35f else 0f
        val decayed = lightPeak * expDamp(2.9f, lightAge)
        val flickerAmp = if (lightAge > 0.8f) 0.22f else 0.06f
        val flicker = 1f + flickerAmp *
            (sin(timeS * 37f) * 0.5f + sin(timeS * 61f + 1.7f) * 0.5f)
        lightIntensity = maxOf(decayed, floor) * flicker
        if (lightAge > 2f) lightPeak = maxOf(lightPeak * expDamp(0.8f, dt), floor)
        // color temperature by phase
        val t = lightAge
        when {
            t < 0.09f -> { lightColor[0] = 1f; lightColor[1] = 0.94f; lightColor[2] = 0.82f }
            t < 0.8f -> {
                val f = (t - 0.09f) / 0.71f
                lightColor[0] = 1f
                lightColor[1] = 0.94f - 0.42f * f
                lightColor[2] = 0.82f - 0.68f * f
            }
            else -> { lightColor[0] = 1f; lightColor[1] = 0.42f; lightColor[2] = 0.12f }
        }
    }

    private fun randomDir(r: Random, upBias: Float): Triple<Float, Float, Float> {
        var x = r.nextFloat() * 2f - 1f
        var y = r.nextFloat() * 2f - 1f + upBias
        var z = r.nextFloat() * 2f - 1f
        val len = sqrt(x * x + y * y + z * z).coerceAtLeast(0.001f)
        x /= len; y /= len; z /= len
        return Triple(x, y, z)
    }

    companion object {
        private const val KIND_ADDITIVE = 0
        private const val KIND_ALPHA = 1
        private const val KIND_DEBRIS = 2
        private const val FLOATS_PER_INSTANCE = 12
        // shader types, see FxShaders.PARTICLE_VS
        private const val PT_PUFF = 0
        private const val PT_DUST = 1
        private const val PT_FLAME = 2
        private const val PT_SPARK = 3
        private const val PT_DEBRIS = 4
        private const val PT_GLOW = 5
        private const val COLUMN_PUFFS = 96
        private const val TRAIL_TIME = 3.2f
        private const val TURRET_PIVOT = 1.85f
        private const val WIND_X = 2.2f
        private const val WIND_Z = 0.7f

        private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f
        private fun easeOut(f: Float) = 1f - (1f - f) * (1f - f)
        private fun expDamp(k: Float, dt: Float): Float =
            kotlin.math.exp(-k * dt)
    }
}
