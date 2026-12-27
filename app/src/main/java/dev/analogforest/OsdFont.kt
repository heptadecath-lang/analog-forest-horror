package dev.analogforest

/**
 * 5x7 bitmap font in the spirit of the MAX7456 OSD chip. Each glyph is seven
 * rows of five bits, two hex digits per row. Special codes:
 * '#' battery, '*' signal bars, '^' home arrow, '|' tape tick, 'o' degree sign.
 */
object OsdFont {
    private const val TABLE =
        "0=0E11131519110E 1=040C040404040E 2=0E11010204081F 3=1F02040201110E 4=02060A121F0202 " +
        "5=1F101E0101110E 6=0608101E11110E 7=1F010204080808 8=0E11110E11110E 9=0E11110F01020C " +
        "A=0E11111F111111 B=1E11111E11111E C=0E11101010110E D=1C12111111121C E=1F10101E10101F " +
        "F=1F10101E101010 G=0E11101711110F H=1111111F111111 I=0E04040404040E J=0702020202120C " +
        "K=11121418141211 L=1010101010101F M=111B1515111111 N=11111915131111 O=0E11111111110E " +
        "P=1E11111E101010 Q=0E11111115120D R=1E11111E141211 S=0F10100E01011E T=1F040404040404 " +
        "U=1111111111110E V=11111111110A04 W=1111111515150A X=11110A040A1111 Y=1111110A040404 " +
        "Z=1F01020408101F .=00000000000C0C :=000C0C000C0C00 -=0000001F000000 %=18190204081303 " +
        "/=00010204081000 #=0E1F111111111F *=01010505151515 ^=040E1504040404 |=04040404040404 " +
        "o=0C12120C000000"

    private val glyphs: Map<Char, IntArray> = TABLE.split(' ').filter { it.isNotEmpty() }.associate { g ->
        g[0] to IntArray(7) { g.substring(2 + it * 2, 4 + it * 2).toInt(16) }
    }

    fun rows(c: Char): IntArray? = glyphs[c]
    fun has(c: Char) = c == ' ' || c in glyphs
}
