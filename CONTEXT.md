# EchoLingo — 새 세션 시작 가이드 (`CONTEXT.md`)

> **새 대화를 시작할 때 이 문서를 가장 먼저 읽으세요.**  
> 프로젝트 현재 상태, 문서 읽기 순서, 로컬 빌드/배포 방법, 주의 규칙, 그리고 다음 작업 우선순위가 한 곳에 정리되어 있습니다.

---

## 1. 문서 읽기 순서 (새 세션 체크리스트)

새 세션을 시작하면 아래 순서로 필요한 문서를 참고하세요:

1. **`CONTEXT.md`** (이 파일) — 현재 버전, 저장소/툴체인 정보, 진행 중인 과제와 다음 할 일
2. **[`.agents/rules/echolingo-guardrails.md`](.agents/rules/echolingo-guardrails.md)** — **필독 안전 규칙** (오디오 기본값, STT `featureDim`/언어 고정, 서명 일관성, 개인 로그 보안)
3. **[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)** — 전체 파이프라인, 패키지/파일 구조, STT·LLM 모델 스펙, Room DB 스키마, `.elpatch` 차분 패치 구조
4. **[`CHANGELOG.md`](CHANGELOG.md)** — `v0.2.5` ~ `v0.7.1` 변경 이력 및 주요 의사결정 기록
5. *(선택)* **[`.agents/skills/claude-opus-review/SKILL.md`](.agents/skills/claude-opus-review/SKILL.md)** — 사용자가 Claude Opus 교차 리뷰를 요청할 때 사용

---

## 2. 현재 상태 스냅샷 (2026-12-21 기준)

| 항목 | 현재 값 |
|---|---|
| **최신 배포 버전** | **`v0.8.0`** (`versionCode = 21`) |
| **GitHub 앱 레포 (공개)** | `https://github.com/jacob-cha-builder/echolingo` (`main` 브랜치) |
| **평가 로그 레포 (비공개)** | `https://github.com/jacob-cha-builder/echolingo-logs` (**PRIVATE** — 개인 발화·패턴 로그 전용) |
| **패키지 / SDK** | `com.jacob.echolingo` · `minSdk 29` · `targetSdk 36` · `compileSdk 37` · `arm64-v8a` |
| **Room DB / LLM 토큰** | Room DB `v4` (`commonMistakeEn` · `lectureNoteKo` · `trapCategory`) · KV 캐시 `2048` |
| **APK 크기 / 차분 패치** | 전체 APK **~37 MB** / `.elpatch` 차분 패치 **< 1 MB** |
| **기본 마이크 STT** | `📱 폰 기본 음성인식 (ANDROID_BUILTIN)` — 구글/삼성 내장 멀티마이크 STT (0MB) |
| **기본 폰 소리(유튜브) STT** | 설치된 온디바이스 ONNX 모델 중 최상위 자동 선택 (`Whisper Turbo` → `Whisper Small` → `SenseVoice` → `Qwen3-ASR` → `Zipformer`) |
| **기본 로컬 LLM** | `Qwen3 4B` (`qwen3_4b_mixed_int4.litertlm`, ~2.5GB) — LiteRT-LM 100% 온디바이스 |
| **화면 꺼짐 수집 기본값** | **OFF** (`keepCaptureScreenOff = false`, 화면 꺼지면 마이크·WakeLock 자동 일시중지) |
| **30분 자동 정제 기본값** | **충전 중일 때만 실행** (`localChargingOnly = true`) |

---

## 3. 로컬 macOS 툴체인 & 빌드/배포 명령어

이 워크스페이스는 프로젝트 루트의 `.toolchain/`(gitignore됨)에 전용 JDK/Gradle이 설치되어 있습니다.

```bash
# 1) 디버그 APK 빌드 (동일 debug keystore 유지 필수 → 인앱 업데이트 데이터 보존)
JAVA_HOME=/Users/jacob/english-study/.toolchain/jdk/Contents/Home \
  /Users/jacob/english-study/.toolchain/gradle-9.9.1/bin/gradle :app:assembleDebug --offline --no-daemon

# 빌드 결과: dist/EchoLingo-v<versionName>.apk (app/build.gradle.kts copyNamedApk 태스크)

# 2) 초경량 차분 패치(.elpatch) 생성 + 바이트 100% 검증
python3 scripts/make_patch.py \
  dist/EchoLingo-v0.7.0.apk \
  dist/EchoLingo-v0.7.1.apk \
  dist/patch-from-v0.7.0-to-v0.7.1.elpatch --verify

# 3) 원스톱 빌드 + 패치 생성 + GitHub Release 발행 스크립트
./scripts/release.sh "릴리즈 노트 내용"
```

- **빌드 전 확인**: Kotlin 컴파일 경고 **0건** 확인 필수.
- **실기기 인앱 업데이트 호환성**: 항상 `:app:assembleDebug`로 빌드해야 기존 설치 앱의 Room DB(`echolingo.db`)와 다운로드한 모델이 유지됩니다.
- **절대 커밋 금지**: `local.properties`, `.toolchain/`, `dist/`, 개인 GitHub PAT 토큰, 개인 음성/발화 로그.

---

## 4. 핵심 의사결정 및 교훈 (반복 실수 방지)

1. **오디오 하드웨어 기본값 회귀 교훈 (`v0.5.1 → v0.5.2`)**:
   - 삼성/일부 안드로이드 기기에서 `AudioSource.VOICE_RECOGNITION` + 하드웨어 `NoiseSuppressor`를 기본값으로 켜면 하드웨어 AGC가 꺼져 마이크 음량이 ~4배(10~15dB) 급감합니다.
   - **원칙**: 온디바이스 마이크 기본 소스는 항상 `AudioSource.MIC` 유지, 실험적 DSP/소스(`VOICE_COMMUNICATION`, `CAMCORDER`, `GTCRN`, `DPDFNet4`, `micHighBoost`)는 반드시 **Opt-in(기본 OFF)**으로 제공.
2. **구글 클라우드 Gemini API 영구 제거 (`v0.4.0`)**:
   - 비용/키 관리 없이 **100% 온디바이스 LiteRT-LM**만 사용합니다.
3. **LLM 기본 모델 교체 (`Gemma 4 E2B → Qwen3 4B`, `v0.7.0`)**:
   - `Gemma 4 E2B`(2.6GB)는 멀티모달 가중치 때문에 순수 텍스트 유효 파라미터가 ~2.3B에 불과해 한국어 복원·영어 문법이 약했습니다.
   - 같은 용량(2.5GB)의 순수 텍스트 4B 모델인 **`Qwen3 4B`**를 #1 추천 기본값으로 승격했고, **3단계 파이프라인(① 한국어 복원/비문 차단 → ② 미국 실생활 1-blank 패턴 추출 → ③ 원어민 문법·콩글리시 검수 + 코드 검증)**을 도입했습니다.
4. **초경량 차분 패치(`ELPATCH1`, `v0.6.0`)**:
   - `useLegacyPackaging = true`로 APK를 87MB → 36.7MB로 줄이고, `scripts/make_patch.py` + `ApkPatcher.kt`로 매 릴리즈 ~0.5MB 패치를 생성·SHA-256 검증합니다.
5. **개인 로그 프라이버시 분리 (`v0.7.1`)**:
   - `jacob-cha-builder/echolingo`는 **공개(Public)** 레포이므로 개인 발화 로그를 절대 올리지 않습니다.
   - `DiagnosticExporter.kt`는 공개 레포 업로드를 코드 레벨에서 차단하고, 클립보드/공유 또는 **비공개 레포(`jacob-cha-builder/echolingo-logs`)**만 허용합니다.

---

## 5. 다음 세션에서 바로 이어서 할 일 (Active Backlog)

1. **`v0.7.1` 실기기 테스트 로그 수집 및 정밀 분석 (최우선)**
   - 사용자가 앱 하단 `🧪 테스트 로그 수집 · 내보내기`로 복사해 준 JSON 또는 `jacob-cha-builder/echolingo-logs`에 올라온 `logs/echolingo-log-*.json`을 읽어 아래를 실측 평가:
     - `📱 폰 기본 음성인식`의 실제 한국어 수음 정확도 및 연속 인식 안정성(재시작 딜레이·끊김·배터리)
     - 3단계 LLM 파이프라인(`Qwen3 4B` / `Gemma 4 E4B`)이 생성한 영어 패턴의 미국 실생활 자연스러움·비문 여부
2. **폰 소리(유튜브) 온디바이스 한국어 STT 품질 개선**
   - `v0.7.0` 테스트에서 깨끗한 유튜브 디지털 오디오에서도 `"부르지 말란 말이예요" → "부르지 마랄말이에요"`, `"씨간장 사치 부려볼까" → "ㅅ시간장 사치부려볼까"` 같은 **자모 분리(`ㅅ`) / 음절 뭉개짐**이 관찰됨.
   - 원인 후보: `sherpa-onnx`의 `int8` 양자화 + Greedy 디코딩 한계 + 다국어 순정 Whisper/SenseVoice의 한국어 구어·고유어 취약성 + 유튜브 BGM.
   - 검토할 해결책:
     - **한국어 파인튜닝 Whisper Turbo ONNX 모델**(`ghost613/whisper-large-v3-turbo-korean` 계열) 추가 및 비교 테스트
     - 폰 소리 캡처(`fromMedia = true`) 시 BGM 분리/억제(예: `DPDFNet4` 또는 `GTCRN` 선택 적용) + VAD 파라미터 실측 튜닝
     - Stage 1 한국어 복원 프롬프트에 자모 분리(`ㅅ시간장 → 씨간장`)·연음 오인식 복원 예시 보강
3. **실데이터 기반 반복 튜닝**
   - 수집된 실제 발화/패턴 로그를 바탕으로 `UtteranceFilter.kt`·`Coach.kt` 프롬프트·콩글리시 차단 규칙 고도화
