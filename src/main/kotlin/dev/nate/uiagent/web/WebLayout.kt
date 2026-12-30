package dev.nate.uiagent.web

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LogicalElement
import dev.nate.uiagent.Origin
import dev.nate.uiagent.Point
import dev.nate.uiagent.bool
import dev.nate.uiagent.int
import dev.nate.uiagent.json
import dev.nate.uiagent.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale
import kotlin.math.roundToInt

object WebLayout {

    const val TEXT_LABEL_MAX_CHARS = 80

    private const val TEXT_TAG = "text"
    private const val ID_ASSIGNED_AT_MERGE = -1

    val EXTRACT_JS: String = """
        (() => {
          const SEL = 'a,button,input,select,textarea,label,[onclick],[role=button],[role=link],' +
                      '[role=checkbox],[role=radio],[role=tab],[role=switch],[role=option],[role=menuitem]';
          const vis = e => { const r = e.getBoundingClientRect();
            return r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < innerHeight &&
                   r.right > 0 && r.left < innerWidth; };
          // Covered by something else (a fixed footer, an overlay): hit-test the centre of the
          // on-screen part. The element's own subtree or an ancestor (pointer-events: none)
          // counts as itself.
          const covered = e => { const r = e.getBoundingClientRect();
            const cx = (Math.max(r.left, 0) + Math.min(r.right, innerWidth)) / 2;
            const cy = (Math.max(r.top, 0) + Math.min(r.bottom, innerHeight)) / 2;
            const hit = document.elementFromPoint(cx, cy);
            return !!hit && hit !== e && !e.contains(hit) && !hit.contains(e); };
          const firstLine = s => ((s || '') + '').split('\n').map(t => t.trim()).filter(Boolean)[0] || null;
          const rectOf = e => (({x, y, width, height}) => ({x, y, width, height}))(e.getBoundingClientRect());
          const els = [];
          for (const e of document.querySelectorAll(SEL)) {
            if (!vis(e)) continue;
            // a control wrapped by a label is represented by that label
            if (e.tagName !== 'LABEL' && e.closest('label')) continue;
            const inner = e.tagName === 'LABEL'
              ? (e.querySelector('input,select,textarea') ||
                 (e.htmlFor ? document.getElementById(e.htmlFor) : null))
              : null;
            const ctl = inner || e;
            els.push({
              label: firstLine(e.innerText) || firstLine(e.value) || e.getAttribute('aria-label')
                     || e.placeholder || (inner && inner.placeholder) || null,
              attrId: e.id || (inner && inner.id) || null,
              tag: ctl.tagName.toLowerCase(),
              type: ctl.type || null,
              role: e.getAttribute('role'),
              rect: rectOf(e), hidden: covered(e),
              state: { checked: ctl.checked === true || e.getAttribute('aria-checked') === 'true',
                       selected: e.getAttribute('aria-selected') === 'true',
                       disabled: ctl.disabled === true,
                       focused: ctl === document.activeElement || e === document.activeElement }
            });
          }
          // Click handlers on plain elements (React onClick) leave no attribute; their one visible
          // trace is the pointer cursor. The outermost pointer element that is not a control (nor
          // inside one) is a click host. Page-sized wrappers are skipped: a pointer cursor set on
          // the body would otherwise turn every top-level container into a "button".
          const hosts = new Set();
          // Inside a frame or a shadow root this script reads nothing.
          const unread = [];
          for (const e of document.querySelectorAll('body *')) {
            if ((e.tagName === 'IFRAME' || e.shadowRoot) && vis(e)) unread.push(rectOf(e));
            if (e.closest(SEL)) continue;
            if (getComputedStyle(e).cursor !== 'pointer') continue;
            const p = e.parentElement;
            if (p && p !== document.body && getComputedStyle(p).cursor === 'pointer') continue;
            if (!vis(e)) continue;
            const r = e.getBoundingClientRect();
            if (r.width * r.height > innerWidth * innerHeight * 0.5) continue;
            hosts.add(e);
            els.push({ label: firstLine(e.innerText) || e.getAttribute('aria-label') || null,
                       attrId: e.id || null, tag: 'div', type: null, role: 'pointer', rect: rectOf(e),
                       hidden: covered(e),
                       state: { checked: false, selected: e.getAttribute('aria-selected') === 'true',
                                disabled: false, focused: e === document.activeElement } });
          }
          const hostOf = e => { for (let a = e; a; a = a.parentElement) if (hosts.has(a)) return a; return null; };
          const union = (a, b) => { const x = Math.min(a.x, b.x), y = Math.min(a.y, b.y);
            return { x, y, width: Math.max(a.x + a.width, b.x + b.width) - x, height: Math.max(a.y + a.height, b.y + b.height) - y }; };
          const texts = [];
          let shown = 0;
          const range = document.createRange();
          for (const e of document.querySelectorAll('body *')) {
            if (shown >= 120) break;
            if (!vis(e)) continue;
            let own = '';
            // The element's box also wraps its child elements (a badge, a struck-out price), which
            // misplaces the text in reading order; measure the text nodes themselves.
            let box = null;
            for (const n of e.childNodes) if (n.nodeType === 3) {
              own += n.textContent;
              if (!n.textContent.trim()) continue;
              range.selectNodeContents(n);
              const r = range.getBoundingClientRect();
              if (r.width > 0 && r.height > 0) box = box ? union(box, r) : { x: r.x, y: r.y, width: r.width, height: r.height };
            }
            own = own.replace(/\s+/g, ' ').trim();
            if (!own) continue;
            // drop text that merely repeats its interactive host's label
            const host = e.closest(SEL) || hostOf(e);
            if (host && firstLine(host.innerText) === own) continue;
            const hidden = covered(e);
            if (!hidden) shown++;
            texts.push({ label: own.slice(0, $TEXT_LABEL_MAX_CHARS), attrId: e.id || null, tag: 'text', type: null,
                         role: null, rect: box || rectOf(e), hidden,
                         state: { checked: false, selected: false, disabled: false, focused: false } });
          }
          const se = document.scrollingElement || document.documentElement;
          return JSON.stringify({ iw: innerWidth, ih: innerHeight, sy: Math.round(scrollY),
                                  sh: se ? se.scrollHeight : 0,
                                  rs: document.readyState, els: els.concat(texts), unread });
        })()
    """.trimIndent()

    data class WebRect(val x: Double, val y: Double, val width: Double, val height: Double)

    data class WebElement(
        val label: String?,
        val attrId: String?,
        val tag: String,
        val type: String?,
        val role: String?,
        val rect: WebRect,
        val checked: Boolean,
        val disabled: Boolean,
        val focused: Boolean,
        val selected: Boolean = false,
        val coveredByAnother: Boolean = false,
    )

    data class WebPage(
        val innerWidth: Int,
        val elements: List<WebElement>,
        val innerHeight: Int = 0,
        val scrollY: Int = 0,
        val scrollHeight: Int = 0,
        val placesTheScriptCannotRead: List<WebRect> = emptyList(),
    )

    fun scrollHint(page: WebPage): String? {
        val viewportPx = page.innerHeight.takeIf { it > 0 } ?: return null
        val negligibleOverflowPx = viewportPx / 10
        val belowPx = page.scrollHeight - page.scrollY - viewportPx
        val abovePx = page.scrollY
        val parts = buildList {
            if (belowPx > negligibleOverflowPx) add("${screens(belowPx, viewportPx)} below")
            if (abovePx > negligibleOverflowPx) add("${screens(abovePx, viewportPx)} above")
        }
        if (parts.isEmpty()) return null
        return "the web page continues past the viewport (${parts.joinToString(", ")})"
    }

    private fun screens(px: Int, viewportPx: Int): String {
        val screens = px.toDouble() / viewportPx
        if (screens < 1) return "less than 1 screen"
        val rounded = String.format(Locale.ROOT, "%.1f", screens)
        return "about $rounded screen" + if (rounded.substringBefore('.').toInt() >= 2) "s" else ""
    }

    fun parsePage(value: String): WebPage? {
        val page = runCatching { json.parseToJsonElement(value) }.getOrNull() as? JsonObject ?: return null
        val innerWidth = page.int("iw") ?: return null
        return WebPage(
            innerWidth,
            elements = (page["els"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::parseElement) } ?: emptyList(),
            innerHeight = page.int("ih") ?: 0,
            scrollY = page.int("sy") ?: 0,
            scrollHeight = page.int("sh") ?: 0,
            placesTheScriptCannotRead = (page["unread"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::parseRect) } ?: emptyList(),
        )
    }

    private fun parseElement(element: JsonObject): WebElement? {
        val rect = (element["rect"] as? JsonObject)?.let(::parseRect) ?: return null
        val state = element["state"] as? JsonObject
        fun isOn(flag: String) = state?.bool(flag) == true
        return WebElement(
            label = element.str("label"),
            attrId = element.str("attrId"),
            tag = element.str("tag") ?: "div",
            type = element.str("type"),
            role = element.str("role"),
            rect = rect,
            checked = isOn("checked"),
            disabled = isOn("disabled"),
            focused = isOn("focused"),
            selected = isOn("selected"),
            coveredByAnother = element.bool("hidden") == true,
        )
    }

    private fun parseRect(rect: JsonObject): WebRect? {
        fun side(key: String) = (rect[key] as? JsonPrimitive)?.doubleOrNull
        return WebRect(side("x") ?: return null, side("y") ?: return null, side("width") ?: return null, side("height") ?: return null)
    }

    fun placesTheScriptCannotRead(page: WebPage, webviewRect: Bounds): List<Bounds> {
        if (page.innerWidth <= 0) return emptyList()
        return page.placesTheScriptCannotRead.map { onScreen(it, page, webviewRect) }
    }

    private fun onScreen(css: WebRect, page: WebPage, webviewRect: Bounds): Bounds {
        val physicalPxPerCssPx = webviewRect.width.toDouble() / page.innerWidth
        return Bounds(
            webviewRect.x0 + (css.x * physicalPxPerCssPx).roundToInt(),
            webviewRect.y0 + (css.y * physicalPxPerCssPx).roundToInt(),
            webviewRect.x0 + ((css.x + css.width) * physicalPxPerCssPx).roundToInt(),
            webviewRect.y0 + ((css.y + css.height) * physicalPxPerCssPx).roundToInt(),
        )
    }

    fun toLogicalElements(page: WebPage, webviewRect: Bounds): List<LogicalElement> {
        if (page.innerWidth <= 0) return emptyList()
        return page.elements.filter { !it.coveredByAnother }.map { element ->
            val bounds = onScreen(element.rect, page, webviewRect)
            LogicalElement(
                id = ID_ASSIGNED_AT_MERGE,
                label = element.label,
                resourceId = element.attrId,
                interactions = interactionsOf(element),
                state = statesOf(element),
                kind = if (element.tag == TEXT_TAG) LogicalElement.KIND_LABEL else null,
                center = Point(bounds.centerX, bounds.centerY),
                bounds = bounds,
                origin = Origin.WEB,
            )
        }
    }

    internal fun interactionsOf(e: WebElement): List<String> {
        val checkable = e.type == "radio" || e.type == "checkbox" ||
            e.role in setOf("checkbox", "radio", "switch")
        val typable = (e.tag == "input" && e.type !in setOf("radio", "checkbox", "submit", "button")) ||
            e.tag == "textarea"
        val interactions = when {
            e.tag == TEXT_TAG -> emptyList()
            checkable -> listOf("clickable", "checkable")
            typable -> listOf("clickable", "focusable")
            else -> listOf("clickable")
        }
        return if (e.disabled) interactions - "clickable" else interactions
    }

    internal fun statesOf(e: WebElement): List<String> = buildList {
        if (e.checked) add("checked")
        if (e.selected) add("selected")
        if (e.focused) add("focused")
    }
}
