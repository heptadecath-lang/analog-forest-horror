package dev.analogforest

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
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
 *  - No flipbook atlas in v1: soft procedural billboards, because
 *    Textures.readImage forces alpha=255. Atlas loader is a follow-up.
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
    private val cr = FloatArray(cap); private val cg = FloatArray(cap); private val cb = FloatArray(cap)
    private val alpha0 = FloatArray(cap)
    private val rot = FloatArray(cap); private val rotSpeed = FloatArray(cap)
    private val drag = FloatArray(cap); private val grav = FloatArray(cap) // +down, -buoyant
    private val seed = FloatArray(cap)
    private val kind = IntArray(cap) // 0 additive, 1 alpha, 2 debris(alpha+bounce)
    private val ptype = IntArray(cap) // 0 flash 1 fire 2 smoke 3 dust 4 spark 5 debris 6 sustained
    private val stretch = FloatArray(cap) // vertical elongation (flame tongues)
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
        var emitAcc = 0f
        var smokeAcc = 0f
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
    private var uViewProj = 0; private var uRight = 0; private var uUp = 0; private var uTime = 0
    private var uFireAtlas = 0; private var uSmokeAtlas = 0
    var fireAtlasCols = 8; var fireAtlasRows = 8
    private var uFireGrid = 0
    private var uSmokeGrid = 0; private var uCamPos = 0; private var uGroundY = 0
    var smokeAtlasCols = 8; var smokeAtlasRows = 8
    private var groundY = 0f
    private var uLightPos = 0; private var uLightColor = 0; private var uLightI = 0; private var uLightR = 0
    private var fireTex = 0; private var smokeTex = 0
    private val instanceData: FloatBuffer =
        ByteBuffer.allocateDirect(cap * FLOATS_PER_INSTANCE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val sortIdx = IntArray(cap)
    private val dist2 = FloatArray(cap)

    fun init() {
        program = buildProgram(VS, FS)
        uViewProj = GLES30.glGetUniformLocation(program, "uViewProj")
        uRight = GLES30.glGetUniformLocation(program, "uCamRight")
        uUp = GLES30.glGetUniformLocation(program, "uCamUp")
        uTime = GLES30.glGetUniformLocation(program, "uTime")
        uFireAtlas = GLES30.glGetUniformLocation(program, "uFireAtlas")
        uSmokeAtlas = GLES30.glGetUniformLocation(program, "uSmokeAtlas")
        uFireGrid = GLES30.glGetUniformLocation(program, "uFireGrid")
        uSmokeGrid = GLES30.glGetUniformLocation(program, "uSmokeGrid")
        uCamPos = GLES30.glGetUniformLocation(program, "uCamPos")
        uGroundY = GLES30.glGetUniformLocation(program, "uGroundY")
        uLightPos = GLES30.glGetUniformLocation(program, "uLightPos")
        uLightColor = GLES30.glGetUniformLocation(program, "uLightColor")
        uLightI = GLES30.glGetUniformLocation(program, "uLightIntensity")
        uLightR = GLES30.glGetUniformLocation(program, "uLightRadius")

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
        // loc1 center xyz; loc2 sizeX,sizeY,rot,alpha; loc3 color rgb; loc4 seed,heat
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

    /** Alpha-preserving flipbook loader (Textures.readImage forces alpha=255).
     *  Atlases: assets/tex/explosion_fire.png, explosion_smoke.png,
     *  each 2048x1024, 8x4 frames of 256px, frame = particle age fraction. */
    fun loadAtlases(assets: AssetManager) {
        fireTex = loadPng(assets, "tex/explosion_fire.png")
        smokeTex = loadPng(assets, "tex/explosion_smoke.png")
    }

    private fun loadPng(assets: AssetManager, path: String): Int {
        // premultiplied on purpose: the shader and blend func expect it
        val opts = BitmapFactory.Options().apply { inPremultiplied = true; inScaled = false }
        val bmp = assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return 0
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        bmp.recycle()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    fun release() {
        if (program != 0) GLES30.glDeleteProgram(program)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(2, intArrayOf(cornerVbo, instanceVbo), 0)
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
                onTurretEvent?.invoke(tx, ty + 0.6f, tz,
                    (r.nextFloat() - 0.5f) * 6f, 17f + r.nextFloat() * 4f,
                    (r.nextFloat() - 0.5f) * 6f, 2.5f + r.nextFloat() * 2f)
            }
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
            val damp = expDamp(drag[n], dt)
            vx[n] *= damp; vz[n] *= damp
            vy[n] = vy[n] * damp - grav[n] * dt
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
     * Draw scorch decals, then alpha group back-to-front, then additive.
     * Call at end of HDR scene pass. Restores blend/depth-write state off/on
     * as documented; caller owns the rest of the state.
     */
    fun draw(viewProj: FloatArray, camRight: FloatArray, camUp: FloatArray, camPos: FloatArray) {
        if (program == 0) return
        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uViewProj, 1, false, viewProj, 0)
        GLES30.glUniform3fv(uRight, 1, camRight, 0)
        GLES30.glUniform3fv(uUp, 1, camUp, 0)
        GLES30.glUniform1f(uTime, timeS)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fireTex)
        GLES30.glUniform1i(uFireAtlas, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, smokeTex)
        GLES30.glUniform1i(uSmokeAtlas, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform2f(uFireGrid, fireAtlasCols.toFloat(), fireAtlasRows.toFloat())
        GLES30.glUniform2f(uSmokeGrid, smokeAtlasCols.toFloat(), smokeAtlasRows.toFloat())
        GLES30.glUniform3fv(uCamPos, 1, camPos, 0)
        GLES30.glUniform1f(uGroundY, groundY)
        GLES30.glUniform3fv(uLightPos, 1, lightPos, 0)
        GLES30.glUniform3fv(uLightColor, 1, lightColor, 0)
        GLES30.glUniform1f(uLightI, lightIntensity)
        GLES30.glUniform1f(uLightR, lightRadius)
        GLES30.glBindVertexArray(vao)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)
        // premultiplied "over": alpha=0 in the shader output means additive,
        // so flash/sparks sort together with smoke in ONE draw call
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawAll(camPos)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
        GLES30.glUseProgram(0)
    }

    private fun drawAll(camPos: FloatArray) {
        var count = 0
        for (n in 0 until alive) {
            sortIdx[count] = n
            val dx = px[n] - camPos[0]; val dy = py[n] - camPos[1]; val dz = pz[n] - camPos[2]
            dist2[count] = dx * dx + dy * dy + dz * dz
            count++
        }
        if (count == 0) return
        sortByDistDesc(count)
        instanceData.position(0)
        for (k in 0 until count) {
            val n = sortIdx[k]
            val f = age[n] / life[n]
            val size = lerp(size0[n], size1[n], easeOut(f))
            val instant = ptype[n] == PT_FLASH || ptype[n] == PT_COLUMN
            val fadeIn = if (instant) 1f else (f / 0.06f).coerceAtMost(1f)
            val fadeOut = 1f - ((f - 0.55f) / 0.45f).coerceIn(0f, 1f)
            // heat encoding: fire/sustained 0..1, spark 2, smoke -(1+f),
            // dust -(3+f), debris/flash -5 (procedural)
            val heat = when (ptype[n]) {
                PT_FIRE, PT_SUSTAINED -> f
                PT_COLUMN -> 3f + columnFrame(age[n]) / 64f
                PT_SPARK -> 2f
                PT_FLASH -> 2f
                PT_SMOKE -> -(1f + f)
                PT_DUST -> -(3f + f)
                else -> -5f
            }
            instanceData.put(px[n]); instanceData.put(py[n]); instanceData.put(pz[n])
            instanceData.put(size); instanceData.put(size * stretch[n]); instanceData.put(rot[n])
            instanceData.put(alpha0[n] * fadeIn * fadeOut)
            instanceData.put(cr[n]); instanceData.put(cg[n]); instanceData.put(cb[n])
            instanceData.put(seed[n]); instanceData.put(heat)
        }
        instanceData.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * FLOATS_PER_INSTANCE * 4, instanceData)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLES, 0, 6, count)
    }

    /** Time -> frame of the attached 8x8 bake. Frames 27+ are near-black dome, unused. */
    private fun columnFrame(t: Float): Float = when {
        t < 0.15f -> t / 0.15f * 3f
        t < 0.50f -> 3f + (t - 0.15f) / 0.35f * 9f
        t < 1.00f -> 12f + (t - 0.50f) / 0.50f * 8f
        else -> (20f + (t - 1.00f) / 0.40f * 4f).coerceAtMost(24f)
    }

    // ---- spawning ----

    private fun spawnFuel(a: Active) {
        val p = a.params; val r = a.rng
        val (fx, fy, fz) = anchorWorld(a, p.fuelAnchor)
        val radius = p.fireballRadiusM
        setLight(fx, fy + radius * 0.4f, fz, 6f + 6f * p.fuelWeight)
        // flash (additive, HDR > 1)
        repeat(ExplosionBudget.FLASH) {
            spawn(fx, fy + radius * 0.35f, fz, 0f, 0f, 0f, ExplosionTiming.FLASH_LIFE,
                radius * 0.55f, radius * 1.0f, 2.2f, 1.4f, 0.5f, 0.9f,
                drag = 0f, grav = 0f, kind = KIND_ADDITIVE, rng = r, ptype = PT_FLASH)
        }
        // v5: whole-sprite column — one tall billboard plays the baked
        // flipbook as a single explosion (reference: vertical column,
        // large white-yellow core). Round particles alone read as dome.
        spawn(fx, a.y, fz, 0f, 1.1f, 0f, 1.40f,
            radius * 1.35f, radius * 1.90f, 1f, 1f, 1f, 0.97f,
            drag = 0.6f, grav = -1.2f, kind = KIND_ALPHA, rng = r,
            ptype = PT_COLUMN, stretch = 1.75f)
        // rolling fireball filler (alpha, buoyant, strong drag) — v5:
        // reduced, texture/billow detail around the column sprite
        val fireCount = (ExplosionBudget.FIRE * (0.4f + 0.6f * p.fuelWeight) * 0.35f).toInt()
        repeat(fireCount) {
            val (dx, dy, dz) = randomDir(r, upBias = 0.55f)
            val speed = (2.5f + r.nextFloat() * 6.5f) * (0.6f + p.fuelWeight)
            spawn(fx + dx * radius * 0.25f, fy + dy * radius * 0.2f, fz + dz * radius * 0.25f,
                dx * speed, dy * speed + 2.2f, dz * speed,
                0.40f + r.nextFloat() * 0.75f,
                radius * (0.42f + r.nextFloat() * 0.34f), radius * (0.72f + r.nextFloat() * 0.42f),
                1f, 1f, 1f, 0.50f, drag = 3.2f, grav = -4.6f, kind = KIND_ALPHA, rng = r,
                ptype = PT_FIRE, stretch = 1.15f + r.nextFloat() * 0.5f)
        }
        spawnSmoke(a, fx, fy, fz, strength = 0.5f + 0.5f * p.fuelWeight)
        spawnDust(a, fx, a.y + 0.15f, fz, strength = 1f)
        spawnSparks(a, fx, fy, fz, count = 90, speed = 16f)
        spawnDebris(a, fx, fy, fz, count = 46, speed = 15f)
        // sustained fire + smoke now emit continuously in update()
    }

    private fun spawnAmmoBurst(a: Active) {
        val p = a.params; val r = a.rng
        val (ax, ay, az) = anchorWorld(a, p.ammoAnchor)
        setLight(ax, ay + 1f, az, 4f + 5f * p.ammoWeight)
        repeat(2) {
            spawn(ax, ay, az, 0f, 0f, 0f, 0.06f,
                p.widthM * 0.5f, p.widthM * 1.0f, 5f, 3.4f, 1.8f, 0.9f,
                drag = 0f, grav = 0f, kind = KIND_ADDITIVE, rng = r, ptype = PT_FLASH)
        }
        // hatch flame jet: narrow up-cone
        repeat(72) {
            val spread = 0.32f
            spawn(ax, ay, az,
                (r.nextFloat() - 0.5f) * 2f * spread * 7f,
                7f + r.nextFloat() * 8f,
                (r.nextFloat() - 0.5f) * 2f * spread * 7f,
                0.30f + r.nextFloat() * 0.55f,
                1.1f + r.nextFloat() * 1.2f, 2.4f + r.nextFloat() * 2.0f,
                1f, 1f, 1f, 0.62f, drag = 1.8f, grav = -2.6f, kind = KIND_ALPHA, rng = r,
                ptype = PT_FIRE, stretch = 1.9f + r.nextFloat() * 0.9f)
        }
        // glowing rounds fountain (additive sparks, full gravity)
        spawnSparks(a, ax, ay, az, count = 115, speed = 27f, upCone = true)
        spawnDebris(a, ax, ay, az, count = 28, speed = 21f)
        spawnSmoke(a, ax, ay, az, strength = 0.35f)
        if (p.turretEvent && !a.turretDone && a.burstsLeft <= p.cookOffBursts / 2) {
            a.turretDone = true
            // Turret flies as a separate object (reference 1): engine
            // animates the turret node; debris burst marks the separation.
            onTurretEvent?.invoke(ax, ay + 0.6f, az,
                (r.nextFloat() - 0.5f) * 6f, 13f + r.nextFloat() * 5f,
                (r.nextFloat() - 0.5f) * 6f, 2.5f + r.nextFloat() * 2f)
            spawnDebris(a, ax, ay + 0.6f, az, count = 30, speed = 22f)
            // large debris chunks minimum if engine has no turret node toss
            repeat(9) {
                val (dx, dy, dz) = randomDir(r, upBias = 1.1f)
                val sp = 10f + r.nextFloat() * 9f
                val shade = 0.05f + r.nextFloat() * 0.10f
                spawn(ax, ay + 0.6f, az, dx * sp, dy * sp + 7f, dz * sp,
                    1.8f + r.nextFloat() * 1.4f,
                    1.1f + r.nextFloat() * 1.2f, 1.1f + r.nextFloat() * 1.2f,
                    shade, shade * 0.92f, shade * 0.85f, 1f,
                    drag = 0.10f, grav = 9.81f, kind = KIND_DEBRIS, rng = r,
                    ptype = PT_DEBRIS, stretch = 0.55f + r.nextFloat() * 0.5f)
            }
        }
    }

    private fun spawnSmoke(a: Active, x: Float, y: Float, z: Float, strength: Float) {
        val r = a.rng; val p = a.params
        val count = (ExplosionBudget.SMOKE * strength).toInt().coerceAtLeast(6)
        repeat(count) {
            val (dx, dy, dz) = randomDir(r, upBias = 0.8f)
            val speed = 1.2f + r.nextFloat() * 3.2f
            val shade = 0.80f + r.nextFloat() * 0.35f // v4: atlas itself is black, tint near 1
            spawn(x + dx * p.widthM * 0.3f, y + dy * 0.6f, z + dz * p.widthM * 0.3f,
                dx * speed, 2.2f + r.nextFloat() * 1.6f, dz * speed,
                3.5f + r.nextFloat() * (ExplosionTiming.SMOKE_LIFE - 3.5f),
                p.widthM * (0.5f + r.nextFloat() * 0.5f), p.smokeRadiusM * (1.1f + r.nextFloat()),
                shade, shade * 0.95f, shade * 0.9f, 0.50f,
                drag = 0.55f, grav = -0.85f, kind = KIND_ALPHA, rng = r, ptype = PT_SMOKE)
        }
    }

    private fun spawnDust(a: Active, x: Float, y: Float, z: Float, strength: Float) {
        val r = a.rng; val s = a.surface
        val count = (ExplosionBudget.DUST * strength * s.dustAmount).toInt()
        repeat(count) {
            val ang = r.nextFloat() * 6.28318f
            val speed = 4f + r.nextFloat() * 9f
            spawn(x, y, z, cos(ang) * speed, 0.6f + r.nextFloat() * 1.8f, sin(ang) * speed,
                1.1f + r.nextFloat() * (ExplosionTiming.DUST_LIFE - 1.1f),
                0.8f + r.nextFloat(), 3.2f + r.nextFloat() * 2.6f,
                s.dustR, s.dustG, s.dustB, 0.42f,
                drag = 1.7f, grav = 0.55f, kind = KIND_ALPHA, rng = r, ptype = PT_DUST)
        }
    }

    private fun spawnSparks(a: Active, x: Float, y: Float, z: Float, count: Int, speed: Float, upCone: Boolean = false) {
        val r = a.rng
        repeat(count) {
            val (dx, dy, dz) = randomDir(r, upBias = if (upCone) 1.4f else 0.35f)
            val sp = speed * (0.35f + r.nextFloat() * 0.85f)
            spawn(x, y, z, dx * sp, dy * sp + 3f, dz * sp,
                0.35f + r.nextFloat() * (ExplosionTiming.SPARK_LIFE - 0.35f),
                0.10f + r.nextFloat() * 0.10f, 0.03f,
                4.5f, 2.1f, 0.55f, 1f, drag = 0.9f, grav = 9.81f, kind = KIND_ADDITIVE, rng = r, ptype = PT_SPARK)
        }
    }

    private fun spawnDebris(a: Active, x: Float, y: Float, z: Float, count: Int, speed: Float) {
        val r = a.rng
        repeat(count) {
            val (dx, dy, dz) = randomDir(r, upBias = 0.75f)
            val sp = speed * (0.3f + r.nextFloat() * 0.9f)
            val shade = 0.08f + r.nextFloat() * 0.16f
            spawn(x, y, z, dx * sp, dy * sp + 4f, dz * sp,
                1.2f + r.nextFloat() * (ExplosionTiming.DEBRIS_LIFE - 1.2f),
                0.16f + r.nextFloat() * 0.38f, 0.16f + r.nextFloat() * 0.38f,
                shade, shade * 0.92f, shade * 0.85f, 1f,
                drag = 0.22f, grav = 9.81f, kind = KIND_DEBRIS, rng = r, ptype = PT_DEBRIS)
        }
    }

    /** Continuous emission: sustained fuel fire seats + smoke column. */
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
        val fuelActive = a.profile != ExplosionProfile.AMMO &&
            a.t in 0.7f..(ExplosionTiming.FUEL_FIRE_LIFE * (0.30f + 0.70f * p.fuelWeight))
        if (fuelActive) {
            a.emitAcc += dt * 95f * p.fuelWeight
            val (fx, fy, fz) = anchorWorld(a, p.fuelAnchor)
            while (a.emitAcc >= 1f) {
                a.emitAcc -= 1f
                // three separate fire seats along the hull (reference 3)
                val seat = (r.nextInt(3) - 1) * p.lengthM * 0.22f
                val c = cos(a.yaw); val sn = sin(a.yaw)
                spawn(fx - seat * sn + (r.nextFloat() - 0.5f) * p.widthM * 0.55f, fy,
                    fz + seat * c + (r.nextFloat() - 0.5f) * p.widthM * 0.55f,
                    (r.nextFloat() - 0.5f) * 0.7f, 2.6f + r.nextFloat() * 2.4f,
                    (r.nextFloat() - 0.5f) * 0.7f,
                    0.55f + r.nextFloat() * 0.75f,
                    0.85f + r.nextFloat() * 0.95f, 1.5f + r.nextFloat() * 1.3f,
                    1f, 1f, 1f, 0.62f, drag = 1.15f, grav = -3.1f,
                    kind = KIND_ALPHA, rng = r, ptype = PT_SUSTAINED,
                    stretch = 2.1f + r.nextFloat() * 1.1f)
            }
            a.smokeAcc += dt * 6f * p.fuelWeight
            while (a.smokeAcc >= 1f) {
                a.smokeAcc -= 1f
                val shade = 0.80f + r.nextFloat() * 0.30f
                spawn(fx + (r.nextFloat() - 0.5f) * p.widthM * 0.7f, fy + p.heightM * 0.8f,
                    fz + (r.nextFloat() - 0.5f) * p.lengthM * 0.4f,
                    (r.nextFloat() - 0.5f) * 0.8f, 3.0f + r.nextFloat() * 1.8f,
                    (r.nextFloat() - 0.5f) * 0.8f,
                    4.5f + r.nextFloat() * 4.5f,
                    p.widthM * 0.55f, p.smokeRadiusM * 1.25f,
                    shade, shade, shade, 0.70f, drag = 0.42f, grav = -0.95f,
                    kind = KIND_ALPHA, rng = r, ptype = PT_SMOKE)
            }
        }
    }

    // ---- helpers ----

    private fun spawn(
        x: Float, y: Float, z: Float, vx0: Float, vy0: Float, vz0: Float,
        lifeS: Float, s0: Float, s1: Float,
        r: Float, g: Float, b: Float, a0: Float,
        drag: Float, grav: Float, kind: Int, rng: Random,
        ptype: Int = PT_ALPHA, stretch: Float = 1f,
    ) {
        if (alive >= cap) return
        val n = alive++
        px[n] = x; py[n] = y; pz[n] = z
        vx[n] = vx0; vy[n] = vy0; vz[n] = vz0
        age[n] = 0f; life[n] = lifeS
        size0[n] = s0; size1[n] = s1
        cr[n] = r; cg[n] = g; cb[n] = b; alpha0[n] = a0
        // flames keep "up"; only smoke/dust/debris may spin freely
        val upright = ptype == PT_COLUMN || ptype == PT_FIRE || ptype == PT_SUSTAINED
        rot[n] = when {
            ptype == PT_COLUMN -> 0f
            upright -> (rng.nextFloat() - 0.5f) * 0.30f
            else -> rng.nextFloat() * 6.28318f
        }
        rotSpeed[n] = if (upright) 0f else (rng.nextFloat() - 0.5f) * 1.6f
        this.drag[n] = drag; this.grav[n] = grav
        seed[n] = rng.nextFloat()
        this.kind[n] = kind; this.ptype[n] = ptype; this.stretch[n] = stretch
    }

    private fun copyParticle(from: Int, to: Int) {
        if (from == to) return
        px[to] = px[from]; py[to] = py[from]; pz[to] = pz[from]
        vx[to] = vx[from]; vy[to] = vy[from]; vz[to] = vz[from]
        age[to] = age[from]; life[to] = life[from]
        size0[to] = size0[from]; size1[to] = size1[from]
        cr[to] = cr[from]; cg[to] = cg[from]; cb[to] = cb[from]
        alpha0[to] = alpha0[from]; rot[to] = rot[from]; rotSpeed[to] = rotSpeed[from]
        drag[to] = drag[from]; grav[to] = grav[from]; seed[to] = seed[from]
        kind[to] = kind[from]; ptype[to] = ptype[from]; stretch[to] = stretch[from]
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

    private fun sortByDistDesc(count: Int) {
        // insertion sort: alpha group is a few hundred, mostly sorted frame to frame
        for (i in 1 until count) {
            val idx = sortIdx[i]; val d = dist2[i]
            var j = i - 1
            while (j >= 0 && dist2[j] < d) {
                sortIdx[j + 1] = sortIdx[j]; dist2[j + 1] = dist2[j]; j--
            }
            sortIdx[j + 1] = idx; dist2[j + 1] = d
        }
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, src)
            GLES30.glCompileShader(id)
            return id
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, shader(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(prog, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(prog)
        return prog
    }

    companion object {
        private const val KIND_ADDITIVE = 0
        private const val KIND_ALPHA = 1
        private const val KIND_DEBRIS = 2
        private const val FLOATS_PER_INSTANCE = 12
        private const val PT_FLASH = 0
        private const val PT_FIRE = 1
        private const val PT_SMOKE = 2
        private const val PT_DUST = 3
        private const val PT_SPARK = 4
        private const val PT_DEBRIS = 5
        private const val PT_SUSTAINED = 6
        private const val PT_ALPHA = 7
        private const val PT_COLUMN = 8

        private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f
        private fun easeOut(f: Float) = 1f - (1f - f) * (1f - f)
        private fun expDamp(k: Float, dt: Float): Float =
            kotlin.math.exp(-k * dt)

        private const val VS = """#version 300 es
layout(location=0) in vec2 aCorner;
layout(location=1) in vec3 aCenter;
layout(location=2) in vec4 aParams; // sizeX, sizeY, rot, alpha
layout(location=3) in vec3 aColor;
layout(location=4) in vec2 aMisc; // seed, heat
uniform mat4 uViewProj;
uniform vec3 uCamRight;
uniform vec3 uCamUp;
uniform vec3 uCamPos;
out vec2 vUv;
out vec4 vColor;
out vec2 vMisc;
out vec3 vWorld;
out vec3 vCenter;
void main() {
    float c = cos(aParams.z);
    float s = sin(aParams.z);
    bool column = aMisc.y >= 2.5;
    bool vertical = column || aParams.y > aParams.x * 1.5;
    vec2 local = aCorner * aParams.xy;
    // flames are anchored at the content bottom of the bake (16.4% of cell)
    if (vertical) local.y += (0.5 - 0.164) * aParams.y;
    vec2 q = vec2(local.x * c - local.y * s, local.x * s + local.y * c);
    vec3 toCam = uCamPos - aCenter;
    vec3 right = uCamRight;
    vec3 up = uCamUp;
    if (vertical) {
        // world-up cylindrical: camera roll tilts it together with the horizon
        float h = length(toCam.xz);
        vec3 cylRight = h > 0.01 ? vec3(toCam.z, 0.0, -toCam.x) / h : uCamRight;
        // from above, blend to a camera-facing card so it does not go edge-on
        float top = smoothstep(0.75, 0.95, toCam.y / max(length(toCam), 0.01));
        right = normalize(mix(cylRight, uCamRight, top));
        up = normalize(mix(vec3(0.0, 1.0, 0.0), uCamUp, top));
    }
    vec3 world = aCenter + right * q.x + up * q.y;
    float near = smoothstep(2.0, 7.0, length(toCam));
    vUv = aCorner + 0.5;
    vColor = vec4(aColor, aParams.w * near);
    vMisc = aMisc;
    vWorld = world;
    vCenter = aCenter;
    gl_Position = uViewProj * vec4(world, 1.0);
    if (near <= 0.0) gl_Position = vec4(2.0, 2.0, 2.0, 1.0); // cull
}
"""

        private const val FS = """#version 300 es
precision highp float;
in vec2 vUv;
in vec4 vColor;
in vec2 vMisc;
in vec3 vWorld;
in vec3 vCenter;
uniform vec3 uLightPos;
uniform vec3 uLightColor;
uniform float uLightIntensity;
uniform float uLightRadius;
uniform float uGroundY;
uniform mediump sampler2D uFireAtlas;
uniform mediump sampler2D uSmokeAtlas;
uniform vec2 uFireGrid;
uniform vec2 uSmokeGrid;
out vec4 fragColor;
float hash(vec2 p) { // no sin(): stable on mobile
    vec3 q = fract(vec3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
float vnoise(vec2 p) {
    vec2 i = floor(p); vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x),
               mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), f.x), f.y);
}
vec4 cellSample(mediump sampler2D t, float idx, vec2 grid) {
    vec2 cell = clamp(vUv, 0.015, 0.985);
    // GLUtils uploads PNG row 0 at v=0, so quad top (cell.y=1) takes the smaller v
    float col = mod(idx, grid.x);
    float row = floor(idx / grid.x);
    return texture(t, vec2((col + cell.x) / grid.x, (row + 1.0 - cell.y) / grid.y));
}
vec4 flipbook(mediump sampler2D t, float progress, vec2 grid) {
    float last = grid.x * grid.y - 1.0;
    float f = clamp(progress * grid.x * grid.y, 0.0, last);
    float i = floor(f);
    return mix(cellSample(t, i, grid), cellSample(t, min(i + 1.0, last), grid), f - i);
}
vec3 linearColor(vec4 tex) { // premultiplied sRGB -> straight linear
    return pow(tex.rgb / max(tex.a, 0.004), vec3(2.2));
}
void main() {
    float seed = vMisc.x;
    float heat = vMisc.y;
    vec3 col = vColor.rgb;
    float a;
    float additive = 0.0;
    if (heat >= 2.5) {
        vec4 tex = flipbook(uFireAtlas, heat - 3.0, uFireGrid);
        col = linearColor(tex) * vec3(5.0, 3.2, 1.5) * vColor.rgb;
        a = tex.a * vColor.a;
    } else if (heat >= 0.0 && heat < 1.5) {
        // particles use only the bright part of the bake (frames 0..24)
        vec4 tex = flipbook(uFireAtlas, min(heat * 0.36 + seed * 0.03, 0.375), uFireGrid);
        col = linearColor(tex) * vec3(4.0, 2.2, 1.0) * vColor.rgb;
        a = tex.a * vColor.a;
    } else if (heat < -0.5 && heat > -2.5) {
        float age = -heat - 1.0;
        vec4 tex = flipbook(uSmokeAtlas, 0.5 + age * 0.45, uSmokeGrid);
        col = (vec3(0.025) + linearColor(tex) * 3.0) * vColor.rgb;
        float d = length(vCenter - uLightPos) / max(uLightRadius, 0.1);
        col += uLightColor * min(uLightIntensity / (1.0 + d * d), 2.2) * 0.03 * (1.0 - age);
        a = tex.a * vColor.a;
    } else {
        float n = vnoise(vUv * 4.0 + seed * 61.7) * 0.65 + vnoise(vUv * 9.0 + seed * 13.1) * 0.35;
        float d = length((vUv - 0.5) * vec2(1.0, 0.92)) * 2.0;
        a = smoothstep(1.0, 0.25, d + (n - 0.5) * 0.85) * vColor.a;
        col *= 0.55 + 0.9 * n;
        if (heat > 1.5) additive = 1.0; // flash and sparks
    }
    // soft contact with the ground instead of a hard depth-test line
    a *= smoothstep(uGroundY - 0.1, uGroundY + 0.8, vWorld.y);
    if (a < 0.008) discard;
    fragColor = vec4(col * a, a * (1.0 - additive));
}
"""
    }
}
