package com.jacob.echolingo.llm

import android.app.ActivityManager
import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.speech.Models
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class LocalLlmPreset(
    val id: String,
    val displayName: String,
    val description: String,
    val repo: String,
    val fileName: String,
    val sizeHint: String,
    val minBytes: Long,
    val isQwen3: Boolean = false,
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
    const val DEFAULT_ID = "qwen3_4b"

    val PRESETS: List<LocalLlmPreset> = listOf(
        LocalLlmPreset(
            id = "qwen3_4b",
            displayName = "Qwen3 4B (추천 · 한국어/미국식 영어 최상)",
            description = "Gemma 4 E2B와 비슷한 용량(2.5GB)에 텍스트 4B 풀성능 · 한국어 복원·자연스러운 영어 문법 최강 (RAM 8GB+)",
            repo = "litert-community/Qwen3-4B",
            fileName = "qwen3_4b_mixed_int4.litertlm",
            sizeHint = "약 2.5GB",
            minBytes = 500_000_000L,
            isQwen3 = true,
        ),
        LocalLlmPreset(
            id = "gemma4_e4b",
            displayName = "Gemma 4 E4B (최고품질 · 발음 코칭 지원)",
            description = "구글 고성능 멀티모달 모델 · 영어 품질 우수 + 오디오 직접 발음 코칭 지원 (RAM 12GB+ 권장)",
            repo = "litert-community/gemma-4-E4B-it-litert-lm",
            fileName = "gemma-4-E4B-it.litertlm",
            sizeHint = "약 3.7GB",
            minBytes = 1_000_000_000L,
        ),
        LocalLlmPreset(
            id = "gemma4_e2b",
            displayName = "Gemma 4 E2B (경량 · 발음 코칭 지원)",
            description = "오디오 직접 발음 코칭 지원 · 단, 순수 텍스트 품질은 Qwen3 4B / Gemma 4 E4B가 더 높습니다",
            repo = "litert-community/gemma-4-E2B-it-litert-lm",
            fileName = "gemma-4-E2B-it.litertlm",
            sizeHint = "약 2.6GB",
            minBytes = 500_000_000L,
        ),
        LocalLlmPreset(
            id = "qwen3_1_7b",
            displayName = "Qwen3 1.7B (초경량 · 저사양용)",
            description = "가장 가볍고 빠름 (1.2GB) · RAM 6GB 기기용",
            repo = "litert-community/Qwen3-1.7B",
            fileName = "Qwen3_1.7B.litertlm",
            sizeHint = "약 1.2GB",
            minBytes = 300_000_000L,
            isQwen3 = true,
        ),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _downloadState = MutableStateFlow(LlmDownloadUiState())
    val downloadState: StateFlow<LlmDownloadUiState> = _downloadState

    private val _installedIds = MutableStateFlow<Set<String>>(emptySet())
    val installedIds: StateFlow<Set<String>> = _installedIds
    private val _installedSizes = MutableStateFlow<Map<String, Long>>(emptyMap())
    val installedSizes: StateFlow<Map<String, Long>> = _installedSizes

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

    /** Refreshes installed preset set & exact disk sizes off the main thread. */
    fun refreshInstalled(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            val found = HashSet<String>()
            val sizes = LinkedHashMap<String, Long>()
            for (preset in PRESETS) {
                val len = fileFor(appContext, preset.id).takeIf { it.isFile }?.length() ?: 0L
                if (len >= preset.minBytes) found.add(preset.id)
                if (len > 0L) sizes[preset.id] = len
            }
            _installedIds.value = found
            _installedSizes.value = sizes
        }
    }

    /** Returns false if the model is currently downloading or actively running inference. */
    fun delete(context: Context, id: String): Boolean {
        val state = _downloadState.value
        if (state.inProgress && state.targetId == id) return false
        val file = fileFor(context, id)
        if (!LocalLlmEngine.unloadIfMatching(file.absolutePath)) return false
        val ok = !file.exists() || file.delete()
        refreshInstalled(context)
        return ok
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
                refreshInstalled(appContext)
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
    // 2048 tokens safely fits multi-sentence Korean lecture contexts + 2-sentence storytelling mini-lecture JSON.
    private const val MAX_NUM_TOKENS = 2048
    private const val IDLE_UNLOAD_MS = 90_000L
    private const val MIN_AVAIL_MEM_BYTES = 1_100L * 1024L * 1024L

    private val lock = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleJob: Job? = null

    private var cachedEngine: Engine? = null
    private var cachedPath: String? = null
    private var cachedRequestedGpu: Boolean = false
    private var cachedAudioEnabled: Boolean = false
    private var activeGpu: Boolean = false
    @Volatile
    private var gpuFailedThisSession: Boolean = false
    @Volatile
    private var pendingUnload: Boolean = false

    private val _busyStatus = MutableStateFlow<String?>(null)
    val busyStatus: StateFlow<String?> = _busyStatus

    private val THINK_BLOCK_REGEX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val UNCLOSED_THINK_REGEX = Regex("""<think>[\s\S]*$""", RegexOption.IGNORE_CASE)

    suspend fun complete(
        context: Context,
        modelId: String,
        preferGpu: Boolean,
        system: String,
        user: String,
        json: Boolean = false,
        maxOutputTokens: Int = 384,
    ): String = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val preset = LocalLlmModels.presetById(modelId)
        val modelFile = LocalLlmModels.fileFor(appContext, preset.id)
        require(modelFile.length() >= preset.minBytes) {
            "로컬 모델(${preset.displayName})을 수집 탭에서 먼저 다운로드하세요."
        }

        idleJob?.cancel()
        lock.withLock {
            pendingUnload = false
            try {
                val needLoad = cachedEngine == null || cachedPath != modelFile.absolutePath || cachedAudioEnabled
                if (needLoad) {
                    _busyStatus.value = "${preset.displayName} 모델 불러오는 중…"
                }
                val engine = getOrInitEngine(appContext, modelFile.absolutePath, preferGpu, needAudio = false)
                _busyStatus.value = "로컬 AI 생성 중…"
                val fullSystem = if (json) {
                    "$system\nIMPORTANT: Output valid raw JSON only. No markdown fences or extra text."
                } else {
                    system
                }
                val effectiveUser = if (preset.isQwen3) "/no_think\n$user" else user
                val conversationConfig = ConversationConfig(
                    systemInstruction = Contents.of(fullSystem),
                    samplerConfig = SamplerConfig(
                        topK = 20,
                        topP = 0.9,
                        temperature = if (json) 0.15 else 0.5,
                    ),
                    maxOutputToken = maxOutputTokens,
                )
                engine.createConversation(conversationConfig).use { conversation ->
                    val reply = conversation.sendMessage(effectiveUser)
                    val rawText = reply.contents.contents
                        .filterIsInstance<Content.Text>()
                        .joinToString("") { it.text }
                        .ifBlank { reply.toString() }
                    val cleaned = rawText
                        .replace(THINK_BLOCK_REGEX, "")
                        .replace(UNCLOSED_THINK_REGEX, "")
                        .trim()
                    check(cleaned.isNotBlank()) { "로컬 모델 응답이 비어 있어요" }
                    cleaned
                }
            } finally {
                _busyStatus.value = null
                if (pendingUnload) {
                    pendingUnload = false
                    closeLocked()
                } else {
                    scheduleIdleUnload()
                }
            }
        }
    }

    /**
     * Multimodal audio coaching using Gemma 4's built-in audio encoder (Content.AudioBytes).
     * Audio stays strictly in memory and is never persisted to disk.
     */
    suspend fun completeWithAudio(
        context: Context,
        modelId: String,
        preferGpu: Boolean,
        system: String,
        user: String,
        wavBytes: ByteArray,
        maxOutputTokens: Int = 320,
    ): String = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val preset = LocalLlmModels.presetById(modelId)
        require(!preset.isQwen3) {
            "직접 오디오 발음 코칭은 Gemma 4 모델(E2B 또는 E4B)을 선택·설치해야 사용할 수 있어요."
        }
        val modelFile = LocalLlmModels.fileFor(appContext, preset.id)
        require(modelFile.length() >= preset.minBytes) {
            "로컬 모델(${preset.displayName})을 수집 탭에서 먼저 다운로드하세요."
        }

        idleJob?.cancel()
        lock.withLock {
            pendingUnload = false
            try {
                val needLoad = cachedEngine == null || cachedPath != modelFile.absolutePath || !cachedAudioEnabled
                if (needLoad) {
                    _busyStatus.value = "${preset.displayName} 오디오 엔진 불러오는 중…"
                }
                val engine = getOrInitEngine(appContext, modelFile.absolutePath, preferGpu, needAudio = true)
                _busyStatus.value = "Gemma 4가 내 영어 발음을 직접 분석 중…"
                val conversationConfig = ConversationConfig(
                    systemInstruction = Contents.of(system),
                    samplerConfig = SamplerConfig(
                        topK = 20,
                        topP = 0.9,
                        temperature = 0.4,
                    ),
                    maxOutputToken = maxOutputTokens,
                )
                engine.createConversation(conversationConfig).use { conversation ->
                    val reply = conversation.sendMessage(
                        Contents.of(
                            Content.AudioBytes(wavBytes),
                            Content.Text(user),
                        ),
                    )
                    val rawText = reply.contents.contents
                        .filterIsInstance<Content.Text>()
                        .joinToString("") { it.text }
                        .ifBlank { reply.toString() }
                    val cleaned = rawText
                        .replace(THINK_BLOCK_REGEX, "")
                        .replace(UNCLOSED_THINK_REGEX, "")
                        .trim()
                    check(cleaned.isNotBlank()) { "로컬 모델 응답이 비어 있어요" }
                    cleaned
                }
            } finally {
                _busyStatus.value = null
                if (pendingUnload) {
                    pendingUnload = false
                    closeLocked()
                } else {
                    scheduleIdleUnload()
                }
            }
        }
    }

    private fun getOrInitEngine(appContext: Context, path: String, preferGpu: Boolean, needAudio: Boolean): Engine {
        val settings = Settings(appContext)
        if (settings.gpuInitInProgress) {
            settings.gpuInitInProgress = false
            settings.gpuDisabledByCrash = true
            gpuFailedThisSession = true
        }
        val effectiveWantGpu = preferGpu && !gpuFailedThisSession && !settings.gpuDisabledByCrash

        val current = cachedEngine
        if (current != null &&
            cachedPath == path &&
            cachedRequestedGpu == effectiveWantGpu &&
            cachedAudioEnabled == needAudio &&
            current.isInitialized()
        ) {
            return current
        }
        closeLocked()
        ensureEnoughMemory(appContext)

        val cacheDir = File(appContext.cacheDir, "litert_lm").apply { mkdirs() }.absolutePath
        val audioBackend = if (needAudio) Backend.CPU() else null

        if (effectiveWantGpu) {
            var gpuEngine: Engine? = null
            settings.gpuInitInProgress = true
            val gpuOk = try {
                val cfg = EngineConfig(
                    modelPath = path,
                    backend = Backend.GPU(),
                    audioBackend = audioBackend,
                    maxNumTokens = MAX_NUM_TOKENS,
                    cacheDir = cacheDir,
                )
                gpuEngine = Engine(cfg).apply { initialize() }
                true
            } catch (_: Throwable) {
                runCatching { gpuEngine?.close() }
                gpuEngine = null
                gpuFailedThisSession = true
                false
            } finally {
                settings.gpuInitInProgress = false
            }
            if (gpuOk && gpuEngine != null) {
                cachedEngine = gpuEngine
                cachedPath = path
                cachedRequestedGpu = true
                cachedAudioEnabled = needAudio
                activeGpu = true
                return gpuEngine
            }
        }

        val cpuCfg = EngineConfig(
            modelPath = path,
            backend = Backend.CPU(),
            audioBackend = audioBackend,
            maxNumTokens = MAX_NUM_TOKENS,
            cacheDir = cacheDir,
        )
        var cpuEngine: Engine? = null
        try {
            cpuEngine = Engine(cpuCfg).apply { initialize() }
        } catch (t: Throwable) {
            runCatching { cpuEngine?.close() }
            throw t
        }
        cachedEngine = cpuEngine
        cachedPath = path
        cachedRequestedGpu = false
        cachedAudioEnabled = needAudio
        activeGpu = false
        return cpuEngine
    }

    private fun ensureEnoughMemory(appContext: Context) {
        val am = appContext.getSystemService(ActivityManager::class.java) ?: return
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        if (memInfo.lowMemory || memInfo.availMem < MIN_AVAIL_MEM_BYTES) {
            val availMb = memInfo.availMem / (1024L * 1024L)
            throw IllegalStateException(
                "기기 여유 메모리가 부족합니다 (${availMb}MB). 다른 앱을 닫거나 Qwen3 1.7B를 사용해 보세요.",
            )
        }
    }

    private fun scheduleIdleUnload() {
        idleJob?.cancel()
        idleJob = idleScope.launch {
            delay(IDLE_UNLOAD_MS)
            lock.withLock { closeLocked() }
        }
    }

    fun unload(): Boolean {
        idleJob?.cancel()
        if (lock.tryLock()) {
            try {
                closeLocked()
                pendingUnload = false
                return true
            } finally {
                lock.unlock()
            }
        }
        pendingUnload = true
        return false
    }

    fun unloadIfMatching(path: String): Boolean {
        if (cachedPath != path) return true
        return unload()
    }

    private fun closeLocked() {
        runCatching { cachedEngine?.close() }
        cachedEngine = null
        cachedPath = null
        cachedRequestedGpu = false
        cachedAudioEnabled = false
        activeGpu = false
    }
}
