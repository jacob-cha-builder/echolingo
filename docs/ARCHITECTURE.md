# EchoLingo 아키텍처 문서 (`docs/ARCHITECTURE.md`)

> 기준 버전: **`v0.7.1`** (`versionCode = 19`)  
> 새 세션 요약 및 현재 작업 우선순위는 [`../CONTEXT.md`](../CONTEXT.md)를 참고하세요.

---

## 1. 전체 데이터 파이프라인

```mermaid
flowchart TD
    A["🎙 마이크 입력 (내장/블루투스/USB)"] --> B{"STT 모드 선택"}
    B -->|"ANDROID_BUILTIN (추천·0MB)"| C["Android SpeechRecognizer (ko-KR)"]
    B -->|"온디바이스 ONNX STT"| D["AudioRecord + 380ms 프리롤 + Silero VAD"]
    M["📺 폰 소리 (AudioPlaybackCapture)"] --> D

    D --> E["원본 RMS/SNR 거리 게이트 + 85Hz HPF + RMS 자동 레벨링"]
    E --> F["선택적 AI 노이즈 제거 (GTCRN / DPDFNet4)"]
    F --> G["화자 판별 (CAMPPlus) + Sherpa-ONNX STT + 인식 점수 필터"]

    C --> H["문장 완결 분리 & 숨고르기 이어붙이기 (UtteranceFilter)"]
    G --> H
    H --> I[("Room DB: utterances (텍스트만 저장 · 오디오 즉시 폐기)")]

    I --> J["PatternWorker (30분 주기 충전 시 자동 / 수동 즉시 정제)"]
    J --> K["Coach 3단계 파이프라인 (LiteRT-LM 온디바이스)"]
    K --> K1["1단계: 깨진 한국어 STT 복원 / 비문 차단"]
    K1 --> K2["2단계: 미국 실생활 1-빈칸(___) 패턴 + 예문 2개 추출"]
    K2 --> K3["3단계: 미국 원어민 문법·콩글리시 검수 + 코드 검증"]
    K3 --> L[("Room DB: patterns / daily_deck / daily_topics")]

    L --> N["ReviewScreen (4종 연습 · SRS · XP/스트릭)"]
    L --> O["TalkScreen (자유 말하기 · Gemma 4 발음 코칭)"]
    L --> P["StudyNotifications (퀴즈 알림 · RemoteInput 바로 답하기)"]
    I --> Q["DiagnosticExporter (클립보드/공유/비공개 GitHub 업로드)"]
    L --> Q
```

---

## 2. 패키지 및 파일 구조

| 패키지 / 파일 | 핵심 역할 |
|---|---|
| `com.jacob.echolingo` | |
| `EchoApp.kt` | 앱 초기화 (`PatternWorker` 30분 주기 스케줄링 등) |
| `MainActivity.kt` | Jetpack Compose 4탭 네비게이션 (`수집` / `패턴` / `복습` / `말하기`) |
| `capture/` | |
| `CaptureService.kt` | 포그라운드 서비스(`microphone\|mediaProjection`), `SpeechRecognizer` 연속 루프, ONNX 마이크/폰소리 수집, `ACTION_SCREEN_OFF/ON` 자동 일시중지, WakeLock 제어, 상단바 수집 제어 알림 |
| `speech/` | |
| `Models.kt` | `SttModel` 6종 & `DenoiserMode` 모델 스펙, 프로세스 스코프 다운로더, 설치 크기/삭제 관리, `bestInstalledOnnxModel()` |
| `AudioInput.kt` | `micRecord(preferredInput, audioSource)`, `playbackRecord()`, `acquirePreferredMicRoute()` (BLE/SCO/USB), `streamSpeechSegments()` (380ms 프리롤 + Silero VAD), `enrollVoice()`, `recordShortWavInMemory()` (Gemma 4 발음 코칭 WAV) |
| `SpeechEngine.kt` | `sherpa-onnx v2.0.1` 래퍼 — OfflineRecognizer(`Whisper Turbo/Small`, `SenseVoice`, `Qwen3-ASR`, `Zipformer`), Silero VAD, CAMPPlus 화자 임베딩, GTCRN/DPDFNet4 디노이저 |
| `data/` | |
| `Db.kt` | Room DB v3 (`Utterance`, `Pattern`, `DailyDeckEntry`, `DailyTopic`), `DailyDeckManager` (오늘의 10패턴 0ms 캐시) |
| `Settings.kt` | `SharedPreferences` 설정, `MicSourcePreset`, `DenoiserMode`, `PracticeDifficulty`, XP/레벨/연속 학습일/스피드 챌린지 최고 기록 |
| `UtteranceFilter.kt` | 원본 음량/SNR 거리 측정, 인식 품질 점수(0~1), 한국어 종결어미 기반 문장 완결 분리, 추임새/잡음 필터, 한국어 유사도 클러스터링 |
| `llm/` | |
| `LocalLlm.kt` | `LocalLlmModels` 프리셋(4종) 다운로드/삭제 관리 + `LocalLlmEngine` (LiteRT-LM, GPU/CPU 자동 폴백, SIGSEGV 방어 플래그, 90초 유휴 RAM 해제, Gemma 4 오디오 입력 지원) |
| `Coach.kt` | 3단계 한국어 복원·미국 실생활 영어 패턴 추출·원어민 검수·결정론적 콩글리시/문법 게이트, 기존 패턴 일괄/개별 미국식 교정, 자유 말하기 토픽/피드백 생성 |
| `study/` | |
| `Srs.kt` | SM-2 기반 간격 반복(`dueAt`, `intervalDays`, `ease`, `reps`, `lapses`) 스케줄러 |
| `work/` | |
| `PatternWorker.kt` | WorkManager 30분 주기(기본 `setRequiresCharging(true)`) & 즉시 패턴화 워커, 발화 단위 커밋(3회 실패 시 보류), 잡음 정리, 진행률 Flow |
| `StudyNotifications.kt` | 새 패턴 도착 알림, 하루 1회 1분 퀴즈 알림, `NotificationReplyReceiver` (`RemoteInput` 상단 알림창 직접 답하기 즉시 채점/XP 적립) |
| `ui/` | |
| `CollectScreen.kt` | 수집 제어, 화면 꺼짐 ON/OFF 토글, 패턴화 진행률, 최근 수집 목록(패턴화 중 삭제 잠금), LLM/STT/노이즈 제거/저장공간 관리, 마이크 소스·필터, 테스트 로그 내보내기 |
| `PatternsScreen.kt` | 추출된 패턴 목록, 빈도(`🔥 ×N`), 원탭 미국식 일괄/개별 교정 |
| `ReviewScreen.kt` | 오늘의 10패턴 0ms 로드, 4종 모드(말하기·블록 조립·60초 스피드·핸즈프리 쉐도잉), 3단계 난이도, XP/스트릭/콤보 |
| `TalkScreen.kt` | 사전 캐싱된 자유 말하기 질문, TTS/음성 입력, Gemma 4 오디오 직결 발음 코칭 |
| `Common.kt` | 공용 Compose 카드/컴포넌트 |
| `update/` | |
| `AppUpdater.kt` | GitHub Releases 최신 버전 확인, `.elpatch` 우선 다운로드·재조립(실패 시 전체 APK 자동 폴백), 설치 완료 캐시 APK 정리 |
| `ApkPatcher.kt` | `ELPATCH1` 바이너리 차분 패처 (디바이스 내 기존 설치 APK + `.elpatch` → 새 APK 100% 바이트 재조립 + SHA-256 검증) |
| `DiagnosticExporter.kt` | 최근 발화 50개 + 패턴 25개 + 설정 JSON 생성, 비공개 GitHub 레포 Contents API 업로드(공개 레포 업로드 차단) |
| `PatchNotes.kt` | 앱 내 표시용 버전별 패치노트 (`v0.2.5` ~ `v0.7.1`) |
| `scripts/` | |
| `make_patch.py` | ZIP 엔트리 오프셋 정렬 기반 `ELPATCH1` 차분 패치 생성기 (`--verify` 바이트 일치 검증 포함) |
| `release.sh` | 빌드 → 최근 2개 이전 버전 `.elpatch` 생성/검증 → `gh release create/upload` 자동화 스크립트 |

---

## 3. STT & 오디오 전처리 스펙

### 3.1 STT 모델 매트릭스 (`SttModel`)

| 모델 ID | 표시명 | 용량 | `featureDim` | 비고 |
|---|---|---|---|---|
| `android_builtin` | 📱 폰 기본 음성인식 (기본·추천) | 0 MB | — | Android `SpeechRecognizer` (`ko-KR`), 구글/삼성 멀티마이크 빔포밍, 마이크 전용 |
| `whisper_turbo` | Whisper Turbo (온디바이스 최강) | ~1.0 GB | **128** | OpenAI Large-v3-Turbo int8, `language="ko"` 고정, 오프라인·폰소리 최강 |
| `whisper_small` | Whisper Small (정확·균형) | ~375 MB | 80 | Whisper Small int8, `language="ko"` 고정 |
| `sensevoice` | SenseVoice (빠름·한국어 고정) | ~260 MB | 80 | `language="ko"` 고정(필수), 빠름 |
| `qwen3_asr` | Qwen3-ASR 0.6B (실험) | ~940 MB | **128** | LLM 기반 STT, 한국어 고정 미지원 |
| `zipformer_ko` | Zipformer (초경량) | ~110 MB | 80 | SentencePiece 한국어 Transducer |

### 3.2 마이크 전처리 & 안전 규칙
- **기본 오디오 소스**: `MediaRecorder.AudioSource.MIC` (삼성 등 하드웨어 AGC 보존). `VOICE_COMMUNICATION` / `CAMCORDER`는 사용자가 선택할 수 있는 Opt-in 프리셋.
- **소프트웨어 전처리 (`enhanceSpeechForStt`)**: DC 오프셋 제거 + 85Hz 1차 고역 통과 필터 + 활성 음성 RMS 기반 자동 레벨링(기본 최대 6x, `micHighBoost` ON 시 최대 8.5x) + `tanh` 소프트 리미터.
- **선택적 신경망 디노이저 (기본 OFF)**: `GTCRN` (0.5MB) / `DPDFNet4` (11.2MB, 잔향·배경소음 강력 제거).

---

## 4. 로컬 LLM 스펙 & 3단계 품질 파이프라인

### 4.1 로컬 LLM 프리셋 (`LocalLlmModels`, LiteRT-LM)

| ID | 모델 | 용량 | 권장 RAM | 특징 |
|---|---|---|---|---|
| `qwen3_4b` *(기본)* | **Qwen3 4B** (`qwen3_4b_mixed_int4.litertlm`) | ~2.5 GB | 8 GB+ | 순수 텍스트 4B 풀성능 · 한국어 복원/미국식 영어 문법 최상 |
| `gemma4_e4b` | **Gemma 4 E4B** (`gemma-4-E4B-it.litertlm`) | ~3.7 GB | 12 GB+ | 최고 품질 + 오디오 직접 발음 코칭 지원 |
| `gemma4_e2b` | **Gemma 4 E2B** (`gemma-4-E2B-it.litertlm`) | ~2.6 GB | 8 GB+ | 경량 멀티모달 · 오디오 발음 코칭 지원 |
| `qwen3_1_7b` | **Qwen3 1.7B** (`Qwen3_1.7B.litertlm`) | ~1.2 GB | 6 GB+ | 초경량 저사양 기기용 |

### 4.2 3단계 품질 파이프라인 (`Coach.kt`)
1. **Stage 1 — 한국어 복원**: STT 오인식 텍스트를 자연스러운 한국어 1문장으로 복원하거나, 복원 불가능한 소음/파편은 폐기.
2. **Stage 2 — 미국 실생활 패턴 추출**: 복원된 한국어에서 실제 미국 일상 구어체 단일 빈칸(`___`) 패턴 1개 + 짧은 예문 2개 추출 (기존 패턴과 중복 시 신규 생성 대신 `frequency` 강화).
3. **Stage 3 — 원어민 검수 + 결정론적 게이트**: 별도 프롬프트로 미국 원어민 시점 문법·콩글리시 교정 후, 코드 레벨에서 슬롯 개수(`___` 1개), 길이, 금지 콩글리시, 예문-패턴 일치 여부를 최종 검증.

---

## 5. 데이터베이스 스키마 (Room DB v3 — `echolingo.db`)

- **`utterances`**: `id`, `text`, `source` (`me`/`other`/`media`), `lang`, `createdAt`, `processed`, `attempts` (3회 실패 시 자동 보류)
- **`patterns`**: `id`, `template` (unique), `meaningKo`, `originKo`, `originEn`, `examplesJson`, `createdAt`, `dueAt`, `intervalDays`, `ease`, `reps`, `lapses`, `frequency`
- **`daily_deck`**: `(dateKey, patternId)`, `slotIndex`, `practiceCount` — 하루 10패턴 0ms 캐시
- **`daily_topics`**: `id`, `dateKey`, `questionEn`, `questionKo`, `patternIdsJson`, `usedCount` — 자유 말하기 질문 사전 캐시

---

## 6. 초경량 차분 패치 (`ELPATCH1`) & 프라이버시/배터리 설계

- **APK 압축 패키징**: `app/build.gradle.kts`에서 `jniLibs.useLegacyPackaging = true`, `dex.useLegacyPackaging = true` 설정으로 전체 APK 크기를 87MB → **~36.7MB**로 절감.
- **`ELPATCH1` 바이너리 패치**: `scripts/make_patch.py`가 이전/신규 APK의 ZIP 엔트리 오프셋(`bisect_right`)을 따라 미변경 블록은 COPY 명령으로, 변경된 DEX/리소스만 zlib 압축 DIFF로 패키징(~0.5MB). 앱의 `ApkPatcher.kt`가 설치된 `applicationInfo.sourceDir` APK에서 ~225ms 만에 신규 APK를 바이트 100% 동일하게 재조립하고 SHA-256 검증 후 설치.
- **배터리 보호**:
  - `keepCaptureScreenOff` 기본 OFF → 화면이 꺼지면 `BroadcastReceiver(ACTION_SCREEN_OFF)`가 마이크와 `PARTIAL_WAKE_LOCK`을 즉시 중지하고, 화면이 켜지면(`ACTION_SCREEN_ON`) 자동 재개.
  - 30분 자동 패턴 정제는 기본 `setRequiresCharging(true)` + `setRequiresBatteryNotLow(true)`.
- **프라이버시**:
  - 오디오 파일 영구 저장 없음(메모리 처리 후 `fill(0)` 폐기).
  - 진단 로그는 클립보드/공유 또는 본인 **비공개** GitHub 레포(`echolingo-logs`)로만 전송하며, 공개 레포(`jacob-cha-builder/echolingo`) 업로드는 코드에서 원천 차단.
