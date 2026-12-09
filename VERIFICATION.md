# 검증 기록 — 탭 에이전트 1.0.1

작성: 2026-12-09 (KST)
대상: `work/local-ai-agent` → `downloads/local-ai-agent-1.0.1.apk`
저장소: `github.com/Samdasoo1076/local-tab-ai-agent`

## 1. 빌드 환경

| 항목 | 값 |
|---|---|
| JDK | Temurin 17.0.21.1+2 (`work/airpods-battery/.tools/jdk-17.0.21.1+2`, `.tools` 심볼릭 링크) |
| Android SDK | platform 35, build-tools 35.0.0 |
| Gradle | 8.9 (wrapper, `--offline` 빌드) |
| AGP / Kotlin | 8.7.3 / 2.0.21 (Compose compiler plugin 2.0.21) |
| Compose BOM | 2024.09.00 (Material 3) |
| 메모리 설정 | `-Xmx1152m`, 워커 2 (호스트 4GB) |

명령:

```bash
export JAVA_HOME=$PWD/.tools/jdk-17.0.21.1+2
export ANDROID_HOME=$PWD/.tools/android-sdk
./gradlew --no-daemon --max-workers=2 --offline :app:testDebugUnitTest :app:assembleRelease :app:lintDebug
```

결과: `BUILD SUCCESSFUL` (테스트 → 릴리스 → lint 모두 통과).

## 2. 단위 테스트 — 108건 / 실패 0

기존 62건에 46건을 추가했다.

| 테스트 클래스 | 건수 | 검증 내용 |
|---|---|---|
| UpdateCoreTest | 5 | SemVer(v 접두사·pre-release·잘못된 값), GitHub Release JSON(tag/notes/asset), APK 에셋 선택(universal 우선), APK 없는 릴리스, 오류 응답, **릴리스 URL이 `Samdasoo1076/local-tab-ai-agent`인지** |
| UsageCoreTest | 9 | 일별 카운터(성공·429·실패·토큰), 날짜 롤오버와 14일 프루닝, Groq `x-ratelimit-*` 헤더(대소문자 무시), OpenRouter `/api/v1/key` 실제 응답 형태(`free_model_daily_requests`, `is_free_tier`, `rate_limit`), 한도 null 처리, 오류 응답, LlmCaller→UsageSink 보고(성공/429) |
| GenParamsTest | 4 | temperature 0~2·max_tokens 256~16384·top_p 0.1~1.0·timeout 30~300 클램프, 직렬화 왕복, 쓰레기값 기본값, `<think>` 제거 |
| ProjectCoreTest | 5 | 프로젝트 CRUD·타임스탬프·폴더 라벨, 빈 이름 거부, 시스템 프롬프트 지침 병합, 상대경로 탈출 차단 |
| MemoryPromptTest | 2 | `enabled=false` 기억은 프롬프트/요약에서 제외 |
| MultimodalMessageTest | 5 | `image_url` data url 파트 직렬화, 텍스트 파일 인라인, 텍스트만이면 문자열 유지, 첨부 JSON 왕복, 확장자 판별 |
| SkillCoreTest | 6 | 스킬 CRUD·토글, 빈 값 거부, `<available_skills>`에 활성 스킬 이름·설명만 포함, `skill_read` 본문, `.md` 가져오기(front-matter/제목), 시드 3종 |
| FreeModelCatalogTest | 10 | `/api/v1/models` 무료 필터(pricing 0), Groq 활성 모델, 성능순 랭킹(라우터→235B→70B→27B), 동점 정렬, 비전/도구 턴 정렬, 무료 전용 가드, 가드 체인에서 유료 모델 제거, 쿨다운 기간, 쿨다운 만료, **429 모델 쿨다운 후 다음 호출에서 요청 없이 다음 모델로 전환** |
| (기존) Json/OpenAI/폴백/엔진/게이트웨이/소켓/HTTP | 62 | 회귀 없음 |

## 3. APK

| 항목 | 값 |
|---|---|
| 경로 | `downloads/local-ai-agent-1.0.1.apk` (= `app/build/outputs/apk/release/app-release.apk`) |
| 크기 | 6,972,200 바이트 (6.97MB) |
| SHA-256 | `742704790c7c214172022df72dddbba8d6c3c5463ebdb7ab8093099482a210a2` |
| 패키지 | `kr.leejimin.localaiagent` |
| 버전 | versionName 1.0.1 / versionCode 2 (1.0.0 위에 덮어 설치 가능) |
| SDK | min 26, target 35, compile 35 |
| 서명 | v2 — `apksigner verify` → `Verifies` (인증서 CN=Android Debug, SHA-256 `41eef14f…a2018` — 1.0.0과 동일 키 `keystore/debug.keystore`) |
| 권한 | INTERNET, ACCESS_NETWORK_STATE, POST_NOTIFICATIONS, FOREGROUND_SERVICE(_DATA_SYNC), WAKE_LOCK, SCHEDULE_EXACT_ALARM, **REQUEST_INSTALL_PACKAGES**, **RECORD_AUDIO** |
| 컴포넌트 | MainActivity, AgentApplication, BridgeService, ReminderReceiver, **FileProvider(`${applicationId}.fileprovider` → `res/xml/file_paths.xml`)** |

## 4. 정적 검증

- **Lint** (`:app:lintDebug`): 오류 0 (경고는 의존성 최신 버전 안내 등).
- **FileProvider**: authority/`grantUriPermissions`/`file_paths.xml(cache-path updates/)` 선언과 `UpdateManager`의 `cacheDir/updates` 경로 일치 확인.
- **SQLite v3**: `onUpgrade`가 `memories.enabled`, `conversations.project_id` 컬럼을 `PRAGMA table_info`로 확인 후 추가하고 `projects`/`skills`를 생성. 신규 설치와 업그레이드 경로 모두 처리.
- **권한 최소화**: 파일 접근은 SAF 트리(사용자가 고른 폴더)와 앱 내부 `filesDir/projects`만 사용. 미디어/저장소 광범위 권한 없음.

## 5. 검증하지 못한 것 (실기기 필요)

- **실기기 설치·실행**: 이 환경에는 adb·에뮬레이터가 없습니다(1.0.0과 동일).
  - 업데이트 알림 → 다운로드 → 설치 화면 → 1.0.1 덮어 설치
  - "알 수 없는 앱 설치" 차단 시 설정 이동
  - 사진/파일 선택기(SAF) 실제 동작, 큰 이미지 리사이즈
  - SAF 폴더 선택 후 `project_*` 도구의 실제 읽기/쓰기
  - 마이크 권한·SpeechRecognizer·Groq Whisper 업로드, TTS 한국어 음성
  - Compose 화면(설정 슬라이더·프로젝트·기억·스킬) 렌더링
- **실제 제공자 호출**: API 키가 없어 OpenRouter/Groq 실호출은 미검증. `/api/v1/key`, `/api/v1/models` 응답 파서는 공식 문서의 실제 필드로 테스트만 했다.

## 6. 실기기 확인 절차

1. `local-ai-agent-1.0.1.apk`를 태블릿에 설치(기존 1.0.0 위에 덮어 설치).
2. 설정 → **앱 정보 & 업데이트** → `현재 버전 v1.0.1` 표시, `업데이트 확인`이 "최신 버전입니다"(릴리스 후).
3. 설정 → **무료 모델 동기화** → 무료 모델 수·순위 표시, Groq 키가 있으면 Groq 모델 수도 표시.
4. 설정 → **사용량 조회** → OpenRouter 크레딧/무료 모델 요청/무료 티어 표시, 채팅 후 Groq 헤더 카드 채워짐.
5. 프로젝트 → 새 프로젝트 → 폴더 선택 → 그 프로젝트로 대화 → `project_list_files` 호출 확인.
6. 기억 화면에서 직접 추가/토글 → 새 대화에서 반영 확인.
7. 📎 사진 첨부 → 비전 모델 답변, 🎤 음성 입력, 🔊 읽기.
