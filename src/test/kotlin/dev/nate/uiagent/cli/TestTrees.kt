package dev.nate.uiagent.cli

import java.io.File

/** The one tree the tests of a project put their scenarios in: the app module's `src/simulTest/`. */
internal val SimulProject.scenariosDir: File get() = File(appRoot, "app/src/simulTest")

/** That tree's traces. */
internal val SimulProject.tracesDir: File get() = File(scenariosDir, "traces")
