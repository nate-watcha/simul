package dev.nate.uiagent.device

import dev.nate.uiagent.Point
import dev.nate.uiagent.el
import dev.nate.uiagent.layout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayoutDiffTest {
    private fun chip(y: Int, vararg state: String) = el("영화", resourceId = "chip", center = Point(100, y), state = state.toList())

    @Test
    fun `a second element of the same name is added, not also changed`() {
        val diff = computeDiff(listOf(chip(100)), listOf(chip(100), chip(200)))

        assertEquals(1, diff.added.size)
        assertTrue(diff.changed.isEmpty(), "the one that was there kept its state: ${diff.changed}")
    }

    @Test
    fun `one of two elements of the same name leaving is removed, not also changed`() {
        val diff = computeDiff(listOf(chip(100), chip(200, "selected")), listOf(chip(200, "selected")))

        assertEquals(1, diff.removed.size)
        assertTrue(diff.changed.isEmpty(), "the one that stayed kept its state: ${diff.changed}")
    }

    @Test
    fun `a state that changes while another of the same name arrives is both`() {
        val diff = computeDiff(listOf(chip(100)), listOf(chip(100, "selected"), chip(200, "selected")))

        assertEquals(1, diff.added.size)
        assertEquals(1, diff.changed.size, "the unselected one is gone: a state changed")
    }

    @Test
    fun `the same elements in the same states are no change, whatever their order`() {
        val diff = computeDiff(listOf(chip(100, "selected"), chip(200)), listOf(chip(200), chip(100, "selected")))

        assertTrue(diff.isEmpty)
    }

    @Test
    fun `a screen that changes whole is shown once, without the screen before it`() {
        val old = (1..40).map { el("old $it", resourceId = "old_$it", center = Point(100, it * 10)) }
        val new = (1..40).map { el("new $it", resourceId = "new_$it", center = Point(100, it * 10)) }

        val lines = renderScreenAfter(computeDiff(old, new), old, new).lines()

        assertEquals("SCREEN NOW:", lines.first())
        assertEquals(40, lines.count { it.startsWith("+ ") })
        assertEquals(41, lines.size, "what is gone is not listed when most of the screen is new")
    }

    private fun ratingList(vararg titles: String, wishSelected: Boolean = false) = layout(
        el("평가", resourceId = "toolbarTitle", kind = "label"),
        el(resourceId = "chips"),
        el("보고싶어요", resourceId = "chipWish", state = if (wishSelected) listOf("selected") else emptyList(), parentId = 1),
        el(resourceId = "recyclerView", interactions = listOf("scrollable")),
        *titles.flatMapIndexed { i, title ->
            val row = 4 + i * 2
            listOf(
                el(resourceId = "rating_item", parentId = 3, center = Point(360, 300 + i * 200)),
                el(title, resourceId = "title", kind = "label", parentId = row, center = Point(360, 300 + i * 200)),
            )
        }.toTypedArray(),
    ).elements

    @Test
    fun `a screen is a tree whose lines say what holds what - a group, a list that scrolls, an item with its number`() {
        assertEquals(
            """
            {"label":"평가","resourceId":"toolbarTitle","kind":"label"}
            {"group":"chips"}
              {"label":"보고싶어요","resourceId":"chipWish"}
            {"list":"recyclerView","interactions":["scrollable"]}
              {"item":"rating_item","nth":1}
                {"label":"만추","resourceId":"title","kind":"label"}
              {"item":"rating_item","nth":2}
                {"label":"러브레터","resourceId":"title","kind":"label"}
            """.trimIndent(),
            renderFullLayout(ratingList("만추", "러브레터")),
        )
    }

    @Test
    fun `a row that reads as one thing is an item with its label, and a holder that is the only one of its name is a group`() {
        val rankingAndOneRow = layout(
            el(resourceId = "list", interactions = listOf("scrollable")),
            el("러브레터", resourceId = "ranking_item", interactions = listOf("clickable"), parentId = 0),
            el("1", resourceId = "ranking_number", kind = "label", parentId = 1),
            el("괴물", resourceId = "ranking_item", interactions = listOf("clickable"), parentId = 0),
            el("2", resourceId = "ranking_number", kind = "label", parentId = 3),
            el(resourceId = "footer_item", parentId = 0),
            el("더보기", parentId = 5),
        ).elements

        assertEquals(
            """
            {"list":"list","interactions":["scrollable"]}
              {"item":"ranking_item","nth":1,"label":"러브레터","interactions":["clickable"]}
                {"label":"1","resourceId":"ranking_number","kind":"label"}
              {"item":"ranking_item","nth":2,"label":"괴물","interactions":["clickable"]}
                {"label":"2","resourceId":"ranking_number","kind":"label"}
              {"group":"footer_item"}
                {"label":"더보기"}
            """.trimIndent(),
            renderFullLayout(rankingAndOneRow),
        )
    }

    @Test
    fun `after an action the whole screen is shown with what changed marked, and what is gone after it where it was`() {
        val before = ratingList("만추", "러브레터")
        val after = ratingList("나의 집은 어디인가", wishSelected = true)

        assertEquals(
            """
            SCREEN NOW:
              {"label":"평가","resourceId":"toolbarTitle","kind":"label"}
              {"group":"chips"}
            ~   {"label":"보고싶어요","resourceId":"chipWish","state":["selected"]}
              {"list":"recyclerView","interactions":["scrollable"]}
                {"group":"rating_item"}
            +     {"label":"나의 집은 어디인가","resourceId":"title","kind":"label"}
            GONE:
              {"list":"recyclerView","interactions":["scrollable"]}
            -   {"item":"rating_item","nth":1}
            -     {"label":"만추","resourceId":"title","kind":"label"}
                {"item":"rating_item","nth":2}
            -     {"label":"러브레터","resourceId":"title","kind":"label"}
            """.trimIndent(),
            renderScreenAfter(computeDiff(before, after), before, after),
        )
    }

    private fun row(name: String, value: String, y: Int) = listOf(
        el(center = Point(360, y), interactions = listOf("clickable"), id = 0),
        el(name, kind = "label", parentId = 0, center = Point(100, y), id = 1),
        el(value, kind = "label", parentId = 0, center = Point(100, y + 30), id = 2),
    )

    @Test
    fun `a text the screen before also had is on the screen shown, without a mark`() {
        val sheet = row("넷플릭스", "넷플릭스", y = 630)
        val settings = row("구독 중인 서비스", "넷플릭스", y = 1078)

        assertEquals(
            """
            SCREEN NOW:
            + {"group":"@x360y1078","interactions":["clickable"]}
            +   {"label":"구독 중인 서비스","kind":"label"}
                {"label":"넷플릭스","kind":"label"}
            """.trimIndent(),
            renderScreenAfter(computeDiff(sheet, settings), sheet, settings),
        )
    }

    @Test
    fun `an action that changed nothing is said in a line`() {
        val screen = ratingList("만추")

        assertEquals("NO CHANGE — the action had no visible effect.", renderScreenAfter(computeDiff(screen, screen), screen, screen))
    }
}
