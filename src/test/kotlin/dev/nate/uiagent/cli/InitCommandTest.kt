package dev.nate.uiagent.cli

import dev.nate.uiagent.device.DisplayProfile
import dev.nate.uiagent.tempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InitCommandTest {

    @Test
    fun `init scaffolds config, authoring guide and claude skill`() {
        val dir = tempDir()
        assertEquals(0, initCommand(listOf("--app", "com.example.app"), dir))

        val config = File(dir, ".simul/config.yaml").readText()
        assertTrue("app: com.example.app" in config, config)
        assertTrue("size: 720x1280" in config && "density: 320" in config, config)
        assertTrue(!File(dir, ".simul/scenarios").exists(), "scenarios are not kept under .simul/")

        val setup = File(dir, ".claude/skills/simul-scenarios/references/setup.md").readText()
        assertTrue("appState" in setup && "deeplink" in setup, "preconditions/entry reference must ship")

        val configGuide = File(dir, ".claude/skills/simul-scenarios/references/config.md").readText()
        assertTrue("context" in configGuide && "states" in configGuide, "config.yaml reference must ship")

        val skill = File(dir, ".claude/skills/simul-scenarios/SKILL.md").readText()
        assertTrue(skill.startsWith("---\nname: simul"), skill.take(60))
        assertTrue("references/setup.md" in skill, "skill must point at the preconditions/entry reference")
        assertTrue("references/config.md" in skill, "skill must point at the config.yaml reference")

        val references = File(dir, ".claude/skills/simul-scenarios/references")
        for (name in listOf("writing.md", "screens.md", "replay.md")) {
            assertTrue(File(references, name).isFile, "$name must ship")
            assertTrue("references/$name" in skill, "skill must point at $name")
        }
        val markdownLink = Regex("""\]\(([A-Za-z/]+\.md)\)""")
        val guides = listOf(File(dir, ".claude/skills/simul-scenarios/SKILL.md")) + references.listFiles().orEmpty()
        for (guide in guides) for (link in markdownLink.findAll(guide.readText())) {
            val target = link.groupValues[1]
            assertTrue(File(guide.parentFile, target).isFile, "${guide.name} links to $target, which is not shipped")
        }

        val scaffoldedConfig = SimulConfig.load(File(dir, ".simul/config.yaml"))
        assertEquals("com.example.app", scaffoldedConfig.app)
        assertEquals(DisplayProfile(720, 1280, 320), scaffoldedConfig.display, "the shipped default")
    }

    @Test
    fun `rerunning init never overwrites existing files`() {
        val dir = tempDir()
        initCommand(listOf("--app", "com.example.app"), dir)
        File(dir, ".simul/config.yaml").appendText("# team edit\n")
        assertEquals(0, initCommand(emptyList(), dir))
        assertTrue("# team edit" in File(dir, ".simul/config.yaml").readText())
    }
}
