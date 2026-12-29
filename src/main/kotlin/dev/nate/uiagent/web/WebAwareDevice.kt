package dev.nate.uiagent.web

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.LogicalLayout
import dev.nate.uiagent.Origin
import dev.nate.uiagent.depthsOf
import dev.nate.uiagent.device.Device
import dev.nate.uiagent.pruneReparent
import kotlin.math.abs

class WebAwareDevice(
    private val delegate: Device,
    private val cdp: CdpClient,
    private val appId: String?,
) : Device by delegate {

    override fun observe(): LogicalLayout = merge(delegate.observe())

    // Not redundant: `by delegate` would send the interface default straight to the delegate, unmerged.
    override fun observeWithoutIdleWait(): LogicalLayout = merge(delegate.observeWithoutIdleWait())

    private fun merge(native: LogicalLayout): LogicalLayout {
        val discovery = cdp.discover(appId)
        val page = discovery.targets.firstOrNull { it.mayBeOnScreen }
        if (page == null) {
            val hostsAWebView = native.elements.any(::isWebViewNode)
            if (!hostsAWebView) return native
            return native.withWebNote(
                "WebView present but not inspectable (release build or debugging disabled)" +
                    (discovery.failure?.let { " — $it" } ?: "")
            )
        }

        awaitLoaded(page)

        val extraction = cdp.evaluate(page, WebLayout.EXTRACT_JS)
        val content = (extraction as? CdpClient.Eval.Ok)?.value?.let(WebLayout::parsePage)
            ?: return native.withWebNote(
                "web content observation failed" +
                    ((extraction as? CdpClient.Eval.Failed)?.reason?.let { " — $it" } ?: "") +
                    " (showing native layout only)"
            )
        val webViewRect = page.rect
            ?: native.elements.firstOrNull(::isWebViewNode)?.bounds
            ?: return native.withWebNote("web content observation failed — WebView bounds unknown")

        val nativeElements = withoutChromesCopyOfThePage(native.elements, content, webViewRect)
        val webElements = readingOrder(WebLayout.toLogicalElements(content, webViewRect))
        val combined = nestUnderWebViewHost(nativeElements, webElements, webViewRect)
        return LogicalLayout(reIdInPreOrder(combined), webNote = WebLayout.scrollHint(content), packages = native.packages)
    }

    private val CdpClient.Target.mayBeOnScreen get() = visible != false && attached != false

    private fun LogicalLayout.withWebNote(note: String) = LogicalLayout(elements, packages = packages, webNote = note)

    private fun withoutChromesCopyOfThePage(
        native: List<LogicalElement>,
        page: WebLayout.WebPage,
        webViewRect: Bounds,
    ): List<LogicalElement> {
        val repeatsThePage = repeatsThePage(page)
        val host = webViewHostIndex(native, webViewRect)
        if (host < 0) return pruneReparent(native) { e ->
            val isChromesCopy = e.center in webViewRect && SCROLLABLE !in e.interactions && repeatsThePage(e)
            !isChromesCopy
        }

        val underTheWebView = descendantIdsOf(native, host)
        val placesTheScriptCannotRead = WebLayout.placesTheScriptCannotRead(page, webViewRect)
        return pruneReparent(native) { e ->
            val isTheOnlyReadingOfItsPlace = placesTheScriptCannotRead.any { e.center in it } && !repeatsThePage(e)
            e.id !in underTheWebView || SCROLLABLE in e.interactions || isTheOnlyReadingOfItsPlace
        }
    }

    private fun descendantIdsOf(preOrder: List<LogicalElement>, ancestor: Int): Set<Int> {
        val descendants = HashSet<Int>()
        val ancestorId = preOrder[ancestor].id
        for (e in preOrder.subList(ancestor + 1, preOrder.size)) {
            if (e.parentId == ancestorId || e.parentId in descendants) descendants += e.id
        }
        return descendants
    }

    private fun repeatsThePage(page: WebLayout.WebPage): (LogicalElement) -> Boolean {
        val webIds = page.elements.mapNotNull { it.attrId }.toHashSet()
        val webLabels = page.elements.mapNotNull { it.label }.toHashSet()
        val concatenatesWebLabels = concatenationOf(webLabels)
        return { e ->
            when {
                e.resourceId != null -> e.resourceId in webIds
                e.label != null -> e.label in webLabels || e.label.take(WebLayout.TEXT_LABEL_MAX_CHARS) in webLabels || concatenatesWebLabels(e.label)
                else -> true
            }
        }
    }

    private fun concatenationOf(webLabels: Set<String>): (String) -> Boolean {
        val pieces = webLabels.map { it.filterNot(Char::isWhitespace) }.filter { it.isNotEmpty() }
        if (pieces.isEmpty()) return { false }
        return { label ->
            val joined = label.filterNot(Char::isWhitespace)
            val splitsFrom = HashMap<Int, Boolean>()
            fun splitsIntoPieces(from: Int): Boolean = from == joined.length || splitsFrom.getOrPut(from) {
                pieces.any { piece -> joined.startsWith(piece, from) && splitsIntoPieces(from + piece.length) }
            }
            joined.isNotEmpty() && splitsIntoPieces(0)
        }
    }

    private fun nestUnderWebViewHost(native: List<LogicalElement>, web: List<LogicalElement>, webViewRect: Bounds): List<LogicalElement> {
        val host = webViewHostIndex(native, webViewRect)
        if (host < 0) return native + web
        val depths = depthsOf(native)
        val endOfHostSubtree = (host + 1 until native.size).firstOrNull { depths[it] <= depths[host] } ?: native.size
        val hostId = native[host].id
        return native.subList(0, endOfHostSubtree) + web.map { it.copy(parentId = hostId) } + native.subList(endOfHostSubtree, native.size)
    }

    private fun webViewHostIndex(native: List<LogicalElement>, webViewRect: Bounds): Int {
        val namedWebView = native.indexOfFirst { isWebViewNode(it) && (it.bounds == null || sameRect(it.bounds, webViewRect)) }
        if (namedWebView >= 0) return namedWebView
        return native.indexOfFirst { SCROLLABLE in it.interactions && it.bounds != null && sameRect(it.bounds, webViewRect) }
    }

    private fun reIdInPreOrder(elements: List<LogicalElement>): List<LogicalElement> {
        val newIdOfNative = HashMap<Int, Int>()
        return elements.mapIndexed { index, e ->
            if (e.origin == Origin.NATIVE) newIdOfNative[e.id] = index
            e.copy(id = index, parentId = e.parentId?.let { newIdOfNative[it] })
        }
    }

    private fun sameRect(a: Bounds, b: Bounds): Boolean =
        abs(a.x0 - b.x0) <= RECT_EDGE_TOLERANCE_PX && abs(a.y0 - b.y0) <= RECT_EDGE_TOLERANCE_PX &&
            abs(a.x1 - b.x1) <= RECT_EDGE_TOLERANCE_PX && abs(a.y1 - b.y1) <= RECT_EDGE_TOLERANCE_PX

    private fun awaitLoaded(page: CdpClient.Target) {
        val deadline = System.currentTimeMillis() + LOAD_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            val readyState = cdp.readyState(page) ?: return
            if (readyState == "complete") return
            delegate.sleep(LOAD_POLL_MS)
        }
    }

    private fun isWebViewNode(e: LogicalElement): Boolean =
        e.resourceId?.contains("webview", ignoreCase = true) == true

    companion object {
        private const val SCROLLABLE = "scrollable"
        private const val RECT_EDGE_TOLERANCE_PX = 8
        private const val LOAD_WAIT_MS = 5_000L
        private const val LOAD_POLL_MS = 500L

        internal fun readingOrder(elements: List<LogicalElement>): List<LogicalElement> {
            val rows = mutableListOf<MutableList<LogicalElement>>()
            var sharedBandTop = 0
            var sharedBandBottom = -1
            for (e in elements.sortedBy { it.center.y }) {
                val top = e.bounds?.y0 ?: e.center.y
                val bottom = e.bounds?.y1 ?: e.center.y
                val joinsCurrentRow = rows.isNotEmpty() && e.center.y in sharedBandTop..sharedBandBottom
                if (joinsCurrentRow) {
                    rows.last() += e
                    sharedBandTop = maxOf(sharedBandTop, top)
                    sharedBandBottom = minOf(sharedBandBottom, bottom)
                } else {
                    rows += mutableListOf(e)
                    sharedBandTop = top
                    sharedBandBottom = bottom
                }
            }
            return rows.flatMap { row -> row.sortedWith(compareBy({ it.bounds?.x0 ?: it.center.x }, { it.center.y })) }
        }
    }
}
