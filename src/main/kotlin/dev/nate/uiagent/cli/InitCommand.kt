package dev.nate.uiagent.cli

import java.io.File

/**
 * `simul init [--app <package>]` — scaffold the `.simul/` convention in a target app repo: the
 * config template and the Claude Code skill — SKILL.md, the frame of the scenario-authoring guide (what simul
 * is for, what is written, how it runs, the order of work), and the rules it points at under `references/`:
 * `writing.md` (a scenario file), `screens.md` (sections, parts, modes, between screens), `replay.md` (the trace,
 * running, reading a result), `setup.md` (preconditions and entry) and `config.md` (what config.yaml holds for
 * every scenario) — so agent sessions in that repo write scenarios by the book.
 * Never overwrites existing files — rerunning after a simul upgrade refreshes only what is
 * missing (delete a doc to refresh it).
 */
internal fun initCommand(args: List<String>, cwd: File): Int {
    var app: String? = null
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--app" -> app = args.getOrNull(++i) ?: return err("--app needs a value")
            else -> return err("unknown option $a")
        }
        i++
    }

    fun resource(name: String): String =
        object {}.javaClass.getResourceAsStream("/simul/$name")?.bufferedReader()?.readText()
            ?: throw IllegalStateException("packaging error: /simul/$name missing")

    val config = resource("config.yaml")
        .replace("__AGENT_VERSION__", AGENT_VERSION)
        .let { if (app != null) it.replace("app: your.app.package   # TODO: set the application id under test", "app: $app") else it }

    val files = listOf(
        File(cwd, ".simul/config.yaml") to config,
        File(cwd, ".claude/skills/simul-scenarios/SKILL.md") to resource("SKILL.md"),
        File(cwd, ".claude/skills/simul-scenarios/references/writing.md") to resource("writing.md"),
        File(cwd, ".claude/skills/simul-scenarios/references/screens.md") to resource("screens.md"),
        File(cwd, ".claude/skills/simul-scenarios/references/replay.md") to resource("replay.md"),
        File(cwd, ".claude/skills/simul-scenarios/references/setup.md") to resource("setup.md"),
        File(cwd, ".claude/skills/simul-scenarios/references/config.md") to resource("config.md"),
    )
    for ((file, content) in files) {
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
          5. simul report                               every scenario: record → replay → .simul/reports/<stamp>/index.html
        """.trimIndent()
    )
    return 0
}
