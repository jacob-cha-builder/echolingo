# EchoLingo Project Guardrails (Mandatory)

Apply these rules before making any change or cutting any release in `/Users/jacob/english-study`:

## 1. Audio & Hardware Safety (No Guesswork Defaults)
- **NEVER change hardware audio capture defaults without device measurement**:
  - Keep `MediaRecorder.AudioSource.MIC` as the default mic source. Do NOT default to `AudioSource.VOICE_RECOGNITION` or enable hardware `NoiseSuppressor` by default (on Samsung/Android devices they can disable hardware AGC and drop mic gain by 10–15 dB).
  - Any experimental audio/DSP option MUST be added as an **opt-in toggle (default OFF)**, never forced ON.
- **NEVER change multiple audio pipeline variables in a single unmeasured release** (e.g., audio source + VAD threshold + RMS cutoff + gain curve all at once). Change one lever at a time and expose real-time telemetry (`micRms`, `speechRms`, `score`, rejection reason) so values are tuned from measurements, not guesses.

## 2. STT & LLM Model Configuration
- **Sherpa-ONNX SenseVoice**: Always keep `language = "ko"` (never `"auto"`, which drifts to Chinese/Japanese on Korean phone audio).
- **Sherpa-ONNX Whisper Turbo (`large-v3-turbo`)**: Must use `FeatureConfig(sampleRate = 16000, featureDim = 128)`. Whisper Small / SenseVoice / Zipformer use `featureDim = 80`.
- **On-device AI only**: Do NOT re-introduce Google Gemini Cloud API or external cloud LLM keys.
- **Signing consistency**: Always build with the same debug keystore (`:app:assembleDebug`) so users can update in-place via the in-app updater without uninstalling or losing Room DB/models.

## 3. Pre-Release Checklist (Before `gh release create`)
1. Verify `app/build.gradle.kts` `versionCode` (+1) and `versionName` are bumped, and `PatchNotes.kt` includes the new version entry.
2. Run `:app:assembleDebug` and verify **0 Kotlin compiler warnings** and `dist/EchoLingo-v<versionName>.apk` exists.
3. Verify `git diff` touches only intended files and no secrets, `local.properties`, `.toolchain/`, or `dist/` are staged.
4. Keep release notes honest about platform limits (e.g., Android 15+ lock-screen `MediaProjection` termination).
