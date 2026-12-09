package dev.nate.uiagent.device

import dev.nate.uiagent.ProcessFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AdbDeviceTest {
    private val dump = """[{"class":"android.widget.Button","text":"확인","interactions":["CLICKABLE"],"bounds":"[0,0][10,10]","center":"[5,5]"}]"""

    private val calls = mutableListOf<List<String>>()

    private fun adbDevice(serial: String? = null, onIdleRefused: (Long) -> Unit = {}, run: (List<String>) -> String) =
        AdbDevice(onCommand = calls::add, retryDelayMs = 0, onIdleRefused = onIdleRefused, serial = serial, run = run)

    private fun failure(argv: List<String>, stderr: String) = ProcessFailure(argv, 1, stderr)

    @Test
    fun `NO_IDLE re-requests the dump with --no-idle instead of waiting or failing`() {
        val device = adbDevice { argv ->
            if ("--no-idle" in argv) dump
            else throw failure(argv, "Could not obtain idle state\nThe following elements were producing layout events:\n  {...}\nRe-run layout with '--no-idle' to ignore layout events")
        }
        val layout = device.observe()
        assertEquals("확인", layout.elements.single().label)
        assertEquals(listOf(listOf("android", "layout"), listOf("android", "layout", "--no-idle")), calls)
    }

    @Test
    fun `a screen that refused the idle wait is dumped with --no-idle until the next gesture`() {
        var refused = 0
        val device = adbDevice(onIdleRefused = { refused++ }) { argv ->
            when {
                argv.first() == "adb" -> ""
                "--no-idle" in argv -> dump
                else -> throw failure(argv, "Could not obtain idle state")
            }
        }
        val idle = listOf("android", "layout")
        val noIdle = idle + "--no-idle"
        device.observe()
        device.observe()
        device.tap(5, 5)
        device.observe()
        assertEquals(listOf(idle, noIdle, noIdle, listOf("adb", "shell", "input", "tap", "5", "5"), idle, noIdle), calls)
        assertEquals(2, refused, "each refused idle wait is reported as lost time")
    }

    @Test
    fun `releaseAutomation force-stops the layout server and a tap alone is just the touch`() {
        val device = adbDevice { "" }
        device.releaseAutomation()
        device.tap(360, 1168)
        assertEquals(
            listOf(
                listOf("adb", "shell", "am", "force-stop", "com.android.cli.interact.instrumentation"),
                listOf("adb", "shell", "input", "tap", "360", "1168"),
            ),
            calls,
        )
    }

    @Test
    fun `a named device gets every command - adb -s and android --device`() {
        val device = adbDevice(serial = "emulator-5556") { argv -> if (argv[0] == "android" && argv[1] == "layout") dump else "" }
        device.observeWithoutIdleWait()
        device.tap(5, 5)
        device.inputText("a", null)
        assertEquals(
            listOf(
                listOf("android", "layout", "--device", "emulator-5556", "--no-idle"),
                listOf("adb", "-s", "emulator-5556", "shell", "input", "tap", "5", "5"),
                listOf("android", "input", "--device", "emulator-5556", "text", "--match", "first", "a", "focused=true"),
            ),
            calls,
        )
    }

    @Test
    fun `inputText is android input text aimed at the field's resource-id with or without its package, or at the focused element`() {
        val device = adbDevice { "" }
        device.inputText("타짜", "search_input")
        device.inputText("타짜", null)
        assertEquals(
            listOf(
                listOf("android", "input", "text", "--match", "first", "타짜", "id=/^(?:[A-Za-z0-9_.]+:id\\/)?search_input$/"),
                listOf("android", "input", "text", "--match", "first", "타짜", "focused=true"),
            ),
            calls,
        )
    }

    @Test
    fun `observeFast asks for --no-idle up front and does not re-request on NO_IDLE`() {
        val device = adbDevice { dump }
        assertEquals("확인", device.observeWithoutIdleWait().elements.single().label)
        assertEquals(listOf(listOf("android", "layout", "--no-idle")), calls)
    }

    @Test
    fun `NO_ROOT during cold start is retried and the eventual dump is used`() {
        var attempts = 0
        val device = adbDevice { argv ->
            if (++attempts < 3) throw failure(argv, "Could not obtain layout root") else dump
        }
        assertEquals("확인", device.observe().elements.single().label)
        assertEquals(3, attempts)
    }

    @Test
    fun `a persistent failure surfaces the CLI stderr instead of an empty screen`() {
        var attempts = 0
        val device = adbDevice { argv -> attempts++; throw failure(argv, "Unrecognized response from instrumentation server") }
        val ex = assertFailsWith<ProcessFailure> { device.observe() }
        assertTrue("Unrecognized response" in ex.message!!)
        assertEquals(5, attempts, "all retries used")
    }

    @Test
    fun `blank output after every retry still yields an empty layout (pre-16406183 behaviour)`() {
        val device = adbDevice { "" }
        assertTrue(device.observe().elements.isEmpty())
    }

    private val graphicsInfo = """
        ** Graphics info for pid 10931 [com.example.app] **

        Stats since: 1015919736607ns
        Total frames rendered: 829
        Janky frames: 72 (8.69%)

        Window: com.example.app/com.example.app.MainActivity
        Total frames rendered: 31
    """.trimIndent()

    @Test
    fun `the frames the app has drawn are the process's total in gfxinfo, asked without a line in the trace`() {
        val asked = mutableListOf<List<String>>()
        val device = AdbDevice(onCommand = calls::add, serial = "emulator-5554", app = "com.example.app", run = { argv -> asked += argv; graphicsInfo })

        assertEquals(829L, device.framesDrawnByTheApp())
        assertEquals(listOf(listOf("adb", "-s", "emulator-5554", "shell", "dumpsys", "gfxinfo", "com.example.app")), asked)
        assertEquals(emptyList(), calls)
    }

    @Test
    fun `the frames drawn are unknown without an app, when the app is not running, or when adb fails`() {
        assertEquals(null, AdbDevice(run = { graphicsInfo }).framesDrawnByTheApp())
        assertEquals(null, AdbDevice(app = "com.example.app", run = { "No process found for: com.example.app" }).framesDrawnByTheApp())
        assertEquals(null, AdbDevice(app = "com.example.app", run = { argv -> throw failure(argv, "device offline") }).framesDrawnByTheApp())
    }
}
