# 검증 기록 — 탭 에이전트 1.0.2

작성: 2026-12-09 (KST)
대상: `work/local-ai-agent` → `downloads/local-ai-agent-1.0.2.apk`, `downloads/install-probe-1.0.apk`
저장소: `github.com/Samdasoo1076/local-tab-ai-agent`

## 1. 빌드 환경

| 항목 | 값 |
|---|---|
| JDK | Temurin 17.0.21.1+2 (`.tools/jdk-17.0.21.1+2`) |
| Android SDK | platform 35, build-tools 35.0.0 |
| Gradle | 8.9 (wrapper) |
| AGP / Kotlin | 8.7.3 / 2.0.21 |
| R8 | `isMinifyEnabled = true`, `isShrinkResources = true`, `proguard-android-optimize.txt` + `app/proguard-rules.pro` |
| 메모리 | Gradle `-Xmx2048m -XX:MaxMetaspaceSize=512m`, 워커 1 (R8은 1152m에서 OOM, 2048m에서 통과) |

```bash
export GRADLE_USER_HOME=$PWD/?      # 이 환경의 기존 Gradle 캐시
export JAVA_HOME=$PWD/.tools/jdk-17.0.21.1+2
export ANDROID_HOME=$PWD/.tools/android-sdk
./gradlew --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx2048m -XX:MaxMetaspaceSize=512m" \
  :app:testDebugUnitTest
./gradlew --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx2048m -XX:MaxMetaspaceSize=512m" \
  :app:assembleRelease
```

> 테스트와 릴리스를 한 번에 돌리면 R8에서 Gradle 데몬이 OOM으로 죽는다(호스트 4GB). 단계별로 실행한다.

## 2. 단위 테스트 — 129건 / 실패 0

| 클래스 | 건수 | 내용 |
|---|---|---|
| UpdateCoreTest | 5 | SemVer·릴리스 JSON·APK 선택 |
| **UpdateInstallTest** (신규) | 5 | 설치 인텐트 MIME/플래그(VIEW + `application/vnd.android.package-archive` + READ/NEW_TASK), 잘린 다운로드 감지(Content-Length·에셋 크기), 캐시 버스터 URL, `sha256:` digest 파싱·파일 해시, 릴리스 JSON의 digest |
| UsageCoreTest | 9 | 사용량·한도 헤더 |
| GenParamsTest | 4 | 생성 파라미터 클램프 |
| ProjectCoreTest / MemoryPromptTest / SkillCoreTest | 13 | 프로젝트·기억·스킬 |
| FreeModelCatalogTest | 10 | 무료 모델 필터·랭킹·쿨다운 |
| **MarkdownTest** (신규) | 10 | 제목 1~6, 굵게/기울임/취소선/인라인 코드, 중첩 목록, 번호 목록, 닫힌/미완성 코드펜스, 표+정렬, 링크/자동 URL, 이스케이프·인용·구분선, 깨진 입력 무예외 |
| **ChatQueueTest** (신규) | 6 | 큐 순서·ID, poll 소진, 개별 취소, clear, 프리뷰, 전송 모드 파싱 |
| 기존(Json/OpenAI/폴백/엔진/게이트웨이/소켓/HTTP/프롬프트 등) | 67 | 회귀 없음 |

## 3. APK

| 항목 | 값 |
|---|---|
| 경로 | `downloads/local-ai-agent-1.0.2.apk` |
| 크기 | **1,441,132 바이트 (1.44MB)** — 1.0.1 6,972,200B 대비 79% 감소 |
| SHA-256 | `2ffe379b32f6175c6e62510cec0c6e4e2a312c5af91ad149a432e5a7db1ed569` |
| 패키지 / 버전 | `kr.leejimin.localaiagent` / versionName `1.0.2`, versionCode `3` |
| SDK | min 26, target 35, compile 35 / `debuggable=false` (badging에 미표기) |
| 서명 | v2 `Verifies`, 인증서 SHA-256 `41eef14f…a2018` (1.0.0·1.0.1과 동일 키) |
| dex | 1개 dex, 단일 파일 (1.0.1은 classes.dex+classes2.dex 18.9MB 비압축) |
| R8 | missing-class 경고 0. 앱 엔트리(MainActivity, AgentApplication, BridgeService, ReminderReceiver, InstallResultReceiver, BuildConfig)와 ViewModel 생성자 keep 확인 |
| 리소스 | shrink 후 `res/*.xml` 4개 + `resources.arsc` (file_paths·아이콘 유지, badging/launchable 정상) |

### 진단용 초소형 APK

| 항목 | 값 |
|---|---|
| 경로 | `downloads/install-probe-1.0.apk` (별도 프로젝트 `work/install-probe`) |
| 크기 | **7,412 바이트** |
| SHA-256 | `124076da58c8d81be0241e7be4e62c6f29da3cc7dade2541d47f505847843802` |
| 패키지 | `kr.leejimin.installprobe`, 버전 1.0(1), min 26 / target 35 |
| 서명 | 동일 keystore(`CN=Android Debug`, SHA-256 `41eef14f…a2018`) |
| 권한/기능 | **권한 0개**, `requestLegacyExternalStorage` 없음, 화면 1개("설치 성공" + 기기 정보) |

## 4. 이번에 고친 설치 경로

1. **다운로드 검증**: `HttpGet.download`가 실제 저장 바이트·Content-Length를 돌려주고, `DownloadCheck`가 서버 길이와 GitHub `assets[].size`를 각각 비교. 불일치·손상이면 파일을 지우고 한국어 사유를 던진다. `assets[].digest`(sha256)가 있으면 SHA-256까지 대조.
2. **CDN 캐시**: `DownloadUrl.withCacheBuster`가 `?t=<epoch>`를 붙이고 `Cache-Control: no-cache`·`Pragma: no-cache`·`Accept-Encoding: identity`를 보낸다.
3. **설치 1순위**: `PackageInstaller` `MODE_FULL_INSTALL` 세션에 `filesDir/updates/*.apk`를 스트리밍하고 `commit(PendingIntent)`. 결과는 manifest의 `InstallResultReceiver`가 받아 prefs + StateFlow에 기록.
4. **폴백**: 세션 생성 실패 시 `Intent.ACTION_VIEW` + `application/vnd.android.package-archive` + `FLAG_GRANT_READ_URI_PERMISSION|FLAG_ACTIVITY_NEW_TASK`. 그래도 안 되면 `ACTION_INSTALL_PACKAGE`.
5. **FileProvider**: 저장 위치를 `cacheDir/updates` → `filesDir/updates`로 옮기고 `file_paths.xml`을 `files-path name="updates"`로 일치(구 경로 `cache-path`도 남겨 1.0.1 다운로드 호환).
6. **안내**: 실패 시 파일 크기·sha256·APK 버전/설치 버전·세션 id·상태 코드를 설정 화면에 표시하고 '출처를 알 수 없는 앱 설치' 설정 버튼 유지.

## 5. 검증하지 못한 것 (실기기 필요)

- **실기기 설치·실행**: adb·에뮬레이터가 없다. R8 산출물의 실제 실행(Compose 화면, PackageInstaller 세션 커밋, 대기 큐, 마크다운 렌더)은 미검증.
- 업데이터가 GitHub CDN에서 1.0.2를 받아 설치하는 전체 흐름(네트워크·설치 승인 포함).
- 실제 모델 응답의 마크다운 표/코드블록 렌더 모양.

## 6. 실기기 확인 절차

1. `install-probe-1.0.apk` 설치 → "설치 성공" 화면이 뜨면 사이드로드 자체는 정상(문제는 APK 쪽).
2. `local-ai-agent-1.0.2.apk` 설치(1.0.1 위에 덮어 설치). 설치가 빨라졌는지 확인.
3. 설정 → 앱 정보 & 업데이트: `현재 버전 v1.0.2`, 업데이트 확인 시 "최신 버전입니다".
4. 채팅에서 표/코드블록이 섞인 답변 확인, 생성 중 메시지 전송 → 대기 칩 → 자동 전송, `■ 중단` 후 부분 응답 유지.
