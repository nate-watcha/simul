package dev.nate.uiagent.device

import dev.nate.uiagent.runProcess
import java.io.IOException

/**
 * The two commands a run needs on this machine, asked about once before it touches the device: without one of
 * them every scenario failed by itself with Java's `Cannot run program "…": error=2` (the android CLI), or the
 * device was reported as not responding (adb) — neither says what the command is nor where it comes from.
 * Only starting a command is asked about: one that starts and then fails says what is wrong itself.
 */
object DeviceTools {
    /** What to tell the person about the first command that cannot be started, or null when both can. */
    fun missing(): String? = Adb.missing() ?: AndroidCli.missing()

    /** [missing] for a place that has one line for a message: what is wrong and where to get it. */
    fun missingLine(): String? =
        Adb.missing()?.let { oneLine(it, Adb.INSTALL_URL) } ?: AndroidCli.missing()?.let { oneLine(it, AndroidCli.INSTALL_URL) }

    private fun oneLine(said: String, url: String) = "${said.lineSequence().first()} — install: $url"

    /** Why [argv] could not be started, or null when it was — whatever it then did. */
    internal fun cannotStart(argv: List<String>, run: (List<String>) -> String): String? = try {
        run(argv)
        null
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    } catch (_: Exception) {
        null
    }
}

/** `adb`, of the Android SDK Platform-Tools: what simul drives the device through (the app's data and launch, gestures, screenshots, the log). */
object Adb {
    const val INSTALL_URL = "https://developer.android.com/tools/releases/platform-tools"

    /** What to tell the person when [bin] cannot be started, or null when it can. `adb version` starts no server. */
    fun missing(bin: String = "adb", run: (List<String>) -> String = { runProcess(it) }): String? {
        val why = DeviceTools.cannotStart(listOf(bin, "version"), run) ?: return null
        return """
            cannot start adb ($why)
              simul drives the device through the `adb` command:
                - install the Android SDK Platform-Tools: in Android Studio's SDK Manager, or from $INSTALL_URL
                - and have its `platform-tools` directory on the PATH of the shell simul runs in
        """.trimIndent()
    }
}

/** The `android` command: what simul reads the screen (`android layout`) and types (`android input`) through. */
object AndroidCli {
    const val INSTALL_URL = "https://developer.android.com/tools/agents/android-cli"

    /** What to tell the person when [bin] cannot be started, or null when it can. */
    fun missing(bin: String = "android", run: (List<String>) -> String = { runProcess(it) }): String? {
        val why = DeviceTools.cannotStart(listOf(bin, "--version"), run) ?: return null
        return """
            cannot start the Android CLI ($why)
              simul reads the screen and types through the `android` command:
                - install it from $INSTALL_URL, then run  android update
                - and have `android` on the PATH of the shell simul runs in
        """.trimIndent()
    }
}
