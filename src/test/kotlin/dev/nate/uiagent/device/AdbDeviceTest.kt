package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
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
                listOf("android", "input", "--device", "emulator-5556", "text", "--match", "first", "a", focusedField),
            ),
            calls,
        )
    }

    private val askedTheInputMethod = listOf("adb", "shell", "dumpsys", "input_method")
    private val askedTheWindows = listOf("adb", "shell", "dumpsys", "window", "displays")
    private val shown = "  mShowRequested=true mInputShown=true mInFullscreenMode=false"
    private val navigationBar = "      InsetsSource id=e0640001 type=navigationBars frame=[0,1232][720,1280] visible=true flags=SUPPRESS_SCRIM sideHint=BOTTOM"
    private fun windowsWithTheKeyboardAt(frame: String) =
        "$navigationBar\n      InsetsSource id=3 type=ime frame=$frame visible=true flags= sideHint=BOTTOM boundingRects=null"

    private fun deviceSaying(inputMethod: String, windows: String) =
        adbDevice { argv -> if (argv == askedTheInputMethod) inputMethod else windows }

    @Test
    fun `a keyboard that is shown and reaches above the navigation bar takes room from the app`() {
        assertEquals(true, deviceSaying(shown, windowsWithTheKeyboardAt("[0,682][720,1280]")).keyboardTakesRoomFromTheApp())
        assertEquals(listOf(askedTheInputMethod, askedTheWindows), calls)
    }

    @Test
    fun `a keyboard that floats holds only the navigation bar's place and takes no room - back would go to the app`() {
        assertEquals(false, deviceSaying(shown, windowsWithTheKeyboardAt("[0,1232][720,1280]")).keyboardTakesRoomFromTheApp())
    }

    @Test
    fun `a keyboard that is not shown takes no room, and the windows are not asked`() {
        assertEquals(false, deviceSaying("  mInputShown=false", windowsWithTheKeyboardAt("[0,682][720,1280]")).keyboardTakesRoomFromTheApp())
        assertEquals(listOf(askedTheInputMethod), calls)
        assertEquals(false, adbDevice { argv -> throw failure(argv, "device offline") }.keyboardTakesRoomFromTheApp())
    }

    @Test
    fun `where the windows do not say where the keyboard is, a shown keyboard counts as taking room`() {
        assertEquals(true, deviceSaying(shown, "WINDOW MANAGER DISPLAY CONTENTS").keyboardTakesRoomFromTheApp())
        assertEquals(true, deviceSaying(shown, navigationBar).keyboardTakesRoomFromTheApp())
        val windowsCannotBeAsked = adbDevice { argv -> if (argv == askedTheInputMethod) shown else throw failure(argv, "device offline") }
        assertEquals(true, windowsCannotBeAsked.keyboardTakesRoomFromTheApp())
    }

    private val focusedField = "focused=true,class=/(EditText|CompleteTextView)$/"
    private val anySearchInput = "id=/^(?:[A-Za-z0-9_.]+:id\\/)?search_input$/"

    @Test
    fun `text goes into the element of the field's id that holds the focus - the field was just tapped, and another element may share its id`() {
        val device = adbDevice { "" }
        device.inputText("타짜", "search_input")
        assertEquals(listOf(listOf("android", "input", "text", "--match", "first", "타짜", "$anySearchInput,focused=true")), calls)
    }

    @Test
    fun `when none of that id holds the focus the text goes to the first of that id, and its refusal is the one that is told`() {
        val noneFocused = adbDevice { argv -> if (argv.last().endsWith("focused=true")) throw failure(argv, "No matching elements") else "" }
        noneFocused.inputText("타짜", "search_input")
        assertEquals(
            listOf(
                listOf("android", "input", "text", "--match", "first", "타짜", "$anySearchInput,focused=true"),
                listOf("android", "input", "text", "--match", "first", "타짜", anySearchInput),
            ),
            calls,
        )

        val refusedBothWays = adbDevice { argv ->
            throw failure(argv, if (argv.last().endsWith("focused=true")) "No matching elements" else "Target element is not editable:")
        }
        val refusal = kotlin.test.assertFailsWith<ProcessFailure> { refusedBothWays.inputText("타짜", "search_input") }
        assertEquals("Target element is not editable:", refusal.stderr)
    }

    @Test
    fun `a field without an id is the focused field of a class that takes text, an AutoCompleteTextView too`() {
        val device = adbDevice { "" }
        device.inputText("타짜", null)
        assertEquals(listOf(listOf("android", "input", "text", "--match", "first", "타짜", focusedField)), calls)
        val takesText = Regex(focusedField.substringAfter("class=/").removeSuffix("/"))
        assertEquals(
            listOf(true, true, true, false, false),
            listOf("android.widget.EditText", "android.widget.AutoCompleteTextView", "android.widget.MultiAutoCompleteTextView",
                "android.view.View", "android.widget.TextView").map { takesText.containsMatchIn(it) },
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

    private val okButton = ServerNode(text = "확인", interactions = listOf("clickable"), bounds = Bounds(0, 0, 10, 10))
    private fun answer(status: ServerLayout.Status = ServerLayout.Status.SUCCESS, vararg roots: ServerNode = arrayOf(okButton)) =
        ServerLayout(status, roots.map { ServerWindow(isApplication = true, layer = 0, active = true, root = it) })

    private fun deviceWith(server: LayoutServer, onIdleRefused: (Long) -> Unit = {}, cli: (List<String>) -> String = { dump }) =
        AdbDevice(onCommand = calls::add, retryDelayMs = 0, onIdleRefused = onIdleRefused, layoutServer = server, run = cli)

    @Test
    fun `the layout is read from the server on the device, without starting the CLI`() {
        val waits = mutableListOf<Boolean>()
        val device = deviceWith({ waitForIdle -> waits += waitForIdle; answer() }, cli = { error("the CLI was started: $it") })

        assertEquals("확인", device.observe().elements.single().label)
        assertEquals("확인", device.observeWithoutIdleWait().elements.single().label)
        assertEquals(listOf(true, false), waits)
        assertEquals(listOf(listOf("layout-server", "layout"), listOf("layout-server", "layout", "--no-idle")), calls)
    }

    @Test
    fun `when the server cannot be reached the CLI reads the layout, and the server is tried again next time`() {
        var up = false
        val device = deviceWith({ if (up) answer() else throw java.io.IOException("closed") })

        assertEquals("확인", device.observe().elements.single().label)
        assertEquals(listOf(listOf("layout-server", "layout"), listOf("android", "layout")), calls)

        up = true
        calls.clear()
        device.observe()
        assertEquals(listOf(listOf("layout-server", "layout")), calls)
    }

    @Test
    fun `a server that failed three reads in a row is left alone`() {
        var asked = 0
        val device = deviceWith({ asked++; throw java.io.IOException("closed") })

        repeat(5) { device.observe() }

        assertEquals(3, asked)
    }

    @Test
    fun `a read that worked forgets the failures before it`() {
        var asked = 0
        val device = deviceWith({ asked++; if (asked % 3 == 0) answer() else throw java.io.IOException("closed") })

        repeat(9) { device.observe() }

        assertEquals(9, asked)
    }

    @Test
    fun `a server that refuses the idle wait is asked again without it, until the next gesture`() {
        var refused = 0
        val waits = mutableListOf<Boolean>()
        val device = deviceWith(
            { waitForIdle -> waits += waitForIdle; if (waitForIdle) answer(ServerLayout.Status.NO_IDLE) else answer() },
            onIdleRefused = { refused++ },
            cli = { argv -> if (argv.first() == "adb") "" else error("the CLI was started: $argv") },
        )

        assertEquals("확인", device.observe().elements.single().label)
        device.observe()
        assertEquals(listOf(true, false, false), waits)
        assertEquals(1, refused)

        device.tap(1, 1)
        device.observe()
        assertEquals(listOf(true, false, false, true, false), waits)
    }

    @Test
    fun `a screen the server finds nothing on goes to the CLI, and does not count against the server`() {
        var asked = 0
        val device = deviceWith({ asked++; answer(roots = arrayOf(ServerNode(bounds = Bounds(0, 0, 10, 10)))) })

        repeat(4) { assertEquals("확인", device.observe().elements.single().label) }

        assertEquals(4, asked)
    }

    @Test
    fun `a server with no root to give goes to the CLI`() {
        val device = deviceWith({ answer(ServerLayout.Status.NO_ROOT) })

        assertEquals("확인", device.observe().elements.single().label)
        assertEquals(listOf(listOf("layout-server", "layout"), listOf("android", "layout")), calls)
    }
}
