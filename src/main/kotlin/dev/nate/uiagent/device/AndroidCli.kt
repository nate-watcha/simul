package dev.nate.uiagent.device

import dev.nate.uiagent.runProcess
import java.io.IOException

/** The `android` command: what simul reads the screen (`android layout`) and types (`android input`) through. */
object AndroidCli {
    const val INSTALL_URL = "https://developer.android.com/tools/agents/android-cli"

    /**
     * What to tell the person when [bin] cannot be started, or null when it can. Asked once, before a run touches
     * the device: without it the app was cleared and launched over adb, and then every scenario failed by itself
     * with Java's `Cannot run program "android": error=2` — which says neither what the command is nor where it
     * comes from. Only starting it is asked about: one that starts and then fails says what is wrong itself.
     */
    fun missing(bin: String = "android", run: (List<String>) -> String = { runProcess(it) }): String? {
        val why = try {
            run(listOf(bin, "--version"))
            return null
        } catch (e: IOException) {
            e.message ?: e.javaClass.simpleName
        } catch (_: Exception) {
            return null
        }
        return """
            cannot start the Android CLI ($why)
              simul reads the screen and types through the `android` command:
                - install it from $INSTALL_URL, then run  android update
                - and have `android` on the PATH of the shell simul runs in
        """.trimIndent()
    }
}
