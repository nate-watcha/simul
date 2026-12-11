package dev.nate.uiagent.device

import dev.nate.uiagent.ProcessError
import dev.nate.uiagent.ProcessFailure
import dev.nate.uiagent.ProcessTimeout
import dev.nate.uiagent.runProcess
import dev.nate.uiagent.runToFile
import java.io.File

const val GUEST_STATE = "guest"

enum class WayBack { RECENT_APPS, TASK }

interface DeviceOps {
    val serial: String? get() = null

    fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String? = null): String?

    fun reopen(app: String?, launch: Boolean, deeplink: String?): String?

    fun evictAndReturn(app: String, back: WayBack = WayBack.RECENT_APPS): String? = "this device cannot be asked to"

    val setupPhases: List<Pair<String, Long>> get() = emptyList()

    fun screenshot(dest: File): Boolean

    fun unresponsive(): String? = null

    fun logcatClear()

    fun logcatDump(dest: File): Boolean

    fun crashLog(): String = ""

    fun appVersionName(app: String?): String?
    fun deviceName(): String?
    fun androidCliVersion(): String?
    fun osVersion(): String? = null

    fun displayProfile(): String?
    fun isEmulator(): Boolean
    fun isDedicatedToSimul(): Boolean = isEmulator()
    fun wake() {}
    fun setDisplay(profile: DisplayProfile)
    fun resetDisplay()

    fun settingGet(namespace: String, key: String): String?
    fun settingPut(namespace: String, key: String, value: String)
    fun settingDelete(namespace: String, key: String)

    fun online(): Boolean? = null
    fun airplaneMode(): Boolean? = null
    fun setAirplaneMode(on: Boolean) {}
    fun reachedOverNetwork(): Boolean = false

    fun appLocales(app: String): String?
    fun setAppLocales(app: String, locales: String?)
}

class AdbOps(
    private val adbBin: String = "adb",
    private val androidBin: String = "android",
    private val statesDir: File? = null,
    override val serial: String? = null,
) : DeviceOps {

    private fun adb(vararg args: String): List<String> = adbCommand(adbBin, serial, *args)

    override var setupPhases: List<Pair<String, Long>> = emptyList()
        private set

    override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? {
        val phaseDone = phaseClock()
        val startsFromClearedData = clearData || appState != null
        if (startsFromClearedData && app != null) clearAppData(app)
        if (appState != null) restoreAppState(requireNotNull(app) { "setup.appState requires `app` in config.yaml" }, appState)
        phaseDone("restore")
        // pm clear wipes the per-app locale, so it is set after the clear.
        if (locale != null && app != null) setAppLocales(app, locale)
        phaseDone("locale")
        return open(app, launch, deeplink, phaseDone)
    }

    override fun reopen(app: String?, launch: Boolean, deeplink: String?): String? {
        val phaseDone = phaseClock()
        if (app != null) forceStop(app)
        phaseDone("stop")
        return open(app, launch, deeplink, phaseDone)
    }

    private fun phaseClock(): (String) -> Unit {
        val phases = mutableListOf<Pair<String, Long>>()
        var phaseStartedAt = System.currentTimeMillis()
        setupPhases = emptyList()
        return { name ->
            val now = System.currentTimeMillis()
            if (now - phaseStartedAt > 0) phases += name to now - phaseStartedAt
            phaseStartedAt = now
            setupPhases = phases.toList()
        }
    }

    private fun forceStop(app: String) {
        runCatching { runProcess(adb("shell", "am", "force-stop", app)) }
    }

    private fun clearAppData(app: String) {
        forceStop(app)
        runProcess(adb("shell", "pm", "clear", app))
        regrantNotificationPermission(app)
    }

    private fun regrantNotificationPermission(app: String) {
        runCatching { runProcess(adb("shell", "pm", "grant", app, "android.permission.POST_NOTIFICATIONS")) }
    }

    private fun restoreAppState(app: String, name: String) {
        val snapshot = File(statesDir ?: error("appState needs a .simul project"), "$name.tar")
        if (!snapshot.isFile) {
            val clearedDataIsTheWholeState = name == GUEST_STATE
            require(clearedDataIsTheWholeState) { "app state '$name' not found: ${snapshot.path} — create it with `simul state save $name`" }
            return
        }
        runProcess(adb("push", snapshot.path, SNAPSHOT_ON_DEVICE))
        runProcess(adb("shell", "run-as", app, "sh", "-c", "'tar xf $SNAPSHOT_ON_DEVICE'"))
        runCatching { runProcess(adb("shell", "rm", SNAPSHOT_ON_DEVICE)) }
    }

    private fun open(app: String?, launch: Boolean, deeplink: String?, phaseDone: (String) -> Unit): String? {
        val appToAwait = app?.takeIf { launch || deeplink != null }
        val drawnBeforeThisLaunch = appToAwait?.let { runCatching { fullyDrawnAll(launchLog(), it) }.getOrNull() } ?: emptyList()
        fun start() {
            if (launch && app != null) coldStart(app, deeplinkFollows = deeplink != null)
            if (deeplink != null) openDeeplink(deeplink, app)
        }
        start()
        phaseDone("launch")
        if (appToAwait == null) return null
        return awaitFullyDrawn(appToAwait, relaunch = ::start, drawnBeforeThisLaunch).also { phaseDone("fully drawn wait") }
    }

    private fun coldStart(app: String, deeplinkFollows: Boolean) {
        forceStop(app)
        runProcess(adb("shell", "monkey", "-p", app, "-c", "android.intent.category.LAUNCHER", "1"))
        if (deeplinkFollows) Thread.sleep(LAUNCH_HEAD_START_BEFORE_DEEPLINK_MS)
    }

    private fun openDeeplink(link: String, app: String?) {
        val pinnedToApp = listOfNotNull(app)
        val amStartStdout = runProcess(
            adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", link) + pinnedToApp
        )
        deeplinkError(amStartStdout)?.let { throw RuntimeException("deeplink not handled by app: $link — $it") }
    }

    private fun launchLog(): String =
        runProcess(adb("logcat", "-d", "-v", "brief", "ActivityTaskManager:I", "ActivityManager:I", "*:S"))

    private fun awaitFullyDrawn(app: String, relaunch: () -> Unit, drawnBeforeThisLaunch: List<String>): String? {
        var deadline = System.currentTimeMillis() + FULLY_DRAWN_TIMEOUT_MS
        var relaunched = false
        while (true) {
            val log = runCatching { launchLog() }.getOrDefault("")
            if (!relaunched && killedWithOldTask(log, app)) {
                relaunched = true
                System.err.println("setup: the launch was killed with the previous scenario's task — launching again")
                relaunch()
                deadline = System.currentTimeMillis() + FULLY_DRAWN_TIMEOUT_MS
                continue
            }
            drawnSince(drawnBeforeThisLaunch, fullyDrawnAll(log, app))?.let { return it }
            if (System.currentTimeMillis() >= deadline) return null
            Thread.sleep(FULLY_DRAWN_POLL_MS)
        }
    }

    override fun evictAndReturn(app: String, back: WayBack): String? {
        val pidsBefore = pids(app)
        if (pidsBefore.isEmpty()) return "the app is not running"
        val taskWhileInFront = resumedTask(resumedActivityLines(), app)
        if (back == WayBack.TASK && taskWhileInFront == null) return "the app's task was not found, and its task is the only way back on this device"
        key("KEYCODE_HOME")
        val killed = killInBackground(app, pidsBefore)
        val front = when (back) {
            WayBack.RECENT_APPS -> cameBackFromRecentApps(app, taskWhileInFront)
            WayBack.TASK -> cameBackByTask(app, checkNotNull(taskWhileInFront))
        }
        return when {
            !killed -> "its process was still running after `am kill` in the background (pid ${pidsBefore.joinToString(" ")}) — something keeps it out of the background, a foreground service for one"
            !front && back == WayBack.TASK -> "the app did not come back to the front when its task was asked for (`am task focus $taskWhileInFront`)"
            !front -> "the app did not come back to the front from the recent apps" +
                if (taskWhileInFront != null) ", nor when its task was asked for (`am task focus $taskWhileInFront`)" else ""
            else -> null
        }
    }

    private fun killInBackground(app: String, pidsBefore: Set<String>): Boolean {
        val deadline = System.currentTimeMillis() + EVICT_TIMEOUT_MS
        while (true) {
            // am kill passes over a process that is not in the background yet.
            Thread.sleep(EVICT_POLL_MS)
            runProcess(adb("shell", "am", "kill", app))
            val noProcessFromBeforeIsLeft = pids(app).none { it in pidsBefore }
            if (noProcessFromBeforeIsLeft || System.currentTimeMillis() >= deadline) return noProcessFromBeforeIsLeft
        }
    }

    private fun cameBackFromRecentApps(app: String, task: Int?): Boolean {
        key("KEYCODE_APP_SWITCH")
        Thread.sleep(RECENTS_OPEN_MS)
        key("KEYCODE_APP_SWITCH")
        val backBy = System.currentTimeMillis() + BACK_IN_FRONT_TIMEOUT_MS
        if (task == null) return inFrontBy(app, backBy)
        if (inFrontBy(app, System.currentTimeMillis() + RECENTS_RETURN_MS)) return true
        focusTask(task)
        return inFrontBy(app, backBy)
    }

    private fun cameBackByTask(app: String, task: Int): Boolean {
        focusTask(task)
        return inFrontBy(app, System.currentTimeMillis() + BACK_IN_FRONT_TIMEOUT_MS)
    }

    private fun focusTask(task: Int) {
        // am task focus is not in `am help`; an OS without it answers with an error.
        runCatching { runProcess(adb("shell", "am", "task", "focus", task.toString())) }
    }

    private fun inFrontBy(app: String, deadline: Long): Boolean {
        var front = inFront(app)
        while (!front && System.currentTimeMillis() < deadline) {
            Thread.sleep(EVICT_POLL_MS)
            front = inFront(app)
        }
        return front
    }

    private fun key(code: String) {
        runProcess(adb("shell", "input", "keyevent", code))
    }

    private fun pids(app: String): Set<String> =
        runProcess(adb("shell", "pidof $app || true")).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    private fun inFront(app: String): Boolean = resumedPackage(resumedActivityLines()) == app

    private fun resumedActivityLines(): String =
        runProcess(adb("shell", "dumpsys activity activities | grep -E 'ResumedActivity' || true"))

    override fun screenshot(dest: File): Boolean =
        runToFile(adb("exec-out", "screencap", "-p"), dest, SCREENCAP_TIMEOUT_MS) == null

    override fun unresponsive(): String? = shellNotAnswering() ?: displayStopped()

    private fun shellNotAnswering(): String? = try {
        val answered = runProcess(adb("shell", "echo", "ok"), PROBE_TIMEOUT_MS).trim() == "ok"
        if (answered) null else "adb shell does not answer"
    } catch (e: Exception) {
        "adb shell does not answer (${(e as? ProcessError)?.brief ?: e.message})"
    }

    private fun displayStopped(): String? = try {
        runProcess(adb("shell", "screencap -p > /dev/null"), SCREENCAP_TIMEOUT_MS)
        null
    } catch (e: ProcessTimeout) {
        "a screencap does not return within ${e.timeoutMs / 1000}s — the display has stopped"
    } catch (_: Exception) {
        null
    }

    override fun logcatClear() {
        logFirebaseAnalyticsEvents()
        runCatching { runProcess(adb("logcat", "-c")) }
    }

    private fun logFirebaseAnalyticsEvents() {
        runCatching { runProcess(adb("shell", "setprop", "log.tag.FA-SVC", "VERBOSE")) }
    }

    override fun logcatDump(dest: File): Boolean =
        runToFile(adb("logcat", "-d", "-v", "threadtime", "-v", "epoch"), dest) == null

    override fun crashLog(): String =
        runProcess(adb("logcat", "-d", "-v", "threadtime", *AppCrash.LOGCAT_FILTER.toTypedArray()))

    override fun appVersionName(app: String?): String? {
        if (app == null) return null
        return runCatching {
            runProcess(adb("shell", "dumpsys", "package", app))
                .lineSequence()
                .firstOrNull { "versionName=" in it }
                ?.substringAfter("versionName=")
                ?.trim()
        }.getOrNull()
    }

    override fun androidCliVersion(): String? = runCatching {
        runProcess(listOf(androidBin, "--version")).lineSequence()
            .map { it.trim() }.firstOrNull { it.matches(Regex("\\d+(\\.\\d+)+")) }
    }.getOrNull()

    override fun osVersion(): String? = runCatching {
        runProcess(adb("shell", "getprop", "ro.build.version.sdk")).trim().takeIf { it.matches(Regex("\\d+")) }?.let { "API $it" }
    }.getOrNull()

    override fun deviceName(): String? {
        val model = runCatching { runProcess(adb("shell", "getprop", "ro.product.model")).trim().ifEmpty { null } }.getOrNull()
        return if (serial == null) model else listOfNotNull(model, "($serial)").joinToString(" ")
    }

    override fun displayProfile(): String? = runCatching {
        parseWm(
            runProcess(adb("shell", "wm", "size")),
            runProcess(adb("shell", "wm", "density")),
        )
    }.getOrNull()

    override fun isEmulator(): Boolean = runCatching {
        runProcess(adb("shell", "getprop", "ro.kernel.qemu")).trim() == "1" ||
            runProcess(adb("shell", "getprop", "ro.boot.qemu")).trim() == "1"
    }.getOrDefault(false)

    fun installed(app: String): Boolean = runCatching { pmKnows(app) }.getOrDefault(false)

    fun isTv(): Boolean =
        runCatching { runProcess(adb("shell", "cmd", "package", "has-feature", LEANBACK_FEATURE)).trim() == "true" }.getOrDefault(false)

    fun notInstalled(app: String): String? {
        val known = try {
            pmKnows(app)
        } catch (e: ProcessFailure) {
            val pmExitedInSilence = e.stderr.isBlank()
            if (!pmExitedInSilence) return null
            false
        } catch (_: Exception) {
            return null
        }
        return if (known) null else notInstalledMessage(app, serial)
    }

    private fun pmKnows(app: String): Boolean =
        runProcess(adb("shell", "pm", "path", app)).lineSequence().any { it.startsWith("package:") }

    override fun isDedicatedToSimul(): Boolean =
        isEmulator() || runCatching { settingGet("global", DEDICATED_KEY) == "1" }.getOrDefault(false)

    override fun wake() {
        runCatching { runProcess(adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")) }
        runCatching { runProcess(adb("shell", "wm", "dismiss-keyguard")) }
    }

    override fun setDisplay(profile: DisplayProfile) {
        runProcess(adb("shell", "wm", "size", "${profile.width}x${profile.height}"))
        runProcess(adb("shell", "wm", "density", "${profile.density}"))
    }

    override fun resetDisplay() {
        runCatching { runProcess(adb("shell", "wm", "size", "reset")) }
        runCatching { runProcess(adb("shell", "wm", "density", "reset")) }
    }

    override fun settingGet(namespace: String, key: String): String? =
        runProcess(adb("shell", "settings", "get", namespace, key)).trim().takeIf { it != "null" }

    override fun settingPut(namespace: String, key: String, value: String) {
        runProcess(adb("shell", "settings", "put", namespace, key, quotedForDeviceShell(value)))
    }

    private fun quotedForDeviceShell(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    override fun settingDelete(namespace: String, key: String) {
        runProcess(adb("shell", "settings", "delete", namespace, key))
    }

    override fun online(): Boolean? = runCatching {
        // adb shell passes a command's exit code on only in its newer protocol, so the command prints it.
        val printedExitCode = runProcess(
            adb("shell", "timeout 5 nc -w 3 $ANDROID_CONNECTIVITY_CHECK_HOST 443 </dev/null >/dev/null 2>&1; echo \$?"),
            PROBE_TIMEOUT_MS,
        )
        onlineOf(printedExitCode)
    }.getOrNull()

    override fun airplaneMode(): Boolean? = runCatching {
        when (settingGet("global", "airplane_mode_on")) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }.getOrNull()

    override fun setAirplaneMode(on: Boolean) {
        runProcess(adb("shell", "cmd", "connectivity", "airplane-mode", if (on) "enable" else "disable"))
    }

    override fun reachedOverNetwork(): Boolean = runCatching {
        overNetwork(serial ?: runProcess(adb("get-serialno")).trim())
    }.getOrDefault(false)

    override fun appLocales(app: String): String? =
        parseAppLocales(runProcess(adb("shell", "cmd", "locale", "get-app-locales", app)), app)

    override fun setAppLocales(app: String, locales: String?) {
        val cmdLocaleStdout = runProcess(
            adb("shell", "cmd", "locale", "set-app-locales", app) +
                (if (locales.isNullOrEmpty()) emptyList() else listOf("--locales", locales))
        )
        localeError(cmdLocaleStdout)?.let { throw RuntimeException("could not set app locale '${locales ?: ""}' for $app: $it") }
    }

    fun saveState(app: String, dest: File): Boolean {
        forceStop(app)
        val err = runToFile(
            adb("exec-out", "run-as", app, "tar", "cf", "-", "--exclude=./cache", "--exclude=./code_cache", "."),
            dest, timeoutMs = STATE_SAVE_TIMEOUT_MS,
        ) ?: return true
        System.err.println("state save failed (run-as needs a debuggable build): ${err.take(200)}")
        return false
    }

    companion object {
        fun notInstalledMessage(app: String, serial: String?): String = """
            $app is not installed on the device${serial?.let { " ($it)" } ?: ""}
              simul runs the build that is on the device — it does not install one:
                - install a debug build of the app, e.g.  ./gradlew installDebug
                - or correct `app` in .simul/config.yaml: it is the applicationId of that build, which for a debug
                  build often carries a suffix (.debug, .dev)
        """.trimIndent()

        const val DEDICATED_KEY = "simul_device"

        const val FULLY_DRAWN_TIMEOUT_MS = 15_000L
        private const val FULLY_DRAWN_POLL_MS = 500L
        private const val LAUNCH_HEAD_START_BEFORE_DEEPLINK_MS = 3000L
        private const val SCREENCAP_TIMEOUT_MS = 20_000L
        private const val PROBE_TIMEOUT_MS = 10_000L
        private const val STATE_SAVE_TIMEOUT_MS = 120_000L
        private const val SNAPSHOT_ON_DEVICE = "/data/local/tmp/simul-state.tar"

        private const val EVICT_TIMEOUT_MS = 5_000L
        private const val EVICT_POLL_MS = 400L
        private const val RECENTS_OPEN_MS = 800L
        private const val BACK_IN_FRONT_TIMEOUT_MS = 10_000L
        private const val RECENTS_RETURN_MS = 4_000L

        private const val ANDROID_CONNECTIVITY_CHECK_HOST = "connectivitycheck.gstatic.com"
        private const val SHELL_CANNOT_EXECUTE = 126
        private const val SHELL_COMMAND_NOT_FOUND = 127

        fun onlineOf(printedExitCode: String): Boolean? =
            when (printedExitCode.trim().lineSequence().lastOrNull()?.trim()?.toIntOrNull()) {
                0 -> true
                null, SHELL_CANNOT_EXECUTE, SHELL_COMMAND_NOT_FOUND -> null
                else -> false
            }

        fun overNetwork(serial: String): Boolean = "_adb-tls-" in serial || Regex(".+:\\d+").matches(serial)

        fun resumedPackage(resumedActivityLines: String): String? =
            frontActivityLine(resumedActivityLines)?.let { Regex("ActivityRecord\\{\\S+ \\S+ ([^/\\s]+)/").find(it)?.groupValues?.get(1) }

        fun resumedTask(resumedActivityLines: String, app: String): Int? =
            frontActivityLine(resumedActivityLines)?.let {
                Regex("ActivityRecord\\{\\S+ \\S+ ${Regex.escape(app)}/\\S+ t(\\d+)\\}").find(it)?.groupValues?.get(1)?.toIntOrNull()
            }

        private fun frontActivityLine(resumedActivityLines: String): String? {
            val lines = resumedActivityLines.lines()
            return lines.firstOrNull { "topResumedActivity" in it } ?: lines.firstOrNull { "ResumedActivity" in it }
        }

        fun fullyDrawnAll(logcat: String, app: String): List<String> =
            Regex("Fully drawn ${Regex.escape(app)}/\\S+: (\\+\\S+)").findAll(logcat).map { it.groupValues[1] }.toList()

        fun drawnSince(before: List<String>, now: List<String>): String? {
            val reportedMore = now.size > before.size
            val lastReportDiffers = now.lastOrNull() != before.lastOrNull()
            return now.lastOrNull()?.takeIf { reportedMore || lastReportDiffers }
        }

        fun killedWithOldTask(logcat: String, app: String): Boolean {
            val lines = logcat.lines()
            val lastLaunch = lines.indexOfLast { "START u0" in it && "cmp=$app/" in it }
            return lastLaunch >= 0 && lines.drop(lastLaunch).any { "Killing" in it && ":$app/" in it && "remove-package-task" in it }
        }

        fun parseAppLocales(cmdLocaleStdout: String, app: String): String? {
            localeError(cmdLocaleStdout)?.let { throw RuntimeException("could not read app locale for $app: $it") }
            val list = Regex("are \\[([^\\]]*)]").find(cmdLocaleStdout)
                ?: throw RuntimeException("could not read app locale for $app: unexpected output '${cmdLocaleStdout.trim()}' (cmd locale needs Android 13+)")
            return list.groupValues[1].trim().ifEmpty { null }
        }

        private fun localeError(cmdLocaleStdout: String): String? =
            cmdLocaleStdout.lineSequence().map { it.trim() }
                .firstOrNull { it.startsWith("Unknown package") || it.startsWith("Error") || it.startsWith("Exception") }

        fun deeplinkError(amStartStdout: String): String? =
            amStartStdout.lineSequence().map { it.trim() }
                .firstOrNull { it.startsWith("Error:") || "unable to resolve Intent" in it }

        fun parseWm(sizeOut: String, densityOut: String): String? {
            fun effective(out: String, key: String): String? {
                val lines = out.lines().map { it.trim() }
                val overrideElsePhysical = lines.firstOrNull { it.startsWith("Override $key:") }
                    ?: lines.firstOrNull { it.startsWith("Physical $key:") }
                return overrideElsePhysical?.substringAfter(':')?.trim()
            }
            val size = effective(sizeOut, "size") ?: return null
            val density = effective(densityOut, "density") ?: return null
            return "$size@$density"
        }
    }
}
