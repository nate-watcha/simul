package dev.nate.uiagent.device

data class DisplayProfile(val width: Int, val height: Int, val density: Int) {
    override fun toString() = "${width}x${height}@${density}"

    val dpWidth: Int get() = width * DP_BASELINE_DENSITY / density

    companion object {
        private const val DP_BASELINE_DENSITY = 160

        private val KEYS = setOf("size", "density")
        private const val SHAPE = "`size` and `density`, as in `size: 720x1280` and `density: 320`"

        fun fromConfig(displayBlock: Any?, where: String): DisplayProfile? {
            if (displayBlock == null) return null
            val display = displayBlock as? Map<*, *>
                ?: throw IllegalArgumentException("$where: `display:` must be a block with $SHAPE")
            val unknown = display.keys.map { it.toString() } - KEYS
            require(unknown.isEmpty()) { "$where: unknown key(s) under display: $unknown (only $SHAPE)" }
            val size = display["size"]
            val density = display["density"]
            require(size != null && density != null) {
                "$where: display needs both $SHAPE (got size=$size density=$density)"
            }
            val (width, height) = requireNotNull(parseSize(size.toString())) { "$where: display.size '$size' is not WxH" }
            val dpi = requireNotNull(parseDensity(density.toString())) {
                "$where: display.density '$density' is not a positive integer"
            }
            return DisplayProfile(width, height, dpi)
        }

        private fun parseSize(s: String): Pair<Int, Int>? =
            Regex("(\\d+)\\s*x\\s*(\\d+)").matchEntire(s.trim())
                ?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

        private fun parseDensity(s: String): Int? = s.trim().toIntOrNull()?.takeIf { it > 0 }

        fun parse(s: String): DisplayProfile? {
            val at = s.lastIndexOf('@')
            if (at <= 0) return null
            val (width, height) = parseSize(s.substring(0, at)) ?: return null
            val dpi = parseDensity(s.substring(at + 1)) ?: return null
            return DisplayProfile(width, height, dpi)
        }
    }
}
