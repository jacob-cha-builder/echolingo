package com.jacob.echolingo.llm

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.jacob.echolingo.speech.Models
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class LlmProvider(val id: String, val label: String) {
    GEMINI_API("gemini_api", "Gemini API (클라우드)"),
    LOCAL_LITERT("local_litert", "온디바이스 로컬 (LiteRT-LM)");

    companion object {
        fun fromId(id: String?): LlmProvider = entries.firstOrNull { it.id == id } ?: GEMINI_API
    }
}

data class LocalLlmPreset(
    val id: String,
    val displayName: String,
    val description: String,
    val repo: String,
    val fileName: String,
    val sizeHint: String,
    val minBytes: Long,
) {
    val downloadUrl: String get() = "https://huggingface.co/$repo/resolve/main/$fileName"
}

data class LlmDownloadUiState(
    val inProgress: Boolean = false,
    val targetId: String? = null,
    val progress: Float = 0f,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 0f,
    val error: String? = null,
)

object LocalLlmModels {
    const val DEFAULT_ID = "gemma4_e2b"

    val PRESETS: List<LocalLlmPreset> = listOf(
        LocalLlmPreset(
            id = "gemma4_e2b",
            displayName = "Gemma 4 E2B (추천)",
            description = "구글 최신 온디바이스 모델 · GPU/CPU 지원",
            repo = "litert-community/gemma-4-E2B-it-litert-lm",
            fileName = "gemma-4-E2B-it.litertlm",
            sizeHint = "약 2.6GB",
            minBytes = 500_000_000L,
        ),
        LocalLlmPreset(
            id = "qwen3_1_7b",
            displayName = "Qwen3 1.7B (가벼움)",
            description = "가볍고 한국어/JSON 처리 우수 · 저용량",
            repo = "litert-community/Qwen3-1.7B",
            fileName = "Qwen3_1.7B.litertlm",
            sizeHint = "약 1.2GB",
            minBytes = 300_000_000L,
        ),
        LocalLlmPreset(
            id = "qwen3_4b",
            displayName = "Qwen3 4B (고품질)",
            description = "한국어 뉘앙스·영어 패턴 품질 우수 (RAM 8GB+)",
            repo = "litert-community/Qwen3-4B",
            fileName = "qwen3_4b_mixed_int4.litertlm",
            sizeHint = "약 2.5GB",
            minBytes = 500_000_000L,
        ),
        LocalLlmPreset(
            id = "gemma4_e4b",
            displayName = "Gemma 4 E4B (최고품질)",
            description = "고성능 온디바이스 모델 (RAM 12GB+ 권장)",
            repo = "litert-community/gemma-4-E4B-it-litert-lm",
            fileName = "gemma-4-E4B-it.litertlm",
            sizeHint = "약 3.7GB",
            minBytes = 1_000_000_000L,
        ),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _downloadState = MutableStateFlow(LlmDownloadUiState())
    val downloadState: StateFlow<LlmDownloadUiState> = _downloadState
    private var activeJob: Job? = null

    fun presetById(id: String): LocalLlmPreset = PRESETS.firstOrNull { it.id == id } ?: PRESETS.first()

    fun dir(context: Context): File = File(context.applicationContext.filesDir, "llm_models")

    fun fileFor(context: Context, id: String): File {
        val preset = presetById(id)
        return File(dir(context), preset.fileName)
    }

    fun ready(context: Context, id: String): Boolean {
        val preset = presetById(id)
        return fileFor(context, id).length() >= preset.minBytes
    }

    fun delete(context: Context, id: String) {
        LocalLlmEngine.unloadIfMatching(fileFor(context, id).absolutePath)
        fileFor(context, id).delete()
    }

    fun startDownload(context: Context, preset: LocalLlmPreset) {
        if (_downloadState.value.inProgress) return
        val appContext = context.applicationContext
        _downloadState.value = LlmDownloadUiState(inProgress = true, targetId = preset.id)
        activeJob = scope.launch {
            try {
                dir(appContext).mkdirs()
                val target = File(dir(appContext), preset.fileName)
                Models.downloadFile(preset.downloadUrl, target, preset.minBytes) { p, doneMb, totalMb ->
                    _downloadState.value = LlmDownloadUiState(
                        inProgress = true,
                        targetId = preset.id,
                        progress = p,
                        downloadedMb = doneMb,
                        totalMb = totalMb,
                    )
                }
                _downloadState.value = LlmDownloadUiState(inProgress = false)
            } catch (e: CancellationException) {
                _downloadState.value = LlmDownloadUiState(inProgress = false)
                throw e
            } catch (e: Exception) {
                _downloadState.value = LlmDownloadUiState(
                    inProgress = false,
                    error = "로컬 LLM 다운로드 실패: ${e.message ?: e.toString()}",
                )
            }
        }
    }

    fun cancelDownload() {
        activeJob?.cancel()
        activeJob = null
    }
}

object LocalLlmEngine {
    private val lock = Mutex()
    private var cachedEngine: Engine? = null
    private var cachedPath: String? = null
    private var cachedGpu: Boolean = false
    private val THINK_BLOCK_REGEX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)

    suspend fun complete(
        context: Context,
        modelId: String,
        preferGpu: Boolean,
        system: String,
        user: String,
        json: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val preset = LocalLlmModels.presetById(modelId)
        val modelFile = LocalLlmModels.fileFor(context, preset.id)
        require(modelFile.length() >= preset.minBytes) {
            "로컬 모델(${preset.displayName})이 아직 내려받아지지 않았어요. 수집 탭에서 먼저 다운로드하세요."
        }

        lock.withLock {
            val engine = getOrInitEngine(context.applicationContext, modelFile.absolutePath, preferGpu)
            val fullSystem = if (json) {
                "$system\nIMPORTANT: Output valid raw JSON only. Do not wrap in explanations or thinking tags."
            } else {
                system
            }
            val conversationConfig = ConversationConfig(
                systemInstruction = Contents.of(fullSystem),
                samplerConfig = SamplerConfig(
                    topK = 40,
                    topP = 0.9,
                    temperature = if (json) 0.3 else 0.6,
                ),
                maxOutputToken = 2048,
            )
            engine.createConversation(conversationConfig).use { conversation ->
                val reply = conversation.sendMessage(user)
                val rawText = reply.contents.contents
                    .filterIsInstance<Content.Text>()
                    .joinToString("") { it.text }
                    .ifBlank { reply.toString() }
                val cleaned = rawText
                    .replace(THINK_BLOCK_REGEX, "")
                    .trim()
                check(cleaned.isNotBlank()) { "로컬 모델 응답이 비어 있어요" }
                cleaned
            }
        }
    }

    private fun getOrInitEngine(appContext: Context, path: String, preferGpu: Boolean): Engine {
        val current = cachedEngine
        if (current != null && cachedPath == path && cachedGpu == preferGpu && current.isInitialized()) {
            return current
        }
        closeLocked()

        val cacheDir = File(appContext.cacheDir, "litert_lm").apply { mkdirs() }.absolutePath

        if (preferGpu) {
            val gpuResult = runCatching {
                val cfg = EngineConfig(
                    modelPath = path,
                    backend = Backend.GPU(),
                    maxNumTokens = 4096,
                    cacheDir = cacheDir,
                )
                Engine(cfg).apply { initialize() }
            }
            gpuResult.getOrNull()?.let { engine ->
                cachedEngine = engine
                cachedPath = path
                cachedGpu = true
                return engine
            }
        }

        val cpuCfg = EngineConfig(
            modelPath = path,
            backend = Backend.CPU(),
            maxNumTokens = 4096,
            cacheDir = cacheDir,
        )
        val engine = Engine(cpuCfg).apply { initialize() }
        cachedEngine = engine
        cachedPath = path
        cachedGpu = false
        return engine
    }

    fun unload() {
        if (lock.tryLock()) {
            try {
                closeLocked()
            } finally {
                lock.unlock()
            }
        }
    }

    fun unloadIfMatching(path: String) {
        if (cachedPath == path) unload()
    }

    private fun closeLocked() {
        runCatching { cachedEngine?.close() }
        cachedEngine = null
        cachedPath = null
        cachedGpu = false
    }
}
