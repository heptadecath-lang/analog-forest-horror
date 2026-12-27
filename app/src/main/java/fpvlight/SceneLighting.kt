package fpvlight

import android.content.res.AssetManager
import android.opengl.GLES30
import android.graphics.BitmapFactory
import android.opengl.GLUtils
import android.opengl.Matrix
import kotlin.math.floor
import kotlin.math.sqrt

/** Light values; the defaults are the ones the preview renders use. All colours are linear HDR. */
class SunSettings {
    val direction = normalized(floatArrayOf(0.78f, 0.52f, 0.34f))   // side sun, about 31 degrees high
    val sunColor = floatArrayOf(2.35f * 1.25f, 2.35f * 1.10f, 2.35f * 0.90f)
    val skyAmbient = floatArrayOf(0.76f, 0.79f, 0.86f)              // HDRI upper-hemisphere mean (kloofendal_43d_clear)
    val groundAmbient = floatArrayOf(0.28f, 0.21f, 0.14f)           // HDRI lower mean x2 bounce
    val haze = floatArrayOf(1.05f, 1.10f, 1.18f)
    val zenith = floatArrayOf(0.30f, 0.50f, 0.92f)
    var hazeDensity = 0.0013f

    private fun normalized(v: FloatArray): FloatArray {
        val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        return floatArrayOf(v[0] / l, v[1] / l, v[2] / l)
    }
}

/** Fill from ExplosionSystem after update(); zero intensity means no explosion. */
class ExplosionLightState {
    val position = FloatArray(3)
    val color = floatArrayOf(1f, 0.55f, 0.25f)
    var intensity = 0f
    var radius = 18f
    var exposureBoost = 0f
}

class PostSettings {
    var exposure = 0.58f
    var saturation = 0.94f
    var fisheye = 0.30f
    var videoWidth = 640f
    var noise = 0.018f
}

class Program(val id: Int) {
    private val cache = HashMap<String, Int>(32)
    fun loc(name: String): Int = cache.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
    fun f(name: String, v: Float) = GLES30.glUniform1f(loc(name), v)
    fun i(name: String, v: Int) = GLES30.glUniform1i(loc(name), v)
    fun v3(name: String, v: FloatArray) = GLES30.glUniform3fv(loc(name), 1, v, 0)
    fun m4(name: String, v: FloatArray) = GLES30.glUniformMatrix4fv(loc(name), 1, false, v, 0)
}

/**
 * Owns the programs, the sun shadow map and the empty VAO for full-screen passes.
 * Vertex layout expected from the engine: 0 = position, 1 = normal, 2 = uv.
 */
class SceneLighting(private val assets: AssetManager, private val shadowSize: Int = 1536) {
    lateinit var armor: Program; private set
    lateinit var ground: Program; private set
    lateinit var shadow: Program; private set
    lateinit var sky: Program; private set
    lateinit var post: Program; private set

    val sun = SunSettings()
    val explosion = ExplosionLightState()
    val postSettings = PostSettings()

    val shadowMatrix = FloatArray(16)
    private val lightView = FloatArray(16)
    private val lightProj = FloatArray(16)
    private var shadowTex = 0
    private var hdriTex = 0
    private var shadowFbo = 0
    private var emptyVao = 0
    private val vehData = FloatArray(8 * 4)
    private val vehHalf = FloatArray(8 * 2)
    private var vehCount = 0

    fun init() {
        val common = read("shaders/common.glsl")
        armor = link(read("shaders/armor.vert"), common + read("shaders/armor.frag"))
        ground = link(read("shaders/ground.vert"), common + read("shaders/ground.frag"))
        shadow = link(read("shaders/shadow.vert"), read("shaders/shadow.frag"))
        sky = link(read("shaders/screen.vert"), common + read("shaders/sky.frag"))
        post = link(read("shaders/screen.vert"), read("shaders/post.frag"))

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0); shadowTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_DEPTH_COMPONENT24, shadowSize, shadowSize)
        param(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        param(GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        param(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        param(GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        param(GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        param(GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)
        GLES30.glGenFramebuffers(1, ids, 0); shadowFbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_TEXTURE_2D, shadowTex, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            "shadow framebuffer incomplete"
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glGenVertexArrays(1, ids, 0); emptyVao = ids[0]
        // Poly Haven CC0 HDRI sky (RGBM PNG, equirect) for sky + armor reflections
        GLES30.glGenTextures(1, ids, 0); hdriTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdriTex)
        param(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        param(GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        param(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        param(GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        assets.open("tex/sky_hdri.png").use { GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, BitmapFactory.decodeStream(it), 0) }
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    }

    /**
     * Binds the shadow map and fits it around the focus point (the ground point the camera
     * looks at). [radius] 30 m gives about 4 cm per texel; the centre is snapped to texels
     * so shadow edges do not crawl while the drone flies. Then draw casters with [shadow]
     * (set uModel, uAlphaCutoff, uBase on unit 0) and call [endShadowPass].
     */
    fun beginShadowPass(focusX: Float, focusZ: Float, radius: Float = 30f) {
        val d = sun.direction
        Matrix.setLookAtM(lightView, 0, d[0] * 100f, d[1] * 100f, d[2] * 100f, 0f, 0f, 0f, 0f, 1f, 0f)
        val lx = lightView[0] * focusX + lightView[8] * focusZ + lightView[12]
        val ly = lightView[1] * focusX + lightView[9] * focusZ + lightView[13]
        val lz = lightView[2] * focusX + lightView[10] * focusZ + lightView[14]
        val texel = 2f * radius / shadowSize
        val sx = floor(lx / texel) * texel
        val sy = floor(ly / texel) * texel
        Matrix.orthoM(lightProj, 0, sx - radius, sx + radius, sy - radius, sy + radius, -lz - 80f, -lz + 80f)
        Matrix.multiplyMM(shadowMatrix, 0, lightProj, 0, lightView, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, shadowSize, shadowSize)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glUseProgram(shadow.id)
        shadow.m4("uShadowMat", shadowMatrix)
        shadow.i("uBase", 0)
    }

    fun endShadowPass() = GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

    /** Contact AO footprints. Call once per frame with the vehicles nearest to the camera. */
    fun clearVehicles() { vehCount = 0 }

    fun addVehicle(x: Float, z: Float, yawRad: Float, widthM: Float, lengthM: Float) {
        if (vehCount >= 8) return
        val i = vehCount++
        vehData[i * 4] = x; vehData[i * 4 + 1] = z
        // matches Matrix.rotateM around +Y
        vehData[i * 4 + 2] = kotlin.math.cos(yawRad); vehData[i * 4 + 3] = -kotlin.math.sin(yawRad)
        vehHalf[i * 2] = widthM / 2f; vehHalf[i * 2 + 1] = lengthM / 2f
    }

    private fun common(p: Program, camPos: FloatArray) {
        GLES30.glUseProgram(p.id)
        p.v3("uSunDir", sun.direction); p.v3("uSunColor", sun.sunColor)
        p.v3("uSkyAmb", sun.skyAmbient); p.v3("uGroundAmb", sun.groundAmbient)
        p.v3("uHazeColor", sun.haze); p.f("uHazeDensity", sun.hazeDensity)
        p.v3("uCamPos", camPos)
        p.m4("uShadowMat", shadowMatrix)
        p.f("uShadowTexel", 1f / shadowSize)
        p.v3("uExplLightPos", explosion.position); p.v3("uExplLightColor", explosion.color)
        p.f("uExplLightIntensity", explosion.intensity); p.f("uExplLightRadius", explosion.radius)
        bind(3, shadowTex); p.i("uShadowMap", 3)
        bind(5, hdriTex); p.i("uSkyHdri", 5)
    }

    fun useGround(viewProj: FloatArray, camPos: FloatArray, groundTex: Int) {
        common(ground, camPos)
        ground.m4("uViewProj", viewProj)
        ground.i("uVehCount", vehCount)
        GLES30.glUniform4fv(ground.loc("uVeh"), 8, vehData, 0)
        GLES30.glUniform2fv(ground.loc("uVehHalf"), 8, vehHalf, 0)
        bind(0, groundTex); ground.i("uBase", 0)
    }

    fun useArmor(viewProj: FloatArray, camPos: FloatArray, groundTex: Int) {
        common(armor, camPos)
        armor.m4("uViewProj", viewProj)
        armor.i("uBase", 0); armor.i("uNormalTex", 1); armor.i("uMrTex", 2); armor.i("uGroundTex", 4)
        bind(4, groundTex)
    }

    /** Per vehicle node: call after [useArmor]. Turret nodes pass their own matrix. */
    fun setModel(model: FloatArray, originY: Float) {
        armor.m4("uModel", model)
        armor.f("uOriginY", originY)
    }

    fun setMaterial(m: ArmorMaterial) {
        bind(0, m.baseTex)
        if (m.normalTex != 0) bind(1, m.normalTex)
        if (m.mrTex != 0) bind(2, m.mrTex)
        GLES30.glUniform4fv(armor.loc("uBaseFactor"), 1, m.baseFactor, 0)
        armor.f("uRoughness", m.roughness); armor.f("uMetallic", m.metallic)
        armor.f("uHasNormal", if (m.normalTex != 0) 1f else 0f)
        armor.f("uHasMr", if (m.mrTex != 0) 1f else 0f)
        armor.f("uAlphaCutoff", m.alphaCutoff); armor.f("uDust", m.dust); armor.f("uSpecular", m.specular)
    }

    /** Draw after the opaque geometry, so only visible sky pixels are shaded. */
    fun drawSky(invViewProj: FloatArray, camPos: FloatArray) {
        common(sky, camPos)
        sky.m4("uInvViewProj", invViewProj)
        sky.v3("uZenith", sun.zenith)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
        GLES30.glDepthFunc(GLES30.GL_LESS)
    }

    /** [sceneTex] is the RGBA16F scene colour; the output framebuffer must already be bound. */
    fun drawPost(sceneTex: Int, width: Int, height: Int, timeS: Float) {
        val s = postSettings
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(post.id)
        bind(0, sceneTex); post.i("uScene", 0)
        GLES30.glUniform2f(post.loc("uResolution"), width.toFloat(), height.toFloat())
        post.f("uTime", timeS % 100f)
        post.f("uExposure", s.exposure); post.f("uSaturation", s.saturation)
        post.f("uFisheye", s.fisheye); post.f("uVideoWidth", s.videoWidth); post.f("uNoise", s.noise)
        post.f("uExplExposureBoost", explosion.exposureBoost)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    fun release() {
        for (p in listOf(armor, ground, shadow, sky, post)) GLES30.glDeleteProgram(p.id)
        GLES30.glDeleteTextures(1, intArrayOf(shadowTex), 0)
        GLES30.glDeleteTextures(1, intArrayOf(hdriTex), 0)
        GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(emptyVao), 0)
    }

    private fun bind(unit: Int, tex: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun param(name: Int, value: Int) = GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, name, value)

    private fun read(path: String): String = assets.open(path).bufferedReader().use { it.readText() }

    private fun link(vs: String, fs: String): Program {
        fun compile(type: Int, src: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, "#version 300 es\n$src")
            GLES30.glCompileShader(id)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES30.glGetShaderInfoLog(id) }
            return id
        }
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v); GLES30.glAttachShader(p, f); GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(p) }
        GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
        return Program(p)
    }
}
