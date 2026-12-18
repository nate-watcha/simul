package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LayoutAdapter
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Point
import dev.nate.uiagent.RawNode
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

fun interface LayoutServer {
    fun layout(waitForIdle: Boolean): ServerLayout
}

class ServerLayout(val status: Status, val windows: List<ServerWindow>) {
    enum class Status { UNKNOWN, SUCCESS, NO_ROOT, NO_IDLE }
}

class ServerWindow(val isApplication: Boolean, val layer: Int, val active: Boolean, val root: ServerNode?)

class ServerNode(
    val text: String = "",
    val contentDesc: String = "",
    val resourceId: String = "",
    val interactions: List<String> = emptyList(),
    val state: List<String> = emptyList(),
    val bounds: Bounds? = null,
    val visibleToUser: Boolean = true,
    val children: List<ServerNode> = emptyList(),
) {
    val isInTheLayoutTheCliPrints: Boolean
        get() = visibleToUser && (interactions.isNotEmpty() || state.isNotEmpty() || text.isNotBlank() || contentDesc.isNotBlank())

    val hasTestTag: Boolean get() = LayoutAdapter.isTestTag(resourceId)

    val isInTheLayout: Boolean get() = isInTheLayoutTheCliPrints || (visibleToUser && hasTestTag)
}

fun ServerLayout.toLogicalLayout(): LogicalLayout {
    val packages = linkedSetOf<String>()
    val roots = windowsTheUserActsIn().mapNotNull { it.root }.flatMap { rawNodes(it, packages) }
    return LayoutAdapter.logicalLayout(LayoutAdapter.Parsed(roots, packages))
}

private fun ServerLayout.windowsTheUserActsIn(): List<ServerWindow> {
    val applicationWindowsTopmostFirst = windows.filter { it.isApplication }.sortedByDescending { it.layer }
    return applicationWindowsTopmostFirst.filter { it.active }.ifEmpty { applicationWindowsTopmostFirst }
}

private fun rawNodes(node: ServerNode, packages: MutableSet<String>): List<RawNode> {
    val children = node.children.flatMap { rawNodes(it, packages) }
    val bounds = node.bounds
    if (!node.isInTheLayout || bounds == null) return children
    val fullResourceId = node.resourceId.takeIf { it.isNotBlank() }
    fullResourceId?.let(LayoutAdapter::packageOf)?.let(packages::add)
    return listOf(
        RawNode(
            interactions = node.interactions,
            state = node.state,
            text = node.text.takeIf { it.isNotBlank() },
            contentDesc = node.contentDesc.takeIf { it.isNotBlank() },
            resourceId = fullResourceId?.let(LayoutAdapter::shortResourceId),
            center = Point(bounds.centerX, bounds.centerY),
            bounds = bounds,
            children = children,
            hasTestTag = node.hasTestTag,
        )
    )
}

class LayoutServerOverAdb(
    private val serial: String?,
    private val adbServerPort: Int = System.getenv("ANDROID_ADB_SERVER_PORT")?.toIntOrNull() ?: DEFAULT_ADB_SERVER_PORT,
) : LayoutServer {

    override fun layout(waitForIdle: Boolean): ServerLayout = Socket().use { socket ->
        socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), adbServerPort), CONNECT_TIMEOUT_MS)
        socket.soTimeout = ANSWER_TIMEOUT_MS
        val toDevice = socket.getOutputStream()
        val fromDevice = DataInputStream(socket.getInputStream())
        askAdb(serial?.let { "host:transport:$it" } ?: "host:transport-any", toDevice, fromDevice)
        askAdb("localabstract:$SOCKET_ON_DEVICE", toDevice, fromDevice)
        toDevice.write(InteractWire.framed(InteractWire.layoutRequest(waitForIdle)))
        toDevice.flush()
        InteractWire.layoutIn(frameFrom(fromDevice))
    }

    private fun askAdb(service: String, toAdb: OutputStream, fromAdb: DataInputStream) {
        val payload = service.toByteArray(Charsets.UTF_8)
        toAdb.write("%04x".format(payload.size).toByteArray(Charsets.US_ASCII) + payload)
        toAdb.flush()
        val status = String(fromAdb.readNBytes(ADB_STATUS_LENGTH), Charsets.US_ASCII)
        if (status == ADB_OKAY) return
        val reasonLength = String(fromAdb.readNBytes(ADB_STATUS_LENGTH), Charsets.US_ASCII).toIntOrNull(radix = 16) ?: 0
        throw IOException("adb refused '$service': " + String(fromAdb.readNBytes(reasonLength), Charsets.UTF_8))
    }

    private fun frameFrom(fromDevice: DataInputStream): ByteArray {
        val length = fromDevice.readInt()
        if (length !in 1..LARGEST_ANSWER_BYTES) throw IOException("the layout server answered with a frame of $length bytes")
        return ByteArray(length).also(fromDevice::readFully)
    }

    private companion object {
        const val SOCKET_ON_DEVICE = "com.android.cli.interact.server"
        const val DEFAULT_ADB_SERVER_PORT = 5037
        const val ADB_OKAY = "OKAY"
        const val ADB_STATUS_LENGTH = 4
        const val CONNECT_TIMEOUT_MS = 2_000
        const val ANSWER_TIMEOUT_MS = 10_000
        const val LARGEST_ANSWER_BYTES = 64 * 1024 * 1024
    }
}

internal object InteractWire {
    private const val IDLE_WAIT_MS = 1_000
    private const val GLOBAL_WAIT_MS = 3_000

    private const val VARINT = 0
    private const val LENGTH_DELIMITED = 2

    private val INTERACTIONS = listOf(null, "checkable", "clickable", "focusable", "scrollable", "long_clickable", "password", "editable", "text_selectable")
    private val STATES = listOf(null, "checked", "focused", "selected")
    private const val WINDOW_TYPE_APPLICATION = 1L

    fun layoutRequest(waitForIdle: Boolean): ByteArray {
        val layoutRequest = if (waitForIdle) varintField(1, IDLE_WAIT_MS) + varintField(2, GLOBAL_WAIT_MS) else ByteArray(0)
        return bytesField(1, layoutRequest)
    }

    fun framed(message: ByteArray): ByteArray =
        byteArrayOf((message.size ushr 24).toByte(), (message.size ushr 16).toByte(), (message.size ushr 8).toByte(), message.size.toByte()) + message

    fun layoutIn(serverResponse: ByteArray): ServerLayout {
        val response = Message(serverResponse, 0, serverResponse.size)
        response.fields().firstOrNull { it.number == 5 }?.let { throw IOException("the layout server could not answer: " + it.string()) }
        val layout = response.fields().firstOrNull { it.number == 1 && it.wireType == LENGTH_DELIMITED }?.message()
            ?: throw IOException("the layout server answered without a layout")
        var status = ServerLayout.Status.UNKNOWN
        val windows = mutableListOf<ServerWindow>()
        for (field in layout.fields()) when (field.number) {
            1 -> status = ServerLayout.Status.entries.getOrElse(field.varint.toInt()) { ServerLayout.Status.UNKNOWN }
            2 -> windows += window(field.message())
        }
        return ServerLayout(status, windows)
    }

    private fun window(message: Message): ServerWindow {
        var root: ServerNode? = null
        var active = false
        var layer = 0
        var isApplication = false
        for (field in message.fields()) when (field.number) {
            1 -> root = node(field.message())
            3 -> active = field.varint != 0L
            6 -> layer = field.varint.toInt()
            8 -> isApplication = field.varint == WINDOW_TYPE_APPLICATION
        }
        return ServerWindow(isApplication, layer, active, root)
    }

    private fun node(message: Message): ServerNode {
        var text = ""
        var resourceId = ""
        var contentDesc = ""
        val interactions = mutableListOf<String>()
        val state = mutableListOf<String>()
        var bounds: Bounds? = null
        var visibleToUser = false
        val children = mutableListOf<ServerNode>()
        for (field in message.fields()) when (field.number) {
            2 -> text = field.string()
            3 -> resourceId = field.string()
            4 -> contentDesc = field.string()
            6 -> field.enumValues().mapNotNullTo(interactions) { INTERACTIONS.getOrNull(it) }
            7 -> field.enumValues().mapNotNullTo(state) { STATES.getOrNull(it) }
            8 -> bounds = bounds(field.message())
            9 -> visibleToUser = field.varint != 0L
            10 -> children += node(field.message())
        }
        return ServerNode(text, contentDesc, resourceId, interactions, state, bounds, visibleToUser, children)
    }

    private fun bounds(message: Message): Bounds {
        var left = 0
        var top = 0
        var right = 0
        var bottom = 0
        for (field in message.fields()) when (field.number) {
            1 -> left = field.varint.toInt()
            2 -> top = field.varint.toInt()
            3 -> right = field.varint.toInt()
            4 -> bottom = field.varint.toInt()
        }
        return Bounds(left, top, right, bottom)
    }

    private fun varintField(number: Int, value: Int): ByteArray = varint((number shl 3 or VARINT).toLong()) + varint(value.toLong())

    private fun bytesField(number: Int, value: ByteArray): ByteArray =
        varint((number shl 3 or LENGTH_DELIMITED).toLong()) + varint(value.size.toLong()) + value

    private fun varint(value: Long): ByteArray {
        val bytes = ArrayList<Byte>()
        var rest = value
        while (rest and 0x7fL.inv() != 0L) {
            bytes += (rest and 0x7f or 0x80).toByte()
            rest = rest ushr 7
        }
        bytes += rest.toByte()
        return bytes.toByteArray()
    }

    private class Field(val number: Int, val wireType: Int, val varint: Long, private val bytes: ByteArray, private val from: Int, private val to: Int) {
        fun string(): String = String(bytes, from, to - from, Charsets.UTF_8)
        fun message(): Message = Message(bytes, from, to)
        fun enumValues(): List<Int> =
            if (wireType == VARINT) listOf(varint.toInt()) else Message(bytes, from, to).packedVarints().map { it.toInt() }
    }

    private class Message(private val bytes: ByteArray, private val from: Int, private val to: Int) {
        private var at = from

        fun fields(): List<Field> {
            at = from
            val fields = ArrayList<Field>()
            while (at < to) {
                val key = nextVarint()
                val number = (key ushr 3).toInt()
                when (val wireType = (key and 7).toInt()) {
                    VARINT -> fields += Field(number, wireType, nextVarint(), bytes, 0, 0)
                    LENGTH_DELIMITED -> {
                        val length = nextVarint().toInt()
                        if (length < 0 || at + length > to) throw IOException("a field of the layout server's answer runs past its message")
                        fields += Field(number, wireType, 0, bytes, at, at + length)
                        at += length
                    }
                    FIXED_64 -> at += 8
                    FIXED_32 -> at += 4
                    else -> throw IOException("the layout server's answer has a field of a kind not known here: $wireType")
                }
            }
            return fields
        }

        fun packedVarints(): List<Long> {
            at = from
            val values = ArrayList<Long>()
            while (at < to) values += nextVarint()
            return values
        }

        private fun nextVarint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                if (at >= to) throw IOException("the layout server's answer ends inside a number")
                val byte = bytes[at++].toLong()
                value = value or (byte and 0x7f shl shift)
                if (byte and 0x80 == 0L) return value
                shift += 7
            }
        }

        private companion object {
            const val FIXED_64 = 1
            const val FIXED_32 = 5
        }
    }
}
