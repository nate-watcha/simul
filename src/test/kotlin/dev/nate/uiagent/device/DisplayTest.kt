package dev.nate.uiagent.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DisplayTest {

    private fun display(vararg entries: Pair<String, Any>) = DisplayProfile.fromConfig(mapOf(*entries), "config.yaml")

    @Test
    fun `the size and density written in the config are the profile`() {
        val written = assertNotNull(display("size" to "720x1280", "density" to "320"))
        assertEquals(DisplayProfile(720, 1280, 320), written)
        assertEquals(360, written.dpWidth)
        assertEquals("720x1280@320", written.toString())
        assertEquals(DisplayProfile(1600, 2560, 240), display("size" to "1600 x 2560", "density" to "240"))
    }

    @Test
    fun `absent block resolves to null, malformed blocks fail loudly`() {
        assertNull(DisplayProfile.fromConfig(null, "config.yaml"))
        assertFailsWith<IllegalArgumentException> { DisplayProfile.fromConfig("720x1280@320", "config.yaml") }
        assertFailsWith<IllegalArgumentException>("density missing") { display("size" to "720x1280") }
        assertFailsWith<IllegalArgumentException>("size missing") { display("density" to "320") }
        assertFailsWith<IllegalArgumentException> { display("size" to "wide", "density" to "320") }
        assertFailsWith<IllegalArgumentException> { display("size" to "720x1280", "density" to "-1") }
    }

    @Test
    fun `a key the display block does not have is named, with the two it has`() {
        val refusal = assertFailsWith<IllegalArgumentException> { display("sizeClass" to "small") }
        val said = assertNotNull(refusal.message)
        assertEquals(true, "sizeClass" in said && "`size`" in said && "`density`" in said, said)
    }

    @Test
    fun `wm outputs parse, override wins over physical`() {
        assertEquals(
            "720x1280@320",
            AdbOps.parseWm("Physical size: 720x1280\n", "Physical density: 320\n"),
        )
        assertEquals(
            "720x1280@320",
            AdbOps.parseWm(
                "Physical size: 1600x2560\nOverride size: 720x1280\n",
                "Physical density: 276\nOverride density: 320\n",
            ),
        )
        assertNull(AdbOps.parseWm("garbage", "Physical density: 320"))
    }
}
