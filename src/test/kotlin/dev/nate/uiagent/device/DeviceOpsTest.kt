package dev.nate.uiagent.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceOpsTest {
    @Test
    fun `the app in front is read from the resumed activity, whichever line the OS prints it on`() {
        val api35 = "    topResumedActivity=ActivityRecord{e087fb8 u0 com.frograms.watcha.dev/com.frograms.watcha.feature.main.view.MainNavigationActivity t461}\n" +
            "  ResumedActivity: ActivityRecord{e087fb8 u0 com.frograms.watcha.dev/com.frograms.watcha.feature.main.view.MainNavigationActivity t461}\n"
        assertEquals("com.frograms.watcha.dev", AdbOps.resumedPackage(api35))
        // after Home: the launcher is in front, the app's own line is further down and is not the answer
        val home = "    topResumedActivity=ActivityRecord{36ae083 u0 com.google.android.apps.nexuslauncher/.NexusLauncherActivity t459}\n" +
            "  ResumedActivity: ActivityRecord{36ae083 u0 com.google.android.apps.nexuslauncher/.NexusLauncherActivity t459}\n"
        assertEquals("com.google.android.apps.nexuslauncher", AdbOps.resumedPackage(home))
        assertEquals("com.x", AdbOps.resumedPackage("  mResumedActivity: ActivityRecord{1a2b3c u0 com.x/.Main t12}\n"), "an older OS")
        assertNull(AdbOps.resumedPackage(""), "nothing resumed (the grep found no line)")
    }

    @Test
    fun `the task to ask for by id is the one the app is in front in`() {
        val pixel = "    topResumedActivity=ActivityRecord{e087fb8 u0 com.frograms.watcha.dev/com.frograms.watcha.feature.main.view.MainNavigationActivity t461}\n"
        assertEquals(461, AdbOps.resumedTask(pixel, "com.frograms.watcha.dev"))
        // One UI prints the record's hash in decimal
        val galaxy = "    topResumedActivity=ActivityRecord{35124856 u0 com.frograms.watcha.dev/com.frograms.watcha.feature.main.view.MainNavigationActivity t29359}\n"
        assertEquals(29359, AdbOps.resumedTask(galaxy, "com.frograms.watcha.dev"))
        assertEquals(12, AdbOps.resumedTask("  mResumedActivity: ActivityRecord{1a2b3c u0 com.x/.Main t12}\n", "com.x"), "an older OS")
        assertNull(AdbOps.resumedTask(pixel, "com.frograms.watcha"), "another app's task is not this app's — a package that only starts the same included")
        assertNull(AdbOps.resumedTask("", "com.x"))
    }

    @Test
    fun `unresolved deeplink is detected`() {
        val err = "Starting: Intent { act=android.intent.action.VIEW dat=myapp://nope pkg=com.x }\n" +
            "Error: Activity not started, unable to resolve Intent { ... }\n"
        assertTrue(AdbOps.deeplinkError(err)?.contains("unable to resolve Intent") == true)
    }

    @Test
    fun `fully drawn is read for the app under test only`() {
        val log = "I/ActivityTaskManager(  672): Displayed com.frograms.wplay/.activity.SchemeActivity for user 0: +2s364ms\n" +
            "I/ActivityTaskManager(  672): Fully drawn com.frograms.wplay.dev/.MainNavActivity: +1s1ms\n" +
            "I/ActivityTaskManager(  672): Fully drawn com.frograms.wplay/.MainNavActivity: +3s812ms\n"
        assertEquals(listOf("+3s812ms"), AdbOps.fullyDrawnAll(log, "com.frograms.wplay"))
        assertTrue(AdbOps.fullyDrawnAll(log.lines().first { ".dev/" in it }, "com.frograms.wplay").isEmpty(), "a package that merely extends ours is not ours")
    }

    @Test
    fun `a second launch in one scenario waits for its own fully drawn report, not the first one's`() {
        // the log is cleared once per scenario: a section's re-entry still sees the report of the scenario's first launch
        val first = "I/ActivityTaskManager(  672): Fully drawn com.x/.Main: +1s203ms\n"
        val second = "I/ActivityTaskManager(  672): Fully drawn com.x/.Main: +987ms\n"
        val before = AdbOps.fullyDrawnAll(first, "com.x")
        assertNull(AdbOps.drawnSince(before, AdbOps.fullyDrawnAll(first, "com.x")), "nothing new yet — keep waiting")
        assertEquals("+987ms", AdbOps.drawnSince(before, AdbOps.fullyDrawnAll(first + second, "com.x")))
        assertEquals("+987ms", AdbOps.drawnSince(before, AdbOps.fullyDrawnAll(second, "com.x")), "the log dropped the old line")
        assertEquals("+1s203ms", AdbOps.drawnSince(emptyList(), before), "a scenario's first launch: any report is its own")
    }

    @Test
    fun `a launch killed with the previous scenario's task is told apart from the force-stop before it`() {
        // stone owner-profile-stats 2026-11-05: the share sheet kept the old task alive past force-stop
        val stop = "I/ActivityManager(  831): Killing 30328:com.x.dev/u0a237 (adj 101): stop com.x.dev due to from pid 30898\n"
        val start = "I/ActivityTaskManager(  831): START u0 {act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.x.dev/.InitActivity} with LAUNCH_MULTIPLE from uid 2000\n" +
            "I/ActivityManager(  831): Start proc 30956:com.x.dev/u0a237 for next-top-activity {com.x.dev/.InitActivity}\n"
        val kill = "I/ActivityManager(  831): Killing 30956:com.x.dev/u0a237 (adj -10000): remove-package-task\n"
        assertTrue(AdbOps.killedWithOldTask(stop + start + kill, "com.x.dev"))
        assertFalse(AdbOps.killedWithOldTask(stop + start, "com.x.dev"))
        assertFalse(AdbOps.killedWithOldTask(stop + start + kill + start, "com.x.dev"), "the launch after the kill is a fresh one")
        assertFalse(AdbOps.killedWithOldTask(stop + start + kill, "com.x"), "a package that merely prefixes ours is not ours")
    }

    @Test
    fun `brought-to-front warning is not an error`() {
        val warn = "Starting: Intent { ... }\n" +
            "Warning: Activity not started, its current task has been brought to the front\nStatus: ok\n"
        assertNull(AdbOps.deeplinkError(warn))
    }

    @Test
    fun `app locale is read from cmd locale output, empty list means system, unknown package is an error`() {
        assertEquals("ko-KR,en-US", AdbOps.parseAppLocales("Locales for com.x for user 0 are [ko-KR,en-US]\n", "com.x"))
        assertNull(AdbOps.parseAppLocales("Locales for com.x for user 0 are []", "com.x"))
        assertFailsWith<RuntimeException> { AdbOps.parseAppLocales("Unknown package com.x for userId 0", "com.x") }
        assertFailsWith<RuntimeException> { AdbOps.parseAppLocales("Unknown command: locale", "com.x") }
    }
}
