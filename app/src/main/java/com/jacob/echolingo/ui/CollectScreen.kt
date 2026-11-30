package com.jacob.echolingo.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.jacob.echolingo.capture.CaptureService
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Source
import com.jacob.echolingo.llm.GeminiClient
import com.jacob.echolingo.llm.GeminiModel
import com.jacob.echolingo.llm.LlmProvider
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.llm.LocalLlmModels
import com.jacob.echolingo.llm.LocalLlmPreset
import com.jacob.echolingo.speech.Models
import com.jacob.echolingo.speech.SttModel
import com.jacob.echolingo.speech.VoiceEnrollment
import com.jacob.echolingo.update.AppUpdater
import com.jacob.echolingo.work.PatternWorker
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd HH:mm")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectScreen(db: AppDatabase, settings: Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by CaptureService.running.collectAsStateWithLifecycle()
    val micActive by CaptureService.micActive.collectAsStateWithLifecycle()
    val mediaActive by CaptureService.mediaActive.collectAsStateWithLifecycle()
    val status by CaptureService.status.collectAsStateWithLifecycle()
    val debugInfo by CaptureService.debugInfo.collectAsStateWithLifecycle()
    val micLevel by CaptureService.micLevel.collectAsStateWithLifecycle()
    val mediaLevel by CaptureService.mediaLevel.collectAsStateWithLifecycle()
    val sttDownload by Models.downloadState.collectAsStateWithLifecycle()
    val llmDownload by LocalLlmModels.downloadState.collectAsStateWithLifecycle()
    val updateState by AppUpdater.state.collectAsStateWithLifecycle()
    val enrollState by VoiceEnrollment.state.collectAsStateWithLifecycle()
    val pending by db.utterances().unprocessedCount().collectAsStateWithLifecycle(0)
    val recent by db.utterances().recent().collectAsStateWithLifecycle(emptyList())
    val nowWork by WorkManager.getInstance(context)
        .getWorkInfosForUniqueWorkFlow(PatternWorker.NOW_WORK)
        .collectAsStateWithLifecycle(emptyList())

    var sttModel by remember { mutableStateOf(settings.sttModel) }
    var sttRefreshTick by remember { mutableIntStateOf(0) }
    val modelsReady = remember(sttModel, sttDownload.inProgress, sttRefreshTick) {
        Models.ready(context, sttModel)
    }

    var meOnly by remember { mutableStateOf(settings.meOnly) }
    var threshold by remember { mutableFloatStateOf(settings.speakerThreshold) }
    var hasVoiceprint by remember { mutableStateOf(settings.voiceprint != null) }
    var message by remember { mutableStateOf<String?>(null) }

    var llmProvider by remember { mutableStateOf(settings.llmProvider) }
    var apiKey by remember { mutableStateOf(settings.apiKey) }
    var model by remember { mutableStateOf(settings.model) }
    var availableModels by remember { mutableStateOf(settings.cachedModels) }
    var loadingModels by remember { mutableStateOf(false) }
    var modelStatus by remember { mutableStateOf<String?>(null) }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var customModelMode by remember { mutableStateOf(false) }

    var localLlmId by remember { mutableStateOf(settings.localLlmId) }
    var localLlmUseGpu by remember { mutableStateOf(settings.localLlmUseGpu) }
    var localIncludeMedia by remember { mutableStateOf(settings.localIncludeMedia) }
    var localChargingOnly by remember { mutableStateOf(settings.localChargingOnly) }
    var localLlmMenuExpanded by remember { mutableStateOf(false) }
    var localLlmRefreshTick by remember { mutableIntStateOf(0) }
    val selectedLocalPreset = remember(localLlmId) { LocalLlmModels.presetById(localLlmId) }
    val localLlmReady = remember(localLlmId, llmDownload.inProgress, localLlmRefreshTick) {
        LocalLlmModels.ready(context, localLlmId)
    }

    fun fetchModels(silent: Boolean = false) {
        if (loadingModels) return
        val key = apiKey.trim()
        if (key.isBlank()) {
            if (!silent) modelStatus = "먼저 Gemini API 키를 입력하세요."
            return
        }
        scope.launch {
            loadingModels = true
            if (!silent) modelStatus = null
            runCatching { GeminiClient.listModels(key) }
                .onSuccess { fetched ->
                    if (fetched.isEmpty()) {
                        modelStatus = "사용 가능한 Gemini 모델을 찾지 못했어요."
                    } else {
                        availableModels = fetched
                        settings.cachedModels = fetched
                        val currentValid = fetched.any { it.id == model }
                        if (!currentValid && !customModelMode) {
                            model = fetched.first().id
                            settings.model = model
                            modelStatus = "모델 ${fetched.size}개를 불러왔고 '${fetched.first().displayName}'로 선택했어요."
                        } else if (!silent) {
                            modelStatus = "사용 가능한 모델 ${fetched.size}개를 불러왔어요."
                        }
                    }
                }
                .onFailure { e ->
                    if (!silent) modelStatus = "모델 목록 불러오기 실패: ${e.message ?: e.toString()}"
                }
            loadingModels = false
        }
    }

    LaunchedEffect(Unit) {
        AppUpdater.checkIfNeeded(context)
        if (llmProvider == LlmProvider.GEMINI_API && apiKey.isNotBlank() && availableModels.isEmpty()) {
            fetchModels(silent = true)
        }
    }
    LaunchedEffect(enrollState.inProgress) {
        if (!enrollState.inProgress) {
            hasVoiceprint = settings.voiceprint != null
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            CaptureService.startMedia(context, r.resultCode, r.data!!)
        } else {
            message = "폰 소리 캡처 동의가 취소되었습니다."
        }
    }

    fun launchMediaConsent() {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true || granted(Manifest.permission.RECORD_AUDIO)) {
            afterPermission?.invoke()
        } else {
            message = "마이크 권한이 필요합니다."
        }
        afterPermission = null
    }
    fun withMic(action: () -> Unit) {
        val toRequest = buildList {
            if (!granted(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !granted(Manifest.permission.POST_NOTIFICATIONS) &&
                !settings.notificationPermissionAsked
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (toRequest.isEmpty()) {
            action()
        } else {
            if (Manifest.permission.POST_NOTIFICATIONS in toRequest) {
                settings.notificationPermissionAsked = true
            }
            afterPermission = action
            permissionLauncher.launch(toRequest.toTypedArray())
        }
    }

    LazyColumn(
        Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            val versionName = remember { AppUpdater.currentVersion(context) }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("말소리 수집", style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (versionName.isNotBlank()) {
                        Text("v$versionName", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        enabled = !updateState.checking && !updateState.downloading,
                        onClick = { AppUpdater.check(context, silent = false) },
                    ) {
                        Text(if (updateState.checking) "확인 중…" else "업데이트 확인")
                    }
                }
            }
            Text(
                "오디오는 파일로 저장하지 않고 인식 후 바로 폐기합니다.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        val availableUpdate = updateState.available
        if (availableUpdate != null || updateState.message != null) {
            item {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (availableUpdate != null) {
                            Text(
                                "새 버전 ${availableUpdate.tag} 사용 가능",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            if (availableUpdate.notes.isNotBlank()) {
                                Text(availableUpdate.notes.take(240), style = MaterialTheme.typography.bodySmall)
                            }
                            if (updateState.downloading) {
                                val mbInfo = if (updateState.totalMb > 0f) {
                                    " (${"%.1f".format(updateState.downloadedMb)} / ${"%.1f".format(updateState.totalMb)} MB)"
                                } else {
                                    ""
                                }
                                Text("업데이트 내려받는 중…$mbInfo", style = MaterialTheme.typography.bodySmall)
                                LinearProgressIndicator(
                                    progress = { updateState.progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedButton(onClick = { AppUpdater.cancelDownload() }) { Text("다운로드 취소") }
                            } else if (updateState.downloadedApk != null) {
                                Button(onClick = { AppUpdater.launchInstaller(context, updateState.downloadedApk!!) }) {
                                    Text("지금 설치 (${availableUpdate.tag})")
                                }
                            } else {
                                Button(onClick = { AppUpdater.startDownload(context, availableUpdate) }) {
                                    Text("업데이트 다운로드 (${availableUpdate.tag})")
                                }
                            }
                        }
                        updateState.message?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        // 1. Independent Mic & Phone Audio ON/OFF capture controls + live meters
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("상태: $status", style = MaterialTheme.typography.bodyMedium)
                if (debugInfo.isNotBlank()) {
                    Text(debugInfo, style = MaterialTheme.typography.bodySmall)
                }
                if (!modelsReady) {
                    InfoCard("선택한 음성 인식 모델(${sttModel.label}, ${sttModel.sizeHint})을 먼저 내려받아야 수집을 켤 수 있어요.")
                }

                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ToggleRow(
                                title = "🎙 마이크 수집",
                                subtitle = "내 목소리 및 주변 대화",
                                checked = micActive,
                                enabled = (modelsReady || micActive) && !enrollState.inProgress,
                            ) { on ->
                                message = null
                                VoiceEnrollment.clearMessage()
                                if (on) {
                                    withMic { CaptureService.startMic(context) }
                                } else {
                                    CaptureService.stopMic(context)
                                }
                            }
                            if (micActive) {
                                LinearProgressIndicator(progress = { micLevel }, modifier = Modifier.fillMaxWidth())
                            }
                        }

                        HorizontalDivider()

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ToggleRow(
                                title = "📺 폰 소리 수집",
                                subtitle = "유튜브·영상·통화 미디어 등 (켤 때 화면 캡처 동의)",
                                checked = mediaActive,
                                enabled = (modelsReady || mediaActive) && !enrollState.inProgress,
                            ) { on ->
                                message = null
                                VoiceEnrollment.clearMessage()
                                if (on) {
                                    withMic(::launchMediaConsent)
                                } else {
                                    CaptureService.stopMedia(context)
                                }
                            }
                            if (mediaActive) {
                                LinearProgressIndicator(progress = { mediaLevel }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    "일부 DRM 앱은 OS 정책상 무음 처리될 수 있습니다.",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }

                if (running) {
                    OutlinedButton(onClick = { CaptureService.stop(context) }) { Text("■ 전체 수집 중지") }
                }
            }
        }

        val banner = message ?: sttDownload.error ?: llmDownload.error ?: enrollState.message
        if (banner != null) {
            item { InfoCard(banner) }
        }

        // 2. STT Model selector & downloader
        item {
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("음성 인식 모델 (온디바이스 STT · HuggingFace)", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SttModel.entries.forEach { m ->
                        val ready = Models.ready(context, m)
                        FilterChip(
                            selected = sttModel == m,
                            onClick = {
                                sttModel = m
                                settings.sttModel = m
                            },
                            label = {
                                Text(if (ready) "✓ ${m.label.substringBefore(" (")}" else m.label.substringBefore(" ("))
                            },
                        )
                    }
                }
                Text("${sttModel.label} · ${sttModel.sizeHint}", style = MaterialTheme.typography.bodyMedium)
                Text(sttModel.description, style = MaterialTheme.typography.bodySmall)
                if (sttDownload.inProgress) {
                    val file = sttDownload.currentFile.orEmpty()
                    val mbInfo = if (sttDownload.totalMb > 0f) {
                        " (${"%.1f".format(sttDownload.downloadedMb)} / ${"%.1f".format(sttDownload.totalMb)} MB)"
                    } else {
                        ""
                    }
                    Text(if (file.isNotBlank()) "$file 내려받는 중…$mbInfo" else "다운로드 준비 중…")
                    LinearProgressIndicator(progress = { sttDownload.progress }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { Models.cancelDownload() }) { Text("다운로드 취소") }
                } else if (!modelsReady) {
                    Button(onClick = {
                        message = null
                        Models.startDownload(context, sttModel)
                    }) { Text("${sttModel.label.substringBefore(" (")} 모델 내려받기 (${sttModel.sizeHint})") }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("✓ 설치됨", style = MaterialTheme.typography.bodySmall)
                        if (!running) {
                            TextButton(onClick = {
                                Models.deleteAsrFiles(context, sttModel)
                                sttRefreshTick++
                            }) { Text("모델 파일 삭제") }
                        }
                    }
                }
            }
        }

        // 3. Mic speaker filter & voiceprint enrollment
        item {
            HorizontalDivider()
            Text("마이크 화자 필터", style = MaterialTheme.typography.titleMedium)
            ToggleRow("내 목소리만 남기기", "마이크 수집 시 내 목소리만 저장 (목소리 등록 필요)", meOnly) {
                meOnly = it
                settings.meOnly = it
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (hasVoiceprint) "목소리 등록됨" else "목소리 미등록 (마이크 소리는 모두 '나'로 기록됩니다)",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (enrollState.inProgress) {
                    Text("10초 동안 평소처럼 계속 말해주세요…")
                    LinearProgressIndicator(progress = { enrollState.progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    OutlinedButton(
                        enabled = modelsReady && !running,
                        onClick = {
                            message = null
                            withMic { VoiceEnrollment.start(context, seconds = 10) }
                        },
                    ) { Text(if (hasVoiceprint) "목소리 다시 등록" else "내 목소리 등록 (10초)") }
                    if (running) {
                        Text("수집을 중지한 뒤 목소리를 등록할 수 있습니다.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("화자 판별 기준 ${"%.2f".format(threshold)} (높을수록 엄격)", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = threshold,
                    onValueChange = { threshold = it },
                    onValueChangeFinished = { settings.speakerThreshold = threshold },
                    valueRange = 0.3f..0.8f,
                )
            }
        }

        // 4. Patternization / Coach LLM settings (Gemini API OR On-Device LiteRT-LM)
        item {
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("패턴화 / 코칭 AI 엔진", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LlmProvider.entries.forEach { p ->
                        FilterChip(
                            selected = llmProvider == p,
                            onClick = {
                                llmProvider = p
                                settings.llmProvider = p
                                PatternWorker.schedule(context)
                            },
                            label = { Text(p.label) },
                        )
                    }
                }

                if (llmProvider == LlmProvider.GEMINI_API) {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { v ->
                            apiKey = v
                            runCatching { settings.apiKey = v }
                                .onFailure { message = it.message ?: "API 키 저장 실패" }
                        },
                        label = { Text("Gemini API 키 (aistudio.google.com에서 무료 발급)") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ModelSelector(
                        selectedId = model,
                        models = availableModels,
                        expanded = modelMenuExpanded,
                        customMode = customModelMode,
                        loading = loadingModels,
                        hasApiKey = apiKey.isNotBlank(),
                        onExpandedChange = { open ->
                            modelMenuExpanded = open
                            if (open && availableModels.isEmpty() && apiKey.isNotBlank() && !loadingModels) {
                                fetchModels(silent = false)
                            }
                        },
                        onSelectModel = { picked ->
                            customModelMode = false
                            model = picked.id
                            settings.model = picked.id
                            modelMenuExpanded = false
                        },
                        onEnableCustom = {
                            customModelMode = true
                            modelMenuExpanded = false
                        },
                        onCustomChange = { v ->
                            model = v
                            settings.model = v
                        },
                        onRefresh = { fetchModels(silent = false) },
                    )
                    modelStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                } else {
                    LocalLlmSelector(
                        selected = selectedLocalPreset,
                        ready = localLlmReady,
                        expanded = localLlmMenuExpanded,
                        useGpu = localLlmUseGpu,
                        includeMedia = localIncludeMedia,
                        chargingOnly = localChargingOnly,
                        downloading = llmDownload.inProgress,
                        downloadTargetId = llmDownload.targetId,
                        downloadProgress = llmDownload.progress,
                        downloadedMb = llmDownload.downloadedMb,
                        totalMb = llmDownload.totalMb,
                        isPresetReady = { LocalLlmModels.ready(context, it.id) },
                        onExpandedChange = { localLlmMenuExpanded = it },
                        onSelect = { preset ->
                            localLlmId = preset.id
                            settings.localLlmId = preset.id
                            localLlmMenuExpanded = false
                        },
                        onToggleGpu = { gpu ->
                            localLlmUseGpu = gpu
                            settings.localLlmUseGpu = gpu
                        },
                        onToggleIncludeMedia = { inc ->
                            localIncludeMedia = inc
                            settings.localIncludeMedia = inc
                        },
                        onToggleChargingOnly = { chg ->
                            localChargingOnly = chg
                            settings.localChargingOnly = chg
                            PatternWorker.schedule(context)
                        },
                        onDownload = {
                            message = null
                            LocalLlmModels.startDownload(context, selectedLocalPreset)
                        },
                        onCancelDownload = { LocalLlmModels.cancelDownload() },
                        onDelete = {
                            if (LocalLlmModels.delete(context, selectedLocalPreset.id)) {
                                localLlmRefreshTick++
                            } else {
                                message = "모델이 사용 중이거나 다운로드 중이라 삭제할 수 없어요."
                            }
                        },
                        onUnloadRam = {
                            val freedNow = LocalLlmEngine.unload()
                            message = if (freedNow) {
                                "로컬 AI 메모리를 비웠어요."
                            } else {
                                "추론 중이라 작업이 끝나는 즉시 메모리를 비울게요."
                            }
                        },
                    )
                }
            }
        }

        item {
            val workInfo = nowWork.firstOrNull()
            val patternRunning = workInfo?.state == WorkInfo.State.RUNNING || workInfo?.state == WorkInfo.State.ENQUEUED
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("패턴화 대기 문장: ${pending}개 (1시간마다 자동, 8문장 이상일 때)")
                Button(
                    enabled = !patternRunning && pending > 0,
                    onClick = { PatternWorker.runNow(context) },
                ) { Text(if (patternRunning) "패턴화 중…" else "지금 패턴화") }
                if (patternRunning) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                workInfo?.let { info ->
                    val text = when (info.state) {
                        WorkInfo.State.SUCCEEDED -> "완료: 새 패턴 ${info.outputData.getInt(PatternWorker.KEY_ADDED, 0)}개"
                        WorkInfo.State.FAILED -> "실패: ${info.outputData.getString(PatternWorker.KEY_ERROR)}"
                        WorkInfo.State.RUNNING -> "패턴화 중… (로컬 모델은 10~40초 걸릴 수 있어요)"
                        WorkInfo.State.ENQUEUED -> "대기 중…"
                        else -> info.state.name
                    }
                    Text(text, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            HorizontalDivider()
            Text("최근 수집한 문장 (${recent.size}개)", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.padding(top = 6.dp))
            OutlinedCard(Modifier.fillMaxWidth()) {
                if (recent.isEmpty()) {
                    Text(
                        "아직 수집된 문장이 없어요.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(recent, key = { it.id }) { u ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    val tag = when (u.source) {
                                        Source.ME -> "🙋"
                                        Source.OTHER -> "👥"
                                        else -> "📺"
                                    }
                                    val formattedTime = Instant.ofEpochMilli(u.createdAt)
                                        .atZone(ZoneId.systemDefault())
                                        .format(TIME_FORMATTER)
                                    Column(Modifier.weight(1f)) {
                                        Text("$tag ${u.text}", style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            formattedTime + if (u.processed) " · 패턴화됨" else "",
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                    TextButton(onClick = { scope.launch { db.utterances().delete(u.id) } }) {
                                        Text("삭제")
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.padding(8.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalLlmSelector(
    selected: LocalLlmPreset,
    ready: Boolean,
    expanded: Boolean,
    useGpu: Boolean,
    includeMedia: Boolean,
    chargingOnly: Boolean,
    downloading: Boolean,
    downloadTargetId: String?,
    downloadProgress: Float,
    downloadedMb: Float,
    totalMb: Float,
    isPresetReady: (LocalLlmPreset) -> Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (LocalLlmPreset) -> Unit,
    onToggleGpu: (Boolean) -> Unit,
    onToggleIncludeMedia: (Boolean) -> Unit,
    onToggleChargingOnly: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDelete: () -> Unit,
    onUnloadRam: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = onExpandedChange,
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = "${if (ready) "✓ " else ""}${selected.displayName}",
                onValueChange = {},
                readOnly = true,
                label = { Text("온디바이스 로컬 모델 (HuggingFace · LiteRT-LM)") },
                supportingText = { Text("${selected.description} · ${selected.sizeHint}") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                singleLine = true,
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { onExpandedChange(false) },
            ) {
                LocalLlmModels.PRESETS.forEach { preset ->
                    val installed = isPresetReady(preset)
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    text = "${if (installed) "✓ " else ""}${preset.displayName} (${preset.sizeHint})",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = "${preset.description} · ${preset.repo}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = { onSelect(preset) },
                    )
                }
            }
        }

        if (downloading) {
            val targetName = downloadTargetId?.let { LocalLlmModels.presetById(it).displayName } ?: selected.displayName
            val mbInfo = if (totalMb > 0f) {
                " (${"%.0f".format(downloadedMb)} / ${"%.0f".format(totalMb)} MB)"
            } else {
                ""
            }
            Text("$targetName 내려받는 중…$mbInfo", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(progress = { downloadProgress }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancelDownload) { Text("다운로드 취소") }
        } else if (!ready) {
            InfoCard("API 키 없이 오프라인으로 패턴화합니다. 용량이 크므로 Wi-Fi에서 다운로드하세요 (${selected.sizeHint}).")
            Button(onClick = onDownload) { Text("${selected.displayName} 내려받기 (${selected.sizeHint})") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("✓ 설치됨 (${selected.fileName})", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onUnloadRam) { Text("RAM 비우기") }
                TextButton(onClick = onDelete) { Text("삭제") }
            }
        }

        ToggleRow(
            title = "GPU 가속 사용",
            subtitle = "빠른 추론 (미지원 기기에서는 CPU로 자동 전환)",
            checked = useGpu,
            onChange = onToggleGpu,
        )
        ToggleRow(
            title = "로컬 패턴화에 폰 소리(유튜브 등) 포함",
            subtitle = "끄면 내 목소리([me]) 위주로만 로컬 패턴을 추출합니다",
            checked = includeMedia,
            onChange = onToggleIncludeMedia,
        )
        ToggleRow(
            title = "자동 패턴화는 충전 중일 때만 실행",
            subtitle = "발열·배터리 보호 (수동 '지금 패턴화'는 언제든 실행 가능)",
            checked = chargingOnly,
            onChange = onToggleChargingOnly,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSelector(
    selectedId: String,
    models: List<GeminiModel>,
    expanded: Boolean,
    customMode: Boolean,
    loading: Boolean,
    hasApiKey: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectModel: (GeminiModel) -> Unit,
    onEnableCustom: () -> Unit,
    onCustomChange: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val selectedModel = models.firstOrNull { it.id == selectedId }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = onExpandedChange,
            modifier = Modifier.fillMaxWidth(),
        ) {
            val anchorType = if (customMode) {
                ExposedDropdownMenuAnchorType.PrimaryEditable
            } else {
                ExposedDropdownMenuAnchorType.PrimaryNotEditable
            }
            OutlinedTextField(
                value = if (customMode) selectedId else (selectedModel?.displayName ?: selectedId),
                onValueChange = { if (customMode) onCustomChange(it) },
                readOnly = !customMode,
                label = { Text(if (customMode) "모델 ID 직접 입력" else "Gemini 모델") },
                supportingText = {
                    val info = when {
                        customMode -> "API 모델 ID를 직접 입력하세요 (예: gemini-2.5-flash)"
                        selectedModel != null -> selectedModel.id
                        models.isEmpty() -> "API 키 입력 후 '모델 목록 불러오기'를 누르면 드롭다운에서 고를 수 있어요"
                        else -> "$selectedId (현재 목록에 없음 — 다른 모델을 선택하세요)"
                    }
                    Text(info)
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                singleLine = true,
                modifier = Modifier
                    .menuAnchor(anchorType)
                    .fillMaxWidth(),
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { onExpandedChange(false) },
            ) {
                if (loading) {
                    DropdownMenuItem(
                        text = { Text("모델 목록 불러오는 중…") },
                        onClick = {},
                        enabled = false,
                    )
                } else if (models.isEmpty()) {
                    DropdownMenuItem(
                        text = {
                            Text(if (hasApiKey) "모델 목록 불러오기" else "먼저 API 키를 입력하세요")
                        },
                        enabled = hasApiKey,
                        onClick = {
                            onExpandedChange(false)
                            onRefresh()
                        },
                    )
                } else {
                    models.forEach { m ->
                        val isSelected = m.id == selectedId
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = if (isSelected) "✓ ${m.displayName}" else m.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = m.id,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            onClick = { onSelectModel(m) },
                        )
                    }
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("직접 입력…") },
                    onClick = onEnableCustom,
                )
            }
        }
        OutlinedButton(
            enabled = hasApiKey && !loading,
            onClick = onRefresh,
        ) {
            Text(
                when {
                    loading -> "모델 목록 불러오는 중…"
                    models.isEmpty() -> "모델 목록 불러오기"
                    else -> "모델 목록 새로고침 (${models.size}개)"
                },
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
    }
}
