package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.Point
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun varint(value: Long): ByteArray {
    val out = ByteArrayOutputStream()
    var rest = value
    while (rest and 0x7fL.inv() != 0L) {
        out.write((rest and 0x7f or 0x80).toInt())
        rest = rest ushr 7
    }
    out.write(rest.toInt())
    return out.toByteArray()
}

private fun number(field: Int, value: Int): ByteArray = varint((field shl 3).toLong()) + varint(value.toLong())
private fun bytes(field: Int, value: ByteArray): ByteArray = varint((field shl 3 or 2).toLong()) + varint(value.size.toLong()) + value
private fun text(field: Int, value: String): ByteArray = bytes(field, value.toByteArray(Charsets.UTF_8))

private const val CLICKABLE = 2
private const val FOCUSABLE = 3
private const val SCROLLABLE = 4
private const val SELECTED = 3
private const val APPLICATION = 1
private const val SYSTEM = 3
private const val SUCCESS = 1
private const val NO_IDLE = 3

private fun rect(left: Int, top: Int, right: Int, bottom: Int): ByteArray = number(1, left) + number(2, top) + number(3, right) + number(4, bottom)

private fun wireNode(
    text: String = "",
    resourceId: String = "",
    contentDesc: String = "",
    interactions: List<Int> = emptyList(),
    state: List<Int> = emptyList(),
    bounds: ByteArray = rect(0, 0, 100, 40),
    visible: Boolean = true,
    children: List<ByteArray> = emptyList(),
): ByteArray =
    text(1, "android.view.View") + text(2, text) + text(3, resourceId) + text(4, contentDesc) +
        interactions.fold(ByteArray(0)) { acc, it -> acc + number(6, it) } +
        (if (state.isEmpty()) ByteArray(0) else bytes(7, state.fold(ByteArray(0)) { acc, it -> acc + varint(it.toLong()) })) +
        bytes(8, bounds) + number(9, if (visible) 1 else 0) +
        children.fold(ByteArray(0)) { acc, it -> acc + bytes(10, it) }

private fun wireWindow(root: ByteArray, type: Int = APPLICATION, layer: Int = 0, active: Boolean = true): ByteArray =
    bytes(1, root) + text(2, "창") + number(3, if (active) 1 else 0) + number(6, layer) + number(8, type)

private fun wireResponse(status: Int, vararg windows: ByteArray): ByteArray =
    bytes(1, number(1, status) + windows.fold(ByteArray(0)) { acc, it -> acc + bytes(2, it) })

class LayoutServerTest {

    @Test
    fun `a layout request waits for idle the way the CLI does, and --no-idle sends no waits`() {
        assertContentEquals(byteArrayOf(0x0a, 0x06, 0x08, 0xe8.toByte(), 0x07, 0x10, 0xb8.toByte(), 0x17), InteractWire.layoutRequest(waitForIdle = true))
        assertContentEquals(byteArrayOf(0x0a, 0x00), InteractWire.layoutRequest(waitForIdle = false))
        assertContentEquals(byteArrayOf(0, 0, 0, 2, 0x0a, 0x00), InteractWire.framed(InteractWire.layoutRequest(waitForIdle = false)))
    }

    @Test
    fun `the server's answer is read into windows and nodes`() {
        val button = wireNode(text = "확인", resourceId = "com.app:id/ok", interactions = listOf(CLICKABLE, FOCUSABLE), state = listOf(SELECTED), bounds = rect(10, 20, 110, 60))
        val answer = InteractWire.layoutIn(wireResponse(SUCCESS, wireWindow(wireNode(children = listOf(button)), layer = 2)))

        assertEquals(ServerLayout.Status.SUCCESS, answer.status)
        val window = answer.windows.single()
        assertTrue(window.isApplication && window.active)
        assertEquals(2, window.layer)
        val node = window.root!!.children.single()
        assertEquals("확인", node.text)
        assertEquals("com.app:id/ok", node.resourceId)
        assertEquals(listOf("clickable", "focusable"), node.interactions)
        assertEquals(listOf("selected"), node.state)
        assertEquals(Bounds(10, 20, 110, 60), node.bounds)
        assertTrue(node.visibleToUser)
    }

    @Test
    fun `bounds above or left of the screen are read as negative numbers`() {
        val answer = InteractWire.layoutIn(wireResponse(SUCCESS, wireWindow(wireNode(text = "위로 밀린 글", bounds = rect(-8, -120, 100, 40)))))

        assertEquals(Bounds(-8, -120, 100, 40), answer.windows.single().root!!.bounds)
    }

    @Test
    fun `an answer that carries the server's error, or no layout, is a failure`() {
        assertFailsWith<IOException> { InteractWire.layoutIn(text(5, "boom")) }
        assertFailsWith<IOException> { InteractWire.layoutIn(ByteArray(0)) }
        assertFailsWith<IOException> { InteractWire.layoutIn(byteArrayOf(0x0a, 0x7f, 0x01)) }
    }

    @Test
    fun `the status the server refuses the idle wait with is told apart`() {
        assertEquals(ServerLayout.Status.NO_IDLE, InteractWire.layoutIn(wireResponse(NO_IDLE)).status)
    }

    @Test
    fun `the layout is what the CLI prints - a node that is not visible is left out, what is under it stays`() {
        val tab = wireNode(resourceId = "com.app:id/home", interactions = listOf(FOCUSABLE), state = listOf(SELECTED), bounds = rect(0, 1232, 144, 1344))
        val barNotVisibleItself = wireNode(visible = false, children = listOf(tab))
        val hiddenButton = wireNode(text = "숨은 버튼", interactions = listOf(CLICKABLE), visible = false)
        val layout = InteractWire.layoutIn(wireResponse(SUCCESS, wireWindow(wireNode(children = listOf(barNotVisibleItself, hiddenButton))))).toLogicalLayout()

        val only = layout.elements.single()
        assertEquals("home", only.resourceId)
        assertEquals(listOf("selected"), only.state)
        assertEquals(Point(72, 1288), only.center)
    }

    @Test
    fun `a node that carries nothing but a testTag is in the layout, around what is under it - a view's id alone is not`() {
        val name = wireNode(text = "simul202", resourceId = "name_text", bounds = rect(168, 225, 300, 263))
        val release = wireNode(text = "해제", resourceId = "release", interactions = listOf(CLICKABLE, FOCUSABLE), bounds = rect(616, 196, 712, 292))
        val row = wireNode(resourceId = "block_user_item", bounds = rect(0, 172, 720, 316), children = listOf(name, release))
        val list = wireNode(resourceId = "list", bounds = rect(0, 162, 720, 1120), children = listOf(row))
        val tagThatDoesNotShow = wireNode(resourceId = "loading_bar", visible = false)
        val viewContainer = wireNode(resourceId = "com.app:id/fragment_container", bounds = rect(0, 0, 720, 1120), children = listOf(list, tagThatDoesNotShow))

        val layout = InteractWire.layoutIn(wireResponse(SUCCESS, wireWindow(viewContainer))).toLogicalLayout()

        assertEquals(listOf("list", "block_user_item", "name_text", "release"), layout.elements.map { it.resourceId })
        val (theList, theRow, theName, theButton) = layout.elements
        assertEquals(listOf(null, theList.id, theRow.id, theRow.id), layout.elements.map { it.parentId }, "the row holds what is in it")
        assertEquals(listOf(null, null, "simul202", "해제"), layout.elements.map { it.label })
        assertEquals(listOf(null, null, "label", null), layout.elements.map { it.kind }, "a tagged group is not text")
        assertEquals(Point(360, 244), theRow.center)
        assertEquals(emptySet(), layout.packages, "a testTag has no package")
    }

    @Test
    fun `containers the CLI does not print do not count toward the packages on screen`() {
        val label = wireNode(text = "구독", bounds = rect(0, 0, 100, 40))
        val frameworkContainer = wireNode(resourceId = "android:id/content", children = listOf(label))
        val layout = InteractWire.layoutIn(wireResponse(SUCCESS, wireWindow(frameworkContainer))).toLogicalLayout()

        assertEquals("구독", layout.elements.single().label)
        assertEquals(emptySet(), layout.packages)
    }

    @Test
    fun `packages are those of the ids the CLI prints, state-only nodes included`() {
        val selectedTabFrame = wireNode(resourceId = "com.app:id/tab", state = listOf(SELECTED))
        val button = wireNode(text = "결제", resourceId = "com.android.vending:id/buy", interactions = listOf(CLICKABLE))
        val layout = InteractWire.layoutIn(wireResponse(SUCCESS, wireWindow(wireNode(children = listOf(selectedTabFrame, button))))).toLogicalLayout()

        assertEquals(setOf("com.app", "com.android.vending"), layout.packages)
        assertEquals("buy", layout.elements.single().resourceId)
    }

    @Test
    fun `blank text is no text`() {
        val list = wireNode(text = " ", interactions = listOf(SCROLLABLE), bounds = rect(0, 0, 720, 1000))
        val layout = InteractWire.layoutIn(wireResponse(SUCCESS, wireWindow(list))).toLogicalLayout()

        assertNull(layout.elements.single().label)
    }

    @Test
    fun `the windows read are the application windows in front - the active one, not the system bars`() {
        val statusBar = wireWindow(wireNode(text = "12:56"), type = SYSTEM, layer = 5, active = false)
        val appBehind = wireWindow(wireNode(text = "뒤의 화면"), layer = 1, active = false)
        val sheetInFront = wireWindow(wireNode(text = "앞의 시트"), layer = 2, active = true)
        val layout = InteractWire.layoutIn(wireResponse(SUCCESS, statusBar, appBehind, sheetInFront)).toLogicalLayout()

        assertEquals(listOf("앞의 시트"), layout.elements.map { it.label })
    }

    @Test
    fun `with no active application window, every application window is read, topmost first`() {
        val below = wireWindow(wireNode(text = "아래"), layer = 1, active = false)
        val above = wireWindow(wireNode(text = "위"), layer = 2, active = false)
        val layout = InteractWire.layoutIn(wireResponse(SUCCESS, below, above)).toLogicalLayout()

        assertEquals(listOf("위", "아래"), layout.elements.map { it.label })
    }

    private class FakeAdbServer(private val answer: ByteArray, private val refuse: String? = null) : AutoCloseable {
        private val listening = ServerSocket(0)
        val port: Int get() = listening.localPort
        val asked = mutableListOf<String>()
        var request: ByteArray? = null

        private val serving = thread {
            listening.accept().use { socket ->
                val from = DataInputStream(socket.getInputStream())
                val to = socket.getOutputStream()
                fun service(): String = String(from.readNBytes(String(from.readNBytes(4)).toInt(16)), Charsets.UTF_8)
                asked += service()
                to.write("OKAY".toByteArray())
                asked += service()
                if (refuse != null) {
                    to.write(("FAIL" + "%04x".format(refuse.length) + refuse).toByteArray())
                    return@use
                }
                to.write("OKAY".toByteArray())
                request = from.readNBytes(from.readInt())
                to.write(InteractWire.framed(answer))
                to.flush()
            }
        }

        override fun close() {
            serving.join(2_000)
            listening.close()
        }
    }

    @Test
    fun `the server on the device is reached through adb - the device, then its socket, then one framed request`() {
        FakeAdbServer(wireResponse(SUCCESS, wireWindow(wireNode(text = "확인")))).use { adb ->
            val answer = LayoutServerOverAdb(serial = "emulator-5554", adbServerPort = adb.port).layout(waitForIdle = false)

            assertEquals("확인", answer.windows.single().root!!.text)
            assertEquals(listOf("host:transport:emulator-5554", "localabstract:com.android.cli.interact.server"), adb.asked)
            assertContentEquals(InteractWire.layoutRequest(waitForIdle = false), adb.request)
        }
    }

    @Test
    fun `with no serial, adb picks the only device`() {
        FakeAdbServer(wireResponse(SUCCESS)).use { adb ->
            LayoutServerOverAdb(serial = null, adbServerPort = adb.port).layout(waitForIdle = true)

            assertEquals("host:transport-any", adb.asked.first())
        }
    }

    @Test
    fun `a device with no server listening is a failure that says what adb said`() {
        FakeAdbServer(ByteArray(0), refuse = "closed").use { adb ->
            val failure = assertFailsWith<IOException> { LayoutServerOverAdb(serial = null, adbServerPort = adb.port).layout(waitForIdle = true) }

            assertTrue("closed" in failure.message!!, failure.message)
        }
    }

    @Test
    fun `no adb server to connect to is a failure`() {
        val freePort = ServerSocket(0).use { it.localPort }

        assertFailsWith<IOException> { LayoutServerOverAdb(serial = null, adbServerPort = freePort).layout(waitForIdle = true) }
    }
}
