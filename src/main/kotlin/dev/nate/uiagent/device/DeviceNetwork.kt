package dev.nate.uiagent.device

object DeviceNetwork {
    const val RECONNECT_TRIES = 15
    private const val DISCONNECT_TRIES = 5
    private const val POLL_MS = 2_000L

    fun ensureOn(ops: DeviceOps, log: (String) -> Unit, pause: (Long) -> Unit = Thread::sleep): String? {
        val airplaneModeWasOn = ops.airplaneMode() == true
        if (airplaneModeWasOn) {
            if (!ops.isDedicatedToSimul()) return "no network: airplane mode is on"
            ops.setAirplaneMode(false)
            log("network: airplane mode was on — turned off")
        }
        if (reachesInternet(ops, tries = if (airplaneModeWasOn) RECONNECT_TRIES else 1, pause)) return null
        if (!ops.isDedicatedToSimul()) return "no network: the device does not reach the internet"
        log("network: the device does not reach the internet — airplane mode on and off")
        ops.setAirplaneMode(true)
        pause(POLL_MS)
        ops.setAirplaneMode(false)
        if (reachesInternet(ops, RECONNECT_TRIES, pause)) {
            log("network: back")
            return null
        }
        return "no network: the device does not reach the internet, also after airplane mode on and off"
    }

    fun turnOff(ops: DeviceOps, log: (String) -> Unit, pause: (Long) -> Unit = Thread::sleep) {
        check(ops.isDedicatedToSimul()) { "network: off needs a device the runner may set up — ${DeviceSettings.NOT_DEDICATED}" }
        check(!ops.reachedOverNetwork()) { "network: off on a device adb reaches over the network would lose the device — connect it by USB" }
        if (ops.airplaneMode() != true) ops.setAirplaneMode(true)
        val offlineOrCannotTell = withinTries(DISCONNECT_TRIES, pause) { ops.online() != true }
        check(offlineOrCannotTell) { "network: off — airplane mode is on and the device still reaches the internet" }
        log("network: off (airplane mode) — back on when the scenario ends")
    }

    fun backOn(ops: DeviceOps, log: (String) -> Unit, pause: (Long) -> Unit = Thread::sleep) {
        try {
            ops.setAirplaneMode(false)
            if (reachesInternet(ops, RECONNECT_TRIES, pause)) log("network: back on")
            else log("warning: network: airplane mode is off again but the device does not reach the internet yet")
        } catch (e: Exception) {
            log("warning: could not turn the network back on: ${e.message?.lineSequence()?.firstOrNull()}")
        }
    }

    private fun reachesInternet(ops: DeviceOps, tries: Int, pause: (Long) -> Unit): Boolean =
        withinTries(tries, pause) { onlineOrCannotTell(ops) }

    private fun onlineOrCannotTell(ops: DeviceOps): Boolean = ops.online() != false

    private inline fun withinTries(tries: Int, pause: (Long) -> Unit, condition: () -> Boolean): Boolean {
        repeat(tries) { attempt ->
            if (condition()) return true
            if (attempt < tries - 1) pause(POLL_MS)
        }
        return false
    }
}
