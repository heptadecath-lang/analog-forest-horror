package dev.analogforest

import org.junit.Assert.*
import org.junit.Test

class OsdFontTest {
    @Test fun everyOsdCharacterHasAGlyph() {
        val used = "0123456789^M*NESW|-o KM/H.V#AHUTOGLD:LOWRSID%"
        for (c in used) assertTrue("missing '$c'", OsdFont.has(c))
        for (c in 'A'..'Z') assertNotNull(OsdFont.rows(c))
        assertTrue(OsdFont.rows('8')!!.all { it in 0..31 })
    }
}
