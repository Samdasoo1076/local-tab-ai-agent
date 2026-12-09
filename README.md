# 탭 에이전트 (Local AI Agent for Galaxy Tab S7)

갤럭시탭 S7 같은 안드로이드 태블릿에 설치해 쓰는 **OpenRouter / Groq / Gemini 통합 AI 에이전트** 앱입니다.
대화·도구 실행·장기 기억·프로젝트 파일 작업을 태블릿 안에서 처리하고, 같은 Wi-Fi의 폰이나 OpenCode 같은 외부 도구에
OpenAI 호환 API(`/v1`)로도 열어 줍니다. 이제 **앱 안에서 GitHub Releases로 스스로 업데이트**합니다.

- 패키지: `kr.leejimin.localaiagent`
- 버전: 1.0.2 (versionCode 3)
- 최소 사양: Android 8.0 (API 26), target/compile SDK 35
- APK: `downloads/local-ai-agent-1.0.2.apk` (R8 압축, 1.44MB), 저장소: `github.com/Samdasoo1076/local-tab-ai-agent`

## 1.0.2에서 달라진 것

| 영역 | 내용 |
|---|---|
| 설치 실패 수정 | 다운로드 무결성 검증(Content-Length·에셋 크기·sha256 digest), 부분 파일 삭제, CDN 캐시 버스터(`?t=`)와 `Cache-Control: no-cache`. 설치 1순위를 `PackageInstaller`(`MODE_FULL_INSTALL` 세션 + 결과 BroadcastReceiver)로 바꾸고, 실패 시 MIME 타입을 지정한 `ACTION_VIEW` + FileProvider 인텐트로 폴백. 저장 위치를 `filesDir/updates`로 옮겨 `files-path`와 일치시킴 |
| 설치 진단 | 실패 시 파일 크기·sha256·APK/설치 버전·세션 id·설치 프로그램 상태 코드를 설정 화면에 그대로 표시하고, '출처를 알 수 없는 앱 설치' 설정으로 가는 버튼 유지 |
| 응답 중 입력 | 생성 중에도 입력창·전송 버튼이 살아 있고, 기본값은 **대기 후 전송**(입력창 위 대기 칩, ✕로 개별 취소). 설정에서 **즉시 중단 후 전송**으로 바꿀 수 있음. `■ 중단`은 부분 응답을 남기고 멈춤 |
| 말풍선 마크다운 | 제목·굵게·기울임·취소선·인라인 코드·중첩 목록·인용·구분선·코드블록(언어 라벨+복사)·링크·자동 URL·표를 Compose로 렌더. 스트리밍 중 미완성 펜스/굵게도 깨지지 않고, 파싱 실패 시 원문 표시. 말풍선 길게 누르면 전체 복사 |
| 크기 | R8 minify + 리소스 축소로 6.97MB → 1.44MB (설치 시 dexopt 시간 대폭 감소) |

## 1.0.1에서 추가된 것

| 영역 | 내용 |
|---|---|
| 인앱 자가 업데이트 | `GET /repos/Samdasoo1076/local-tab-ai-agent/releases/latest` 확인 → SemVer 비교 → APK 스트리밍 다운로드(진행률) → `FileProvider` + 시스템 설치 화면. 시작 시 조용히 확인하고 새 버전이면 상단/사이드바에 `⬆ 업데이트` 배지. "알 수 없는 앱 설치" 권한이 꺼져 있으면 설정 화면으로 안내 |
| API 키별 사용량 | OpenRouter `/api/v1/key` 서버 조회(`usage`, `limit`, `limit_remaining`, `is_free_tier`, `free_model_daily_requests`, `rate_limit`), Groq 응답 헤더(`x-ratelimit-*`) 최신값 보관, 세 제공자 모두 날짜별 로컬 집계(요청·성공·429·실패·prompt/completion 토큰). 브리지 `/v1/chat/completions` 호출도 집계 |
| 무료 모델 가드·로테이션 | OpenRouter `/api/v1/models`에서 `pricing.prompt == "0" && completion == "0"`(또는 `:free`)만 허용하는 **무료 전용 모드(기본 ON)**, 무료 모델 전체를 성능 휴리스틱(파라미터 규모·계열·도구/비전 지원)으로 정렬해 자동 로테이션, 429/402/5xx 모델은 쿨다운(10분/1시간/2분)으로 건너뛰고 다음 무료 모델로 연쇄 폴백 |
| 생성 파라미터 | `temperature` 0.0~2.0, `max_tokens` 256~16,384, `top_p` 0.1~1.0, 요청 타임아웃 30~300초, 자동 폴백 ON/OFF, `<think>` 추론 블록 표시 ON/OFF |
| 도구 제어 | 내장 도구 16종을 하나씩 ON/OFF (웹, 노트, 기억, 알림, 기기, 프로젝트 파일, 스킬) |
| 프로젝트 | SQLite `projects`(이름·설명·사용자 지정 지침·소스 폴더), `conversations.project_id`. 프로젝트 관리 화면(생성/편집/삭제), SAF 폴더 선택(`ACTION_OPEN_DOCUMENT_TREE`, 권한 영속), 앱 기본 폴더 자동 지원. 프로젝트 대화에서는 지침이 시스템 프롬프트에 자동 주입되고 `project_list_files`·`project_read_file`·`project_write_file`·`project_search_text`가 실제 폴더를 읽고 씀 |
| 기억 관리 화면 | key·category·content·enabled를 직접 조회/추가/수정/삭제/검색. 끈 기억은 시스템 프롬프트에서 제외 |
| 스킬 | SQLite `skills` + 기본 시드 3종(`code-reviewer`, `daily-briefing`, `translator`). 목록/생성/`.md` 가져오기/편집/삭제/ON-OFF, 활성 스킬의 이름·설명만 `<available_skills>`로 주입하고 필요할 때 `skill_read(name)`이 전체 지침을 반환 |
| 사진·파일 첨부 | 채팅 입력창 📎 → 사진/파일 선택. 이미지는 1280px JPEG로 줄여 base64 data url(`image_url` 파트)로 전송, 텍스트/코드 파일은 파일명과 본문을 텍스트 파트로 인라인 |
| 음성 입출력 | 🎤 음성 입력(기본 Android `SpeechRecognizer` ko-KR, 선택 시 Groq `whisper-large-v3-turbo`), 답변 말풍선의 🔊 읽기/⏹ 정지(TTS ko-KR), 설정의 자동 음성 읽기 토글 |

## 무엇을 하는 앱인가

### 대화 (Kotlin + Jetpack Compose + Material 3)
- 태블릿 가로 화면에서는 대화 목록 사이드바 + 채팅 영역, 세로/폰 폭에서는 드로어로 전환되는 반응형 UI.
- 대화는 SQLite에 저장되고, 사이드바에서 이어 보거나 삭제할 수 있습니다.
- 답변 말풍선 아래에 **실제 응답 모델명 · 제공자 · 소요 시간 · 사용한 도구 배지**가 붙고,
  도구 배지를 누르면 입력(JSON)과 출력 전문을 볼 수 있습니다.
- API 키가 없으면 채팅 화면 상단에 설정으로 안내하는 배너가 뜹니다.

### 모델과 자동 폴백
- 1순위 모델을 제공자(OpenRouter / Groq / Gemini)와 모델 ID로 직접 정합니다.
- 폴백 순서를 설정 화면에서 위/아래로 조정할 수 있고, 429(무료 한도)·5xx·타임아웃이면 다음 모델로,
  401/키 오류·쿼터 소진이면 그 제공자의 나머지 모델을 건너뛰고 다른 제공자로 넘어갑니다.
- 무료 모델 동기화를 켜 두면 동기화된 무료 모델 전체가 성능순으로 폴백 체인에 붙고,
  방금 429를 받은 모델은 쿨다운 동안 요청 없이 건너뜁니다.
- 이미지 첨부 턴에서는 비전 지원 모델을, 도구 호출 턴에서는 도구 지원 모델을 앞에 배치합니다.

### 내장 도구
| 도구 | 하는 일 |
|---|---|
| `memory_save` / `memory_search` / `memory_delete` | SQLite 장기 기억. 켜 둔 기억만 매 턴 시스템 프롬프트에 요약 주입 |
| `web_search` | DuckDuckGo HTML/Lite → Wikipedia → DDG 즉답 순 폴백 (API 키 불필요) |
| `web_fetch` | Jsoup 본문 추출(스크립트/광고 제거, 글자 수 제한) |
| `note_write` / `note_read` / `note_list` | `filesDir/workspace` 마크다운/텍스트 |
| `schedule_reminder` | AlarmManager + NotificationChannel 예약 알림 |
| `get_current_time` / `get_device_status` | 기기 시각, 배터리·네트워크·저장공간 |
| `project_list_files` / `project_read_file` / `project_write_file` / `project_search_text` | 프로젝트 소스 폴더(SAF 또는 앱 폴더) 실제 파일 조작 |
| `skill_read` | 활성 스킬의 전체 지침 로드 |

### 로컬 브리지 서버 (기본 포트 8765)
설정 → 브리지 서버에서 켜면 포그라운드 서비스로 HTTP 서버가 뜹니다.
같은 Wi-Fi의 폰(S23 등) 브라우저에서 `http://<태블릿IP>:8765`를 열면 태블릿 앱과 같은 기억·도구로 대화합니다.

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/v1/models` | 사용 가능한 모델 목록(`auto` 포함) |
| POST | `/v1/chat/completions` | OpenAI 호환 프록시. `stream: true` SSE, `tools`/`tool_calls` 패스스루, 제공자 폴백 |
| POST | `/api/chat` | 앱 에이전트(도구·기억 포함) 스트리밍 |
| GET | `/api/status` | 모델 체인·키 상태·도구 목록 |
| GET | `/` | 웹 채팅 UI |

> ⚠️ 로컬망 전용이고 인증이 없습니다. 신뢰할 수 있는 Wi-Fi에서만 켜세요.

## 첫 실행

1. APK 설치 후 앱 실행 → 알림 권한 허용(알림 예약·브리지 서비스에 사용).
2. 채팅 화면 배너의 **설정 열기** → OpenRouter API 키 입력(https://openrouter.ai/keys).
   Groq 키(https://console.groq.com/keys)를 넣으면 무료 한도에 걸릴 때 자동으로 넘어갑니다.
3. 설정 → **무료 모델 동기화**를 한 번 눌러 두면 무료 모델 로테이션이 켜집니다.
4. 폰에서 쓰려면 **브리지 서버** 화면에서 스위치를 켜고 표시되는 주소로 접속.

## 빌드

이 저장소는 이 환경의 오프라인 툴체인을 그대로 씁니다(JDK 17 + Android SDK 35).

```bash
export JAVA_HOME=$PWD/.tools/jdk-17.0.21.1+2
export ANDROID_HOME=$PWD/.tools/android-sdk
./gradlew --no-daemon --max-workers=2 :app:testDebugUnitTest :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk ../../downloads/local-ai-agent-1.0.1.apk
```

`.tools`는 `work/airpods-battery/.tools`(JDK 17.0.21.1+2, Android SDK platform 35, build-tools 35.0.0)를 가리키는 심볼릭 링크입니다.
메모리가 4GB인 환경이라 `gradle.properties`에서 힙을 1.1GB로 낮추고 워커를 2개로 제한했습니다.

## 구조

```
app/src/main/java/kr/leejimin/localaiagent/
├── core/            순수 Kotlin 로직 (JVM 테스트 대상)
│   ├── Json.kt          자체 JSON 파서/직렬화
│   ├── Models.kt        Provider·ModelSpec·첨부(Attachment)·메시지 모델
│   ├── OpenAi.kt        OpenAI 호환 요청/응답·SSE·멀티모달 content 파트
│   ├── Fallback.kt      폴백 체인·모델 해석 정책
│   ├── FreeModels.kt    무료 모델 카탈로그·성능 랭킹·무료 전용 가드·쿨다운
│   ├── LlmCaller.kt     제공자 호출 + 폴백 + 사용량 보고 + 쿨다운
│   ├── AgentEngine.kt   도구 루프
│   ├── Prompt.kt        시스템 프롬프트·기억·프로젝트 지침·스킬 주입
│   ├── GenParams.kt     생성 파라미터 클램프/직렬화, <think> 제거
│   ├── Projects.kt      프로젝트 모델·CRUD 규칙·지침 병합·상대경로
│   ├── Skills.kt        스킬 모델·CRUD·<available_skills> 블록·skill_read
│   ├── Usage.kt         일별 사용량 집계·Groq 헤더·OpenRouter 키 응답 파서
│   ├── Update.kt        SemVer 비교·GitHub Release 파싱·APK 선택
│   └── Gateway.kt       /v1 OpenAI 호환 프록시 (브리지 호출도 사용량 집계)
├── data/MemoryDb.kt     SQLite v3: 기억·대화(project_id)·메시지·프로젝트·스킬
├── platform/            HttpURLConnection 전송/GET, Prefs, 사용량, 업데이트,
│                        모델 카탈로그 동기화, TTS/STT/Whisper, 첨부 로더
├── tools/               내장 도구 16종, 프로젝트 폴더(SAF/내부), 알림 리시버
├── server/              ServerSocket 브리지, 라우트, 웹 UI, 포그라운드 서비스
└── ui/                  Compose 화면(채팅·설정·서버·프로젝트·기억·스킬), ViewModel, 테마
```

## 테스트

`./gradlew :app:testDebugUnitTest` — **108건 통과** (기존 62 + 업데이트·사용량·프로젝트·스킬·멀티모달·무료모델 46).
자세한 결과와 실기기에서 확인해야 할 항목은 `VERIFICATION.md` 참고.

## 알려진 제한
- 이 개발 환경에는 연결된 안드로이드 기기/에뮬레이터가 없어 **실기기 설치·실행은 검증하지 못했습니다.**
- 스트리밍 응답에 usage 블록이 없으면 토큰은 글자수/4로 추정합니다.
- SAF 폴더는 사용자가 선택한 트리 안에서만 접근합니다(경로 탈출 차단).
- 무료 모델 목록·ID는 제공자 사정으로 자주 바뀝니다. `/api/v1/models` 동기화 버튼으로 갱신하세요.
- API 키는 앱 전용 SharedPreferences에 저장되고, 자동 백업(allowBackup)은 꺼 두었습니다.
- 예약 알림은 Android 12+에서 "알람 및 리마인더" 권한이 없으면 대략적인 시각에 울립니다.
