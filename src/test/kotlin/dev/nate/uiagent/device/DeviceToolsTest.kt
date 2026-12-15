package dev.nate.uiagent.device

import dev.nate.uiagent.ProcessFailure
import dev.nate.uiagent.ProcessTimeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DeviceToolsTest {
    @Test
    fun `an android command that cannot be started is said in one message that names it and where to get it`() {
        val asked = mutableListOf<List<String>>()
        val said = AndroidCli.missing { argv ->
            asked += argv
            throw IOException("Cannot run program \"android\": error=2, No such file or directory")
        }
        assertEquals(listOf(listOf("android", "--version")), asked)
        assertNotNull(said)
        assertEquals(true, said.startsWith("cannot start the Android CLI (Cannot run program \"android\": error=2"), said)
        assertEquals(true, AndroidCli.INSTALL_URL in said && "android update" in said && "PATH" in said, said)
    }

    @Test
    fun `an adb that cannot be started is said the same way - asked with the command that starts no server`() {
        val asked = mutableListOf<List<String>>()
        val said = Adb.missing { argv ->
            asked += argv
            throw IOException("Cannot run program \"adb\": error=2, No such file or directory")
        }
        assertEquals(listOf(listOf("adb", "version")), asked)
        assertNotNull(said)
        assertEquals(true, said.startsWith("cannot start adb (Cannot run program \"adb\": error=2"), said)
        assertEquals(true, Adb.INSTALL_URL in said && "Platform-Tools" in said && "PATH" in said, said)
    }

    @Test
    fun `a command that is really not there is found missing`() {
        assertNotNull(AndroidCli.missing(bin = "simul-no-such-android-cli"))
        assertNotNull(Adb.missing(bin = "simul-no-such-adb"))
    }

    @Test
    fun `one that starts is there - what it then says is its own to tell`() {
        assertNull(AndroidCli.missing { "1.1.16717390\n" })
        assertNull(AndroidCli.missing { throw ProcessFailure(it, 1, "A new version is available") })
        assertNull(AndroidCli.missing { throw ProcessTimeout(it, 20_000) })
        assertNull(Adb.missing { "Android Debug Bridge version 1.0.41\n" })
        assertNull(Adb.missing { throw ProcessFailure(it, 1, "") })
    }

    @Test
    fun `an app that is not on the device is said with the device, how to install it and the applicationId to check`() {
        val said = AdbOps.notInstalledMessage("com.example.app", "emulator-5554")
        assertEquals(true, said.startsWith("com.example.app is not installed on the device (emulator-5554)"), said)
        assertEquals(true, "installDebug" in said && ".simul/config.yaml" in said && "applicationId" in said, said)
        assertEquals(true, AdbOps.notInstalledMessage("com.example.app", null).startsWith("com.example.app is not installed on the device\n"))
    }
}
