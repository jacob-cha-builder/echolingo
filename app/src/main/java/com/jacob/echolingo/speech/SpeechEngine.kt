package com.jacob.echolingo.speech

import android.content.Context
import com.jacob.echolingo.data.DenoiserMode
import com.jacob.echolingo.data.Settings
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlin.math.sqrt

const val SAMPLE_RATE = 16_000
const val VAD_WINDOW_SIZE = 512

data class Transcript(
    val text: String,
    val lang: String = "ko",
    val tokenCount: Int = 0,
    val durationSec: Float = 0f,
)

class SpeechEngine private constructor(private val context: Context) {

    private var recognizerRef: OfflineRecognizer? = null
    private var loadedSttModel: SttModel? = null
    private var speakerRef: SpeakerEmbeddingExtractor? = null
    private var denoiserRef: OfflineSpeechDenoiser? = null
    private var loadedDenoiserMode: DenoiserMode? = null
    @Volatile
    private var closed = false

    private fun getRecognizer(): Pair<OfflineRecognizer, SttModel> {
        check(!closed) { "SpeechEngine has been closed" }
        val configured = Settings(context).sttModel
        val desired = if (configured.isBuiltIn) {
            Models.bestInstalledOnnxModel(context)
                ?: throw IllegalStateException("폰 소리(유튜브) 수집에는 Whisper/SenseVoice 등 온디바이스 STT 모델이 1개 필요합니다.")
        } else {
            configured
        }
        if (recognizerRef != null && loadedSttModel != desired) {
            runCatching { recognizerRef?.release() }
            recognizerRef = null
            loadedSttModel = null
        }
        val rec = recognizerRef ?: buildRecognizer(desired).also {
            recognizerRef = it
            loadedSttModel = desired
        }
        return rec to desired
    }

    private fun buildRecognizer(model: SttModel): OfflineRecognizer {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val featureDim = if (model == SttModel.WHISPER_TURBO || model == SttModel.QWEN3_ASR) 128 else 80
        val modelConfig = when (model) {
            SttModel.ANDROID_BUILTIN -> throw IllegalStateException("ANDROID_BUILTIN uses Android SpeechRecognizer")
            SttModel.QWEN3_ASR -> OfflineModelConfig(
                qwen3Asr = OfflineQwen3AsrModelConfig(
                    convFrontend = Models.path(context, Models.QWEN3_CONV),
                    encoder = Models.path(context, Models.QWEN3_ENC),
                    decoder = Models.path(context, Models.QWEN3_DEC),
                    tokenizer = Models.qwen3TokenizerDir(context),
                ),
                tokens = "",
                numThreads = threads,
            )
            SttModel.WHISPER_TURBO -> OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = Models.path(context, Models.WHISPER_TURBO_ENC),
                    decoder = Models.path(context, Models.WHISPER_TURBO_DEC),
                    language = "ko",
                    task = "transcribe",
                    tailPaddings = 1000,
                ),
                tokens = Models.path(context, Models.WHISPER_TURBO_TOKENS),
                numThreads = threads,
            )
            SttModel.WHISPER_SMALL -> OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = Models.path(context, Models.WHISPER_SMALL_ENC),
                    decoder = Models.path(context, Models.WHISPER_SMALL_DEC),
                    language = "ko",
                    task = "transcribe",
                    tailPaddings = 1000,
                ),
                tokens = Models.path(context, Models.WHISPER_SMALL_TOKENS),
                numThreads = threads,
            )
            SttModel.SENSEVOICE -> OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = Models.path(context, Models.SV_MODEL),
                    language = "ko",
                    useInverseTextNormalization = true,
                ),
                tokens = Models.path(context, Models.SV_TOKENS),
                numThreads = threads,
            )
            SttModel.ZIPFORMER_KO -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = Models.path(context, Models.ENCODER),
                    decoder = Models.path(context, Models.DECODER),
                    joiner = Models.path(context, Models.JOINER),
                ),
                tokens = Models.path(context, Models.TOKENS),
                modelType = "transducer",
                numThreads = threads,
            )
        }
        return OfflineRecognizer(
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = featureDim),
                modelConfig = modelConfig,
            ),
        )
    }

    private fun getSpeaker(): SpeakerEmbeddingExtractor {
        check(!closed) { "SpeechEngine has been closed" }
        return speakerRef ?: SpeakerEmbeddingExtractor(
            config = SpeakerEmbeddingExtractorConfig(
                model = Models.path(context, Models.SPEAKER),
                numThreads = 1,
            ),
        ).also { speakerRef = it }
    }

    /** Each audio source needs its own VAD: it is stateful. */
    fun newVad(
        threshold: Float = 0.45f,
        minSilenceDuration: Float = 0.60f,
        maxSpeechDuration: Float = 22f,
    ): Vad {
        check(!closed) { "SpeechEngine has been closed" }
        return Vad(
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = Models.path(context, Models.VAD),
                    threshold = threshold,
                    minSilenceDuration = minSilenceDuration,
                    minSpeechDuration = 0.30f,
                    windowSize = VAD_WINDOW_SIZE,
                    maxSpeechDuration = maxSpeechDuration,
                ),
                sampleRate = SAMPLE_RATE,
                numThreads = 1,
            ),
        )
    }

    @Synchronized
    fun transcribe(samples: FloatArray): Transcript {
        if (closed) return Transcript("")
        val durationSec = samples.size.toFloat() / SAMPLE_RATE
        val (recognizer, model) = getRecognizer()
        val stream = recognizer.createStream()
        // Pad 200ms leading + 300ms trailing silence so first/last Korean syllables aren't swallowed.
        val leadPad = (SAMPLE_RATE * 2) / 10
        val trailPad = (SAMPLE_RATE * 3) / 10
        val padded = FloatArray(leadPad + samples.size + trailPad)
        samples.copyInto(padded, destinationOffset = leadPad)
        try {
            stream.acceptWaveform(padded, SAMPLE_RATE)
            recognizer.decode(stream)
            val r = recognizer.getResult(stream)
            return formatTranscript(model, r.text, r.tokens, r.lang, r.event, durationSec)
        } finally {
            padded.fill(0f)
            stream.release()
        }
    }

    @Synchronized
    fun embed(samples: FloatArray): FloatArray {
        if (closed) return FloatArray(0)
        val speaker = getSpeaker()
        val stream = speaker.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.inputFinished()
            return if (speaker.isReady(stream)) speaker.compute(stream) else FloatArray(0)
        } finally {
            stream.release()
        }
    }

    @Synchronized
    fun denoise(samples: FloatArray, mode: DenoiserMode): FloatArray {
        if (closed || samples.isEmpty() || mode == DenoiserMode.OFF || !Models.denoiserReady(context, mode)) {
            return samples
        }
        return runCatching {
            if (denoiserRef != null && loadedDenoiserMode != mode) {
                runCatching { denoiserRef?.release() }
                denoiserRef = null
                loadedDenoiserMode = null
            }
            val dn = denoiserRef ?: run {
                val modelCfg = when (mode) {
                    DenoiserMode.GTCRN -> OfflineSpeechDenoiserModelConfig(
                        gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(
                            model = Models.path(context, Models.GTCRN),
                        ),
                        numThreads = 2,
                    )
                    DenoiserMode.DPDFNET4 -> OfflineSpeechDenoiserModelConfig(
                        dpdfnet = OfflineSpeechDenoiserDpdfNetModelConfig(
                            model = Models.path(context, Models.DPDFNET4),
                            attenuationLimitDb = 100f,
                        ),
                        numThreads = 2,
                    )
                    DenoiserMode.OFF -> return samples
                }
                OfflineSpeechDenoiser(
                    assetManager = null,
                    config = OfflineSpeechDenoiserConfig(model = modelCfg),
                ).also {
                    denoiserRef = it
                    loadedDenoiserMode = mode
                }
            }
            val out = dn.run(samples, SAMPLE_RATE).samples
            if (out.isNotEmpty()) out else samples
        }.getOrDefault(samples)
    }

    @Synchronized
    private fun close() {
        if (closed) return
        closed = true
        runCatching { recognizerRef?.release() }
        recognizerRef = null
        loadedSttModel = null
        runCatching { speakerRef?.release() }
        speakerRef = null
        runCatching { denoiserRef?.release() }
        denoiserRef = null
        loadedDenoiserMode = null
    }

    companion object {
        @Volatile
        private var instance: SpeechEngine? = null
        private val SPECIAL_TAG_REGEX = Regex("""<\|[^|]+\|>""")
        private val NON_SPEECH_EVENTS = setOf("bgm", "noise", "applause", "laughter", "crying", "cough", "sneeze")
        private val BLOCKED_LANGS = setOf("zh", "yue", "ja")

        fun get(context: Context): SpeechEngine = instance ?: synchronized(this) {
            instance ?: SpeechEngine(context.applicationContext).also { instance = it }
        }

        /** Explicitly releases native model memory (~100-250 MB) and clears the singleton. */
        fun shutdown() {
            val old = synchronized(this) {
                val cur = instance
                instance = null
                cur
            }
            old?.close()
        }

        private fun formatTranscript(
            model: SttModel,
            text: String,
            tokens: Array<String>,
            detectedLang: String,
            detectedEvent: String,
            durationSec: Float,
        ): Transcript {
            if (model == SttModel.QWEN3_ASR || model == SttModel.WHISPER_TURBO || model == SttModel.WHISPER_SMALL) {
                val cleaned = text
                    .replace(SPECIAL_TAG_REGEX, " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                return Transcript(cleaned, "ko", tokenCount = tokens.size, durationSec = durationSec)
            }
            if (model == SttModel.SENSEVOICE) {
                val eventNorm = detectedEvent.replace("<|", "").replace("|>", "").trim().lowercase()
                if (eventNorm in NON_SPEECH_EVENTS) return Transcript("", durationSec = durationSec)
                val langNorm = detectedLang.replace("<|", "").replace("|>", "").trim().lowercase()
                if (langNorm in BLOCKED_LANGS) return Transcript("", durationSec = durationSec)
                val cleaned = text
                    .replace(SPECIAL_TAG_REGEX, " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                val lang = if (langNorm == "en") "en" else "ko"
                return Transcript(cleaned, lang, tokenCount = tokens.size, durationSec = durationSec)
            }

            // Zipformer Korean: preserve SentencePiece word spacing when sherpa-onnx v2.0.x strips CJK spaces.
            val raw = if (tokens.isNotEmpty() && tokens.any { it.contains(' ') || it.contains('\u2581') }) {
                val joined = tokens.joinToString("").replace('\u2581', ' ')
                if (joined.isNotBlank()) joined else text
            } else {
                text
            }
            val cleaned = raw
                .replace(SPECIAL_TAG_REGEX, " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return Transcript(cleaned, "ko", tokenCount = tokens.size, durationSec = durationSec)
        }

        fun cosine(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size || a.isEmpty()) return 0f
            var dot = 0f
            var na = 0f
            var nb = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            return dot / (sqrt(na) * sqrt(nb) + 1e-9f)
        }
    }
}
