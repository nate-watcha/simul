package dev.nate.uiagent.cli

import java.io.File

internal val SimulProject.scenariosDir: File get() = File(appRoot, "app/src/${SimulProject.MODULE_DIR}")

internal val SimulProject.tracesDir: File get() = File(scenariosDir, SimulProject.MODULE_TRACES)
