package dev.nate.uiagent.cli

import java.io.File

object AnalyticsEvents {

    data class Logged(val atEpochMs: Long, val origin: String, val name: String, val params: Map<String, String>)

    const val SETUP_STEP = 0

    // Play services logs each Firebase event at VERBOSE as `<epoch s>.<ms> <pid> <tid> V FA-SVC : Logging event: origin=…,name=…,params=Bundle[{key=value, …}]`
    private val EVENT_LINE = Regex("^\\s*(\\d+)\\.(\\d{1,3})\\s+\\d+\\s+\\d+\\s+V\\s+FA-SVC\\s*:\\s+Logging event: origin=([^,]*),name=([^,]*),params=Bundle\\[\\{(.*)\\}\\]\\s*$")

    private val SEPARATOR_BEFORE_NEXT_KEY = Regex(", (?=[A-Za-z_][\\w().]*=)")

    fun parseLine(line: String): Logged? {
        val (seconds, secondFraction, origin, name, bundle) = EVENT_LINE.find(line)?.destructured ?: return null
        val atEpochMs = seconds.toLong() * 1000 + secondFraction.padEnd(3, '0').toLong()
        return Logged(atEpochMs, origin, name, parseParams(bundle))
    }

    private fun parseParams(bundle: String): Map<String, String> {
        if (bundle.isBlank()) return emptyMap()
        return bundle.split(SEPARATOR_BEFORE_NEXT_KEY)
            .associateTo(LinkedHashMap()) { entry -> entry.substringBefore('=') to entry.substringAfter('=', "") }
    }

    fun read(logcat: File): List<Logged> =
        if (logcat.isFile) logcat.useLines { lines -> lines.mapNotNull(::parseLine).toList() } else emptyList()

    fun bucket(events: List<Logged>, stepStarts: List<Pair<Int, Long>>): Map<Int, List<Logged>> =
        events.groupBy { event -> stepStarts.lastOrNull { (_, start) -> start <= event.atEpochMs }?.first ?: SETUP_STEP }
}
