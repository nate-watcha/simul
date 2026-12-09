package dev.nate.uiagent.cli

/**
 * Every word the HTML report says of its own — headings, chips, hints, the sentences around a number — in one
 * language. What a scenario's author wrote (names, prose, steps, labels on the screen) is shown as written and is
 * not here. Chosen by config.yaml `report.lang` ([of]); English unless it says otherwise.
 *
 * A new language is one more object: every member is abstract, so the compiler lists what is missing.
 */
sealed class ReportText(
    /** The `lang` attribute of the pages, and what `report.lang` is written as. */
    val code: String,
) {
    // ---- verdicts and counts
    abstract val failed: String
    abstract val notRun: String
    abstract val passed: String
    abstract val allPassed: String
    abstract val recordFailed: String
    /** A step the model could not judge from the screen: neither passed nor failed. */
    abstract val unverifiable: String
    abstract val toRewrite: String
    /** The label of the element the recording's model pointed at as why a step passed. */
    abstract val because: String
    abstract fun groupOf(n: Int): String
    abstract val toRewriteNote: String
    abstract val didNotRun: String
    abstract val none: String
    abstract val scenarios: String
    abstract val checks: String
    abstract val screens: String
    abstract val sections: String
    abstract val parts: String
    abstract val tabCount: String
    abstract fun nSteps(n: Int): String
    abstract fun nPlaces(n: Int): String
    abstract fun nItems(n: Int): String
    abstract fun nActions(n: Int): String
    abstract fun stoppedAt(where: String): String
    abstract fun stoppedAtStep(step: Int, of: Int): String
    abstract fun evidenceGone(what: String): String
    abstract fun andMore(n: Int): String

    // ---- the first page
    abstract fun summaryLine(checks: Int, passed: Int, scenarios: Int, screens: Int, took: String): String
    abstract val llmRecording: String
    abstract val recorded: String
    abstract val model: String
    abstract val replayBelow: String
    abstract val needsAttention: String
    abstract val stoppedStepAndWhy: String
    abstract fun allPassedLine(n: Int, recordedToday: Boolean): String
    abstract val allScreens: String
    abstract val clickScreenHint: String
    abstract val failedOnly: String
    abstract val screen: String
    abstract val entry: String
    abstract val status: String
    abstract val fromOtherScreens: String
    abstract val fromOtherScreensHint: String
    abstract val toOtherScreens: String
    abstract val toOtherScreensHint: String
    abstract val time: String
    abstract val failureShot: String
    abstract fun entryFailedNotRun(n: Int): String
    abstract val committedReplay: String
    abstract val noReplay: String
    abstract val rec: String
    abstract val stepsVideo: String
    abstract val environmentProblem: String
    abstract fun checkOfFailed(place: String): String
    abstract val restNotRun: String
    abstract val find: String

    // ---- a screen's page
    abstract val entryShot: String
    abstract val opensHere: String
    abstract val tab: String
    abstract val tabs: String
    abstract fun tabsOf(screen: String): String
    abstract fun tabOnlyInMode(mode: String): String
    abstract val inThisTab: String
    abstract val onThisScreen: String
    abstract val asOtherAccount: String
    abstract val noAccount: String
    abstract fun only(mode: String): String
    abstract val differsByMode: String
    abstract val common: String
    abstract val waysIn: String
    abstract fun startHere(n: Int): String
    abstract fun couldNotRun(n: Int): String
    abstract val deeplink: String
    abstract val opensDirectly: String
    /** The line of a screen's way in that says whether the screen came back after the app was killed in the background. */
    abstract val restore: String
    abstract val comesBack: String
    abstract fun didNotComeBack(missing: List<String>): String
    abstract val restoreNotTried: String
    abstract val restoreFailed: String
    /** The restore check as a row of the way in's page: what the row is, and what the runner did in it. */
    abstract val kindRestore: String
    abstract val restoreDid: String
    /** The restore check's own page: the block of the kill between the way in and the check, and the arrows' words. */
    abstract val processKill: String
    abstract val processKillLine: String
    abstract val processKillNote: String
    abstract val reopenFromRecents: String
    abstract val entrySteps: String
    abstract fun openThen(address: String, moves: String): String
    abstract val changes: String
    abstract val changeScenario: String
    /** The block of a check's own page that says what it came to see: the change made on another screen. */
    abstract val change: String
    abstract val checkStepsVideo: String
    abstract val seenElsewhere: String
    abstract val showsElsewhere: String
    abstract val afterChecks: String
    abstract val afterFailedCheck: String
    abstract fun asAccount(account: String): String
    abstract val preparation: String
    abstract fun opensByEntryOf(screen: String): String
    abstract val appLaunch: String

    // ---- modes
    abstract fun modesLine(n: Int): String
    abstract val mode: String
    abstract val all: String
    abstract val commonToModes: String
    abstract fun onlyIn(mode: String): String
    abstract val legendUnmarked: String
    abstract val legendMarked: String
    abstract val legendData: String
    abstract val modeDiff: String
    abstract val noModeDiff: String
    abstract val place: String
    abstract fun sameInModes(n: Int): String

    // ---- a scenario's page
    abstract fun osNote(recorded: String, replayed: String): String
    abstract val timelineBelow: String
    abstract val replayOfThatBelow: String
    abstract val committedReplayBelow: String
    abstract val notReplayedNoTrace: String
    abstract val screenThen: String
    abstract val todaysRecording: String
    abstract val hintPlay: String
    abstract val hintStill: String
    abstract val downloadMp4: String
    abstract val recHeading: String
    abstract val perSectionVideo: String
    abstract val oneVideoFile: String
    abstract val downloadWholeMp4: String
    abstract val replayOfCommitted: String
    abstract val apartFromToday: String
    abstract val downloadReplayMp4: String
    abstract val stepShot: String
    abstract val noRecording: String
    abstract val play: String
    abstract val sectionFlow: String
    abstract val playThrough: String
    abstract val pause: String
    abstract fun entryOf(screen: String): String
    abstract val firstScreen: String
    abstract fun startsFrom(where: String): String
    abstract fun reopensFrom(where: String): String
    abstract val keepsChanges: String
    abstract val preparationFailed: String
    abstract val prepared: String
    abstract val notRunAfterFailure: String
    abstract val modelPrepared: String
    abstract val nothingDone: String
    abstract val preparationNote: String
    abstract val kindPrep: String
    abstract val kindAction: String
    abstract val kindCheck: String
    abstract val kindStart: String
    abstract val noEvidence: String
    abstract val expected: String
    abstract val scenarioWord: String
    abstract val actual: String
    abstract fun missing(what: String): String
    abstract val agentDid: String
    abstract val logcat: String
    abstract val appStartRow: String
    /** What the player says of the frame it stops on: before and after the step's number, on the launch's frame, on the frame the step itself read. */
    abstract val heldAfter: Pair<String, String>
    abstract val heldOpen: String
    abstract val heldSeen: String

    fun kind(k: Site.Kind): String = when (k) {
        Site.Kind.FAILED -> failed
        Site.Kind.SETUP -> notRun
        Site.Kind.PASSED -> passed
    }

    object En : ReportText("en") {
        private fun n(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

        override val failed = "failed"
        override val notRun = "not run"
        override val passed = "passed"
        override val allPassed = "all passed"
        override val recordFailed = "recording failed"
        override val unverifiable = "unverifiable"
        override val toRewrite = "Scenarios to rewrite"
        override val because = "why"
        override fun groupOf(n: Int) = "a group of $n"
        override val toRewriteNote = "a step asks what the screen does not say — it neither passed nor failed, and checks nothing as written"
        override val didNotRun = "did not run"
        override val none = "none"
        override val scenarios = "scenarios"
        override val checks = "checks"
        override val screens = "screens"
        override val sections = "sections"
        override val parts = "parts"
        override val tabCount = "tabs"
        override fun nSteps(n: Int) = n(n, "step")
        override fun nPlaces(n: Int) = n(n, "place")
        override fun nItems(n: Int) = n(n, "item")
        override fun nActions(n: Int) = n(n, "action")
        override fun stoppedAt(where: String) = "stopped at $where"
        override fun stoppedAtStep(step: Int, of: Int) = "stopped at step $step of $of"
        override fun evidenceGone(what: String) = "what the recording saw is not on screen: $what"
        override fun andMore(n: Int) = "+$n more"

        override fun summaryLine(checks: Int, passed: Int, scenarios: Int, screens: Int, took: String) =
            "$passed of ${n(checks, "check")} passed · scenarios $scenarios · screens $screens · took $took"
        override val llmRecording = "LLM recording"
        override val recorded = "recorded"
        override val model = "model"
        override val replayBelow = " → below is the replay of those traces, without the LLM."
        override val needsAttention = "Needs attention"
        override val stoppedStepAndWhy = "the step it stopped on and why"
        override fun allPassedLine(n: Int, recordedToday: Boolean) = "All $n passed — ${if (recordedToday) "recorded today and " else ""}replayed to the end."
        override val allScreens = "All screens"
        override val clickScreenHint = "click a screen to see its scenarios and checks"
        override val failedOnly = "Failed only"
        override val screen = "Screen"
        override val entry = "entry"
        override val status = "Status"
        override val fromOtherScreens = "From other screens"
        override val fromOtherScreensHint = "Checks of other screens that mention this one"
        override val toOtherScreens = "To other screens"
        override val toOtherScreensHint = "Checks of this screen that mention another"
        override val time = "Time"
        override val failureShot = "Screenshot at the failure"
        override fun entryFailedNotRun(n: Int) = "This screen's entry failed, so ${n(n, "scenario")} could not run."
        override val committedReplay = "replay of the committed trace"
        override val noReplay = "no replay"
        override val rec = "recording"
        override val stepsVideo = "steps · video ›"
        override val environmentProblem = " — a problem of the environment, not a verdict on the app."
        override fun checkOfFailed(place: String) = "the check of $place failed"
        override val restNotRun = " — the rest did not run"
        override val find = "Find a screen, scenario or event id"

        override val entryShot = "The screen right after entry"
        override val opensHere = "Screens opened from here"
        override val tab = "tab"
        override val tabs = "Tabs"
        override fun tabsOf(screen: String) = "Tabs of $screen"
        override fun tabOnlyInMode(mode: String) = "a tab only the $mode mode has"
        override val inThisTab = "In this tab"
        override val onThisScreen = "On this screen"
        override val asOtherAccount = "Seen as another account"
        override val noAccount = "no account"
        override fun only(mode: String) = "$mode only"
        override val differsByMode = "differs by mode"
        override val common = "common"
        override val waysIn = "Ways in"
        override fun startHere(n: Int) = "${n(n, "scenario")} of this screen ${if (n == 1) "starts" else "start"} here"
        override fun couldNotRun(n: Int) = " — ${n(n, "scenario")} could not run"
        override val deeplink = "deeplink"
        override val opensDirectly = "this address opens it directly"
        override val restore = "after a kill"
        override val comesBack = "killed in the background and reopened, the app is back on this screen"
        override fun didNotComeBack(missing: List<String>) = "It did not come back to this screen" + if (missing.isEmpty()) "." else " — not on screen: ${missing.joinToString(", ")}"
        override val restoreNotTried = "not tried"
        override val restoreFailed = "not restored"
        override val kindRestore = "restore"
        override val restoreDid = "home → killed in the background → back from the recent apps"
        override val processKill = "process kill"
        override val processKillLine = "The app is sent home and its process is killed in the background"
        override val processKillNote = "as the system does when it wants the memory — the task and what the app saved of its state are all that is left"
        override val reopenFromRecents = "reopened from the recent apps"
        override val entrySteps = "the way in"
        override fun openThen(address: String, moves: String) = "open $address, then $moves"
        override val changes = "Change checks"
        override val changeScenario = "The scenario that makes this change"
        override val change = "Change"
        override val checkStepsVideo = "This check's steps and video"
        override val seenElsewhere = "seen on other screens · open one for its steps and video"
        override val showsElsewhere = "whether the change shows on other screens"
        override val afterChecks = "then, after the checks"
        override val afterFailedCheck = "then, though a check failed"
        override fun asAccount(account: String) = "as $account"
        override val preparation = "Preparation"
        override fun opensByEntryOf(screen: String) = "opens by the entry of $screen"
        override val appLaunch = "app launch"

        override fun modesLine(n: Int) = "This screen behaves in $n modes."
        override val mode = "Mode"
        override val all = "All"
        override val commonToModes = "Common to all modes"
        override fun onlyIn(mode: String) = "Only in $mode"
        override val legendUnmarked = "A line without a mark behaves the same in every mode. "
        override val legendMarked = " Only the lines and groups that carry a mark behave differently in that mode."
        override val legendData = " The grey text under a line is the data each mode ran that behaviour with."
        override val modeDiff = "Differences by mode"
        override val noModeDiff = "No check differs between the modes."
        override val place = "Where"
        override fun sameInModes(n: Int) = "The ${n(n, "check")} not in this table ${if (n == 1) "is" else "are"} the same in every mode."

        override fun osNote(recorded: String, replayed: String) =
            "Recorded on $recorded, replayed on $replayed — screens outside the app, such as the share sheet or a browser, may differ"
        override val timelineBelow = " — its timeline is below"
        override val replayOfThatBelow = " — below is the replay of that trace"
        override val committedReplayBelow = " — the trace is the committed one; below is its replay"
        override val notReplayedNoTrace = "not replayed: there is no committed trace"
        override val screenThen = "The screen at that moment"
        override val todaysRecording = "Today's recording (LLM)"
        override val hintPlay = "click a step to play it · a step that only looked stops on its frame"
        override val hintStill = "click a step to see the screen it ended on"
        override val downloadMp4 = "Download mp4"
        override val recHeading = "RECORDING"
        override val perSectionVideo = "each section plays its own part of the video"
        override val oneVideoFile = "There is one video file — each section plays its own part of it."
        override val downloadWholeMp4 = "Download the whole mp4"
        override val replayOfCommitted = "Replay of the committed trace"
        override val apartFromToday = " — apart from today's failure (the trace is the committed one)"
        override val downloadReplayMp4 = "Download the replay mp4"
        override val stepShot = "The step's screen"
        override val noRecording = "no recording (--video)"
        override val play = "Play"
        override val sectionFlow = "Sections"
        override val playThrough = "▶ Play through"
        override val pause = "❚❚ Pause"
        override fun entryOf(screen: String) = "the entry of $screen"
        override val firstScreen = "the first screen"
        override fun startsFrom(where: String) = "starts from $where"
        override fun reopensFrom(where: String) = "reopens the app and starts from $where"
        override val keepsChanges = " · what the section before changed stays"
        override val preparationFailed = "preparation failed"
        override val prepared = "prepared"
        override val notRunAfterFailure = "did not run: a section before it failed"
        override val modelPrepared = "prepared by the model"
        override val nothingDone = "nothing to do"
        override val preparationNote = "This is a preparation, not a test. Whatever state the last run left behind, the model looks at the screen — in a replay too — " +
            "and does only what is needed, so that the sections below start from the same state."
        override val kindPrep = "prep"
        override val kindAction = "action"
        override val kindCheck = "check"
        override val kindStart = "start"
        override val noEvidence = "no evidence"
        override val expected = "Expected"
        override val scenarioWord = "scenario"
        override val actual = "Actual"
        override fun missing(what: String) = "$what missing"
        override val agentDid = "What the agent did"
        override val logcat = "logcat (2s around the tap)"
        override val appStartRow = "app launch — before the first step"
        override val heldAfter = "stopped on the screen step " to " ended on"
        override val heldOpen = "stopped on the screen the app opened to"
        override val heldSeen = "stopped on the screen this step read"
    }

    object Ko : ReportText("ko") {
        override val failed = "실패"
        override val notRun = "안 돌림"
        override val passed = "통과"
        override val allPassed = "전부 통과"
        override val recordFailed = "녹화 실패"
        override val unverifiable = "판단 불가"
        override val toRewrite = "고칠 시나리오"
        override val because = "근거"
        override fun groupOf(n: Int) = "${n}개를 묶은 영역"
        override val toRewriteNote = "화면이 말해 주지 않는 것을 묻는 스텝 — 통과도 실패도 아니고, 지금 문장으로는 아무것도 확인하지 않는다"
        override val didNotRun = "돌지 않음"
        override val none = "없음"
        override val scenarios = "시나리오"
        override val checks = "확인"
        override val screens = "화면"
        override val sections = "구간"
        override val parts = "부분"
        override val tabCount = "탭"
        override fun nSteps(n: Int) = "${n}스텝"
        override fun nPlaces(n: Int) = "${n}곳"
        override fun nItems(n: Int) = "${n}건"
        override fun nActions(n: Int) = "조작 ${n}번"
        override fun stoppedAt(where: String) = "${where}에서 멈춤"
        override fun stoppedAtStep(step: Int, of: Int) = "${of}스텝 중 ${step}에서 멈춤"
        override fun evidenceGone(what: String) = "녹화 때 있던 것이 화면에 없음: $what"
        override fun andMore(n: Int) = "외 $n"

        override fun summaryLine(checks: Int, passed: Int, scenarios: Int, screens: Int, took: String) =
            "확인 ${checks}개 중 ${passed}개 통과 · 시나리오 $scenarios · 화면 $screens · 총 소요 $took"
        override val llmRecording = "LLM 녹화"
        override val recorded = "녹화됨"
        override val model = "모델"
        override val replayBelow = " → 그 trace를 LLM 없이 재생한 결과가 아래다."
        override val needsAttention = "봐야 할 것"
        override val stoppedStepAndWhy = "멈춘 스텝과 이유"
        override fun allPassedLine(n: Int, recordedToday: Boolean) = "전부 통과 $n — ${if (recordedToday) "오늘 녹화되고 " else ""}끝까지 재생됨."
        override val allScreens = "전체"
        override val clickScreenHint = "화면을 누르면 시나리오와 확인이 펼쳐진다"
        override val failedOnly = "실패만"
        override val screen = "화면"
        override val entry = "진입"
        override val status = "상태"
        override val fromOtherScreens = "다른 화면에서"
        override val fromOtherScreensHint = "다른 화면의 확인이 이 화면을 말한 줄"
        override val toOtherScreens = "다른 화면으로"
        override val toOtherScreensHint = "이 화면의 확인이 다른 화면을 말한 줄"
        override val time = "소요"
        override val failureShot = "실패 시점 스크린샷"
        override fun entryFailedNotRun(n: Int) = "이 화면의 진입이 실패해 시나리오 ${n}개를 돌리지 못했다."
        override val committedReplay = "커밋 trace 재생"
        override val noReplay = "재생 없음"
        override val rec = "녹화"
        override val stepsVideo = "스텝·영상 ›"
        override val environmentProblem = " — 앱 판정이 아니라 환경 문제입니다."
        override fun checkOfFailed(place: String) = "${place}의 확인이 실패"
        override val restNotRun = " — 뒤는 돌지 않음"
        override val find = "화면·시나리오·이벤트 id 찾기"

        override val entryShot = "진입 직후 화면"
        override val opensHere = "여기서 열리는 화면"
        override val tab = "탭"
        override val tabs = "탭"
        override fun tabsOf(screen: String) = "${screen}의 탭"
        override fun tabOnlyInMode(mode: String) = "$mode 모드에만 있는 탭"
        override val inThisTab = "이 탭에서"
        override val onThisScreen = "이 화면에서"
        override val asOtherAccount = "다른 계정으로 보면"
        override val noAccount = "계정 없음"
        override fun only(mode: String) = "${mode}만"
        override val differsByMode = "모드마다 다르게"
        override val common = "공통"
        override val waysIn = "들어오는 길"
        override fun startHere(n: Int) = "이 화면의 시나리오 ${n}개가 여기서 시작한다"
        override fun couldNotRun(n: Int) = " — 시나리오 ${n}개를 돌리지 못했다"
        override val deeplink = "딥링크"
        override val opensDirectly = "이 주소가 바로 연다"
        override val restore = "종료 뒤 복구"
        override val comesBack = "백그라운드에서 종료된 뒤 다시 열어도 이 화면으로 돌아온다"
        override fun didNotComeBack(missing: List<String>) = "이 화면으로 돌아오지 않았다" + if (missing.isEmpty()) "." else " — 화면에 없는 것: ${missing.joinToString(", ")}"
        override val restoreNotTried = "해 보지 못함"
        override val restoreFailed = "복구 실패"
        override val kindRestore = "복구"
        override val restoreDid = "홈으로 → 백그라운드에서 종료 → 최근 앱에서 다시 열기"
        override val processKill = "프로세스 종료"
        override val processKillLine = "앱을 홈으로 내보내고 백그라운드에서 프로세스를 종료한다"
        override val processKillNote = "시스템이 메모리가 모자라 앱을 종료할 때와 같다 — 태스크와 앱이 저장해 둔 상태만 남는다"
        override val reopenFromRecents = "최근 앱에서 다시 연다"
        override val entrySteps = "진입 스텝·영상"
        override fun openThen(address: String, moves: String) = "$address 를 열고 $moves"
        override val changes = "변경 확인"
        override val changeScenario = "이 변경을 하는 시나리오"
        override val change = "변경"
        override val checkStepsVideo = "이 확인의 스텝과 영상"
        override val seenElsewhere = "다른 화면에서 본 것 · 누르면 그 확인의 스텝과 영상"
        override val showsElsewhere = "바꾼 것이 다른 화면에 나오는지"
        override val afterChecks = "확인이 끝난 뒤 이어서"
        override val afterFailedCheck = "확인이 실패해도 이어서"
        override fun asAccount(account: String) = "$account 계정으로"
        override val preparation = "준비"
        override fun opensByEntryOf(screen: String) = "${screen}의 진입으로 연다"
        override val appLaunch = "앱 실행"

        override fun modesLine(n: Int) = "한 화면이 ${n}가지 모드로 동작합니다."
        override val mode = "모드"
        override val all = "전체"
        override val commonToModes = "모드 공통"
        override fun onlyIn(mode: String) = "${mode}에서만"
        override val legendUnmarked = "표시가 없는 줄은 모드와 상관없이 같은 동작입니다. "
        override val legendMarked = " 표시가 있는 줄과 묶음만 그 모드에서 다르게 동작합니다."
        override val legendData = " 줄 아래 회색 글은 같은 동작을 모드마다 어떤 데이터로 돌려 봤는지입니다."
        override val modeDiff = "모드별 차이"
        override val noModeDiff = "모드마다 다른 확인이 없습니다."
        override val place = "자리"
        override fun sameInModes(n: Int) = "이 표에 없는 확인 ${n}개는 모드마다 같습니다."

        override fun osNote(recorded: String, replayed: String) =
            "녹화한 기기는 $recorded, 재생한 기기는 $replayed — 공유 시트·브라우저처럼 앱 밖의 화면은 다를 수 있음"
        override val timelineBelow = " — 아래가 그 타임라인"
        override val replayOfThatBelow = " — 아래는 그 trace의 재생"
        override val committedReplayBelow = " — trace는 커밋본 그대로, 아래는 그 재생"
        override val notReplayedNoTrace = "커밋된 trace가 없어 재생하지 않음"
        override val screenThen = "그때 화면"
        override val todaysRecording = "오늘 녹화 (LLM)"
        override val hintPlay = "스텝을 누르면 재생 · 화면만 본 스텝은 그 장면에서 멈춤"
        override val hintStill = "스텝을 클릭하면 그 스텝이 끝난 화면"
        override val downloadMp4 = "mp4 다운로드"
        override val recHeading = "녹화"
        override val perSectionVideo = "구간마다 그 구간의 영상"
        override val oneVideoFile = "영상 파일은 하나입니다 — 구간마다 그 구간만 재생합니다."
        override val downloadWholeMp4 = "전체 mp4 다운로드"
        override val replayOfCommitted = "커밋된 trace의 재생"
        override val apartFromToday = " — 오늘 실패와 별개 (trace는 커밋본 그대로)"
        override val downloadReplayMp4 = "재생 mp4 다운로드"
        override val stepShot = "스텝 화면"
        override val noRecording = "녹화 없음 (--video)"
        override val play = "재생"
        override val sectionFlow = "구간 흐름"
        override val playThrough = "▶ 이어 재생"
        override val pause = "❚❚ 멈춤"
        override fun entryOf(screen: String) = "${screen}의 진입"
        override val firstScreen = "첫 화면"
        override fun startsFrom(where: String) = "${where}에서 시작"
        override fun reopensFrom(where: String) = "앱을 다시 열어 ${where}에서 시작"
        override val keepsChanges = " · 앞 구간이 바꾼 것은 그대로"
        override val preparationFailed = "준비 실패"
        override val prepared = "준비됨"
        override val notRunAfterFailure = "앞에서 실패해 돌지 않음"
        override val modelPrepared = "모델이 준비"
        override val nothingDone = "한 일 없음"
        override val preparationNote = "테스트가 아니라 준비입니다. 지난 실행이 남긴 상태가 무엇이든 아래 구간이 같은 상태에서 시작하도록, 재생에서도 모델이 화면을 보고 필요한 만큼만 조작합니다."
        override val kindPrep = "준비"
        override val kindAction = "행동"
        override val kindCheck = "확인"
        override val kindStart = "시작"
        override val noEvidence = "evidence 없음"
        override val expected = "기대"
        override val scenarioWord = "시나리오"
        override val actual = "실제"
        override fun missing(what: String) = "$what 없음"
        override val agentDid = "에이전트가 한 일"
        override val logcat = "logcat (탭 전후 2초)"
        override val appStartRow = "앱 시작 — 첫 스텝 전"
        override val heldAfter = "" to "번이 끝난 화면에서 멈춤"
        override val heldOpen = "앱이 열린 화면에서 멈춤"
        override val heldSeen = "이 스텝이 본 화면에서 멈춤"
    }

    companion object {
        val ALL: List<ReportText> get() = listOf(En, Ko)

        /** The language config.yaml `report.lang` names; English when it names none. An unknown one is the config's error. */
        fun of(code: String?, where: String = "config.yaml"): ReportText =
            if (code == null) En
            else ALL.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("$where: report.lang '$code' — the report is written in ${ALL.joinToString(" or ") { "`${it.code}`" }}")
    }
}
