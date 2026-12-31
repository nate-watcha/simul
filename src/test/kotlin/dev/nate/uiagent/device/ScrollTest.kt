package dev.nate.uiagent.device

import dev.nate.uiagent.Bounds
import dev.nate.uiagent.LayoutAdapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScrollTest {

    private val outerListUnderBannerCarousel = LayoutAdapter.adapt(
        """
        [
          {"interactions":["focusable","scrollable"],"center":"[360,639]","bounds":"[0,160][720,1118]","resource-id":"recycler_view"},
          {"interactions":["focusable","scrollable"],"center":"[360,880]","bounds":"[0,643][720,1118]","resource-id":"rv_cell"},
          {"interactions":["scrollable"],"center":"[360,321]","bounds":"[0,0][720,643]"},
          {"content-desc":"영화 인기 TOP 100","interactions":["clickable","focusable"],"center":"[360,880]"}
        ]
        """.trimIndent()
    ).elements

    private val recyclerView = outerListUnderBannerCarousel.single { it.resourceId == "recycler_view" }
    private val banner = outerListUnderBannerCarousel.single { it.bounds == Bounds(0, 0, 720, 643) }
    private val recyclerViewTop = 160
    private val recyclerViewHeight = 958

    @Test
    fun `down swipe on outer list starts above the bottom overlay and is long`() {
        val stroke = SwipeGeometry.scrollStroke(recyclerView, "down", outerListUnderBannerCarousel)
        assertEquals(360, stroke.x1, "swipe column = region center x")
        assertEquals(recyclerViewTop + recyclerViewHeight * 68 / 100, stroke.y1)
        assertEquals(recyclerViewTop + recyclerViewHeight * 10 / 100, stroke.y2)
        assertTrue(stroke.y1 < 1118 * 8 / 10, "start must clear the bottom overlay zone")
        assertTrue(stroke.y1 - stroke.y2 > 400, "stroke must be long enough to bubble through nested rails")
    }

    @Test
    fun `picking the banner redirects to the tallest focusable scroller`() {
        val stroke = SwipeGeometry.scrollStroke(banner, "down", outerListUnderBannerCarousel)
        assertEquals(recyclerViewTop + recyclerViewHeight * 68 / 100, stroke.y1, "must use recycler_view, not the banner")
        assertTrue(stroke.y2 < stroke.y1)
    }

    @Test
    fun `vertical scroll prefers the focusable list over a taller bare pager`() {
        val focusableListUnderTallerPager = LayoutAdapter.adapt(
            """
            [
              {"interactions":["focusable","scrollable"],"center":"[360,689]","bounds":"[0,260][720,1118]","resource-id":"recycler_view"},
              {"interactions":["scrollable"],"center":"[360,704]","bounds":"[0,260][720,1149]"}
            ]
            """.trimIndent()
        ).elements
        val pager = focusableListUnderTallerPager.single { it.resourceId == null }
        val stroke = SwipeGeometry.scrollStroke(pager, "down", focusableListUnderTallerPager)
        assertEquals(260 + 858 * 68 / 100, stroke.y1, "must use focusable recycler_view (1118), not the pager (1149)")
        assertEquals(260 + 858 * 10 / 100, stroke.y2)
    }

    @Test
    fun `horizontal scroll swipes within the picked rail bounds`() {
        val rail = LayoutAdapter.adapt(
            """[{"interactions":["scrollable"],"center":"[360,880]","bounds":"[0,643][720,1118]","resource-id":"rail"}]"""
        ).elements.single()
        val stroke = SwipeGeometry.scrollStroke(rail, "left", listOf(rail))
        val railCenterY = (643 + 1118) / 2
        assertEquals(railCenterY, stroke.y1)
        assertEquals(railCenterY, stroke.y2)
        assertTrue(stroke.x1 > stroke.x2, "left means finger moves left (endX < startX)")
    }

    @Test
    fun `a sideways swipe crosses well over six tenths of the width, so a pager turns the page whether or not it takes the swipe for a fling`() {
        val pager = LayoutAdapter.adapt(
            """[{"interactions":["scrollable"],"center":"[360,688]","bounds":"[0,256][720,1120]","resource-id":"view_pager"}]"""
        ).elements.single()
        val whatAViewPagerTurnsOnWithoutAFling = 720 * 60 / 100
        val whatATouchTakesBeforeItDrags = 64

        val toTheNextPage = SwipeGeometry.scrollStroke(pager, "left", listOf(pager))
        val toThePageBefore = SwipeGeometry.scrollStroke(pager, "right", listOf(pager))

        assertEquals(Stroke(576, 688, 72, 688), toTheNextPage)
        assertEquals(Stroke(72, 688, 576, 688), toThePageBefore)
        assertTrue(toTheNextPage.x1 - toTheNextPage.x2 > whatAViewPagerTurnsOnWithoutAFling + whatATouchTakesBeforeItDrags)
    }

    @Test
    fun `a swipe up or down is as long as it was`() {
        val list = LayoutAdapter.adapt(
            """[{"interactions":["scrollable"],"center":"[360,688]","bounds":"[0,256][720,1120]","resource-id":"list"}]"""
        ).elements.single()

        assertEquals(Stroke(360, 256 + 864 * 68 / 100, 360, 256 + 864 * 10 / 100), SwipeGeometry.scrollStroke(list, "down", listOf(list)))
    }

    @Test
    fun `a drag moves content by the distance asked, slowly enough not to fling`() {
        val region = Bounds(0, 248, 720, 1120)
        val height = 872
        val scrollStartLine = 248 + height * 68 / 100
        assertEquals(
            Stroke(360, scrollStartLine, 360, scrollStartLine - 300), SwipeGeometry.dragStroke(region, true, 300),
            "up: the finger goes down on the scroll gesture's start line and travels the distance",
        )
        assertEquals(
            Stroke(360, 684, 360, 984), SwipeGeometry.dragStroke(region, true, -300),
            "down: from the middle, away from the top edge",
        )
        assertEquals(
            Stroke(0 + 720 * 68 / 100, 684, 0 + 720 * 68 / 100 - 200, 684), SwipeGeometry.dragStroke(region, false, 200),
            "sideways, the same along x",
        )
        assertEquals(750, SwipeGeometry.dragDurationMs(300))
        assertEquals(750, SwipeGeometry.dragDurationMs(-300))
        assertEquals(SwipeGeometry.DRAG_MIN_MS, SwipeGeometry.dragDurationMs(40))
    }

    @Test
    fun `element without bounds falls back to synthetic region`() {
        val noBounds = LayoutAdapter.adapt(
            """[{"interactions":["scrollable"],"center":"[360,600]"}]"""
        ).elements.single()
        val stroke = SwipeGeometry.scrollStroke(noBounds, "down", listOf(noBounds))
        assertEquals(360, stroke.x1, "the synthetic region is centered on the element center x")
        assertTrue(stroke.y2 < stroke.y1)
    }
}
