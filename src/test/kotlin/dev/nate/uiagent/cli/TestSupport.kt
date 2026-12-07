package dev.nate.uiagent.cli

import dev.nate.uiagent.agent.ScenarioSession
import dev.nate.uiagent.device.DisplayProfile
import dev.nate.uiagent.device.DeviceOps
import java.io.File

/** The report as the Korean projects read it: the pages' own words are asserted in the language the fixtures are written in. */
internal val KO = SitePages.Options(text = ReportText.Ko)

// ---------------------------------------------------------------- runner fakes

internal class FakeOps(private val versionName: String? = "5.4.0") : DeviceOps {
    /** Every setup call as `app|appState|clearData|launch|deeplink`. */
    val setups = mutableListOf<String>()
    var display: String? = null

    /** What setup reports as the app's fully-drawn time; null = the app never reported. */
    var fullyDrawn: String? = null
    override fun setup(app: String?, appState: String?, clearData: Boolean, launch: Boolean, deeplink: String?, locale: String?): String? {
        setups += "$app|$appState|$clearData|$launch|$deeplink"
        // like the device: the clear wipes the app locale, then setup sets the wanted one
        if (clearData || appState != null) appLocale = null
        if (locale != null) setAppLocales(app!!, locale)
        return fullyDrawn
    }
    /** Every re-entry inside a scenario as `app|launch|deeplink`. */
    val reopens = mutableListOf<String>()
    override fun reopen(app: String?, launch: Boolean, deeplink: String?): String? {
        reopens += "$app|$launch|$deeplink"
        return fullyDrawn
    }
    override fun screenshot(dest: File): Boolean = false
    /** What the device probe answers; null = the device is fine. */
    var down: String? = null
    override fun unresponsive(): String? = down
    override fun logcatClear() {}
    override fun logcatDump(dest: File): Boolean = false
    override fun appVersionName(app: String?): String? = versionName
    override fun deviceName(): String? = "fake-device"
    override fun displayProfile(): String? = display
    var androidCli: String? = "1.0.test"
    override fun androidCliVersion(): String? = androidCli
    var os: String? = null
    override fun osVersion(): String? = os

    var emulator = true
    override fun isEmulator(): Boolean = emulator
    /** `settings put global simul_device 1` on a physical device. */
    var marked = false
    override fun dedicated(): Boolean = emulator || marked
    var woken = 0
    override fun wake() { woken++ }
    /** The device's serial in a run over several; null on one device. */
    var named: String? = null
    override val serial: String? get() = named
    override fun setDisplay(profile: DisplayProfile) { display = profile.toString() }
    override fun resetDisplay() { display = null }
    /** `namespace.key` → value; absent = unset. */
    val settings = linkedMapOf<String, String>()
    /** Every settings write in order: `put ns.key=value` / `delete ns.key`. */
    val settingLog = mutableListOf<String>()
    override fun settingGet(namespace: String, key: String): String? = settings["$namespace.$key"]
    override fun settingPut(namespace: String, key: String, value: String) {
        settings["$namespace.$key"] = value; settingLog += "put $namespace.$key=$value"
    }
    override fun settingDelete(namespace: String, key: String) {
        settings.remove("$namespace.$key"); settingLog += "delete $namespace.$key"
    }
    /** Airplane mode on the device. */
    var airplane = false
    /** The device does not reach the internet although airplane mode is off (an emulator that booted without a network). */
    var offline = false
    /** Does airplane mode on and off bring an [offline] device back? */
    var healsOnToggle = false
    /** false = the device has no `nc` to try a connection with. */
    var canTell = true
    /** Every airplane-mode write in order: `airplane on` / `airplane off`. */
    val airplaneLog = mutableListOf<String>()
    /** How many times the device was asked whether it reaches the internet. */
    var onlineAsked = 0
    override fun online(): Boolean? { onlineAsked++; return if (canTell) !(airplane || offline) else null }
    override fun airplaneMode(): Boolean? = airplane
    override fun setAirplaneMode(on: Boolean) {
        if (airplane && !on && healsOnToggle) offline = false
        airplane = on; airplaneLog += "airplane ${if (on) "on" else "off"}"
    }
    /** adb reaches the device over the network (wireless debugging). */
    var wireless = false
    override fun reachedOverNetwork(): Boolean = wireless
    /** The app's per-app locale; null = follows the system. */
    var appLocale: String? = null
    /** Every locale write in order: `locale ko-KR` / `locale system`. */
    val localeLog = mutableListOf<String>()
    override fun appLocales(app: String): String? = appLocale
    override fun setAppLocales(app: String, locales: String?) {
        appLocale = locales?.ifEmpty { null }; localeLog += "locale ${appLocale ?: "system"}"
    }
}

/** Step executor driven by a lambda (which may drive the controller to simulate agent actions). */
internal class ScriptedExecutor(private val behavior: (String) -> ScenarioSession.Verdict) : StepExecutor {
    var calls = 0
    /** Every conversation started ([StepExecutor.newSession]), in order: true for a preparation's. */
    val sessions = mutableListOf<Boolean>()
    val criteria = mutableListOf<String?>()
    /** Why the model cannot be consulted; null = it can. */
    var problem: String? = null
    /** What [point] answers: the lines of the numbered screen, by the step's text; null = not asked. */
    var pointer: ((String, String) -> List<Int>?)? = null
    override fun point(stepText: String, reason: String, numberedScreen: String, lines: Int): List<Int>? = pointer?.invoke(stepText, numberedScreen)

    /** The account each conversation was told its section runs as; null = the scenario's. */
    val accounts = mutableListOf<String?>()

    override fun newSession(preparation: Boolean, account: String?) { sessions += preparation; accounts += account }
    override fun unavailable(): String? = problem

    override fun runStep(stepText: String, initialLayout: String?, criterion: String?): ScenarioSession.Verdict {
        calls++
        criteria += criterion
        return behavior(stepText)
    }
}

/** Write a run's result.json the way the CLI does, with placeholder scenario metadata. */
internal fun writeResult(r: ScenarioRunResult, mode: String, ops: DeviceOps, dir: File, traceOs: String? = null): File {
    ResultJson.write(r, mode, ResultJson.Meta(
        feature = "", name = r.scenario, state = null, file = "${r.scenario}.md", title = r.scenario, owner = null,
        description = "", traceRecordedAt = null,
        env = ResultJson.Env(ops.appVersionName(null), ops.deviceName(), ops.androidCliVersion(), ops.osVersion()),
        traceOs = traceOs,
    ), dir)
    return File(dir, ResultJson.FILE)
}

internal val neverCalledExecutor = ScriptedExecutor { throw AssertionError("LLM must not be called in pure replay") }
