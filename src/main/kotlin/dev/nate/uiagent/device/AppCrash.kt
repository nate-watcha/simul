package dev.nate.uiagent.device

data class AppCrash(val summary: String, val stack: List<String>, val pid: String) {

    fun before(reason: String?): String = listOfNotNull(summary, reason).joinToString(" — ")

    fun after(reason: String): String = "$reason — $summary"

    companion object {
        val LOGCAT_FILTER = listOf("AndroidRuntime:E", "ActivityManager:E", "DEBUG:F", "*:S")

        private const val HEADLINE_MAX_CHARS = 200
        private const val STACK_LINE_MAX_CHARS = 300
        private const val STACK_MAX_LINES = 30
        private const val ANR_REASON_WITHIN_LINES = 4

        private const val JAVA_CRASH_STARTS = "FATAL EXCEPTION"
        private const val CAUSED_BY = "Caused by: "
        private const val TOMBSTONE_STARTS = "*** ***"
        private const val ABORT_MESSAGE = "Abort message: "
        private const val ANR_REASON = "Reason: "

        private val LOGCAT_LINE = Regex("""^\s*(?:\d\d-\d\d \d\d:\d\d:\d\d\.\d+|\d+\.\d+)\s+(\d+)\s+(\d+)\s+[VDIWEF]\s+(\S+?)\s*:\s?(.*)$""")
        private val JAVA_PROCESS = Regex("""^Process: (\S+), PID: (\d+)""")
        private val NATIVE_PROCESS = Regex("""^pid: (\d+),.*>>> (\S+) <<<""")
        private val NATIVE_FRAME = Regex("""^#\d+ pc """)
        private val ANR_PROCESS = Regex("""^ANR in (\S+)""")
        private val ANR_PID = Regex("""^PID: (\d+)""")

        private class LogLine(val writer: String, val tag: String, val message: String)

        fun inLog(logcat: String, app: String): List<AppCrash> {
            val lines = logcat.lineSequence().mapNotNull(::parse).toList()
            fun isOfApp(process: String) = process == app || process.startsWith("$app:")
            return lines.indices.mapNotNull { i ->
                val line = lines[i]
                when {
                    line.tag == "AndroidRuntime" && line.message.startsWith(JAVA_CRASH_STARTS) ->
                        javaCrash(sameWriterAfter(lines, i) { it.startsWith(JAVA_CRASH_STARTS) }, ::isOfApp)
                    line.tag == "DEBUG" && NATIVE_PROCESS.containsMatchIn(line.message) ->
                        nativeCrash(line.message, sameWriterAfter(lines, i) { it.startsWith(TOMBSTONE_STARTS) }, ::isOfApp)
                    line.tag == "ActivityManager" && ANR_PROCESS.containsMatchIn(line.message) ->
                        anr(line.message, sameWriterAfter(lines, i) { ANR_PROCESS.containsMatchIn(it) }, ::isOfApp)
                    else -> null
                }
            }
        }

        private fun parse(line: String): LogLine? =
            LOGCAT_LINE.find(line)?.destructured?.let { (pid, tid, tag, message) -> LogLine("$pid/$tid", tag, message) }

        private fun sameWriterAfter(lines: List<LogLine>, start: Int, nextBlockStarts: (String) -> Boolean): List<String> =
            lines.asSequence().drop(start + 1)
                .filter { it.writer == lines[start].writer && it.tag == lines[start].tag }
                .map { it.message }
                .takeWhile { !nextBlockStarts(it) }
                .toList()

        private fun javaCrash(block: List<String>, isOfApp: (String) -> Boolean): AppCrash? {
            val processAt = block.indexOfFirst { JAVA_PROCESS.containsMatchIn(it) }
            if (processAt < 0) return null
            val (process, pid) = JAVA_PROCESS.find(block[processAt])!!.destructured
            if (!isOfApp(process)) return null
            val thrown = block.drop(processAt + 1)
            val rootCauseAt = thrown.indexOfLast { it.startsWith(CAUSED_BY) }.coerceAtLeast(0)
            val rootCause = thrown.drop(rootCauseAt).map { it.trim().removePrefix(CAUSED_BY) }
            val exception = rootCause.firstOrNull() ?: return null
            val firstFrame = rootCause.firstOrNull { it.startsWith("at ") }
            return AppCrash("the app crashed: " + headline(exception, firstFrame), stackOf(rootCause), pid)
        }

        private fun nativeCrash(processLine: String, block: List<String>, isOfApp: (String) -> Boolean): AppCrash? {
            val (pid, process) = NATIVE_PROCESS.find(processLine)!!.destructured
            if (!isOfApp(process)) return null
            val signal = block.firstOrNull { it.startsWith("signal ") } ?: return null
            val abortMessage = block.firstOrNull { it.startsWith(ABORT_MESSAGE) }
            val frames = block.map { it.trim() }.filter { NATIVE_FRAME.containsMatchIn(it) }
            val what = listOfNotNull(signal, abortMessage?.removePrefix(ABORT_MESSAGE)).joinToString(" — ")
            return AppCrash("the app crashed in native code: " + headline(what, firstFrame = null), stackOf(listOfNotNull(signal, abortMessage) + frames), pid)
        }

        private fun anr(processLine: String, block: List<String>, isOfApp: (String) -> Boolean): AppCrash? {
            val process = ANR_PROCESS.find(processLine)!!.groupValues[1]
            if (!isOfApp(process)) return null
            val head = block.take(ANR_REASON_WITHIN_LINES)
            val pid = head.firstNotNullOfOrNull { ANR_PID.find(it)?.groupValues?.get(1) } ?: ""
            val reason = head.firstOrNull { it.startsWith(ANR_REASON) }
            val what = reason?.removePrefix(ANR_REASON) ?: processLine
            return AppCrash("the app stopped responding (ANR): " + headline(what, firstFrame = null), stackOf(listOfNotNull(processLine, reason)), pid)
        }

        private fun headline(what: String, firstFrame: String?): String =
            capped(what, HEADLINE_MAX_CHARS) + (firstFrame?.let { " $it" } ?: "")

        private fun stackOf(lines: List<String>): List<String> =
            lines.take(STACK_MAX_LINES).map { capped(it, STACK_LINE_MAX_CHARS) }

        private fun capped(text: String, max: Int): String = if (text.length <= max) text else text.take(max) + "…"
    }
}
