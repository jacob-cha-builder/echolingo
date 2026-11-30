package com.jacob.echolingo.speech

import android.content.Context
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
    SENSEVOICE(
        id = "sensevoice",
        label = "SenseVoice 한·영 혼용 (추천)",
        description = "한국어·영어·외래어 인식 우수, 구어체/잡음에 강함",
        sizeHint = "약 260MB",
    ),
    ZIPFORMER_KO(
        id = "zipformer_ko",
        label = "Zipformer 한국어 (가벼움)",
        description = "가장 가볍고 배터리 소모가 적음 (한국어 전용)",
        sizeHint = "약 110MB",
    );

    companion object {
        fun fromId(id: String?): SttModel = entries.firstOrNull { it.id == id } ?: ZIPFORMER_KO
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

    // Zipformer Korean
    val ENCODER = Spec("ko-encoder.int8.onnx", "$KOREAN_ASR/encoder-epoch-99-avg-1.int8.onnx", minBytes = 10_000_000L)
    val DECODER = Spec("ko-decoder.int8.onnx", "$KOREAN_ASR/decoder-epoch-99-avg-1.int8.onnx", minBytes = 100_000L)
    val JOINER = Spec("ko-joiner.int8.onnx", "$KOREAN_ASR/joiner-epoch-99-avg-1.int8.onnx", minBytes = 100_000L)
    val TOKENS = Spec("ko-tokens.txt", "$KOREAN_ASR/tokens.txt", minBytes = 1_000L)

    // SenseVoice Multilingual (Korean + English + etc.)
    val SV_MODEL = Spec("sensevoice-int8.onnx", "$SENSEVOICE_ASR/model.int8.onnx", minBytes = 100_000_000L)
    val SV_TOKENS = Spec("sensevoice-tokens.txt", "$SENSEVOICE_ASR/tokens.txt", minBytes = 50_000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _downloadState = MutableStateFlow(DownloadUiState())
    val downloadState: StateFlow<DownloadUiState> = _downloadState
    private val _installedModels = MutableStateFlow<Set<SttModel>>(emptySet())
    val installedModels: StateFlow<Set<SttModel>> = _installedModels
    private var activeJob: Job? = null

    fun specsFor(model: SttModel): List<Spec> = when (model) {
        SttModel.ZIPFORMER_KO -> listOf(VAD, SPEAKER, ENCODER, DECODER, JOINER, TOKENS)
        SttModel.SENSEVOICE -> listOf(VAD, SPEAKER, SV_MODEL, SV_TOKENS)
    }

    fun path(context: Context, spec: Spec): String = File(dir(context), spec.file).absolutePath

    fun ready(context: Context, model: SttModel = Settings(context).sttModel): Boolean =
        specsFor(model).all { spec -> File(dir(context), spec.file).length() >= spec.minBytes }

    fun refreshInstalled(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            _installedModels.value = SttModel.entries.filterTo(HashSet()) { ready(appContext, it) }
        }
    }

    fun deleteAsrFiles(context: Context, model: SttModel) {
        val toDelete = when (model) {
            SttModel.ZIPFORMER_KO -> listOf(ENCODER, DECODER, JOINER, TOKENS)
            SttModel.SENSEVOICE -> listOf(SV_MODEL, SV_TOKENS)
        }
        toDelete.forEach { File(dir(context), it.file).delete() }
        refreshInstalled(context)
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
