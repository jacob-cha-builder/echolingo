# EchoLingo Project Guardrails (Mandatory)

Apply these rules before making any change or cutting any release in `/Users/jacob/english-study`:

## 0. New Session Starting Docs (Read First!)
Before making edits in a fresh conversation, consult these workspace docs in order:
1. [`CONTEXT.md`](../../CONTEXT.md) — Current version (`v0.8.0`), local toolchain paths, decisions, and active next backlog.
2. [`docs/ARCHITECTURE.md`](../../docs/ARCHITECTURE.md) — Full audio/STT/3-stage-LLM/DB/`ELPATCH1` architecture and file map.
3. [`CHANGELOG.md`](../../CHANGELOG.md) — Complete version history (`v0.2.5` → `v0.8.0`).

## 1. Audio & Hardware Safety (No Guesswork Defaults)
- **NEVER change hardware audio capture defaults without device measurement**:
  - Keep `MediaRecorder.AudioSource.MIC` as the default ONNX mic source (`MicSourcePreset.MIC`). Do NOT default to `AudioSource.VOICE_RECOGNITION` or enable hardware `NoiseSuppressor` by default (on Samsung/Android devices they can disable hardware AGC and drop mic gain by 10–15 dB).
  - Any experimental audio/DSP option (`VOICE_COMMUNICATION`, `CAMCORDER`, `micHighBoost`, `GTCRN`, `DPDFNet4`, `preferExternalMic`) MUST remain **opt-in (default OFF)**, never forced ON.
- **Screen-off capture & battery safety**:
  - Keep `keepCaptureScreenOff = false` by default and hold `PARTIAL_WAKE_LOCK` / `START_STICKY` ONLY when `_micActive && keepCaptureScreenOff && !userPaused`.
  - Keep `localChargingOnly = true` by default for 30-minute background `PatternWorker`.
- **NEVER change multiple audio pipeline variables in a single unmeasured release**. Change one lever at a time and rely on telemetry (`micRms`, `speechRms`, `score`, diagnostic logs).

## 2. STT & LLM Model Configuration
- **Android Built-in STT (`SttModel.ANDROID_BUILTIN`)**:
  - Default mic STT (0MB, uses `SpeechRecognizer` on Main looper, checks `isRecognitionAvailable` / API 31+ `isOnDeviceRecognitionAvailable`).
  - Media/YouTube capture (`AudioPlaybackCapture`) cannot use `SpeechRecognizer` and must resolve via `Models.bestInstalledOnnxModel(context)`.
- **Sherpa-ONNX SenseVoice**: Always keep `language = "ko"` (never `"auto"`, which drifts to Chinese/Japanese on Korean phone audio).
- **Sherpa-ONNX Feature Dimensions**:
  - `WHISPER_TURBO` (`large-v3-turbo`) and `QWEN3_ASR` **MUST use `FeatureConfig(sampleRate = 16000, featureDim = 128)`**.
  - `WHISPER_SMALL`, `SENSEVOICE`, and `ZIPFORMER_KO` use `featureDim = 80`.
- **On-device AI only**: Do NOT re-introduce Google Gemini Cloud API or external cloud LLM keys.
- **Signing consistency**: Always build with the same debug keystore (`:app:assembleDebug`) so users can update in-place via the in-app updater without uninstalling or losing Room DB/models.

## 3. Privacy & Personal Log Protection
- `jacob-cha-builder/echolingo` is a **PUBLIC** repository. **NEVER** commit or upload personal speech logs, utterances, or GitHub PAT tokens into the public repo or APK.
- Evaluation/diagnostic log uploads MUST only target a user-owned **PRIVATE** repo (`jacob-cha-builder/echolingo-logs`) using a user-entered PAT stored locally in device `SharedPreferences`.

## 4. Pre-Release Checklist (Before `gh release create`)
1. Bump `app/build.gradle.kts` `versionCode` (+1) and `versionName`, and update `PatchNotes.kt` + `CHANGELOG.md` + `CONTEXT.md`.
2. Run `:app:assembleDebug --offline --no-daemon` and verify **0 Kotlin compiler warnings** and `dist/EchoLingo-v<versionName>.apk` exists.
3. Generate & byte-verify `.elpatch` delta patches from the 1–2 most recent prior APKs (`scripts/make_patch.py ... --verify` + Kotlin `ApkPatcher` check).
4. Verify `git diff` touches only intended files and no secrets, `local.properties`, `.toolchain/`, or `dist/` are staged.
5. Keep release notes honest about platform limits (e.g., Android 15+ lock-screen `MediaProjection` termination, DRM-muted playback apps).
