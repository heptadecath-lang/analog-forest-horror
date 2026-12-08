package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The GLSL hard-codes the texel size of the shadow maps; keep it in sync with the sizes the renderer allocates. */
class ShadersTest {
    @Test
    fun shadowTexelSizeMatchesTheMapSize() {
        assertEquals(1024, Shaders.SHADOW_SIZE)
        val texel = "1.0 / ${Shaders.SHADOW_SIZE}.0"
        assertTrue("FS_LIT", Shaders.FS_LIT.contains(texel))
        assertTrue("FS_VOL", Shaders.FS_VOL.contains(texel))
        assertTrue("no stale 2048 left", !Shaders.FS_LIT.contains("2048") && !Shaders.FS_VOL.contains("2048"))
    }

    @Test
    fun flashShadowMapIsSmallAndSampledByTheEffects() {
        assertEquals(512, Shaders.FLASH_SHADOW_SIZE)
        val texel = "1.0 / ${Shaders.FLASH_SHADOW_SIZE}.0"
        assertTrue(Shaders.FS_LIT.contains(texel))
        assertTrue(Shaders.FS_FX.contains(texel))
        assertTrue(Shaders.FS_FX.contains("flashVis(wp, N)"))
    }
}
