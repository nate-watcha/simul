package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LayoutAdapter
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.ProcessFailure
import dev.nate.uiagent.runProcess
import java.io.IOException

internal const val LEANBACK_FEATURE = "android.software.leanback"

interface Device {
    fun observe(): LogicalLayout

    fun observeWithoutIdleWait(): LogicalLayout = observe()

    fun tap(x: Int, y: Int)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int)

    fun inputText(text: String, resourceId: String?)
    fun keyBack()
    fun sleep(ms: Long)

    fun keyboardTakesRoomFromTheApp(): Boolean = false

    val isTv: Boolean get() = false

    fun pressKeys(keycodes: List<String>): Unit = throw UnsupportedOperationException("this device takes no key presses")

    fun releaseAutomation() {}
}

fun adbCommand(adbBin: String, serial: String?, vararg args: String): List<String> =
    listOf(adbBin) + (serial?.let { listOf("-s", it) } ?: emptyList()) + args

class AdbDevice(
    private val adbBin: String = "adb",
    private val androidBin: String = "android",
    private val onCommand: (List<String>) -> Unit = {},
    private val retryDelayMs: Long = 1000L,
    private val onIdleRefused: (Long) -> Unit = {},
    private val serial: String? = null,
    private val layoutServer: LayoutServer? = null,
    private val run: (List<String>) -> String = { runProcess(it) },
) : Device {

    private var idleWaitRefusedSinceLastGesture = false
    private var serverReadsFailedInARow = 0

    override fun observe(): LogicalLayout = observe(skipIdleWait = idleWaitRefusedSinceLastGesture)

    override fun observeWithoutIdleWait(): LogicalLayout = observe(skipIdleWait = true)

    private fun observe(skipIdleWait: Boolean): LogicalLayout =
        layoutFromTheServerOnTheDevice(skipIdleWait) ?: layoutFromTheCli(skipIdleWait)

    private fun layoutFromTheServerOnTheDevice(skipIdleWait: Boolean): LogicalLayout? {
        val server = layoutServer?.takeIf { serverReadsFailedInARow < SERVER_READS_FAILED_UNTIL_LEFT_ALONE } ?: return null
        val answer = try {
            answerOf(server, skipIdleWait)
        } catch (ex: IOException) {
            null
        }
        serverReadsFailedInARow = if (answer == null) serverReadsFailedInARow + 1 else 0
        return answer?.toLogicalLayout()?.takeIf { it.elements.isNotEmpty() }
    }

    private fun answerOf(server: LayoutServer, skipIdleWait: Boolean): ServerLayout? {
        onCommand(serverCommand(skipIdleWait))
        val startedAt = System.currentTimeMillis()
        val answer = server.layout(waitForIdle = !skipIdleWait)
        val idleWaitRefused = answer.status == ServerLayout.Status.NO_IDLE
        if (!idleWaitRefused) return answer.takeIf { it.status == ServerLayout.Status.SUCCESS }
        onIdleRefused(System.currentTimeMillis() - startedAt)
        idleWaitRefusedSinceLastGesture = true
        onCommand(serverCommand(skipIdleWait = true))
        return server.layout(waitForIdle = false).takeIf { it.status == ServerLayout.Status.SUCCESS }
    }

    private fun serverCommand(skipIdleWait: Boolean): List<String> =
        listOf(LAYOUT_SERVER_ON_DEVICE, "layout") + (if (skipIdleWait) listOf(NO_IDLE_FLAG) else emptyList())

    private fun layoutFromTheCli(skipIdleWait: Boolean): LogicalLayout {
        val argv = androidCommand("layout") + (if (skipIdleWait) listOf(NO_IDLE_FLAG) else emptyList())
        var lastFailure: ProcessFailure? = null
        repeat(OBSERVE_ATTEMPTS) { attempt ->
            val dump = try {
                layoutDump(argv)
            } catch (ex: ProcessFailure) {
                lastFailure = ex
                ""
            }
            if (dump.isNotBlank()) return LayoutAdapter.adapt(dump)
            if (attempt < OBSERVE_ATTEMPTS - 1) Thread.sleep(retryDelayMs)
        }
        lastFailure?.let { throw it }
        return LogicalLayout(emptyList())
    }

    private fun layoutDump(argv: List<String>): String {
        onCommand(argv)
        val startedAt = System.currentTimeMillis()
        return try {
            run(argv)
        } catch (ex: ProcessFailure) {
            val idleWaitRefused = IDLE_WAIT_REFUSED_STDERR in ex.stderr && NO_IDLE_FLAG !in argv
            if (!idleWaitRefused) throw ex
            onIdleRefused(System.currentTimeMillis() - startedAt)
            idleWaitRefusedSinceLastGesture = true
            val withoutIdleWait = argv + NO_IDLE_FLAG
            onCommand(withoutIdleWait)
            run(withoutIdleWait)
        }
    }

    override fun tap(x: Int, y: Int) = input("tap", "$x", "$y")

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) =
        input("swipe", "$x1", "$y1", "$x2", "$y2", "$durationMs")

    override fun keyBack() = input("keyevent", "KEYCODE_BACK")

    override fun keyboardTakesRoomFromTheApp(): Boolean {
        val keyboardIsShown = dumpsys("input_method")?.contains(KEYBOARD_IS_SHOWN) == true
        return keyboardIsShown && !keyboardFloatsOverTheApp()
    }

    private fun keyboardFloatsOverTheApp(): Boolean {
        val windows = dumpsys("window", "displays") ?: return false
        val keyboard = insetsFrame("ime", windows) ?: return false
        val navigationBar = insetsFrame("navigationBars", windows) ?: return false
        return keyboard.x0 >= navigationBar.x0 && keyboard.y0 >= navigationBar.y0 &&
            keyboard.x1 <= navigationBar.x1 && keyboard.y1 <= navigationBar.y1
    }

    private fun insetsFrame(type: String, windows: String): Bounds? =
        Regex("InsetsSource id=\\S+ type=$type frame=\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]").find(windows)
            ?.destructured?.let { (x0, y0, x1, y1) -> Bounds(x0.toInt(), y0.toInt(), x1.toInt(), y1.toInt()) }

    private fun dumpsys(vararg service: String): String? {
        val argv = adbCommand(adbBin, serial, "shell", "dumpsys", *service)
        onCommand(argv)
        return runCatching { run(argv) }.getOrNull()
    }

    override val isTv: Boolean by lazy {
        runCatching { run(adbCommand(adbBin, serial, "shell", "cmd", "package", "has-feature", LEANBACK_FEATURE)).trim() == "true" }.getOrDefault(false)
    }

    override fun pressKeys(keycodes: List<String>) = input("keyevent", *keycodes.toTypedArray())

    override fun inputText(text: String, resourceId: String?) {
        val anyOfThatId = resourceId?.let { "id=/^$OPTIONAL_PACKAGE_PREFIX${escapedForSlashDelimitedRegex(it)}$/" }
            ?: return setText(text, FOCUSED_FIELD)
        try {
            setText(text, "$anyOfThatId,$HOLDS_THE_FOCUS")
        } catch (noneOfThatIdHoldsTheFocus: ProcessFailure) {
            setText(text, anyOfThatId)
        }
    }

    private fun setText(text: String, field: String) {
        val argv = androidCommand("input") + listOf("text", "--match", "first", text, field)
        idleWaitRefusedSinceLastGesture = false
        onCommand(argv)
        run(argv)
    }

    override fun releaseAutomation() = shell("am", "force-stop", LAYOUT_SERVER_HOLDING_UI_AUTOMATION)

    override fun sleep(ms: Long) = Thread.sleep(ms)

    private fun input(vararg args: String) {
        idleWaitRefusedSinceLastGesture = false
        shell("input", *args)
    }

    private fun shell(vararg args: String) {
        val argv = adbCommand(adbBin, serial, "shell", *args)
        onCommand(argv)
        run(argv)
    }

    // Unlike adb, the android CLI does not read ANDROID_SERIAL.
    private fun androidCommand(command: String): List<String> =
        listOf(androidBin, command) + ((serial ?: System.getenv("ANDROID_SERIAL"))?.let { listOf("--device", it) } ?: emptyList())

    private fun escapedForSlashDelimitedRegex(s: String): String =
        s.replace(Regex("[\\\\.\\[\\]{}()*+?^\$|/]")) { "\\" + it.value }

    private companion object {
        const val OBSERVE_ATTEMPTS = 5
        const val SERVER_READS_FAILED_UNTIL_LEFT_ALONE = 3
        const val LAYOUT_SERVER_ON_DEVICE = "layout-server"
        const val NO_IDLE_FLAG = "--no-idle"
        const val IDLE_WAIT_REFUSED_STDERR = "Could not obtain idle state"
        const val LAYOUT_SERVER_HOLDING_UI_AUTOMATION = "com.android.cli.interact.instrumentation"
        const val HOLDS_THE_FOCUS = "focused=true"
        const val FOCUSED_FIELD = "$HOLDS_THE_FOCUS,class=/(EditText|CompleteTextView)$/"
        const val KEYBOARD_IS_SHOWN = "mInputShown=true"
        const val OPTIONAL_PACKAGE_PREFIX = "(?:[A-Za-z0-9_.]+:id\\/)?"
    }
}
