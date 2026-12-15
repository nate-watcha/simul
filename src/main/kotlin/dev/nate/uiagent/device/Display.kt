package dev.nate.uiagent.device

data class DisplayProfile(val width: Int, val height: Int, val density: Int) {
    override fun toString() = "${width}x${height}@${density}"

    val dpWidth: Int get() = width * DP_BASELINE_DENSITY / density

    companion object {
        private const val DP_BASELINE_DENSITY = 160

        private val SIZE_CLASSES = mapOf(
            "small" to DisplayProfile(720, 1280, 320),
            "medium" to DisplayProfile(1280, 1920, 320),
            "large" to DisplayProfile(1600, 2560, 240),
        )

        fun fromConfig(sizeClass: String?, size: String?, density: String?): DisplayProfile? {
            if (sizeClass == null && size == null && density == null) return null
            val base = sizeClass?.let {
                requireNotNull(SIZE_CLASSES[it.lowercase().trim()]) {
                    "config display.sizeClass '$it' unknown (use ${SIZE_CLASSES.keys.joinToString("|")})"
                }
            }
            val explicitSize = size?.let { requireNotNull(parseSize(it)) { "config display.size '$it' is not WxH" } }
            val explicitDensity = density?.let {
                requireNotNull(parseDensity(it)) { "config display.density '$it' is not a positive integer" }
            }
            val width = explicitSize?.first ?: base?.width
            val height = explicitSize?.second ?: base?.height
            val dpi = explicitDensity ?: base?.density
            require(width != null && height != null && dpi != null) {
                "config display needs sizeClass, or both size and density (got size=$size density=$density)"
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
