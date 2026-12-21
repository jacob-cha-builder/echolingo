package com.jacob.echolingo.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.jacob.echolingo.capture.CaptureService
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.CuratedLecturePack
import com.jacob.echolingo.data.DailyDeckManager
import com.jacob.echolingo.data.DenoiserMode
import com.jacob.echolingo.data.MicSourcePreset
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Source
import com.jacob.echolingo.data.Utterance
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.llm.LocalLlmModels
import com.jacob.echolingo.llm.LocalLlmPreset
import com.jacob.echolingo.speech.Models
import com.jacob.echolingo.speech.SttModel
import com.jacob.echolingo.speech.VoiceEnrollment
import com.jacob.echolingo.update.AppUpdater
import com.jacob.echolingo.update.DiagnosticExporter
import com.jacob.echolingo.update.PatchNotes
import com.jacob.echolingo.work.PatternWorker
import com.jacob.echolingo.work.StudyNotifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd HH:mm")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CollectScreen(db: AppDatabase, settings: Settings, coach: Coach) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by CaptureService.running.collectAsStateWithLifecycle()
    val micActive by CaptureService.micActive.collectAsStateWithLifecycle()
    val mediaActive by CaptureService.mediaActive.collectAsStateWithLifecycle()
    val status by CaptureService.status.collectAsStateWithLifecycle()
    val debugInfo by CaptureService.debugInfo.collectAsStateWithLifecycle()
    val micLevel by CaptureService.micLevel.collectAsStateWithLifecycle()
    val micRms by CaptureService.micRms.collectAsStateWithLifecycle()
    val activeMicDevice by CaptureService.activeMicDevice.collectAsStateWithLifecycle()
    val mediaLevel by CaptureService.mediaLevel.collectAsStateWithLifecycle()
    val sttDownload by Models.downloadState.collectAsStateWithLifecycle()
    val installedStt by Models.installedModels.collectAsStateWithLifecycle()
    val sttSizes by Models.installedSizes.collectAsStateWithLifecycle()
    val denoiserSizes by Models.denoiserSizes.collectAsStateWithLifecycle()
    val llmDownload by LocalLlmModels.downloadState.collectAsStateWithLifecycle()
    val installedLlm by LocalLlmModels.installedIds.collectAsStateWithLifecycle()
    val llmSizes by LocalLlmModels.installedSizes.collectAsStateWithLifecycle()
    val llmBusyStatus by LocalLlmEngine.busyStatus.collectAsStateWithLifecycle()
    val patternProgress by PatternWorker.progress.collectAsStateWithLifecycle()
    val updateState by AppUpdater.state.collectAsStateWithLifecycle()
    val enrollState by VoiceEnrollment.state.collectAsStateWithLifecycle()
    val pending by db.utterances().unprocessedCount().collectAsStateWithLifecycle(0)
    val totalUtterances by db.utterances().totalCount().collectAsStateWithLifecycle(0)
    val recent by db.utterances().recent().collectAsStateWithLifecycle(emptyList())
    val nowWork by WorkManager.getInstance(context)
        .getWorkInfosForUniqueWorkFlow(PatternWorker.NOW_WORK)
        .collectAsStateWithLifecycle(emptyList())

    var sttModel by remember { mutableStateOf(settings.sttModel) }
    val modelsReady = sttModel.isBuiltIn || sttModel in installedStt
    val mediaReady = if (sttModel.isBuiltIn) installedStt.any { !it.isBuiltIn } else modelsReady
    val voiceEnrollReady = installedStt.any { !it.isBuiltIn } || remember(installedStt) { Models.voiceEnrollReady(context) }

    var meOnly by remember { mutableStateOf(settings.meOnly) }
    var threshold by remember { mutableFloatStateOf(settings.speakerThreshold) }
    var minMicRms by remember { mutableFloatStateOf(settings.minMicRms) }
    var minRecScore by remember { mutableFloatStateOf(settings.minRecognitionScore) }
    var micHighBoost by remember { mutableStateOf(settings.micHighBoost) }
    var denoiserMode by remember { mutableStateOf(settings.denoiserMode) }
    var denoiseMedia by remember { mutableStateOf(settings.denoiseMedia) }
    var preferExternalMic by remember { mutableStateOf(settings.preferExternalMic) }
    var micSourcePreset by remember { mutableStateOf(settings.micSourcePreset) }
    var keepCaptureScreenOff by remember { mutableStateOf(settings.keepCaptureScreenOff) }
    var notificationsEnabled by remember { mutableStateOf(settings.notificationsEnabled) }
    var hasVoiceprint by remember { mutableStateOf(settings.voiceprint != null) }
    var message by remember { mutableStateOf<String?>(null) }

    var logGitRepo by remember { mutableStateOf(settings.logGitRepo) }
    var logGitToken by remember { mutableStateOf(settings.logGitToken) }
    var showGitUploadFields by remember { mutableStateOf(false) }
    var logExportBusy by remember { mutableStateOf(false) }

    var localLlmId by remember { mutableStateOf(settings.localLlmId) }
    var localLlmUseGpu by remember { mutableStateOf(settings.localLlmUseGpu) }
    var localIncludeMedia by remember { mutableStateOf(settings.localIncludeMedia) }
    var localChargingOnly by remember { mutableStateOf(settings.localChargingOnly) }
    var localLlmMenuExpanded by remember { mutableStateOf(false) }
    val selectedLocalPreset = remember(localLlmId) { LocalLlmModels.presetById(localLlmId) }
    val localLlmReady = localLlmId in installedLlm

    val workInfo = nowWork.firstOrNull()
    val patternRunning = patternProgress.running ||
        workInfo?.state == WorkInfo.State.RUNNING ||
        workInfo?.state == WorkInfo.State.ENQUEUED

    val powerManager = remember { context.getSystemService(PowerManager::class.java) }
    var batteryUnrestricted by remember {
        mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: true)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryUnrestricted = powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val versionName = remember { AppUpdater.currentVersion(context) }
    var showPatchNotes by remember { mutableStateOf(false) }
    var showClearUtterancesDialog by remember { mutableStateOf(false) }
    var showLectureImportDialog by remember { mutableStateOf(false) }
    var lectureScriptInput by remember { mutableStateOf("") }
    var lectureImportBusy by remember { mutableStateOf(false) }
    var lectureImportDone by remember { mutableIntStateOf(0) }
    var lectureImportTotal by remember { mutableIntStateOf(0) }
    var quickKoInput by remember { mutableStateOf("") }
    var editingUtterance by remember { mutableStateOf<Utterance?>(null) }
    var editingText by remember { mutableStateOf("") }
    var showModelSettings by remember { mutableStateOf(!modelsReady || !localLlmReady) }
    var showAdvancedSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        AppUpdater.checkIfNeeded(context)
        Models.refreshInstalled(context)
        LocalLlmModels.refreshInstalled(context)
        if (versionName.isNotBlank() && settings.lastSeenVersion != versionName) {
            showPatchNotes = true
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
    var afterNotifPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notifPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) {
            afterNotifPermission?.invoke()
        } else {
            message = "상단 알림을 받으려면 알림 권한을 허용해 주세요."
        }
        afterNotifPermission = null
    }
    var afterBtPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val btPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) {
            afterBtPermission?.invoke()
        } else {
            message = "블루투스 이어폰 마이크를 쓰려면 '근처 기기' 권한을 허용해 주세요."
        }
        afterBtPermission = null
    }
    fun withBluetoothPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            action()
        } else {
            afterBtPermission = action
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
    fun withNotifPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(Manifest.permission.POST_NOTIFICATIONS)) {
            action()
        } else {
            settings.notificationPermissionAsked = true
            afterNotifPermission = action
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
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

    if (showPatchNotes) {
        PatchNotesDialog(
            currentVersion = versionName,
            onDismiss = {
                if (versionName.isNotBlank()) settings.lastSeenVersion = versionName
                showPatchNotes = false
            },
        )
    }

    if (showLectureImportDialog) {
        AlertDialog(
            onDismissRequest = { if (!lectureImportBusy) showLectureImportDialog = false },
            title = { Text("🎓 강의 노트·대본 붙여넣기") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "유튜브 영어 강의 대본이나 정리해둔 회화 노트를 붙여넣으세요. 한국인이 헷갈리는 핵심 포인트를 2문장 스토리텔링(20~35단어) 미니 강의 카드로 자동 변환합니다.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = lectureScriptInput,
                        onValueChange = { if (it.length <= 4000) lectureScriptInput = it },
                        placeholder = { Text("예: 한국 사람들이 until이랑 by를 많이 헷갈리는데 마감 기한은 무조건 by를 써야 해요…") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 240.dp),
                        maxLines = 10,
                        enabled = !lectureImportBusy,
                    )
                    if (lectureImportBusy) {
                        Text(
                            "강의 블록 분석 중 ($lectureImportDone/$lectureImportTotal)… ${llmBusyStatus.orEmpty()}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        if (lectureImportTotal > 0) {
                            LinearProgressIndicator(
                                progress = { lectureImportDone.toFloat() / lectureImportTotal },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    } else {
                        OutlinedButton(
                            enabled = lectureScriptInput.trim().length >= 12,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val blocks = UtteranceFilter.splitLectureScript(lectureScriptInput)
                                lectureScriptInput = ""
                                showLectureImportDialog = false
                                scope.launch {
                                    val now = System.currentTimeMillis()
                                    blocks.forEachIndexed { idx, block ->
                                        db.utterances().insert(
                                            Utterance(
                                                text = block,
                                                source = Source.LECTURE,
                                                lang = "ko",
                                                createdAt = now + idx,
                                            ),
                                        )
                                    }
                                    message = "🎓 강의 노트 ${blocks.size}개 문맥을 대기열에 넣었어요. '지금 패턴 만들기'로 한 번에 카드화할 수 있어요."
                                }
                            },
                        ) { Text("📥 대기열에만 넣어두기 (나중에 일괄 생성)") }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !lectureImportBusy && localLlmReady && lectureScriptInput.trim().length >= 12,
                    onClick = {
                        val blocks = UtteranceFilter.splitLectureScript(lectureScriptInput)
                        if (blocks.isEmpty()) return@Button
                        scope.launch {
                            lectureImportBusy = true
                            lectureImportTotal = blocks.size
                            lectureImportDone = 0
                            var added = 0
                            var boosted = 0
                            try {
                                for (block in blocks) {
                                    val existing = db.patterns().allOnce()
                                    val outcome = coach.extractPatternFromLectureBlock(block, existing)
                                    if (outcome.newPatterns.isNotEmpty()) {
                                        added += db.patterns().insertAll(outcome.newPatterns).count { it != -1L }
                                    }
                                    val now = System.currentTimeMillis()
                                    for (pid in outcome.boostedPatternIds) {
                                        db.patterns().boostFrequency(pid, 2, now)
                                        boosted++
                                    }
                                    lectureImportDone++
                                }
                                if (added > 0) {
                                    DailyDeckManager.loadOrCreateToday(db)
                                }
                                lectureScriptInput = ""
                                showLectureImportDialog = false
                                message = "🎓 강의 노트 분석 완료: 새 스토리텔링 카드 ${added}개 생성" +
                                    if (boosted > 0) " · 기존 패턴 ${boosted}개 강화" else ""
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                message = "강의 노트 분석 오류: ${e.message ?: e.toString()}"
                            } finally {
                                lectureImportBusy = false
                                LocalLlmEngine.unload()
                            }
                        }
                    },
                ) {
                    Text(if (lectureImportBusy) "생성 중…" else "✨ 바로 강의 카드 만들기")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !lectureImportBusy,
                    onClick = { showLectureImportDialog = false },
                ) { Text("닫기") }
            },
        )
    }

    if (showClearUtterancesDialog) {
        AlertDialog(
            onDismissRequest = { showClearUtterancesDialog = false },
            title = { Text("수집된 한국어 문장 정리") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "현재 저장된 한국어 문장 총 ${totalUtterances}개 (대기 ${pending}개)를 삭제할까요?\n이미 만들어진 영어 패턴은 그대로 유지됩니다.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (pending in 1 until totalUtterances) {
                        OutlinedButton(
                            onClick = {
                                showClearUtterancesDialog = false
                                scope.launch {
                                    val removed = db.utterances().deleteAllUnprocessed()
                                    message = "대기 중인 문장 ${removed}개를 삭제했어요."
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("대기 문장만 비우기 (${pending}개)")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearUtterancesDialog = false
                        scope.launch {
                            val removed = db.utterances().deleteAll()
                            message = "수집된 한국어 문장 ${removed}개를 모두 비웠어요."
                        }
                    },
                ) {
                    Text("전체 싹 비우기 (${totalUtterances}개)")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearUtterancesDialog = false }) {
                    Text("취소")
                }
            },
        )
    }

    editingUtterance?.let { target ->
        AlertDialog(
            onDismissRequest = { editingUtterance = null },
            title = { Text("수집 문장 수정") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editingText,
                        onValueChange = { editingText = it },
                        label = { Text("한국어 문장") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4,
                    )
                    if (target.processed) {
                        OutlinedButton(
                            enabled = editingText.trim().isNotEmpty(),
                            onClick = {
                                val updated = editingText.trim()
                                editingUtterance = null
                                scope.launch {
                                    db.utterances().updateTextAndRequeue(target.id, updated)
                                    message = "문장을 수정하고 영어 패턴 대기열에 다시 넣었어요."
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("저장 후 영어 패턴 다시 만들기")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editingText.trim().isNotEmpty(),
                    onClick = {
                        val updated = editingText.trim()
                        editingUtterance = null
                        scope.launch {
                            db.utterances().updateText(target.id, updated)
                            message = "문장을 수정했어요."
                        }
                    },
                ) {
                    Text("저장")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingUtterance = null }) {
                    Text("취소")
                }
            },
        )
    }

    LazyColumn(
        Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("말소리 수집", style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        onClick = { showPatchNotes = true },
                    ) {
                        Text(if (versionName.isNotBlank()) "v$versionName 패치노트" else "패치노트")
                    }
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        enabled = !updateState.checking && !updateState.downloading,
                        onClick = { AppUpdater.check(context, silent = false) },
                    ) {
                        Text(if (updateState.checking) "확인 중…" else "업데이트")
                    }
                }
            }
            Text(
                "오디오는 파일로 저장하지 않고 인식 후 바로 폐기합니다. (100% 온디바이스 AI)",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        val availableUpdate = updateState.available
        if (availableUpdate != null || updateState.message != null) {
            item {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (availableUpdate != null) {
                            Text("새 버전 ${availableUpdate.tag} 사용 가능", style = MaterialTheme.typography.titleSmall)
                            if (availableUpdate.notes.isNotBlank()) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp)
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    Text(availableUpdate.notes, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (updateState.downloading) {
                                val mbInfo = if (updateState.totalMb > 0f && updateState.stage.contains("내려받는")) {
                                    " (${"%.1f".format(updateState.downloadedMb)} / ${"%.1f".format(updateState.totalMb)} MB)"
                                } else {
                                    ""
                                }
                                val stageLabel = updateState.stage.ifBlank { "업데이트 내려받는 중…" }
                                Text("$stageLabel$mbInfo", style = MaterialTheme.typography.bodySmall)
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
                                val sizeLabel = if (availableUpdate.patchUrl != null && availableUpdate.patchSizeBytes > 0L) {
                                    val mb = availableUpdate.patchSizeBytes / (1024f * 1024f)
                                    "⚡ 초경량 패치 (${"%.1f".format(mb)} MB)"
                                } else if (availableUpdate.sizeBytes > 0L) {
                                    val mb = availableUpdate.sizeBytes / (1024f * 1024f)
                                    "업데이트 다운로드 (${"%.0f".format(mb)} MB)"
                                } else {
                                    "업데이트 다운로드 (${availableUpdate.tag})"
                                }
                                Button(onClick = { AppUpdater.startDownload(context, availableUpdate) }) {
                                    Text(sizeLabel)
                                }
                            }
                        }
                        updateState.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }

        // 1. Independent Mic & Phone Audio ON/OFF capture controls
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
                                subtitle = if (sttModel.isBuiltIn) {
                                    "폰 기본 음성인식 (구글/삼성 멀티마이크 · 0MB)"
                                } else {
                                    "내 목소리 및 주변 대화 (${sttModel.label.substringBefore(" (")})"
                                },
                                checked = micActive,
                                enabled = (modelsReady || micActive) && !enrollState.inProgress,
                            ) { on ->
                                message = null
                                VoiceEnrollment.clearMessage()
                                if (on) withMic { CaptureService.startMic(context) } else CaptureService.stopMic(context)
                            }
                            if (micActive) {
                                LinearProgressIndicator(progress = { micLevel }, modifier = Modifier.fillMaxWidth())
                                if (sttModel.isBuiltIn) {
                                    Text(
                                        "입력: ${activeMicDevice.ifBlank { "폰 기본 음성인식" }}",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                } else {
                                    val devTag = if (activeMicDevice.isNotBlank()) " · 입력: $activeMicDevice" else ""
                                    Text(
                                        "실시간 음량 ${"%.3f".format(micRms)} (차단 기준 ${"%.3f".format(minMicRms)})$devTag",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }

                        HorizontalDivider()

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ToggleRow(
                                title = "📺 폰 소리 수집",
                                subtitle = "유튜브 영어 강의·팟캐스트·영상 (긴 문맥 자동 이어붙이기)",
                                checked = mediaActive,
                                enabled = (mediaReady || mediaActive) && !enrollState.inProgress,
                            ) { on ->
                                message = null
                                VoiceEnrollment.clearMessage()
                                if (on) withMic(::launchMediaConsent) else CaptureService.stopMedia(context)
                            }
                            if (sttModel.isBuiltIn && !mediaReady) {
                                Text(
                                    "폰 소리(유튜브) 수집을 쓰려면 아래에서 Whisper 또는 SenseVoice 모델을 1개 내려받으세요.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (mediaActive) {
                                LinearProgressIndicator(progress = { mediaLevel }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    "일부 DRM 앱은 OS 정책상 무음 처리될 수 있습니다.",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }

                        HorizontalDivider()

                        ToggleRow(
                            title = "🌙 화면 꺼져도 계속 수집하기",
                            subtitle = if (keepCaptureScreenOff) {
                                "켜짐: 화면이 꺼져도 마이크 수집 유지 (배터리 소모 증가)"
                            } else {
                                "꺼짐 (권장): 화면이 꺼지면 마이크 자동 일시중지 · 배터리 절약"
                            },
                            checked = keepCaptureScreenOff,
                        ) { on ->
                            keepCaptureScreenOff = on
                            settings.keepCaptureScreenOff = on
                            CaptureService.syncScreenOffPolicy(context)
                            message = if (on) {
                                "화면이 꺼져도 마이크 수집을 계속 유지합니다."
                            } else {
                                "화면이 꺼지면 마이크 수집을 자동으로 일시중지해 배터리를 절약합니다."
                            }
                        }
                    }
                }

                if (running) {
                    OutlinedButton(onClick = { CaptureService.stop(context) }) { Text("■ 전체 수집 중지") }
                }
                if (keepCaptureScreenOff && !batteryUnrestricted) {
                    @SuppressLint("BatteryLife")
                    OutlinedButton(onClick = {
                        val intent = Intent(
                            AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}"),
                        )
                        runCatching { context.startActivity(intent) }
                            .onFailure {
                                context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                    }) {
                        Text("⚡ 안드로이드 배터리 제한 해제 (화면 꺼짐 수집 안정화)")
                    }
                }
            }
        }

        val banner = message ?: sttDownload.error ?: llmDownload.error ?: enrollState.message
        if (banner != null) {
            item { InfoCard(banner) }
        }

        // 2. Patternization control + Lecture Script Import + Curated Pack
        item {
            HorizontalDivider()
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("긴 문장 영어 강의 카드 만들기", style = MaterialTheme.typography.titleMedium)
                    val autoRefineBadge = if (localChargingOnly) {
                        "🔋 충전 중일 때만 30분마다 자동 정리"
                    } else {
                        "⚡ 배터리 사용 중에도 30분마다 자동 정리"
                    }
                    Text(
                        "대기 문맥 ${pending}개 · $autoRefineBadge · 20~35단어 2문장 스토리텔링 + 한국인 함정 강의",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Button(
                            enabled = !patternRunning && pending > 0 && localLlmReady,
                            onClick = {
                                message = null
                                PatternWorker.runNow(context)
                            },
                        ) {
                            if (patternRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.size(8.dp))
                                Text("만드는 중…")
                            } else {
                                Text("지금 패턴 만들기")
                            }
                        }
                        OutlinedButton(
                            enabled = !patternRunning && !lectureImportBusy,
                            onClick = {
                                message = null
                                showLectureImportDialog = true
                            },
                        ) { Text("📝 강의 노트 붙여넣기") }
                        OutlinedButton(
                            enabled = !patternRunning,
                            onClick = {
                                scope.launch {
                                    val added = CuratedLecturePack.installIntoDb(db)
                                    message = if (added > 0) {
                                        "🎓 한국인 헷갈림 필수 강의 팩 ${added}개를 불러왔어요! 복습 탭에서 바로 연습해 보세요."
                                    } else {
                                        "🎓 필수 강의 팩 16개가 이미 모두 들어 있어요."
                                    }
                                }
                            },
                        ) { Text("🎓 필수 강의 팩 (${CuratedLecturePack.CARDS.size}개)") }
                        OutlinedButton(
                            enabled = !patternRunning && pending > 0,
                            onClick = {
                                scope.launch {
                                    val removed = PatternWorker.purgeNoise(context)
                                    message = if (removed > 0) {
                                        "짧거나 쓸모없는 문장 ${removed}개를 정리했어요."
                                    } else {
                                        "정리할 쓸모없는 문장이 없어요."
                                    }
                                }
                            },
                        ) { Text("쓸모없는 문장 정리") }
                    }

                    if (patternRunning) {
                        val stageText = buildString {
                            append(patternProgress.stage.ifBlank { "기기 내 AI 준비 중…" })
                            if (!llmBusyStatus.isNullOrBlank()) {
                                append(" · ")
                                append(llmBusyStatus)
                            }
                        }
                        Text(stageText, style = MaterialTheme.typography.bodySmall)
                        if (patternProgress.total > 0) {
                            LinearProgressIndicator(
                                progress = { patternProgress.done.toFloat() / patternProgress.total },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "진행 ${patternProgress.done}/${patternProgress.total} · 한국어 다듬기 ${patternProgress.cleanedKo} · 삭제 ${patternProgress.cleanedNoise} · 새 패턴 ${patternProgress.added} · 반복 강화 ${patternProgress.boosted}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    } else {
                        workInfo?.let { info ->
                            val text = when (info.state) {
                                WorkInfo.State.SUCCEEDED -> {
                                    val added = info.outputData.getInt(PatternWorker.KEY_ADDED, 0)
                                    val boosted = info.outputData.getInt(PatternWorker.KEY_BOOSTED, 0)
                                    val cleaned = info.outputData.getInt(PatternWorker.KEY_CLEANED, 0)
                                    val cleanedKo = info.outputData.getInt(PatternWorker.KEY_CLEANED_KO, 0)
                                    buildString {
                                        append("완료: 새 패턴 ${added}개")
                                        if (cleanedKo > 0) append(" · 한국어 다듬기 ${cleanedKo}개")
                                        if (boosted > 0) append(" · 반복 강화 ${boosted}개")
                                        if (cleaned > 0) append(" · 잡음 ${cleaned}개 삭제")
                                    }
                                }
                                WorkInfo.State.FAILED -> "실패: ${info.outputData.getString(PatternWorker.KEY_ERROR)}"
                                else -> null
                            }
                            text?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }

        // 3. Recent utterances (scrollable box; delete buttons locked while patternizing!)
        item {
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (totalUtterances > recent.size) "최근 수집한 문장 (전체 ${totalUtterances}개)" else "최근 수집한 문장 (${totalUtterances}개)",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (patternRunning) {
                    Text("🔒 패턴 만드는 중 삭제 잠금", style = MaterialTheme.typography.labelSmall)
                } else if (totalUtterances > 0) {
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        onClick = { showClearUtterancesDialog = true },
                    ) {
                        Text("🗑️ 전체 삭제")
                    }
                }
            }
            Spacer(Modifier.padding(top = 6.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = quickKoInput,
                    onValueChange = { quickKoInput = it },
                    placeholder = { Text("영어로 배우고 싶은 한국어 문장 직접 추가…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = quickKoInput.trim().length >= 4,
                    onClick = {
                        val toAdd = quickKoInput.trim()
                        quickKoInput = ""
                        scope.launch {
                            db.utterances().insert(
                                Utterance(
                                    text = toAdd,
                                    source = Source.ME,
                                    lang = "ko",
                                    createdAt = System.currentTimeMillis(),
                                ),
                            )
                            message = "한국어 문장을 직접 추가했어요. '지금 패턴 만들기'로 바로 영어로 만들 수 있어요."
                        }
                    },
                ) { Text("추가") }
            }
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
                            .heightIn(max = 280.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(recent, key = { it.id }) { u ->
                            val formattedTime = remember(u.id, u.createdAt) {
                                Instant.ofEpochMilli(u.createdAt)
                                    .atZone(ZoneId.systemDefault())
                                    .format(TIME_FORMATTER)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !patternRunning) {
                                            editingUtterance = u
                                            editingText = u.text
                                        },
                                ) {
                                    val tag = when (u.source) {
                                        Source.LECTURE -> "🎓"
                                        Source.ME -> "🙋"
                                        Source.OTHER -> "👥"
                                        else -> "📺"
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text("$tag ${u.text}", style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            formattedTime + when {
                                                u.processed -> " · 패턴 생성 완료"
                                                patternRunning -> " · 패턴 만드는 중…"
                                                else -> " · 탭해서 수정"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                    TextButton(
                                        enabled = !patternRunning,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                        onClick = { scope.launch { db.utterances().delete(u.id) } },
                                    ) { Text("삭제") }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }

        // 4. Collapsible AI & STT Model + Storage Settings
        item {
            val totalBytes = sttSizes.values.sum() + llmSizes.values.sum() + denoiserSizes.values.sum()
            val unusedStt = sttSizes.keys.filter { it != sttModel }
            val unusedLlm = llmSizes.keys.filter { it != localLlmId }
            val unusedDenoisers = denoiserSizes.keys.filter { it != denoiserMode }
            val hasUnused = unusedStt.isNotEmpty() || unusedLlm.isNotEmpty() || unusedDenoisers.isNotEmpty()
            val modelsExpanded = showModelSettings || sttDownload.inProgress || llmDownload.inProgress || !modelsReady || !localLlmReady

            HorizontalDivider()
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { showModelSettings = !modelsExpanded },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("🤖 AI · 음성 모델 · 저장공간", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${selectedLocalPreset.displayName.substringBefore(" (")} · ${sttModel.label.substringBefore(" (")} · ${formatBytesMb(totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(if (modelsExpanded) "접기 ▲" else "열기 ▼", style = MaterialTheme.typography.labelMedium)
                    }

                    if (modelsExpanded) {
                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("영어 생성 AI 모델 (기기 내 실행)", style = MaterialTheme.typography.titleSmall)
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
                                installedIds = installedLlm,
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
                                    if (!LocalLlmModels.delete(context, selectedLocalPreset.id)) {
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

                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("음성 받아쓰기 모델", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                SttModel.entries.forEach { m ->
                                    val ready = m.isBuiltIn || m in installedStt
                                    FilterChip(
                                        selected = sttModel == m,
                                        onClick = {
                                            sttModel = m
                                            settings.sttModel = m
                                            if (micActive && ready) {
                                                CaptureService.restartMicIfActive(context)
                                                message = "음성 인식 모델을 '${m.label.substringBefore(" (")}'로 즉시 전환했어요."
                                            }
                                        },
                                        label = {
                                            Text(if (ready) "✓ ${m.label.substringBefore(" (")}" else m.label.substringBefore(" ("))
                                        },
                                    )
                                }
                            }
                            Text("${sttModel.label} · ${sttModel.sizeHint}", style = MaterialTheme.typography.bodyMedium)
                            Text(sttModel.description, style = MaterialTheme.typography.bodySmall)
                            if (sttModel.isBuiltIn) {
                                Text("✓ 기기 내장 (다운로드 0MB · 바로 사용 가능)", style = MaterialTheme.typography.bodySmall)
                            } else if (sttDownload.inProgress) {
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
                                    val curBytes = sttSizes[sttModel] ?: 0L
                                    val sizeTag = if (curBytes > 0L) " (${formatBytesMb(curBytes)})" else ""
                                    Text("✓ 설치됨$sizeTag", style = MaterialTheme.typography.bodySmall)
                                    if (!running) {
                                        TextButton(onClick = {
                                            val freed = Models.deleteAsrFiles(context, sttModel)
                                            message = "${sttModel.label.substringBefore(" (")} 삭제 완료 (${formatBytesMb(freed)} 확보)"
                                        }) {
                                            Text("삭제")
                                        }
                                    }
                                }
                            }
                            if (!sttModel.isBuiltIn) {
                                HorizontalDivider()
                                Text("🎙 마이크 수음 방식 (오프라인 모델 전용)", style = MaterialTheme.typography.titleSmall)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    MicSourcePreset.entries.forEach { preset ->
                                        FilterChip(
                                            selected = micSourcePreset == preset,
                                            onClick = {
                                                micSourcePreset = preset
                                                settings.micSourcePreset = preset
                                                if (micActive) {
                                                    CaptureService.restartMicIfActive(context)
                                                    message = "마이크 소스를 '${preset.label}'로 즉시 변경했어요."
                                                }
                                            },
                                            label = { Text(preset.label) },
                                        )
                                    }
                                }
                                Text(micSourcePreset.description, style = MaterialTheme.typography.bodySmall)
                            }
                            HorizontalDivider()
                            Text("✨ AI 주변 소음·울림 줄이기", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                DenoiserMode.entries.forEach { dm ->
                                    val installed = dm == DenoiserMode.OFF || dm in denoiserSizes
                                    FilterChip(
                                        selected = denoiserMode == dm,
                                        enabled = !sttDownload.inProgress,
                                        onClick = {
                                            if (dm == DenoiserMode.OFF || Models.denoiserReady(context, dm)) {
                                                denoiserMode = dm
                                                settings.denoiserMode = dm
                                            } else {
                                                message = "${dm.label}(${dm.sizeHint}) 모델을 내려받는 중…"
                                                Models.downloadDenoiser(context, dm) {
                                                    denoiserMode = dm
                                                    settings.denoiserMode = dm
                                                    message = "✨ ${dm.label} AI 노이즈·울림 제거가 활성화되었어요!"
                                                }
                                            }
                                        },
                                        label = {
                                            Text(
                                                when {
                                                    dm == DenoiserMode.OFF -> dm.label
                                                    installed -> "✓ ${dm.label}"
                                                    else -> "${dm.label} ${dm.sizeHint}"
                                                },
                                            )
                                        },
                                    )
                                }
                            }
                            Text(denoiserMode.description, style = MaterialTheme.typography.bodySmall)
                            if (denoiserMode != DenoiserMode.OFF) {
                                ToggleRow(
                                    title = "📺 폰 소리(유튜브 BGM)에도 노이즈 제거 적용",
                                    subtitle = "유튜브 배경음악·효과음을 억제해 한국어 인식 정확도를 높입니다 (실험 옵션)",
                                    checked = denoiseMedia,
                                ) { on ->
                                    denoiseMedia = on
                                    settings.denoiseMedia = on
                                }
                            }
                        }

                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("💾 설치된 모델 · 저장공간 관리", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    formatBytesMb(totalBytes),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (sttSizes.isEmpty() && llmSizes.isEmpty() && denoiserSizes.isEmpty()) {
                                Text("설치된 AI 모델이 없습니다.", style = MaterialTheme.typography.bodySmall)
                            } else {
                                if (hasUnused) {
                                    OutlinedButton(
                                        enabled = !sttDownload.inProgress && !llmDownload.inProgress,
                                        onClick = {
                                            var freed = 0L
                                            for (m in unusedStt) {
                                                freed += Models.deleteAsrFiles(context, m)
                                            }
                                            for (dm in unusedDenoisers) {
                                                freed += Models.deleteDenoiser(context, dm)
                                            }
                                            for (id in unusedLlm) {
                                                val sz = llmSizes[id] ?: 0L
                                                if (LocalLlmModels.delete(context, id)) freed += sz
                                            }
                                            message = if (freed > 0L) {
                                                "미사용 모델 정리 완료! ${formatBytesMb(freed)} 용량을 확보했어요."
                                            } else {
                                                "정리할 미사용 모델이 없어요."
                                            }
                                        },
                                    ) { Text("🧹 사용 안 하는 모델 일괄 정리") }
                                }

                                sttSizes.entries.forEach { (model, bytes) ->
                                    val isCurrent = model == sttModel
                                    val canDelete = !(running && isCurrent) && !sttDownload.inProgress
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "🎙 ${model.label.substringBefore(" (")}" + if (isCurrent) " (사용 중)" else "",
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(formatBytesMb(bytes), style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            enabled = canDelete,
                                            onClick = {
                                                val freed = Models.deleteAsrFiles(context, model)
                                                message = "${model.label.substringBefore(" (")} 삭제 완료 (${formatBytesMb(freed)} 확보)"
                                            },
                                        ) { Text("삭제") }
                                    }
                                }

                                denoiserSizes.entries.forEach { (dm, bytes) ->
                                    val isCurrent = dm == denoiserMode
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "✨ AI 노이즈 제거: ${dm.label}" + if (isCurrent) " (켜짐)" else "",
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(formatBytesMb(bytes), style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            enabled = !(running && isCurrent),
                                            onClick = {
                                                if (isCurrent) {
                                                    denoiserMode = DenoiserMode.OFF
                                                    settings.denoiserMode = DenoiserMode.OFF
                                                }
                                                val freed = Models.deleteDenoiser(context, dm)
                                                message = "${dm.label} 삭제 완료 (${formatBytesMb(freed)} 확보)"
                                            },
                                        ) { Text("삭제") }
                                    }
                                }

                                llmSizes.entries.forEach { (id, bytes) ->
                                    val preset = LocalLlmModels.presetById(id)
                                    val isCurrent = id == localLlmId
                                    val canDelete = !(patternRunning && isCurrent) && !llmDownload.inProgress
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "🧠 ${preset.displayName.substringBefore(" (")}" + if (isCurrent) " (사용 중)" else "",
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(formatBytesMb(bytes), style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            enabled = canDelete,
                                            onClick = {
                                                if (LocalLlmModels.delete(context, id)) {
                                                    message = "${preset.displayName.substringBefore(" (")} 삭제 완료 (${formatBytesMb(bytes)} 확보)"
                                                } else {
                                                    message = "모델이 사용 중이라 지금 삭제할 수 없어요."
                                                }
                                            },
                                        ) { Text("삭제") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Collapsible Advanced Audio, Notifications, Voiceprint & Diagnostic Export
        item {
            val advancedExpanded = showAdvancedSettings || enrollState.inProgress
            HorizontalDivider()
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { showAdvancedSettings = !advancedExpanded },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("⚙️ 고급 소리 · 알림 · 내 목소리 · 진단 로그", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "블루투스 · 작은 소리 무시 · 상단 알림 · 내 목소리 등록 · 진단 리포트",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(if (advancedExpanded) "접기 ▲" else "열기 ▼", style = MaterialTheme.typography.labelMedium)
                    }

                    if (advancedExpanded) {
                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("마이크 감도 · 오인식 차단 · 내 목소리 구분", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "작은·먼 소리 무시 기준 (${"%.3f".format(minMicRms)} · 높을수록 가까운 목소리만 수집)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Slider(
                                value = minMicRms,
                                onValueChange = { minMicRms = it },
                                onValueChangeFinished = { settings.minMicRms = minMicRms },
                                valueRange = 0.003f..0.050f,
                            )
                            Text(
                                "오인식 차단 강도 (${"%.2f".format(minRecScore)} · 깨지거나 반복된 문장 제외)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Slider(
                                value = minRecScore,
                                onValueChange = { minRecScore = it },
                                onValueChangeFinished = { settings.minRecognitionScore = minRecScore },
                                valueRange = 0.35f..0.85f,
                            )
                            ToggleRow(
                                title = "🎧 블루투스 이어폰·외장 마이크 우선 수음",
                                subtitle = "버즈·에어팟·USB-C 마이크 연결 시 입에 가까운 외장 마이크로 우선 수집 (즉시 반영)",
                                checked = preferExternalMic,
                            ) { on ->
                                if (on) {
                                    withBluetoothPermission {
                                        preferExternalMic = true
                                        settings.preferExternalMic = true
                                        if (micActive) {
                                            CaptureService.restartMicIfActive(context)
                                            message = "블루투스/외장 마이크 경로로 즉시 재연결했습니다."
                                        }
                                    }
                                } else {
                                    preferExternalMic = false
                                    settings.preferExternalMic = false
                                    if (micActive) {
                                        CaptureService.restartMicIfActive(context)
                                        message = "내장 마이크 경로로 즉시 전환했습니다."
                                    }
                                }
                            }
                            ToggleRow(
                                title = "강한 수음 부스트 (최대 8.5배 증폭)",
                                subtitle = "폰을 책상에 두고 쓸 때 작은 목소리를 더 크게 보정 (기본 6배 자동 레벨링 + 85Hz 잡음 제거는 상시 적용)",
                                checked = micHighBoost,
                            ) {
                                micHighBoost = it
                                settings.micHighBoost = it
                            }
                            HorizontalDivider()
                            Text("🔔 상단 알림 설정", style = MaterialTheme.typography.titleSmall)
                            ToggleRow(
                                title = "상단 학습·패턴 알림 받기",
                                subtitle = "새 패턴 정제 완료 알림 + 하루 1회 1분 퀴즈 미리보기 (수집 중 상단바에서 일시중지/지금 정제/중지 제어 가능)",
                                checked = notificationsEnabled,
                            ) { on ->
                                if (on) {
                                    withNotifPermission {
                                        notificationsEnabled = true
                                        settings.notificationsEnabled = true
                                    }
                                } else {
                                    notificationsEnabled = false
                                    settings.notificationsEnabled = false
                                }
                            }
                            OutlinedButton(onClick = {
                                withNotifPermission {
                                    scope.launch {
                                        val sample = DailyDeckManager.loadOrCreateToday(db).randomOrNull()?.pattern
                                        val posted = StudyNotifications.notifyDailyQuiz(
                                            context = context,
                                            sample = sample,
                                            streakDays = settings.activeStreakDays(),
                                            ignoreEnabledFlag = true,
                                        )
                                        message = if (posted) {
                                            "상단 알림을 보냈어요! 알림창을 내려 확인해 보세요."
                                        } else {
                                            "알림 권한이 꺼져 있어 알림을 표시하지 못했습니다."
                                        }
                                    }
                                }
                            }) { Text("🔔 상단 퀴즈 알림 테스트") }
                            HorizontalDivider()
                            ToggleRow("내 목소리만 남기기", "마이크 수집 시 내 목소리만 저장 (목소리 등록 필요)", meOnly) {
                                meOnly = it
                                settings.meOnly = it
                            }
                            Text(
                                if (hasVoiceprint) "목소리 등록됨" else "목소리 미등록 (마이크 소리는 모두 '나'로 기록됩니다)",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (enrollState.inProgress) {
                                Text("10초 동안 평소처럼 계속 말해주세요…")
                                LinearProgressIndicator(progress = { enrollState.progress }, modifier = Modifier.fillMaxWidth())
                            } else {
                                OutlinedButton(
                                    enabled = voiceEnrollReady,
                                    onClick = {
                                        message = null
                                        withMic { VoiceEnrollment.start(context, seconds = 10) }
                                    },
                                ) { Text(if (hasVoiceprint) "목소리 다시 등록" else "내 목소리 등록 (10초)") }
                                Text(
                                    if (!voiceEnrollReady) {
                                        "음성 모델을 먼저 내려받으면 목소리를 등록할 수 있습니다."
                                    } else if (micActive) {
                                        "수집 중에도 바로 등록할 수 있어요 (10초간 마이크 수집 자동 일시중지 후 재개)"
                                    } else {
                                        "언제든 내 목소리를 다시 등록해 화자 판별 정확도를 높일 수 있어요."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Text("내 목소리 일치 기준 ${"%.2f".format(threshold)} (높을수록 엄격)", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = threshold,
                                onValueChange = { threshold = it },
                                onValueChangeFinished = { settings.speakerThreshold = threshold },
                                valueRange = 0.3f..0.8f,
                            )
                        }

                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("🧪 테스트 로그 수집 · 내보내기", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "최근 수집 문장(최대 50개) + 패턴(최대 25개) + 오디오/AI 설정을 JSON으로 묶어 품질 점검에 활용합니다. (오디오 파일 없음)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(
                                    enabled = !logExportBusy,
                                    onClick = {
                                        scope.launch {
                                            logExportBusy = true
                                            try {
                                                val report = DiagnosticExporter.buildReportJson(context, db, settings)
                                                val cm = context.getSystemService(ClipboardManager::class.java)
                                                cm?.setPrimaryClip(ClipData.newPlainText("EchoLingo Diagnostic Report", report))
                                                message = "📋 진단 리포트를 클립보드에 복사했어요! 채팅에 붙여넣어 품질 점검을 받으세요."
                                            } catch (e: Exception) {
                                                message = "리포트 복사 실패: ${e.message ?: e.toString()}"
                                            } finally {
                                                logExportBusy = false
                                            }
                                        }
                                    },
                                ) { Text("📋 리포트 복사") }
                                OutlinedButton(
                                    enabled = !logExportBusy,
                                    onClick = {
                                        scope.launch {
                                            logExportBusy = true
                                            try {
                                                val report = DiagnosticExporter.buildReportJson(context, db, settings)
                                                val send = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_SUBJECT, "EchoLingo 진단 리포트 (v$versionName)")
                                                    putExtra(Intent.EXTRA_TEXT, report)
                                                }
                                                context.startActivity(Intent.createChooser(send, "EchoLingo 진단 리포트 공유"))
                                            } catch (e: Exception) {
                                                message = "리포트 공유 실패: ${e.message ?: e.toString()}"
                                            } finally {
                                                logExportBusy = false
                                            }
                                        }
                                    },
                                ) { Text("📤 공유하기") }
                            }

                            TextButton(
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                onClick = { showGitUploadFields = !showGitUploadFields },
                            ) {
                                Text(
                                    if (showGitUploadFields) "☁️ 비공개 GitHub 업로드 접기 ▲" else "☁️ 비공개 GitHub 레포로 바로 올리기 ▼",
                                )
                            }

                            if (showGitUploadFields) {
                                Text(
                                    "개인 말소리 보호를 위해 반드시 비공개 레포(예: jacob-cha-builder/echolingo-logs)와 본인 Fine-grained PAT(Contents: Read & Write)만 입력하세요. 토큰은 이 기기에만 저장됩니다.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    value = logGitRepo,
                                    onValueChange = {
                                        logGitRepo = it
                                        settings.logGitRepo = it
                                    },
                                    label = { Text("비공개 레포 (owner/repo)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = logGitToken,
                                    onValueChange = {
                                        logGitToken = it
                                        settings.logGitToken = it
                                    },
                                    label = { Text("GitHub PAT (기기 로컬 저장)") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    enabled = !logExportBusy && logGitRepo.isNotBlank() && logGitToken.isNotBlank(),
                                    onClick = {
                                        scope.launch {
                                            logExportBusy = true
                                            try {
                                                val report = DiagnosticExporter.buildReportJson(context, db, settings)
                                                val path = DiagnosticExporter.uploadToPrivateGitHub(logGitRepo, logGitToken, report)
                                                message = "☁️ 비공개 깃 업로드 완료! ($logGitRepo / $path)"
                                            } catch (e: Exception) {
                                                message = e.message ?: "비공개 깃 업로드 실패"
                                            } finally {
                                                logExportBusy = false
                                            }
                                        }
                                    },
                                ) {
                                    if (logExportBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Text("업로드 중…")
                                    } else {
                                        Text("☁️ 비공개 깃에 로그 업로드")
                                    }
                                }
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
    installedIds: Set<String>,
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
                label = { Text("로컬 AI 모델 (HuggingFace · LiteRT-LM)") },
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
                    val installed = preset.id in installedIds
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
            InfoCard("인터넷 없이 기기 안에서 영어 패턴을 만듭니다. 용량이 크므로 Wi-Fi에서 내려받으세요 (${selected.sizeHint}).")
            Button(onClick = onDownload) { Text("${selected.displayName} 내려받기 (${selected.sizeHint})") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("✓ 설치됨 (${selected.fileName})", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onUnloadRam) { Text("메모리 비우기") }
                TextButton(onClick = onDelete) { Text("삭제") }
            }
        }

        ToggleRow(
            title = "GPU 가속 사용",
            subtitle = "빠르게 영어 생성 (미지원 기기에서는 CPU로 자동 전환)",
            checked = useGpu,
            onChange = onToggleGpu,
        )
        ToggleRow(
            title = "유튜브·폰 소리도 영어 패턴에 포함",
            subtitle = "끄면 내 목소리 위주로만 영어 패턴을 만듭니다",
            checked = includeMedia,
            onChange = onToggleIncludeMedia,
        )
        ToggleRow(
            title = "30분마다 자동 정리는 충전 중일 때만",
            subtitle = "끄면 배터리 사용 중에도 30분마다 자동으로 영어 패턴을 만듭니다",
            checked = chargingOnly,
            onChange = onToggleChargingOnly,
        )
    }
}

private fun formatBytesMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        "${"%.2f".format(mb / 1024.0)} GB"
    } else if (mb >= 10.0) {
        "${"%.0f".format(mb)} MB"
    } else {
        "${"%.1f".format(mb)} MB"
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

@Composable
private fun PatchNotesDialog(
    currentVersion: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("패치노트")
                if (currentVersion.isNotBlank()) {
                    Text(
                        "현재 설치 버전: v$currentVersion",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PatchNotes.HISTORY.forEachIndexed { index, entry ->
                    val isCurrent = entry.version == currentVersion
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (isCurrent) "v${entry.version} (현재) · ${entry.title}" else "v${entry.version} · ${entry.title}",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        entry.items.forEach { bullet ->
                            Text(
                                text = "• $bullet",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (index < PatchNotes.HISTORY.lastIndex) {
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("확인")
            }
        },
    )
}
