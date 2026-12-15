package dev.nate.uiagent.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppCrashTest {
    private val app = "com.frograms.watcha.dev"

    private val fontWeightCrash = """
        --------- beginning of crash
                 1796805226.594 26037 26037 D AndroidRuntime: Shutting down VM
                 1796805226.595 26037 26037 E AndroidRuntime: FATAL EXCEPTION: main
                 1796805226.595 26037 26037 E AndroidRuntime: Process: com.frograms.watcha.dev, PID: 26037
                 1796805226.595 26037 26037 E AndroidRuntime: java.lang.IllegalArgumentException: Font weight must be in [FontWeight(weight=400), FontWeight(weight=500), FontWeight(weight=600)]
                 1796805226.595 26037 26037 E AndroidRuntime: 	at com.frograms.designsystem.theme.StoneTextStyle.logWrongFontWeight-impl(StoneTypography.kt:205)
                 1796805226.595 26037 26037 E AndroidRuntime: 	at com.frograms.designsystem.theme.StoneTextStyle.constructor-impl(StoneTypography.kt:198)
                 1796805226.601   555  1802 W ActivityTaskManager:   Force finishing activity com.frograms.watcha.dev/.feature.setting.SettingActivity
                 1796805226.595 26037 26037 E AndroidRuntime: 	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:886)
    """.trimIndent()

    @Test
    fun `a java crash of the app is told by its exception and the frame that threw it`() {
        val crash = AppCrash.inLog(fontWeightCrash, app).single()

        assertEquals(
            "the app crashed: java.lang.IllegalArgumentException: Font weight must be in [FontWeight(weight=400), FontWeight(weight=500), FontWeight(weight=600)]" +
                " at com.frograms.designsystem.theme.StoneTextStyle.logWrongFontWeight-impl(StoneTypography.kt:205)",
            crash.summary,
        )
        assertEquals(
            listOf(
                "java.lang.IllegalArgumentException: Font weight must be in [FontWeight(weight=400), FontWeight(weight=500), FontWeight(weight=600)]",
                "at com.frograms.designsystem.theme.StoneTextStyle.logWrongFontWeight-impl(StoneTypography.kt:205)",
                "at com.frograms.designsystem.theme.StoneTextStyle.constructor-impl(StoneTypography.kt:198)",
                "at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:886)",
            ),
            crash.stack,
        )
        assertEquals("26037", crash.pid)
    }

    @Test
    fun `the cause at the bottom of the chain is the one told`() {
        val wrapped = """
            12-11 03:10:00.100  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main
            12-11 03:10:00.100  4321  4321 E AndroidRuntime: Process: com.frograms.watcha.dev, PID: 4321
            12-11 03:10:00.100  4321  4321 E AndroidRuntime: java.lang.RuntimeException: Unable to start activity ComponentInfo{com.frograms.watcha.dev/.Detail}: kotlin.UninitializedPropertyAccessException: lateinit property binding has not been initialized
            12-11 03:10:00.100  4321  4321 E AndroidRuntime: 	at android.app.ActivityThread.performLaunchActivity(ActivityThread.java:4280)
            12-11 03:10:00.100  4321  4321 E AndroidRuntime: Caused by: kotlin.UninitializedPropertyAccessException: lateinit property binding has not been initialized
            12-11 03:10:00.100  4321  4321 E AndroidRuntime: 	at com.frograms.watcha.Detail.onCreate(Detail.kt:42)
            12-11 03:10:00.100  4321  4321 E AndroidRuntime: 	... 13 more
        """.trimIndent()

        val crash = AppCrash.inLog(wrapped, app).single()

        assertEquals(
            "the app crashed: kotlin.UninitializedPropertyAccessException: lateinit property binding has not been initialized at com.frograms.watcha.Detail.onCreate(Detail.kt:42)",
            crash.summary,
        )
        assertEquals("kotlin.UninitializedPropertyAccessException: lateinit property binding has not been initialized", crash.stack.first())
    }

    @Test
    fun `another app's crash is not this app's`() {
        val playStore = fontWeightCrash.replace("Process: com.frograms.watcha.dev,", "Process: com.android.vending,")
        assertEquals(emptyList(), AppCrash.inLog(playStore, app))
        assertEquals(emptyList(), AppCrash.inLog(fontWeightCrash, "com.frograms.watcha"), "a package that only starts the same")
        assertEquals(1, AppCrash.inLog(fontWeightCrash.replace("watcha.dev, PID", "watcha.dev:push, PID"), app).size, "a process of the app's own")
    }

    @Test
    fun `each crash of a crash loop is its own`() {
        val secondLaunch = fontWeightCrash.replace("26037", "26101")
        assertEquals(listOf("26037", "26101"), AppCrash.inLog(fontWeightCrash + "\n" + secondLaunch, app).map { it.pid })
    }

    @Test
    fun `an ANR is told by why the system gave up waiting`() {
        val anr = """
                     1796401004.338   555 26258 E ActivityManager: ANR in com.frograms.watcha.dev (com.frograms.watcha.dev/com.frograms.watcha.feature.base.features.init.view.InitActivity)
                     1796401004.338   555 26258 E ActivityManager: PID: 25741
                     1796401004.338   555 26258 E ActivityManager: Reason: Input dispatching timed out (a001099 com.frograms.watcha.dev/com.frograms.watcha.feature.base.features.init.view.InitActivity (server) is not responding. Waited 5071ms for MotionEvent)
                     1796401004.338   555 26258 E ActivityManager: Parent: com.frograms.watcha.dev/com.frograms.watcha.feature.base.features.init.view.InitActivity
                     1796401004.338   555 26258 E ActivityManager: Load: 6.03 / 5.02 / 3.36
        """.trimIndent()

        val crash = AppCrash.inLog(anr, app).single()

        assertTrue(crash.summary.startsWith("the app stopped responding (ANR): Input dispatching timed out (a001099 "), crash.summary)
        assertEquals("25741", crash.pid)
        assertEquals(2, crash.stack.size)
        assertEquals(emptyList(), AppCrash.inLog(anr, "com.android.vending"))
    }

    private val uwbServiceTombstone = """
                 1796912926.143 12540 12540 F libc    : Fatal signal 6 (SIGABRT), code -1 (SI_QUEUE) in tid 12540 (android.hardwar), pid 12540 (android.hardwar)
                 1796912926.153 12548 12548 F DEBUG   : *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
                 1796912926.153 12548 12548 F DEBUG   : Build fingerprint: 'google/sdk_gphone16k_arm64/emu64a16k:17/CP41.260828.004.A7/16296984:user/dev-keys'
                 1796912926.153 12548 12548 F DEBUG   : Cmdline: /vendor/bin/hw/android.hardware.uwb-service /dev/uwb0
                 1796912926.153 12548 12548 F DEBUG   : pid: 12540, ppid: 1, tid: 12540, name: android.hardwar  >>> /vendor/bin/hw/android.hardware.uwb-service <<<
                 1796912926.153 12548 12548 F DEBUG   : uid: 1083
                 1796912926.153 12548 12548 F DEBUG   : signal 6 (SIGABRT), code -1 (SI_QUEUE), fault addr --------
                 1796912926.153 12548 12548 F DEBUG   : Abort message: 'failed to open the serial device: Os { code: 6, kind: Uncategorized, message: "No such device or address" }'
                 1796912926.153 12548 12548 F DEBUG   :
                 1796912926.153 12548 12548 F DEBUG   :     x0  0000000000000000  x1  00000000000030fc  x2  0000000000000006  x3  00007fffde5ee570
                 1796912926.153 12548 12548 F DEBUG   : 18 total frames
                 1796912926.153 12548 12548 F DEBUG   : backtrace:
                 1796912926.153 12548 12548 F DEBUG   :       #00 pc 0000000000078a90  /apex/com.android.runtime/lib64/bionic/libc.so (abort+160) (BuildId: a9afed04b969b74eb803b352fd273d29)
                 1796912926.153 12548 12548 F DEBUG   :       #01 pc 000000000003e284  /vendor/bin/hw/android.hardware.uwb-service (std::sys::pal::unix::abort_internal+8) (BuildId: d8af1002061c01b15dcf40f9b81df8a3)
    """.trimIndent()

    @Test
    fun `a system service that dies beside the app is not the app's crash`() {
        assertEquals(emptyList(), AppCrash.inLog(uwbServiceTombstone, app))
    }

    @Test
    fun `a native crash of the app is told by its signal and abort message`() {
        val ofApp = uwbServiceTombstone.replace(">>> /vendor/bin/hw/android.hardware.uwb-service <<<", ">>> com.frograms.watcha.dev <<<")

        val crash = AppCrash.inLog(ofApp, app).single()

        assertEquals(
            "the app crashed in native code: signal 6 (SIGABRT), code -1 (SI_QUEUE), fault addr -------- — " +
                "'failed to open the serial device: Os { code: 6, kind: Uncategorized, message: \"No such device or address\" }'",
            crash.summary,
        )
        assertEquals("12540", crash.pid)
        assertEquals(4, crash.stack.size)
        assertTrue(crash.stack[2].startsWith("#00 pc 0000000000078a90"), crash.stack[2])
    }

    @Test
    fun `a long exception message is cut in the one line, and the frame still follows`() {
        val longMessage = fontWeightCrash.replace("FontWeight(weight=600)]", "FontWeight(weight=600)] : " + "StoneTextStyle(value=TextStyle(color=Color(0.0, 0.0, 0.0, 0.0, None))) ".repeat(20))

        val summary = AppCrash.inLog(longMessage, app).single().summary

        assertTrue(summary.endsWith("… at com.frograms.designsystem.theme.StoneTextStyle.logWrongFontWeight-impl(StoneTypography.kt:205)"), summary)
        assertTrue(summary.length < 350, "${summary.length}")
    }

    @Test
    fun `the crash comes before what the step said`() {
        val crash = AppCrash("the app crashed: x", emptyList(), "1")
        assertEquals("the app crashed: x — replay broken: cannot re-ground target", crash.before("replay broken: cannot re-ground target"))
        assertEquals("the app crashed: x", crash.before(null))
    }
}
