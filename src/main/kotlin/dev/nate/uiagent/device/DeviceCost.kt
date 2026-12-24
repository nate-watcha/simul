package dev.nate.uiagent.device

import dev.nate.uiagent.secs

data class DeviceCost(
    val dumps: Int = 0,
    val dumpMs: Long = 0,
    val idleRefused: Int = 0,
    val idleRefusedMs: Long = 0,
    val unsettled: Int = 0,
    val stillChanging: List<String> = emptyList(),
    val waitMs: Long = 0,
    val gestures: Int = 0,
    val gestureMs: Long = 0,
    val shots: Int = 0,
    val shotMs: Long = 0,
) {
    operator fun plus(o: DeviceCost) = DeviceCost(
        dumps + o.dumps, dumpMs + o.dumpMs, idleRefused + o.idleRefused, idleRefusedMs + o.idleRefusedMs,
        unsettled + o.unsettled, stillChanging + o.stillChanging, waitMs + o.waitMs, gestures + o.gestures, gestureMs + o.gestureMs,
        shots + o.shots, shotMs + o.shotMs,
    )

    operator fun minus(o: DeviceCost) = DeviceCost(
        dumps - o.dumps, dumpMs - o.dumpMs, idleRefused - o.idleRefused, idleRefusedMs - o.idleRefusedMs,
        unsettled - o.unsettled, stillChanging.drop(o.stillChanging.size), waitMs - o.waitMs, gestures - o.gestures, gestureMs - o.gestureMs,
        shots - o.shots, shotMs - o.shotMs,
    )

    val totalMs: Long get() = dumpMs + waitMs + gestureMs + shotMs

    fun observed(time: (Long) -> String = ::secs, share: (Long) -> String = { "" }): String? {
        if (dumps == 0) return null
        val lost = listOfNotNull(
            if (idleRefused > 0) "idle wait refused $idleRefused× ${time(idleRefusedMs)}" else null,
            if (unsettled > 0) "$unsettled settle${if (unsettled == 1) "" else "s"} ran out${whatWasStillChanging()}" else null,
        )
        return "observe ${share(dumpMs)}${time(dumpMs)}/$dumps dump${if (dumps == 1) "" else "s"}" +
            if (lost.isEmpty()) "" else lost.joinToString(", ", " (", ")")
    }

    private fun whatWasStillChanging(): String {
        val named = stillChanging.distinct()
        if (named.isEmpty()) return ""
        val shown = named.take(STILL_CHANGING_SHOWN).joinToString(", ") { "\"$it\"" }
        val more = named.size - STILL_CHANGING_SHOWN
        return " with $shown${if (more > 0) " and $more more" else ""} still changing"
    }

    fun brief(): List<String> = listOfNotNull(observed(), if (shots > 0) "screenshots ${secs(shotMs)}/$shots" else null)

    fun parts(time: (Long) -> String = ::secs, share: (Long) -> String = { "" }): List<String> = listOfNotNull(
        observed(time, share),
        if (waitMs > 0) "waits ${share(waitMs)}${time(waitMs)}" else null,
        if (gestures > 0) "gestures ${share(gestureMs)}${time(gestureMs)}/$gestures" else null,
        if (shots > 0) "screenshots ${share(shotMs)}${time(shotMs)}/$shots" else null,
    )
}

private const val STILL_CHANGING_SHOWN = 3

class DeviceMeter {
    var cost = DeviceCost()
        private set

    fun dump(ms: Long) { cost = cost.copy(dumps = cost.dumps + 1, dumpMs = cost.dumpMs + ms) }
    fun idleRefused(ms: Long) { cost = cost.copy(idleRefused = cost.idleRefused + 1, idleRefusedMs = cost.idleRefusedMs + ms) }
    fun unsettled(stillChanging: List<String> = emptyList()) {
        cost = cost.copy(unsettled = cost.unsettled + 1, stillChanging = cost.stillChanging + stillChanging)
    }
    fun waited(ms: Long) { cost = cost.copy(waitMs = cost.waitMs + ms) }
    fun gesture(ms: Long) { cost = cost.copy(gestures = cost.gestures + 1, gestureMs = cost.gestureMs + ms) }
    fun shot(ms: Long) { cost = cost.copy(shots = cost.shots + 1, shotMs = cost.shotMs + ms) }

    inline fun <T> timed(record: (Long) -> Unit, block: () -> T): T {
        val startedAt = System.currentTimeMillis()
        try {
            return block()
        } finally {
            record(System.currentTimeMillis() - startedAt)
        }
    }
}
