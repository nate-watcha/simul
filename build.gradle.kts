plugins {
    kotlin("jvm") version "2.4.10"
    application
    `maven-publish`
}

group = "com.song"
// The version is `version` in gradle.properties — the one place it is written.

repositories {
    mavenCentral()
}

val koog = "1.3.0"
val junitPlatform = "1.13.3"

dependencies {
    // The LLM stack is Koog throughout: AIAgent + a custom strategy, ChatMemory (one conversation per scenario),
    // EventHandler (the live log) and the OpenAI-compatible client (llama-server). agents-features-memory is not
    // part of the umbrella artifact, so it is declared on its own.
    implementation("ai.koog:koog-agents:$koog")
    implementation("ai.koog:agents-features-memory:$koog")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2") // agent.run is suspend — bridged with runBlocking
    // Our code uses the JsonElement runtime only — no @Serializable compiler plugin (see Core.kt).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    implementation("org.jline:jline:3.26.3")    // TUI: raw mode, alt screen, key input
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")   // binding for koog's logging (slf4j) — without it a stderr warning lands in the TUI
    // simul is a JUnit Platform engine too (dev.nate.uiagent.junit): the launcher that runs it — a Gradle test task, an
    // Android Gradle plugin test suite — brings the platform, so the CLI does not carry it.
    compileOnly("org.junit.platform:junit-platform-engine:$junitPlatform")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.platform:junit-platform-testkit:$junitPlatform")
}

// `./gradlew publishToMavenLocal` → com.song:simul:<version>, for a build that names the engine as a dependency
publishing {
    publications {
        create<MavenPublication>("simul") {
            artifactId = "simul"
            from(components["java"])
        }
    }
}

kotlin {
    jvmToolchain(17)
}

application {
    // the CLI is the product: installDist -> build/install/simul/bin/simul
    applicationName = "simul"
    mainClass.set("dev.nate.uiagent.cli.CliKt")
}

tasks.test {
    useJUnitPlatform()
}

// What `simul --version` prints: the version, and the commit this binary was built from — `abc1234`, or
// `abc1234-dirty` with uncommitted changes, or nothing when the source is not a git checkout. Two builds of one
// version (develop's, and the release's) are told apart by the commit.
val buildInfo = tasks.register("buildInfo") {
    val out = layout.buildDirectory.dir("generated/buildInfo")
    val version = project.version.toString()
    val commit = runCatching {
        val git = ProcessBuilder("git", "describe", "--always", "--dirty", "--exclude", "*")
            .directory(rootDir).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        git.inputStream.bufferedReader().readText().trim().takeIf { git.waitFor() == 0 }
    }.getOrNull().orEmpty()
    inputs.property("version", version)
    inputs.property("commit", commit)
    outputs.dir(out)
    doLast {
        out.get().file("simul/build.properties").asFile.apply {
            parentFile.mkdirs()
            writeText("version=$version\ncommit=$commit\n")
        }
    }
}
sourceSets.main { resources.srcDir(buildInfo) }

// ad-hoc agent entry point: ./gradlew runAgent --args="\"Tap the Library tab\""
tasks.register<JavaExec>("runAgent") {
    group = "application"
    description = "Run the tool-calling agent on a single natural-language command"
    mainClass.set("dev.nate.uiagent.cli.AdhocKt")
    classpath = sourceSets["main"].runtimeClasspath
    standardInput = System.`in`
    isIgnoreExitValue = true // FAILED verdict exits 1; that's a result, not a build failure
}
