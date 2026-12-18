package com.jacob.echolingo.speech

import android.content.Context
import com.jacob.echolingo.data.DenoiserMode
import com.jacob.echolingo.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class SttModel(
    val id: String,
    val label: String,
    val description: String,
    val sizeHint: String,
) {
    ANDROID_BUILTIN(
        id = "android_builtin",
        label = "📱 폰 기본 음성인식 (추천 · 가장 정확)",
        description = "구글/삼성 내장 음성인식 활용 · 추가 용량 0MB · 배터리 절약 · 일상 한국어 가장 정확 (마이크 전용)",
        sizeHint = "0MB (내장)",
    ),
    WHISPER_TURBO(
        id = "whisper_turbo",
        label = "Whisper Turbo (오프라인 최강)",
        description = "OpenAI Large-v3-Turbo 한국어 고정 · 오프라인·유튜브 소리 수집 겸용 최강",
        sizeHint = "약 1.0GB",
    ),
    WHISPER_SMALL(
        id = "whisper_small",
        label = "Whisper Small (정확·균형)",
        description = "Whisper 다국어 소형 · SenseVoice보다 한국어 구어체 안정적",
        sizeHint = "약 375MB",
    ),
    SENSEVOICE(
        id = "sensevoice",
        label = "SenseVoice (빠름·한국어 고정)",
        description = "매우 빠르고 가벼움 · 한국어(ko) 고정 모드로 오인식 대폭 감소",
        sizeHint = "약 260MB",
    ),
    QWEN3_ASR(
        id = "qwen3_asr",
        label = "Qwen3-ASR 0.6B (실험)",
        description = "알리바바 0.6B LLM-STT · 한국어 고정 미지원 (Whisper Turbo 추천)",
        sizeHint = "약 940MB",
    ),
    ZIPFORMER_KO(
        id = "zipformer_ko",
        label = "Zipformer (초경량)",
        description = "가장 가볍고 배터리 소모가 적음 (정확도는 상대적으로 낮음)",
        sizeHint = "약 110MB",
    );

    val isBuiltIn: Boolean get() = this == ANDROID_BUILTIN

    companion object {
        fun fromId(id: String?): SttModel = entries.firstOrNull { it.id == id } ?: ANDROID_BUILTIN
    }
}

data class DownloadUiState(
    val inProgress: Boolean = false,
    val targetModel: SttModel? = null,
    val currentFile: String? = null,
    val progress: Float = 0f,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 0f,
    val error: String? = null,
)

object Models {
    data class Spec(val file: String, val url: String, val minBytes: Long)

    private const val KOREAN_ASR =
        "https://huggingface.co/k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24/resolve/main"
    private const val SENSEVOICE_ASR =
        "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"
    private const val WHISPER_SMALL_ASR =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main"
    private const val WHISPER_TURBO_ASR =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-turbo/resolve/main"
    private const val QWEN3_ASR_BASE =
        "https://huggingface.co/csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/resolve/main"
    private const val MAX_REDIRECTS = 10

    val VAD = Spec(
        "silero_vad.onnx",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
        minBytes = 500_000L,
    )
    val SPEAKER = Spec(
        "speaker-campplus.onnx",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
        minBytes = 5_000_000L,
    )
    val GTCRN = Spec(
        "gtcrn_simple.onnx",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx",
        minBytes = 300_000L,
    )
    val DPDFNET4 = Spec(
        "dpdfnet4.onnx",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/dpdfnet4.onnx",
        minBytes = 8_000_000L,
    )

    // Zipformer Korean
    val ENCODER = Spec("ko-encoder.int8.onnx", "$KOREAN_ASR/encoder-epoch-99-avg-1.int8.onnx", minBytes = 10_000_000L)
    val DECODER = Spec("ko-decoder.int8.onnx", "$KOREAN_ASR/decoder-epoch-99-avg-1.int8.onnx", minBytes = 100_000L)
    val JOINER = Spec("ko-joiner.int8.onnx", "$KOREAN_ASR/joiner-epoch-99-avg-1.int8.onnx", minBytes = 100_000L)
    val TOKENS = Spec("ko-tokens.txt", "$KOREAN_ASR/tokens.txt", minBytes = 1_000L)

    // SenseVoice Multilingual (locked to Korean)
    val SV_MODEL = Spec("sensevoice-int8.onnx", "$SENSEVOICE_ASR/model.int8.onnx", minBytes = 100_000_000L)
    val SV_TOKENS = Spec("sensevoice-tokens.txt", "$SENSEVOICE_ASR/tokens.txt", minBytes = 50_000L)

    // Whisper Small (multilingual int8, ~375 MB)
    val WHISPER_SMALL_ENC = Spec("whisper-small-encoder.int8.onnx", "$WHISPER_SMALL_ASR/small-encoder.int8.onnx", minBytes = 80_000_000L)
    val WHISPER_SMALL_DEC = Spec("whisper-small-decoder.int8.onnx", "$WHISPER_SMALL_ASR/small-decoder.int8.onnx", minBytes = 150_000_000L)
    val WHISPER_SMALL_TOKENS = Spec("whisper-small-tokens.txt", "$WHISPER_SMALL_ASR/small-tokens.txt", minBytes = 500_000L)

    // Whisper Large-v3-Turbo (multilingual int8, ~1.03 GB, 128 mel bins)
    val WHISPER_TURBO_ENC = Spec("whisper-turbo-encoder.int8.onnx", "$WHISPER_TURBO_ASR/turbo-encoder.int8.onnx", minBytes = 500_000_000L)
    val WHISPER_TURBO_DEC = Spec("whisper-turbo-decoder.int8.onnx", "$WHISPER_TURBO_ASR/turbo-decoder.int8.onnx", minBytes = 250_000_000L)
    val WHISPER_TURBO_TOKENS = Spec("whisper-turbo-tokens.txt", "$WHISPER_TURBO_ASR/turbo-tokens.txt", minBytes = 500_000L)

    // Qwen3-ASR 0.6B (int8, ~941 MB, 128 mel bins)
    val QWEN3_CONV = Spec("qwen3-asr/conv_frontend.onnx", "$QWEN3_ASR_BASE/conv_frontend.onnx", minBytes = 20_000_000L)
    val QWEN3_ENC = Spec("qwen3-asr/encoder.int8.onnx", "$QWEN3_ASR_BASE/encoder.int8.onnx", minBytes = 100_000_000L)
    val QWEN3_DEC = Spec("qwen3-asr/decoder.int8.onnx", "$QWEN3_ASR_BASE/decoder.int8.onnx", minBytes = 500_000_000L)
    val QWEN3_VOCAB = Spec("qwen3-asr/tokenizer/vocab.json", "$QWEN3_ASR_BASE/tokenizer/vocab.json", minBytes = 1_000_000L)
    val QWEN3_MERGES = Spec("qwen3-asr/tokenizer/merges.txt", "$QWEN3_ASR_BASE/tokenizer/merges.txt", minBytes = 500_000L)
    val QWEN3_TOK_CFG = Spec("qwen3-asr/tokenizer/tokenizer_config.json", "$QWEN3_ASR_BASE/tokenizer/tokenizer_config.json", minBytes = 1_000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _downloadState = MutableStateFlow(DownloadUiState())
    val downloadState: StateFlow<DownloadUiState> = _downloadState
    private val _installedModels = MutableStateFlow<Set<SttModel>>(emptySet())
    val installedModels: StateFlow<Set<SttModel>> = _installedModels
    private val _installedSizes = MutableStateFlow<Map<SttModel, Long>>(emptyMap())
    val installedSizes: StateFlow<Map<SttModel, Long>> = _installedSizes
    private val _denoiserSizes = MutableStateFlow<Map<DenoiserMode, Long>>(emptyMap())
    val denoiserSizes: StateFlow<Map<DenoiserMode, Long>> = _denoiserSizes
    private var activeJob: Job? = null

    fun denoiserSpecFor(mode: DenoiserMode): Spec? = when (mode) {
        DenoiserMode.OFF -> null
        DenoiserMode.GTCRN -> GTCRN
        DenoiserMode.DPDFNET4 -> DPDFNET4
    }

    fun denoiserReady(context: Context, mode: DenoiserMode): Boolean {
        val spec = denoiserSpecFor(mode) ?: return true
        return File(dir(context), spec.file).length() >= spec.minBytes
    }

    fun asrOnlySpecsFor(model: SttModel): List<Spec> = when (model) {
        SttModel.ANDROID_BUILTIN -> emptyList()
        SttModel.QWEN3_ASR -> listOf(QWEN3_CONV, QWEN3_ENC, QWEN3_DEC, QWEN3_VOCAB, QWEN3_MERGES, QWEN3_TOK_CFG)
        SttModel.WHISPER_TURBO -> listOf(WHISPER_TURBO_ENC, WHISPER_TURBO_DEC, WHISPER_TURBO_TOKENS)
        SttModel.WHISPER_SMALL -> listOf(WHISPER_SMALL_ENC, WHISPER_SMALL_DEC, WHISPER_SMALL_TOKENS)
        SttModel.SENSEVOICE -> listOf(SV_MODEL, SV_TOKENS)
        SttModel.ZIPFORMER_KO -> listOf(ENCODER, DECODER, JOINER, TOKENS)
    }

    fun specsFor(model: SttModel): List<Spec> = when (model) {
        SttModel.ANDROID_BUILTIN -> emptyList()
        else -> listOf(VAD, SPEAKER) + asrOnlySpecsFor(model)
    }

    /** Returns the best installed ONNX STT model (for media/YouTube capture when ANDROID_BUILTIN is selected). */
    fun bestInstalledOnnxModel(context: Context): SttModel? {
        val preferred = listOf(SttModel.WHISPER_TURBO, SttModel.WHISPER_SMALL, SttModel.SENSEVOICE, SttModel.QWEN3_ASR, SttModel.ZIPFORMER_KO)
        return preferred.firstOrNull { ready(context, it) }
    }

    fun qwen3TokenizerDir(context: Context): String = File(dir(context), "qwen3-asr/tokenizer").absolutePath

    fun voiceEnrollReady(context: Context): Boolean =
        listOf(VAD, SPEAKER).all { spec -> File(dir(context), spec.file).length() >= spec.minBytes }

    fun gtcrnReady(context: Context): Boolean = denoiserReady(context, DenoiserMode.GTCRN)

    fun path(context: Context, spec: Spec): String = File(dir(context), spec.file).absolutePath

    fun ready(context: Context, model: SttModel = Settings(context).sttModel): Boolean =
        specsFor(model).all { spec -> File(dir(context), spec.file).length() >= spec.minBytes }

    fun sizeBytes(context: Context, model: SttModel): Long =
        asrOnlySpecsFor(model).sumOf { spec -> File(dir(context), spec.file).takeIf { it.isFile }?.length() ?: 0L }

    fun refreshInstalled(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            val installed = HashSet<SttModel>()
            val sizes = LinkedHashMap<SttModel, Long>()
            for (m in SttModel.entries) {
                val sz = sizeBytes(appContext, m)
                if (ready(appContext, m)) {
                    installed.add(m)
                }
                if (sz > 0L) {
                    sizes[m] = sz
                }
            }
            val dnSizes = LinkedHashMap<DenoiserMode, Long>()
            for (dm in listOf(DenoiserMode.GTCRN, DenoiserMode.DPDFNET4)) {
                val spec = denoiserSpecFor(dm) ?: continue
                val f = File(dir(appContext), spec.file)
                if (f.isFile && f.length() >= spec.minBytes) {
                    dnSizes[dm] = f.length()
                }
            }
            _installedModels.value = installed
            _installedSizes.value = sizes
            _denoiserSizes.value = dnSizes
        }
    }

    /** Deletes a downloaded STT model's files and returns bytes freed. */
    fun deleteAsrFiles(context: Context, model: SttModel): Long {
        val appContext = context.applicationContext
        var freed = 0L
        asrOnlySpecsFor(model).forEach { spec ->
            val f = File(dir(appContext), spec.file)
            if (f.exists()) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        if (model == SttModel.QWEN3_ASR) {
            File(dir(appContext), "qwen3-asr").deleteRecursively()
        }
        refreshInstalled(appContext)
        return freed
    }

    fun deleteDenoiser(context: Context, mode: DenoiserMode): Long {
        val spec = denoiserSpecFor(mode) ?: return 0L
        val f = File(dir(context), spec.file)
        val len = if (f.exists()) f.length() else 0L
        val deleted = f.delete()
        refreshInstalled(context)
        return if (deleted) len else 0L
    }

    fun downloadDenoiser(context: Context, mode: DenoiserMode, onReady: () -> Unit = {}) {
        val spec = denoiserSpecFor(mode) ?: return
        if (_downloadState.value.inProgress) return
        val appContext = context.applicationContext
        _downloadState.value = DownloadUiState(inProgress = true, currentFile = spec.file)
        activeJob = scope.launch {
            try {
                dir(appContext).mkdirs()
                val target = File(dir(appContext), spec.file)
                if (target.length() < spec.minBytes) {
                    downloadFile(spec.url, target, spec.minBytes) { p, doneMb, totalMb ->
                        _downloadState.value = DownloadUiState(
                            inProgress = true,
                            currentFile = spec.file,
                            progress = p,
                            downloadedMb = doneMb,
                            totalMb = totalMb,
                        )
                    }
                }
                _downloadState.value = DownloadUiState(inProgress = false)
                refreshInstalled(appContext)
                withContext(Dispatchers.Main) { onReady() }
            } catch (e: CancellationException) {
                _downloadState.value = DownloadUiState(inProgress = false)
                throw e
            } catch (e: Exception) {
                _downloadState.value = DownloadUiState(
                    inProgress = false,
                    error = "AI 노이즈 제거 모델 다운로드 실패: ${e.message ?: e.toString()}",
                )
            }
        }
    }

    /** Process-scoped download so switching tabs never cancels STT model downloads. */
    fun startDownload(context: Context, model: SttModel) {
        if (_downloadState.value.inProgress) return
        val appContext = context.applicationContext
        _downloadState.value = DownloadUiState(inProgress = true, targetModel = model, currentFile = "")
        activeJob = scope.launch {
            try {
                downloadFor(appContext, model) { name, p, doneMb, totalMb ->
                    _downloadState.value = DownloadUiState(
                        inProgress = true,
                        targetModel = model,
                        currentFile = name,
                        progress = p,
                        downloadedMb = doneMb,
                        totalMb = totalMb,
                    )
                }
                _downloadState.value = DownloadUiState(inProgress = false)
                refreshInstalled(appContext)
            } catch (e: CancellationException) {
                _downloadState.value = DownloadUiState(inProgress = false)
                throw e
            } catch (e: Exception) {
                _downloadState.value = DownloadUiState(
                    inProgress = false,
                    error = "음성 모델 다운로드 실패: ${e.message ?: e.toString()}",
                )
            }
        }
    }

    fun cancelDownload() {
        activeJob?.cancel()
        activeJob = null
    }

    private suspend fun downloadFor(
        context: Context,
        model: SttModel,
        onProgress: (String, Float, Float, Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        dir(context).mkdirs()
        for (spec in specsFor(model)) {
            currentCoroutineContext().ensureActive()
            val target = File(dir(context), spec.file)
            target.parentFile?.mkdirs()
            if (target.length() >= spec.minBytes) continue
            onProgress(spec.file, 0f, 0f, 0f)
            downloadFile(spec.url, target, spec.minBytes) { p, doneMb, totalMb ->
                onProgress(spec.file, p, doneMb, totalMb)
            }
        }
    }

    private fun dir(context: Context) = File(context.applicationContext.filesDir, "models")

    internal suspend fun downloadFile(
        url: String,
        target: File,
        minBytes: Long,
        onProgress: (Float, Float, Float) -> Unit,
    ) {
        val part = File(target.path + ".part")
        var conn: HttpURLConnection? = null
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { conn?.disconnect() }
        }
        try {
            conn = openFollowingRedirects(url)
            val activeConn = conn
            val code = activeConn.responseCode
            if (code !in 200..299) throw IOException("${target.name}: HTTP $code")
            val total = activeConn.contentLengthLong
            val totalMb = if (total > 0) total / (1024f * 1024f) else 0f
            var done = 0L
            var lastEmit = 0L
            activeConn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120 || done == total) {
                            lastEmit = now
                            val progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                            onProgress(progress, done / (1024f * 1024f), totalMb)
                        }
                    }
                }
            }
            if (total > 0 && done != total) {
                throw IOException("${target.name}: 다운로드 불완전 ($done / $total bytes)")
            }
            if (done < minBytes) {
                throw IOException("${target.name}: 파일 크기가 예상보다 작습니다 ($done bytes)")
            }
            if (target.exists() && !target.delete()) {
                throw IOException("${target.name}: 기존 파일 삭제 실패")
            }
            if (!part.renameTo(target)) throw IOException("${target.name}: 파일 이동 실패")
        } finally {
            cancelHandle?.dispose()
            conn?.disconnect()
            if (part.exists()) part.delete()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var current = URL(initialUrl)
        repeat(MAX_REDIRECTS) {
            val conn = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "EchoLingo-Android/0.1")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("리다이렉트 위치가 비어 있습니다 (HTTP $code)")
                current = URL(current, location)
            } else {
                return conn
            }
        }
        throw IOException("리다이렉트가 너무 많습니다: $initialUrl")
    }
}
