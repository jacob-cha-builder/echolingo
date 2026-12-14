# EchoLingo

> **내가 실제로 자주 쓰는 한국어 말소리와 유튜브 소리에서, 미국 실생활 영어 회화 패턴을 자동 추출해 매일 반복 훈련하는 100% 온디바이스 Android 앱**

- **최신 릴리즈**: [`v0.7.1`](https://github.com/jacob-cha-builder/echolingo/releases/latest)
- **새 세션 / 개발 컨텍스트**: [`CONTEXT.md`](CONTEXT.md)
- **기술 아키텍처 문서**: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
- **버전별 변경 이력**: [`CHANGELOG.md`](CHANGELOG.md)
- **개발 가드레일 규칙**: [`.agents/rules/echolingo-guardrails.md`](.agents/rules/echolingo-guardrails.md)

---

## 핵심 기능

### 1. 말소리 & 폰 소리 수집 (`CollectScreen`)
- **오디오 즉시 폐기 (Zero Audio Storage)**: 음성을 파일로 저장하지 않고 메모리에서 텍스트로 변환한 뒤 즉시 폐기합니다.
- **독립 ON/OFF 수집**:
  - `🎙 마이크 수집`: 내 목소리 및 주변 대화 수집
  - `📺 폰 소리 수집`: `AudioPlaybackCapture`로 유튜브·영상 소리 수집
  - `🌙 화면 꺼져도 계속 수집하기`: 기본 OFF(화면 꺼짐 시 자동 일시중지·배터리 절약), 필요 시 ON 전환
- **6종 STT 엔진 지원**:
  - **`📱 폰 기본 음성인식 (추천 · 0MB)`**: 구글/삼성 내장 멀티마이크 한국어 STT (마이크 전용, 초고정확·저전력)
  - **`Whisper Turbo` (~1.0GB)**: 온디바이스 최고 정확도 (`language="ko"`, `featureDim=128`)
  - **`Whisper Small` (~375MB)** / **`SenseVoice` (~260MB, `ko` 고정)** / **`Qwen3-ASR 0.6B` (~940MB)** / **`Zipformer` (~110MB)**
- **수음 품질 & 필터링**:
  - 85Hz 저주파 컷 + RMS 자동 레벨링 + 소프트 리미터
  - 블루투스 이어폰(버즈/에어팟)·USB-C 외장 마이크 우선 라우팅
  - 선택적 AI 노이즈·울림 제거 (`GTCRN` 0.5MB / `DPDFNet4` 11.2MB)
  - 먼 목소리 차단(RMS), 인식 품질 점수 필터, 화자 판별(목소리 등록), 문장 완결 자동 분리

### 2. 3단계 온디바이스 AI 영어 패턴 추출 (`Coach` + `LocalLlmEngine`)
- **100% 온디바이스 LiteRT-LM** (클라우드 API 없음 · 충전 중 30분마다 자동 정제):
  - **추천 기본 모델**: `Qwen3 4B` (~2.5GB) · `Gemma 4 E4B` (~3.7GB) · `Gemma 4 E2B` (~2.6GB) · `Qwen3 1.7B` (~1.2GB)
- **3단계 미국 실생활 품질 파이프라인**:
  1. **한국어 STT 복원/정화**: 오인식된 구어체를 자연스러운 한국어 1문장으로 복원 (의미 없는 파편 차단)
  2. **미국식 1-빈칸(`___`) 패턴 추출**: 원어민 구어체 패턴 + 예문 2개 생성
  3. **원어민 문법·콩글리시 검수 + 코드 검증**: 어색한 번역투·비문 자동 차단 및 교정
- **반복 표현 집중 강화(`🔥 ×N`)** 및 기존 패턴 원탭 **미국식 일괄/개별 교정** 지원

### 3. 재미있는 4종 반복 훈련 & 상단 알림 (`ReviewScreen` / `TalkScreen`)
- **오늘의 10패턴 하루 캐싱(0ms 즉시 로드)** + SRS 간격 반복 + XP/레벨/연속 학습일(스트릭)/콤보
- **4종 연습 모드**: 말하기 복습 · 🧩 블록 조립 · ⚡ 60초 스피드 챌린지 · 🎧 핸즈프리 자동 쉐도잉
- **3단계 난이도**: 🌱 입문 · 🌿 중급 · 🔥 고급
- **자유 말하기 (`TalkScreen`)**: 사전 캐싱된 질문 + Gemma 4 오디오 직결 발음 코칭
- **상단바 알림**: 수집 제어(일시중지/지금 정제/중지) + 하루 1회 퀴즈 알림 & **`RemoteInput` 바로 답하기**

### 4. 초경량 차분 패치 업데이트 & 품질 진단 로그
- **인앱 원클릭 업데이트 (`ELPATCH1`)**: 37MB 전체 APK 대신 **~0.5MB 차분 패치**만 내려받아 기기에서 바이트 100% 일치 재조립 + SHA-256 검증 후 설치
- **테스트 로그 내보내기 (`DiagnosticExporter`)**: 최근 발화·패턴·설정 JSON 원탭 복사/공유 및 비공개 GitHub 레포 안전 업로드

---

## 설치 및 빌드

### 사용자 설치
1. [GitHub Releases](https://github.com/jacob-cha-builder/echolingo/releases/latest)에서 `EchoLingo-v*.apk`를 다운로드해 설치합니다.
2. 이후 업데이트는 앱 상단 **`업데이트`** 버튼으로 ~0.5MB 초경량 패치를 자동 적용할 수 있습니다.

### 로컬 빌드 (macOS)
```bash
# 디버그 APK 빌드 (dist/EchoLingo-v<version>.apk 자동 복사)
JAVA_HOME=/Users/jacob/english-study/.toolchain/jdk/Contents/Home \
  /Users/jacob/english-study/.toolchain/gradle-9.9.1/bin/gradle :app:assembleDebug --offline --no-daemon

# 차분 패치 생성 및 바이트 검증
python3 scripts/make_patch.py dist/EchoLingo-v0.7.0.apk dist/EchoLingo-v0.7.1.apk \
  dist/patch-from-v0.7.0-to-v0.7.1.elpatch --verify

# 빌드 + 패치 생성 + GitHub 릴리즈 발행
./scripts/release.sh "릴리즈 설명"
```

---

## 요구 사양
- Android 10 (API 29) 이상 · `arm64-v8a`
- 로컬 LLM(`Qwen3 4B`) 사용 시 RAM 8GB+ 권장 (`Gemma 4 E4B`는 12GB+ 권장)
