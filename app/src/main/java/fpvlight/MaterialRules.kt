package fpvlight

/** What the armor shader needs for one glTF material. */
data class ArmorMaterial(
    val baseTex: Int,
    val normalTex: Int,          // 0 = none
    val mrTex: Int,              // 0 = none
    val baseFactor: FloatArray,
    val roughness: Float,
    val metallic: Float,
    val alphaCutoff: Float,      // 0 = opaque
    val dust: Float,
    val specular: Float,
)

/** Surface values derived from the data in the five supplied GLB files. */
object MaterialRules {
    enum class Part { TRACK, WHEEL, OPTICS, INTERIOR, ARMOR }

    fun classify(name: String): Part {
        val n = name.lowercase()
        return when {
            "track" in n || "chenille" in n -> Part.TRACK
            "wheel" in n -> Part.WHEEL
            "light" in n || "lens" in n || "glass" in n -> Part.OPTICS
            "interior" in n -> Part.INTERIOR
            else -> Part.ARMOR
        }
    }

    /**
     * [hasMr]: only the T-72 ships metallic-roughness maps; then the factors stay multipliers.
     * The other models have factor-only values, some of them roughness 0 (mirror), so
     * roughness is assigned by part type.
     */
    fun build(
        name: String,
        baseTex: Int, normalTex: Int, mrTex: Int,
        baseFactor: FloatArray,
        roughnessFactor: Float, metallicFactor: Float,
        alphaMode: String, alphaCutoff: Float,
        specularFactor: Float,
    ): ArmorMaterial {
        val part = classify(name)
        val hasMr = mrTex != 0
        val rough = if (hasMr) roughnessFactor else when (part) {
            Part.TRACK -> 0.62
            Part.WHEEL -> 0.78
            Part.OPTICS -> 0.40
            Part.INTERIOR -> 0.90
            Part.ARMOR -> 0.66
        }.toFloat()
        val metal = if (hasMr) metallicFactor else if (part == Part.TRACK) 0.35f else 0f
        val dust = when (part) {
            Part.TRACK -> 1.0f
            Part.WHEEL -> 0.95f
            Part.OPTICS -> 0.25f
            Part.INTERIOR -> 0.3f
            Part.ARMOR -> 0.7f
        }
        // BLEND materials are drawn as cut-outs: no sorting, and they cast correct shadows
        val cutoff = when (alphaMode) {
            "MASK" -> alphaCutoff
            "BLEND" -> 0.4f
            else -> 0f
        }
        // some exporters write specularFactor = 0, which would remove all highlights from paint
        return ArmorMaterial(baseTex, normalTex, mrTex, baseFactor, rough, metal, cutoff, dust,
            specularFactor.coerceIn(0.6f, 1f))
    }
}
