package dev.nate.uiagent.device

import dev.nate.uiagent.runProcess
import java.io.IOException

object DeviceTools {
    fun missing(): String? = Adb.missing() ?: AndroidCli.missing()

    fun missingLine(): String? =
        Adb.missing()?.let { oneLine(it, Adb.INSTALL_URL) } ?: AndroidCli.missing()?.let { oneLine(it, AndroidCli.INSTALL_URL) }

    private fun oneLine(said: String, url: String) = "${said.lineSequence().first()} — install: $url"

    internal fun cannotStart(argv: List<String>, run: (List<String>) -> String): String? = try {
        run(argv)
        null
    } catch (e: IOException) {
        e.message ?: e.javaClass.simpleName
    } catch (_: Exception) {
        null
    }
}

object Adb {
    const val INSTALL_URL = "https://developer.android.com/tools/releases/platform-tools"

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

object AndroidCli {
    const val INSTALL_URL = "https://developer.android.com/tools/agents/android-cli"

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
