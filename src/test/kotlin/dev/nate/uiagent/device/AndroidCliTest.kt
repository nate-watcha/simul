package dev.nate.uiagent.device

import dev.nate.uiagent.ProcessFailure
import dev.nate.uiagent.ProcessTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AndroidCliTest {
    @Test
    fun `a command that cannot be started is said in one message that names it and where to get it`() {
        val asked = mutableListOf<List<String>>()
        val said = AndroidCli.missing { argv ->
            asked += argv
            throw java.io.IOException("Cannot run program \"android\": error=2, No such file or directory")
        }
        assertEquals(listOf(listOf("android", "--version")), asked)
        assertNotNull(said)
        assertEquals(true, said.startsWith("cannot start the Android CLI (Cannot run program \"android\": error=2"), said)
        assertEquals(true, AndroidCli.INSTALL_URL in said && "android update" in said && "PATH" in said, said)
    }

    @Test
    fun `a command that is really not there is found missing`() {
        assertNotNull(AndroidCli.missing(bin = "simul-no-such-android-cli"))
    }

    @Test
    fun `one that starts is there - what it then says is its own to tell`() {
        assertNull(AndroidCli.missing { "1.1.16717390\n" })
        assertNull(AndroidCli.missing { throw ProcessFailure(it, 1, "A new version is available") })
        assertNull(AndroidCli.missing { throw ProcessTimeout(it, 20_000) })
    }
}
