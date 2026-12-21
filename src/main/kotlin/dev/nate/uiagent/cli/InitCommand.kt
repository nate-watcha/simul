package dev.nate.uiagent.cli

import java.io.File

private const val APP_PLACEHOLDER = "app: your.app.package   # TODO: set the application id under test"
private const val SKILL_DIR = ".claude/skills/simul-scenarios"

internal fun initCommand(args: List<String>, cwd: File): Int = exitCodeOf {
    val app = appOption(args)
    val config = packagedResource("config.yaml")
        .replace("__AGENT_VERSION__", AGENT_VERSION)
        .let { if (app != null) it.replace(APP_PLACEHOLDER, "app: $app") else it }

    val scaffold = listOf(
        File(cwd, ".simul/config.yaml") to config,
        File(cwd, "$SKILL_DIR/SKILL.md") to packagedResource("SKILL.md"),
        File(cwd, "$SKILL_DIR/references/writing.md") to packagedResource("writing.md"),
        File(cwd, "$SKILL_DIR/references/screens.md") to packagedResource("screens.md"),
        File(cwd, "$SKILL_DIR/references/replay.md") to packagedResource("replay.md"),
        File(cwd, "$SKILL_DIR/references/setup.md") to packagedResource("setup.md"),
        File(cwd, "$SKILL_DIR/references/config.md") to packagedResource("config.md"),
        File(cwd, "$SKILL_DIR/references/tv.md") to packagedResource("tv.md"),
    )
    for ((file, content) in scaffold) {
        if (file.exists()) {
            println("kept    ${file.relativeTo(cwd)}")
        } else {
            file.parentFile?.mkdirs()
            file.writeText(content)
            println("created ${file.relativeTo(cwd)}")
        }
    }
    println(
        """

        next steps:
          1. check `app` and `llm.url` in .simul/config.yaml
          2. write the first scenario: <module>/src/simulTest/<screen>/<name>.md
             in the module that has the screen's code — the app module (app/src/simulTest/…) when no other module does
             (the guide is .claude/skills/simul-scenarios/SKILL.md — a coding agent in this repo reads it by itself)
          3. simul run <screen>/<name>.md --mode both   record it with the model, then replay the recording without it
          4. commit the scenario and its trace: <module>/src/simulTest/traces/<screen>/<name>.trace.json
             (or keep the traces out of the branch with `traces.dir` / `before` / `after`: docs/ci.md)
          5. simul report                               every scenario: record → replay → build/reports/simul/mobile/index.html
        """.trimIndent()
    )
    0
}

private fun appOption(args: List<String>): String? {
    var app: String? = null
    val arguments = Arguments(args)
    while (true) {
        when (val option = arguments.next() ?: break) {
            "--app" -> app = arguments.valueOf(option)
            else -> fail("unknown option $option")
        }
    }
    return app
}

private fun packagedResource(name: String): String =
    object {}.javaClass.getResourceAsStream("/simul/$name")?.bufferedReader()?.readText()
        ?: throw IllegalStateException("packaging error: /simul/$name missing")
