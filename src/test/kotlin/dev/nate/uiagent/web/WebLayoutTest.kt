package dev.nate.uiagent.web

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.Origin
import dev.nate.uiagent.Point
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebLayoutTest {

    private val extractResult = """
        {"iw":360,"rs":"complete","els":[
          {"label":"프리미엄","attrId":null,"tag":"input","type":"radio","role":null,
           "rect":{"x":20,"y":66,"width":160,"height":571},
           "state":{"checked":true,"disabled":false,"focused":false}},
          {"label":"베이직","attrId":"grade-basic","tag":"input","type":"radio","role":null,
           "rect":{"x":180,"y":66,"width":160,"height":571},
           "state":{"checked":false,"disabled":false,"focused":false}},
          {"label":"구독 시작하기","attrId":null,"tag":"button","type":"submit","role":null,
           "rect":{"x":20,"y":454,"width":320,"height":48},
           "state":{"checked":false,"disabled":false,"focused":false}},
          {"label":"15,900원","attrId":null,"tag":"text","type":null,"role":null,
           "rect":{"x":20,"y":138,"width":160,"height":24},
           "state":{"checked":false,"disabled":false,"focused":false}}
        ]}
    """.trimIndent()

    private val webviewRect = Bounds(0, 160, 720, 1232)

    private fun parsed(extraction: String): WebLayout.WebPage = assertNotNull(WebLayout.parsePage(extraction))

    private fun webElement(
        tag: String,
        type: String? = null,
        role: String? = null,
        disabled: Boolean = false,
        checked: Boolean = false,
        focused: Boolean = false,
        selected: Boolean = false,
    ) = WebLayout.WebElement("x", null, tag, type, role, WebLayout.WebRect(0.0, 0.0, 1.0, 1.0),
        checked = checked, disabled = disabled, focused = focused, selected = selected)

    @Test
    fun `malformed extract result parses to null`() {
        assertNull(WebLayout.parsePage("garbage"))
        assertNull(WebLayout.parsePage("""{"rs":"complete"}"""), "missing iw")
        assertNull(WebLayout.parsePage("""{"rs":"complete","iw":{"px":360}}"""), "iw of the wrong shape")
    }

    @Test
    fun `css rects transform to the screen coordinates validated on-device`() {
        val page = parsed(extractResult)
        val els = WebLayout.toLogicalElements(page, webviewRect)
        val basic = els.first { it.label == "베이직" }
        assertEquals(Point(520, 863), basic.center)
        assertEquals(Bounds(360, 292, 680, 1434), basic.bounds)
        assertTrue(els.all { it.origin == Origin.WEB })
    }

    @Test
    fun `a covered element is parsed but not converted`() {
        val page = parsed(
            """{"iw":360,"rs":"complete","els":[
              {"label":"(필수) 언제든 해지 가능하며","attrId":"webview-legal-checkbox","tag":"input","type":"checkbox","role":null,
               "rect":{"x":20,"y":464,"width":320,"height":84},"hidden":true,
               "state":{"checked":false,"disabled":false,"focused":false}},
              {"label":"구독 시작하기","attrId":null,"tag":"button","type":"submit","role":null,
               "rect":{"x":20,"y":454,"width":320,"height":48},"hidden":false,
               "state":{"checked":false,"disabled":false,"focused":false}}]}"""
        )
        assertEquals(listOf(true, false), page.elements.map { it.coveredByAnother })
        assertEquals(listOf("구독 시작하기"), WebLayout.toLogicalElements(page, webviewRect).map { it.label })
    }

    @Test
    fun `attrId lands in resourceId`() {
        val els = WebLayout.toLogicalElements(parsed(extractResult), webviewRect)
        assertEquals("grade-basic", els.first { it.label == "베이직" }.resourceId)
        assertNull(els.first { it.label == "프리미엄" }.resourceId)
    }

    @Test
    fun `interaction mapping mirrors the native vocabulary`() {
        assertEquals(listOf("clickable"), WebLayout.interactionsOf(webElement("a")))
        assertEquals(listOf("clickable"), WebLayout.interactionsOf(webElement("button", "submit")))
        assertEquals(listOf("clickable", "checkable"), WebLayout.interactionsOf(webElement("input", "radio")))
        assertEquals(listOf("clickable", "checkable"), WebLayout.interactionsOf(webElement("div", role = "checkbox")))
        assertEquals(listOf("clickable", "focusable"), WebLayout.interactionsOf(webElement("input", "text")))
        assertEquals(listOf("clickable", "focusable"), WebLayout.interactionsOf(webElement("textarea")))
        assertEquals(emptyList(), WebLayout.interactionsOf(webElement("text")))
        assertEquals(listOf("checkable"), WebLayout.interactionsOf(webElement("input", "radio", disabled = true)))
    }

    @Test
    fun `aria-selected maps into the native selected state`() {
        assertEquals(listOf("selected"), WebLayout.statesOf(webElement("div", role = "tab", selected = true)))
        assertEquals(listOf("checked", "focused"), WebLayout.statesOf(webElement("input", "checkbox", checked = true, focused = true)))

        val page = parsed(
            """{"iw":360,"rs":"complete","els":[
               {"label":"멤버십","attrId":"tab-membership","tag":"div","type":null,"role":"tab",
                "rect":{"x":0,"y":0,"width":100,"height":40},
                "state":{"checked":false,"selected":true,"disabled":false,"focused":false}}]}"""
        )
        assertEquals(true, page.elements[0].selected)
    }

    @Test
    fun `text nodes become label kind`() {
        val els = WebLayout.toLogicalElements(parsed(extractResult), webviewRect)
        assertEquals("label", els.first { it.label == "15,900원" }.kind)
        assertNull(els.first { it.label == "구독 시작하기" }.kind)
    }

    @Test
    fun `a pointer-cursor host parses as a clickable element, not text`() {
        val page = parsed(
            """{"iw":360,"rs":"complete","els":[
           {"label":"상세 보기","attrId":null,"tag":"div","type":null,"role":"pointer",
            "rect":{"x":20,"y":100,"width":320,"height":48},
            "state":{"checked":false,"disabled":false,"focused":false}}]}"""
        )
        val el = WebLayout.toLogicalElements(page, webviewRect).single()
        assertEquals(listOf("clickable"), el.interactions)
        assertNull(el.kind)
    }
}
