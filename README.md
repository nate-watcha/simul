# simul — layout 기반 Android 자연어 UI 테스트 러너

자연어 커맨드/시나리오를 받아 연결된 에뮬레이터에서 수행한다.

- **판단**: OpenAI 호환 엔드포인트(기본은 로컬 llama-server, `llm.apiKey`로 호스티드 API도 가능) +
  자체 tool-calling 루프. 판정 근거는 액션이 만든 LAYOUT DIFF
- **관찰**: `android layout` 출력 + WebView 내부는 CDP로 병합 (스크린샷/vision 없음)
- **조작**: `adb shell input ...` — 웹 요소도 병합 시 화면 좌표로 변환되어 동일 경로

## 사용

앱 레포가 `.simul/` 규약(config.yaml + scenarios/*.md)을 갖추면 CLI로 실행한다.
시나리오 작성법·워크플로·트러블슈팅은 init이 설치하는
**`.claude/skills/simul-scenarios/SKILL.md`**(+ `references/setup.md`, `references/config.md`) 참조. 내부 구조·리포트 형식·설계 불변은 `CLAUDE.md`.

```bash
./gradlew installDist            # → build/install/simul/bin/simul
ln -s "$(pwd)/scripts/simul" ~/.local/bin/simul   # PATH 래퍼

simul                            # 개발자는 이것 하나: 시나리오 목록/실행/녹화/상태 저장/ad-hoc REPL (TUI)
simul init --app com.example     # 타겟 레포에 .simul/ 스캐폴드 + 작성 가이드 + Claude 스킬 설치
simul "Tap the \"웹툰\" tab"     # ad-hoc 단일 커맨드 (규약 없이 동작)
simul --version                  # 러너에 깔린 simul 버전 확인 (CI 로그용, `-v`도 됨)

./gradlew runAgent --args='"설정 탭을 눌러"'   # 개발용 ad-hoc 직접 실행
```

그 외 커맨드는 나이틀리(아래) 전용이다. 종료 코드: 전부 PASSED=0, 실패=1.

### 나이틀리 운영

나이틀리는 `simul report` 한 줄이다. LLM이 전 시나리오를 다시 녹화하고(산출물은 trace), 그 trace를 LLM 없이 replay하면서(그래서 빠르다)
**HTML 리포트**를 쓴다. 녹화가 실패한 시나리오(에이전트가 오늘 앱에서 못 했거나 LLM 게이트웨이 오류)는 커밋된 trace가 재생되더라도
리포트에 **실패**로 올라오고, 그 페이지는 녹화의 타임라인(통과한 스텝, 멈춘 스텝에서 에이전트가 한 액션과 그때마다의 화면, 이후 SKIPPED)과 녹화 영상을 보여준다 —
커밋 trace의 재생은 그 아래 접혀 있다. 워크플로 파일은 **앱 레포가 가진다** — 이 레포는 커맨드만 제공하고, 조립 순서는 이것이다:

리포트는 세 층이다. `index.html`은 점검표 — 판정과, 봐야 할 것(실패마다 화면 › 시나리오 › 구간, 멈춘 스텝과 이유, 그때 화면), 그리고 전체를
**화면**(시나리오의 그룹 디렉토리) 한 줄씩으로 접은 표다. 화면 줄을 펼치면 그 화면의 시나리오와 각각이 **확인**하는 것(`##` 구간 하나, 구간이
없으면 시나리오 자체 — 통과·실패를 세는 단위)이 문장으로 나온다. `<그룹>/_screen.html`은 그 화면의 스펙 — 진입 직후 화면(녹화에서 잘라 낸
`_screen.jpg`, ffmpeg가 있을 때), 들어오는 길, 다른 화면에서 바꾼 뒤 여기서 본 것(**변경 확인**), 그리고 이 화면의 시나리오가 한 줄씩(펼치면 설명문과 확인
문장, 그 아래 스텝). `<그룹>/<이름>.html`은 시나리오의 스텝과 영상이다. 시나리오 하나만 돌린 리포트도, 피쳐 브랜치의 리포트도 같은 구조에 들어
있는 화면 수만 다르다.

화면 사이의 관계는 시나리오가 적는다. 화면의 디렉토리에 `_entry.md`가 있으면 그것이 그 화면에 **들어오는 길**이다(여는 주소와 거기서부터의
스텝). 같은 디렉토리의 시나리오는 자기 `deeplink`가 없으면 그 길의 trace를 모델 없이 재생한 뒤에 시작하고(다른 디렉토리의 시나리오는
`setup.entry: 화면`으로), 길이 깨지면 실패는 그 한 건이며 그 화면의 시나리오는 돌지 않는다. 설명문이나 구간 설명의 `@화면`은 그 확인이 다른
화면 얘기이기도 하다는 **멘션**이다. 확인은 한 번 돌고 한 번 센다. 걸어서 간 확인은 쓰인 화면의 것이고, 리포트는 멘션된 화면의 "들어오는
길"에도 그 줄을 싣는다. 한 화면에서 바꾼 것이 다른 화면에 나오는지는 나오는 화면의 확인이다: 그 자리에 파일로 쓰고, 바꾸는 구간이 스텝 아래의
**넘기는 줄**(`@프로필/활동/평가/새 평가 (작품: 치이카와)`)로 그 파일에 무엇을 찾을지 넘긴다. 러너는 그 구간 바로 뒤에 그 파일을 제 자리의
진입으로 열어 돌린다(혼자서는 돌지 않고, 스텝은 넘기는 시나리오의 trace에 남는다). 리포트는 그 줄을 나오는 화면에서만 읽고 세며(본 자리 맨
위의 **변경 확인**에, 바꾼 구간의 이름 `작품상세 › 평가`로), 시나리오가 쓰인 화면에는 거기서 일어나는 구간(추가, 삭제)만 남는다. 전에 쓰던
모양, 곧 그 화면을 따로 여는 구간(`setup: entry` + `@화면`)도 그대로 돌고 같은 자리에 읽힌다.

화면은 디렉토리처럼 중첩된다(`나의 왓챠/활동`, 그 경로가 화면의 이름이다). 화면이 무엇으로 이루어졌는지는 그 디렉토리의 `_screen.md`가
`parts: [상단 바, 프로필 헤더, [홈, 활동]]`처럼 그려지는 순서대로 적는다: 이름 하나는 화면의 **부분**(그 이름의 아래 디렉토리), 대괄호 줄은 **탭**, 적히지 않은 아래
디렉토리는 **여기서 열리는 화면**이다. `_screen.md`는 실행되지 않는다(들어오는 길은 `_entry.md`). 부분도 디렉토리라서 `@나의 왓챠/활동/평가`처럼 멘션하고, 리포트는 그 확인을 그 부분 아래에 싣는다. 디렉토리는 자리로 묶고, 파일은 독립인 확인 하나(또는 흐름 하나)이며, `##` 구간은 앞 구간에 기대는 흐름의 단계에만 쓴다. 부분의 시나리오는 위 화면의 진입에서 시작한다.
리포트는 그 순서대로 부분을 화면의 페이지에 쌓고, 탭을 탭으로 그리고, 열리는 화면은 카드와 자기 페이지로 보여 준다. 왼쪽 목록은 그 트리다.
`_screen.md`가 없으면 자기 `_entry.md`가 있는 아래 디렉토리가 열리는 화면, 없는 것이 부분(이름순)이다.

같은 화면이 누구에게 보이느냐에 따라 조금씩 다르게 동작하면(내 프로필 / 남의 프로필) 화면을 나누지 않고 한 화면의 **모드**로 쓴다. `_screen.md`에
`modes: [본인, 타인]`을 적고, 규칙이 모드마다 다른 것만 파일 이름에 `@모드`를 붙여 나눈다(`헤더@본인.md`, `헤더@타인.md`). 같은 규칙에 들어가는
데이터가 다른 것(누구의 목록으로 가는가)은 차이가 아니다 — "본인이면" 없이 한 문장으로 쓸 수 있으면 공통이다. 들어오는 길도 모드마다
하나다(`_entry@본인.md`, `_entry@타인.md`): 한 모드에만 있는 탭은 그 모드의 진입만 둔다. 표시가 없는 파일은 모드 공통이고 첫 모드에서 한 번만
돈다. 모드마다 달라지는 데이터(누구의 프로필인가)는 `modes:` 아래 모드별 값으로 적고(`주인: 구름` / `주인: WATCHA`) 시나리오가 `$주인`으로
쓴다: 그 이름을 쓴 공통 파일은 모드마다 한 번씩 그 모드의 값으로 돌고(trace도 모드마다, `헤더@타인.trace.json`), 리포트에는 한 줄과 돌려 본
값(`주인: 구름 · WATCHA`)으로 나온다. 리포트는 그 화면 페이지의 맨 앞에 모드별 차이를 표로 싣고(접혀 있고 누르면 펼쳐진다. 같은 자리의 같은 이름이 한 줄, 시나리오의 모드에서 계산한다), 페이지를 한
모드만 골라 읽을 수 있게 한다. trace는 파일 옆에 그 이름으로 남는다(`헤더@타인.trace.json`).

리포트에서 시나리오를 더할 수 있다. `.simul/config.yaml`에 `report: add: <주소>`가 있으면 화면 페이지의 화면 · 부분 · 탭마다 `+`가 붙고(주소가
없으면 `+`도 없다), 누르면 그 자리의 폼이 뜬다. 자리가 파일이 갈 디렉토리와 시작(물려받는 진입과 그 계정)을 정해 주므로 적는 것은 이름 · 설명 한
줄 · 스텝뿐이다. 페이지가 파일을 만든다 — `<자리>/<이름>.md`(한 모드의 것은 `<이름>@<모드>.md`), frontmatter는 자리가 말해 주지 않는 것만(진입과
다른 계정, 물려받을 진입이 없는 화면의 주소) — 그리고 그 주소로 JSON을 POST한다: `id`(페이지가 만든 요청 id), `app`, `path`(scenarios 디렉토리
기준), `content`(md), `owner`, `page`(적은 페이지). 2xx면 받은 것이고 응답 JSON의 `message`와 `url`을 폼에 보여 준다. 그 밖의 응답은 못 보낸
것이고 적은 내용은 폼에 남는다(브라우저에 자리별로 저장). 받은 파일을 돌려 보고 PR로 올리는 것은 받는 쪽(리포트를 서빙하는 뷰어와 앱 레포의
워크플로) 몫이다 — 러너는 GitHub도 Slack도 모른다. 받는 곳이 리포트와 같은 출처면 주소는 경로만 적는다(`report: add: /add`).

설정은 `setup` 하나고 쓰는 자리가 범위다. frontmatter의 `setup:`(`appState`, `deeplink` · `launch` · `entry`)은 모든 구간의 기본값이고,
`## 제목` 바로 아래의 `setup:`(`appState`, `deeplink`, `entry`)은 그 구간만 바꾼다. 구간이 `appState`를 쓰면 그 계정으로 복원해 돌고 다음
구간은 파일의 계정으로 다시 복원한다. 자기 `setup`이 있거나 `@화면`을 적은 구간은 실패해도 뒤 구간이 돈다.

```bash
simul report                                   # 녹화 → 재생 → .simul/reports/<stamp>/ (index.html + record.json + record/ + run.json) — 이 디렉토리가 아티팩트
V=$(ls -d .simul/reports/[0-9]*/ | sort | tail -1)
simul report $V/record.json $V/run.json --title "simul nightly $(date +%F)" --link "Run=$RUN_URL" --format md --out $V/report.md   # $GITHUB_STEP_SUMMARY / trace PR 본문
simul report $V/record.json $V/run.json --format junit --out $V/junit.xml   # 테스트 리포터용
simul report $V/record.json $V/run.json --check >/dev/null                  # 게이트: regression/trace flake/crash → exit 1
```

`simul report`는 실패해도 종료 코드만 1이고 리포트는 쓴다(GitHub Actions면 `continue-on-error: true`). 녹화가 다시 쓴
`.simul/scenarios/**/*.trace.json`은 워크플로가 PR로 올리고(본문에 `report.md`) 사람이 diff를 보고 머지한다.

새로 쓴 시나리오 하나를 나이틀리에 넣기 전에 돌려 보는 것도 같은 커맨드다: `simul report auth/login.md`는 그 파일만 녹화 → 재생하고
마지막 줄에 그 시나리오의 상세 페이지(`.simul/reports/<stamp>/auth/login.html`, `states:`면 상태마다 하나)를 찍는다 — 요청한 사람에게
돌려줄 피드백이 그 페이지(와 같은 디렉토리의 `replay.mp4`·스텝 스크린샷)다. `record.json`/`run.json`도 같이 남으므로 `--format slack`으로
Slack 메시지 블록을 뽑을 수 있다.

피쳐 브랜치가 바꾼 시나리오만 그 브랜치의 빌드에서 확인하는 리포트는 trace 파일을 준다: `simul report auth/login.trace.json mypage/edit@member.trace.json`은
녹화 없이(LLM 0회 — `## 준비`가 있는 시나리오의 준비만 모델이 한다) 그 trace들을 커밋된 그대로 재생하고 같은 구조의 `.simul/reports/<stamp>/`(`record.json`·`record/` 없음)를 쓴 뒤 마지막 줄에
`index.html`을 찍는다. trace 하나가 런 하나다(`<name>@<state>.trace.json`은 그 상태만). 어떤 trace가 기준 브랜치와 다른지는 워크플로가 고른다 —
`git -c core.quotePath=false diff --name-only --no-renames --diff-filter=AM origin/develop...HEAD -- '.simul/scenarios/*.trace.json'`(세 점: 갈라진 뒤 develop에서 바뀐 trace는 빼야
하므로 merge-base가 보이는 깊이로 체크아웃한다; `core.quotePath=false`가 없으면 한글 디렉토리가 `"…\353\202\230…"`로 나와 simul이 그 파일을 못 찾는다 — 한 줄에 하나로 받아 공백으로 쪼개지 말 것). 판정·Slack 블록은 `simul report <stamp>/run.json --format md|slack [--check]`.

**러너 요구사항** (self-hosted — 호스티드 러너엔 에뮬레이터도 LLM도 없다)

- PATH에 `simul`(이 레포 `./gradlew installDist` + `scripts/simul`), `adb`·`emulator`·`android`(CLI), `ffprobe`/`ffmpeg`(녹화
  타임라인 보정·180s 세그먼트 이어붙임용, 선택)
- 에뮬레이터: 매번 콜드 부팅·스냅샷 저장 안 함(기기 드리프트가 앱 회귀로 둔갑하지 않게). **붙어 있는 대수만큼 동시에 돈다** —
  옵션은 없다. 여러 대가 online이면 재생(`--mode replay|auto`, `simul report <trace>`)이 그중 **시험할 앱(config `app:`)이 설치된**
  기기 전부에 나뉘고(같은 호스트에서 다른 앱용으로 떠 있는 에뮬레이터는 빠진다 — 빌드를 설치하는 것이 그 기기를 이 실행의 것으로 만든다), 한 대뿐이거나
  `ANDROID_SERIAL`이 있으면 그 한 대에서 전과 같이 돈다. 녹화(`--mode llm`, `simul report`의 녹화 단계)도 같은 식으로 나뉜다 — 그때는
  기기 수만큼의 LLM 요청이 동시에 나가므로 **키의 동시 요청 한도가 기기 수 이상**이어야 한다(러너는 줄 세우지 않는다). 나뉘는 순서: 들어오는 길(`_entry.md`)
  전부가 먼저, 그다음 화면(디렉토리)별로 — 한 화면의 시나리오는 한 기기에서 차례로 돈다(같은 계정의 같은 데이터를 고치는 것들이라).
  같은 AVD를 여러 대 띄우려면 `emulator -read-only -port <5554, 5556, …>`, 앱은 기기마다 설치한다(`adb -s <serial> install`).
  기기가 CPU를 나눠 쓰므로 호스트가 감당하는 대수까지만 빨라진다(2019 Mac Pro 8코어: `-gpu host`로 4대 ≈ 2.2~2.8배,
  `swiftshader`는 3대에서 포화 — 2026-11-16 실측).
  **네트워크는 러너가 지킨다**: 시나리오마다 시작 전에 기기가 인터넷에 닿는지 보고(기기 안에서 `nc`로 이름을 풀고 연결), 비행기 모드가
  켜져 있으면 끄고, 그래도 안 닿으면 비행기 모드를 켰다 꺼 본다. 그래도 안 되는 기기는 그 실행에서 빠지고 맡았던 시나리오는 다른 기기가
  돈다(한 대뿐이면 남은 시나리오가 "not run — device has no network"로 남는다) — 에뮬레이터 한 대가 네트워크 없이 떠서 맡은 시나리오가
  전부 앱 회귀처럼 실패한 적이 있다(stone run 44235375505). 네트워크 없는 화면을 보는 시나리오는 `setup.device.network: off`.
  화면은 config.yaml `display:`가, 자격 증명 제공자·자동완성 같은 기기 설정은 `device.settings`가, 앱 언어는
  `device.locale`(앱별 언어, 시나리오 setup마다)이 실행 중 강제하므로 AVD 해상도·설정·시스템 언어는 무관. 단 "저장된 비밀번호" 시트처럼 Google 계정 데이터가 전제인 시나리오는
  그 데이터가 AVD 이미지에 있어야 한다
- debug 빌드 설치(WebView 채널이 debuggable 전제), `.simul/config.yaml llm.url`에 닿는 OpenAI 호환 LLM —
  키는 `llm.apiKey: ${VAR}` + 러너 시크릿
- 앱의 목적지 액티비티(런치 홈·딥링크가 도착하는 곳)가 첫 프레임에 `reportFullyDrawn()`을 부른다(예: `onCreate`의
  `doOnPreDraw`) — setup은 그 `Fully drawn` 신호를 기다려 첫 스텝을 시작한다(스플래시·광고 인터스티셜 액티비티 위에서 관찰하지
  않게). 런치당 첫 호출만 유효하다. 신호가 15s 안에 없으면 경고만 남기고 진행한다
- 로그인 등 상태 스냅샷(`.simul/states/*.tar`, gitignored)은 러너 로컬 디렉터리에서 체크아웃 뒤 복사
- 실제 기기를 쓸 때: 그 기기에 **한 번** `adb shell settings put global simul_device 1`을 넣어 둔다. 이 표시가 있는 기기만
  에뮬레이터처럼 다룬다(`display:`·`device.settings` 적용, 여러 대일 때 대상에 포함). 표시가 없는 폰은 사람의 것이라 화면도 설정도
  건드리지 않는다. 기기를 놓을 때 손으로 해 둘 것: USB 디버깅 "항상 허용", 화면 잠금 "없음"(PIN·패턴이 있으면 adb로 못 연다 —
  러너는 실행 전에 화면을 깨우기만 한다), 시스템 자동 업데이트 끄기, 충전 80% 제한, 계정·앱 최소화. 같은 기종끼리만 묶는다
- 끝나면 `adb emu kill`; 아티팩트는 `.simul/reports/<stamp>/` 디렉토리 통째(받아서 `index.html`을 열면 끝)

## 빌드 & 테스트

```bash
./gradlew test          # 유닛 테스트 (device/cli/web 전 계층, fake 기반)
./gradlew installDist   # simul 바이너리
```

## 제약 / 스코프 밖

- 타이핑은 키보드를 거치지 않는다(`android input text` = 접근성 set-text) — 어떤 언어든 들어가지만 IME 조합·자동완성은 검증 대상이 아니다
- WebView 관찰은 debug 빌드(`setWebContentsDebuggingEnabled`) 전제, cross-origin iframe 미지원
- 스크린샷/vision 판단, 웹 성능 계측 — 스코프 밖

