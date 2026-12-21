package com.jacob.echolingo.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.jacob.echolingo.MainActivity
import com.jacob.echolingo.R
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Source
import com.jacob.echolingo.data.Utterance
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.speech.MicRouteHandle
import com.jacob.echolingo.speech.Models
import com.jacob.echolingo.speech.SAMPLE_RATE
import com.jacob.echolingo.speech.SpeechEngine
import com.jacob.echolingo.speech.acquirePreferredMicRoute
import com.jacob.echolingo.speech.micRecord
import com.jacob.echolingo.speech.playbackRecord
import com.jacob.echolingo.speech.streamSpeechSegments
import com.jacob.echolingo.work.PatternWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.tanh

class CaptureService : LifecycleService() {

    private data class PendingFragment(
        val text: String,
        val source: String,
        val lang: String,
        val fromMedia: Boolean,
        val updatedAt: Long,
    )

    private var projection: MediaProjection? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var micJob: Job? = null
    private var playbackJob: Job? = null
    private var stoppedWithError = false
    private val asrLock = Mutex()
    private val bufferLock = Mutex()
    private var pendingMic: PendingFragment? = null
    private var pendingMedia: PendingFragment? = null
    private var micFlushJob: Job? = null
    private var mediaFlushJob: Job? = null
    private var cachedVoiceprintVersion = -1
    private var cachedVoiceprint: FloatArray? = null
    @Volatile
    private var userPaused: Boolean = false
    @Volatile
    private var screenOffPaused: Boolean = false
    @Volatile
    private var lastCapturedLine: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var builtInRecognizer: SpeechRecognizer? = null
    private var builtInRoute: MicRouteHandle? = null
    private var builtInActive: Boolean = false
    private var builtInErrorStreak: Int = 0
    private var builtInLastPartial: String = ""
    private var builtInRestartRunnable: Runnable? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val settings = Settings(this@CaptureService)
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    if (!settings.keepCaptureScreenOff) {
                        screenOffPaused = true
                        releaseWakeLock()
                        if (builtInActive) {
                            pauseBuiltInRecognizer(releaseHard = true)
                        }
                        if (_micActive.value) {
                            _micLevel.value = 0f
                            _micRms.value = 0f
                            _status.value = "🌙 화면 꺼짐 · 마이크 일시중지 (배터리 절약)"
                            updateForegroundNotification()
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (screenOffPaused) {
                        screenOffPaused = false
                        syncWakeLock(settings)
                        if (builtInActive && !isMicPaused()) {
                            scheduleBuiltInListen(250L)
                        }
                        if (_micActive.value || _mediaActive.value) {
                            _status.value = activeStatusText()
                            updateForegroundNotification()
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onStudyPauseChanged = { paused ->
            val apply = {
                if (builtInActive) {
                    if (paused) {
                        pauseBuiltInRecognizer(releaseHard = true)
                    } else if (!isMicPaused()) {
                        scheduleBuiltInListen(320L)
                    }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                apply()
            } else {
                mainHandler.post(apply)
            }
        }
    }

    private fun isMicPaused(): Boolean = studyMicPaused || userPaused || screenOffPaused

    private fun stickyReturnPolicy(settings: Settings): Int =
        if (_micActive.value && settings.keepCaptureScreenOff) START_STICKY else START_NOT_STICKY

    private fun isBuiltInSttAvailable(): Boolean {
        if (SpeechRecognizer.isRecognitionAvailable(this)) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val settings = Settings(this)

        when (intent?.action) {
            ACTION_STOP_MIC -> {
                settings.micKeepRunning = false
                userPaused = false
                screenOffPaused = false
                stopMicCapture()
                syncWakeLock(settings)
                updateForegroundOrStop()
                return stickyReturnPolicy(settings)
            }
            ACTION_STOP_MEDIA -> {
                stopPlaybackCapture()
                syncWakeLock(settings)
                updateForegroundOrStop()
                return stickyReturnPolicy(settings)
            }
            ACTION_TOGGLE_PAUSE -> {
                userPaused = !userPaused
                syncWakeLock(settings)
                if (builtInActive) {
                    if (userPaused) pauseBuiltInRecognizer() else if (!isMicPaused()) scheduleBuiltInListen(220L)
                }
                _status.value = if (userPaused) "⏸ 상단 알림에서 일시중지됨" else activeStatusText()
                updateForegroundNotification()
                return stickyReturnPolicy(settings)
            }
            ACTION_REFINE_NOW -> {
                PatternWorker.runNow(this)
                _status.value = "🧩 상단 알림에서 영어 패턴 만들기 시작됨"
                updateForegroundNotification()
                return stickyReturnPolicy(settings)
            }
            ACTION_SYNC_SCREEN_OFF -> {
                val pm = getSystemService(PowerManager::class.java)
                val screenInteractive = pm?.isInteractive ?: true
                screenOffPaused = !screenInteractive && !settings.keepCaptureScreenOff
                syncWakeLock(settings)
                if (builtInActive) {
                    if (isMicPaused()) pauseBuiltInRecognizer() else scheduleBuiltInListen(220L)
                }
                if (_micActive.value || _mediaActive.value) {
                    _status.value = activeStatusText()
                    updateForegroundNotification()
                }
                return stickyReturnPolicy(settings)
            }
            ACTION_RESTART_MIC -> {
                if (!_micActive.value) return stickyReturnPolicy(settings)
                val stt = settings.sttModel
                if (stt.isBuiltIn) {
                    if (!isBuiltInSttAvailable()) {
                        _status.value = "이 기기에서 폰 기본 음성인식을 사용할 수 없어요. Whisper 또는 SenseVoice를 선택해 주세요."
                        stopMicCapture()
                        updateForegroundOrStop()
                        return stickyReturnPolicy(settings)
                    }
                    startBuiltInMicCapture(settings)
                } else {
                    if (!Models.ready(this, stt)) {
                        _status.value = "선택한 음성 모델(${stt.label})을 먼저 내려받으세요."
                        stopMicCapture()
                        updateForegroundOrStop()
                        return stickyReturnPolicy(settings)
                    }
                    startOnnxMicCapture(SpeechEngine.get(this), settings)
                }
                syncWakeLock(settings)
                syncRunningState()
                updateForegroundNotification()
                return stickyReturnPolicy(settings)
            }
            ACTION_STOP_ALL -> {
                settings.micKeepRunning = false
                userPaused = false
                screenOffPaused = false
                stopSelf()
                return START_NOT_STICKY
            }
        }

        // Handle OS sticky restart (intent == null) ONLY if user enabled keepCaptureScreenOff & had mic ON.
        val stickyRestartMic = intent == null && settings.micKeepRunning && settings.keepCaptureScreenOff
        val wantsMic = intent?.action == ACTION_START_MIC || stickyRestartMic
        val projectionData = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val projectionCode = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val wantsMedia = intent?.action == ACTION_START_MEDIA && projectionData != null

        if (!wantsMic && !wantsMedia) {
            updateForegroundOrStop()
            return START_NOT_STICKY
        }

        val willHaveMic = wantsMic || _micActive.value
        val willHaveMedia = wantsMedia || projection != null
        val types = foregroundTypes(willHaveMic, willHaveMedia)

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(willHaveMic, willHaveMedia), types)
        } catch (e: Exception) {
            stoppedWithError = true
            _status.value = "백그라운드 수집 시작 오류: ${e.message ?: e.toString()}"
            if (!_micActive.value && playbackJob == null) stopSelf()
            return START_NOT_STICKY
        }

        stoppedWithError = false

        if (wantsMic) {
            val stt = settings.sttModel
            if (stt.isBuiltIn) {
                if (!isBuiltInSttAvailable()) {
                    stoppedWithError = true
                    _status.value = "이 기기에서 폰 기본 음성인식을 사용할 수 없어요. Whisper 또는 SenseVoice를 선택해 주세요."
                    if (!_mediaActive.value && !wantsMedia) {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                } else {
                    settings.micKeepRunning = true
                    val pm = getSystemService(PowerManager::class.java)
                    screenOffPaused = !(pm?.isInteractive ?: true) && !settings.keepCaptureScreenOff
                    if (!builtInActive) {
                        startBuiltInMicCapture(settings)
                    }
                }
            } else {
                if (!Models.ready(this, stt)) {
                    stoppedWithError = true
                    _status.value = "음성 모델(${stt.label})이 없습니다. 먼저 내려받으세요."
                    if (!_mediaActive.value && !wantsMedia) {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                } else {
                    settings.micKeepRunning = true
                    val pm = getSystemService(PowerManager::class.java)
                    screenOffPaused = !(pm?.isInteractive ?: true) && !settings.keepCaptureScreenOff
                    if (micJob?.isActive != true) {
                        startOnnxMicCapture(SpeechEngine.get(this), settings)
                    }
                }
            }
        }

        if (wantsMedia) {
            val mediaModel = if (settings.sttModel.isBuiltIn) {
                Models.bestInstalledOnnxModel(this)
            } else {
                settings.sttModel.takeIf { Models.ready(this, it) }
            }
            if (mediaModel == null) {
                _status.value = "📺 폰 소리 수집을 하려면 Whisper 또는 SenseVoice 모델을 1개 이상 내려받으세요."
                if (!_micActive.value) {
                    stoppedWithError = true
                    stopSelf()
                    return START_NOT_STICKY
                }
            } else {
                startPlaybackCapture(SpeechEngine.get(this), projectionCode, projectionData)
            }
        }

        syncWakeLock(settings)
        syncRunningState()
        updateForegroundNotification()
        return stickyReturnPolicy(settings)
    }

    private fun syncWakeLock(settings: Settings) {
        if (_micActive.value && settings.keepCaptureScreenOff && !userPaused) {
            acquireWakeLock()
        } else {
            releaseWakeLock()
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EchoLingo:CaptureWakeLock").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun startOnnxMicCapture(engine: SpeechEngine, settings: Settings) {
        stopMicCapture()
        _micActive.value = true
        _running.value = true
        _status.value = activeStatusText()
        micJob = lifecycleScope.launch(Dispatchers.IO) {
            val route = acquirePreferredMicRoute(this@CaptureService, settings.preferExternalMic)
            val sourcePreset = settings.micSourcePreset
            _activeMicDevice.value = "${route.deviceLabel} · ${sourcePreset.label.substringBefore(" (")}"
            try {
                streamSpeechSegments(
                    openRecord = { micRecord(route.preferredInput, sourcePreset.androidSource) },
                    engine = engine,
                    vadThreshold = 0.38f,
                    minSilenceDuration = 0.95f,
                    maxSpeechDuration = 22f,
                    useNoiseSuppressor = false,
                    isPaused = { isMicPaused() },
                    onHardwareHeld = { _micHardwareHeld.value = it },
                    onLevel = { _micLevel.value = it },
                    onRms = { _micRms.value = it },
                ) { handleSegment(engine, it, fromMedia = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _micActive.value = false
                _micLevel.value = 0f
                _micRms.value = 0f
                micJob = null
                _status.value = "마이크 오류: ${e.message ?: e.toString()}"
                if (!_mediaActive.value) {
                    stoppedWithError = true
                    stopSelf()
                }
            } finally {
                route.close()
                _activeMicDevice.value = ""
            }
        }
    }

    private fun startBuiltInMicCapture(settings: Settings) {
        stopMicCapture()
        builtInActive = true
        builtInErrorStreak = 0
        _micActive.value = true
        _running.value = true
        val route = acquirePreferredMicRoute(this, settings.preferExternalMic)
        builtInRoute = route
        _activeMicDevice.value = "폰 기본 STT (${route.deviceLabel})"
        _debugInfo.value = "📱 폰 기본 한국어 음성인식 대기 중…"
        _status.value = activeStatusText()
        if (!isMicPaused()) {
            scheduleBuiltInListen(150L)
        }
    }

    private fun buildSpeechIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ko-KR")
        putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2600L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
    }

    private fun ensureBuiltInRecognizer(): SpeechRecognizer? {
        builtInRecognizer?.let { return it }
        val sr = runCatching {
            when {
                SpeechRecognizer.isRecognitionAvailable(this) -> SpeechRecognizer.createSpeechRecognizer(this)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(this) ->
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                else -> null
            }
        }.getOrNull() ?: return null
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                builtInErrorStreak = 0
                builtInLastPartial = ""
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {
                if (!builtInActive || isMicPaused()) return
                val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                _micLevel.value = norm
                _micRms.value = norm * 0.12f
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                _micLevel.value = 0f
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!partial.isNullOrBlank()) {
                    builtInLastPartial = partial
                    _debugInfo.value = "📱 실시간 인식: ${partial.take(40)}"
                }
            }

            override fun onResults(results: Bundle?) {
                builtInErrorStreak = 0
                _micLevel.value = 0f
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                    .ifBlank { builtInLastPartial }
                builtInLastPartial = ""
                if (text.isNotBlank()) {
                    _debugInfo.value = "📱 폰 기본 인식 완료 (${text.length}자)"
                    lifecycleScope.launch(Dispatchers.IO) {
                        ingestWithSentenceSplit(
                            newText = text,
                            source = Source.ME,
                            lang = "ko",
                            fromMedia = false,
                        )
                    }
                }
                if (builtInActive && !isMicPaused()) {
                    scheduleBuiltInListen(220L)
                }
            }

            override fun onError(error: Int) {
                _micLevel.value = 0f
                val rescued = builtInLastPartial.trim()
                builtInLastPartial = ""
                if (!builtInActive) return
                if (isMicPaused()) return
                if (rescued.length >= 6 &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                ) {
                    _debugInfo.value = "📱 폰 기본 인식 저장 (${rescued.length}자)"
                    lifecycleScope.launch(Dispatchers.IO) {
                        ingestWithSentenceSplit(
                            newText = rescued,
                            source = Source.ME,
                            lang = "ko",
                            fromMedia = false,
                        )
                    }
                }
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        _status.value = "마이크 권한이 필요합니다."
                        stopMicCapture()
                        updateForegroundOrStop()
                    }
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        scheduleBuiltInListen(260L)
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        recreateBuiltInRecognizer()
                        scheduleBuiltInListen(700L)
                    }
                    SpeechRecognizer.ERROR_AUDIO,
                    SpeechRecognizer.ERROR_CLIENT -> {
                        builtInErrorStreak++
                        recreateBuiltInRecognizer()
                        val backoff = (1000L * builtInErrorStreak.coerceAtMost(4))
                        _debugInfo.value = "📱 기본 음성인식 재연결 중…"
                        scheduleBuiltInListen(backoff)
                    }
                    else -> {
                        builtInErrorStreak++
                        val backoff = (1000L * builtInErrorStreak.coerceAtMost(5))
                        _debugInfo.value = "📱 기본 음성인식 대기 중 (code=$error)"
                        scheduleBuiltInListen(backoff)
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        builtInRecognizer = sr
        return sr
    }

    private fun recreateBuiltInRecognizer() {
        runCatching { builtInRecognizer?.cancel() }
        runCatching { builtInRecognizer?.destroy() }
        builtInRecognizer = null
        _micHardwareHeld.value = false
    }

    private fun pauseBuiltInRecognizer(releaseHard: Boolean = false) {
        builtInRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        builtInRestartRunnable = null
        builtInLastPartial = ""
        _micLevel.value = 0f
        _micRms.value = 0f
        if (releaseHard) {
            runCatching {
                builtInRecognizer?.cancel()
                builtInRecognizer?.destroy()
            }
            builtInRecognizer = null
            builtInRoute?.close()
            builtInRoute = null
        } else {
            runCatching { builtInRecognizer?.cancel() }
        }
        _micHardwareHeld.value = false
    }

    private fun scheduleBuiltInListen(delayMs: Long) {
        builtInRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            builtInRestartRunnable = null
            if (!builtInActive || isMicPaused()) return@Runnable
            if (builtInRoute == null) {
                val route = acquirePreferredMicRoute(this, Settings(this).preferExternalMic)
                builtInRoute = route
                _activeMicDevice.value = "폰 기본 STT (${route.deviceLabel})"
            }
            val sr = ensureBuiltInRecognizer()
            if (sr == null) {
                _status.value = "폰 기본 음성인식을 초기화하지 못했어요."
                stopMicCapture()
                updateForegroundOrStop()
                return@Runnable
            }
            _micHardwareHeld.value = true
            runCatching {
                sr.startListening(buildSpeechIntent())
            }.onFailure {
                recreateBuiltInRecognizer()
                scheduleBuiltInListen(1500L)
            }
        }
        builtInRestartRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun stopBuiltInMicCapture() {
        builtInActive = false
        builtInLastPartial = ""
        builtInRoute?.close()
        builtInRoute = null
        _micHardwareHeld.value = false
        val stopOnMain = {
            builtInRestartRunnable?.let { mainHandler.removeCallbacks(it) }
            builtInRestartRunnable = null
            runCatching {
                builtInRecognizer?.cancel()
                builtInRecognizer?.destroy()
            }
            builtInRecognizer = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopOnMain()
        } else {
            mainHandler.post(stopOnMain)
        }
    }

    private fun stopMicCapture() {
        micJob?.cancel()
        micJob = null
        stopBuiltInMicCapture()
        micFlushJob?.cancel()
        micFlushJob = null
        flushPendingAsync(fromMedia = false)
        _micActive.value = false
        _micLevel.value = 0f
        _micRms.value = 0f
        _activeMicDevice.value = ""
    }

    private fun startPlaybackCapture(engine: SpeechEngine, projectionCode: Int, projectionData: Intent) {
        stopPlaybackCapture()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = runCatching { mpm.getMediaProjection(projectionCode, projectionData) }.getOrNull()
        if (mp == null) {
            _mediaActive.value = false
            _status.value = "폰 소리 캡처 권한을 얻지 못했어요"
            if (!_micActive.value) {
                stoppedWithError = true
                stopSelf()
            }
            return
        }
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                projection = null
                playbackJob?.cancel()
                playbackJob = null
                _mediaActive.value = false
                _mediaLevel.value = 0f
                if (_micActive.value) {
                    _status.value = "폰 소리 캡처가 중단됨 · 마이크 수집 중"
                    updateForegroundNotification()
                } else {
                    _status.value = "폰 소리 캡처가 중단됨"
                    stoppedWithError = true
                    stopSelf()
                }
            }
        }, Handler(Looper.getMainLooper()))
        projection = mp
        _mediaActive.value = true
        _running.value = true
        _status.value = activeStatusText()
        playbackJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                streamSpeechSegments(
                    openRecord = { playbackRecord(mp) },
                    engine = engine,
                    vadThreshold = 0.40f,
                    minSilenceDuration = 1.05f,
                    maxSpeechDuration = 24f,
                    onLevel = { _mediaLevel.value = it },
                ) { handleSegment(engine, it, fromMedia = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _mediaActive.value = false
                _mediaLevel.value = 0f
                playbackJob = null
                runCatching { projection?.stop() }
                projection = null
                _status.value = "폰 소리 캡처 오류: ${e.message ?: e.toString()}"
                if (!_micActive.value) {
                    stoppedWithError = true
                    stopSelf()
                }
            }
        }
    }

    private fun stopPlaybackCapture() {
        playbackJob?.cancel()
        playbackJob = null
        mediaFlushJob?.cancel()
        mediaFlushJob = null
        flushPendingAsync(fromMedia = true)
        runCatching { projection?.stop() }
        projection = null
        _mediaActive.value = false
        _mediaLevel.value = 0f
    }

    private fun updateForegroundOrStop() {
        val mic = _micActive.value
        val media = _mediaActive.value
        if (!mic && !media) {
            stopSelf()
            return
        }
        _running.value = true
        _status.value = activeStatusText()
        updateForegroundNotification()
    }

    private fun updateForegroundNotification() {
        val mic = _micActive.value
        val media = _mediaActive.value
        if (!mic && !media) return
        runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(mic, media),
                foregroundTypes(mic, media),
            )
        }
    }

    private fun syncRunningState() {
        val active = _micActive.value || _mediaActive.value
        _running.value = active
        if (active) {
            _status.value = activeStatusText()
        }
    }

    private fun activeStatusText(): String = when {
        screenOffPaused && _micActive.value -> "🌙 화면 꺼짐 · 마이크 일시중지 (배터리 절약)"
        userPaused && _micActive.value -> "⏸ 상단 알림에서 일시중지됨"
        _micActive.value && _mediaActive.value -> "수집 중 (🎙 마이크 + 📺 폰 소리)"
        _micActive.value -> if (builtInActive) "수집 중 (📱 폰 기본 음성인식)" else "수집 중 (🎙 마이크만)"
        _mediaActive.value -> "수집 중 (📺 폰 소리만)"
        else -> "중지됨"
    }

    private fun foregroundTypes(mic: Boolean, media: Boolean): Int {
        var types = 0
        if (mic) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (media) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (types == 0) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        return types
    }

    private suspend fun handleSegment(engine: SpeechEngine, samples: FloatArray, fromMedia: Boolean) {
        // Ignore sub-0.7s clips (coughs, short fillers, fragments) before touching ASR.
        if (samples.size < (SAMPLE_RATE * 7) / 10) {
            samples.fill(0f)
            return
        }
        val settings = Settings(this)
        var acceptedText: String? = null
        var acceptedSource = if (fromMedia) Source.MEDIA else Source.ME
        var acceptedLang = "ko"
        var nextDebug: String? = null
        val durationSec = samples.size.toFloat() / SAMPLE_RATE

        try {
            // Measure raw loudness & SNR BEFORE any gain boost so distant/reverberant voices are rejected.
            val rawAudio = UtteranceFilter.measureAudioQuality(samples)
            if (!fromMedia) {
                val distantReason = UtteranceFilter.isTooDistant(rawAudio, settings.minMicRms)
                if (distantReason != null) {
                    _debugInfo.value = "제외: $distantReason"
                    return
                }
                enhanceSpeechForStt(samples, rawAudio.speechRms, highBoost = settings.micHighBoost)
            }

            asrLock.withLock {
                // Optional software neural speech denoiser (GTCRN / DPDFNet4 — runs AFTER raw capture, never affects AGC).
                val denoiserMode = settings.denoiserMode
                val shouldDenoise = denoiserMode != com.jacob.echolingo.data.DenoiserMode.OFF &&
                    Models.denoiserReady(this, denoiserMode) &&
                    (!fromMedia || settings.denoiseMedia)
                val speechSamples = if (shouldDenoise) {
                    engine.denoise(samples, denoiserMode)
                } else {
                    samples
                }
                val (source, similarity) = if (fromMedia) {
                    Source.MEDIA to null
                } else {
                    classifySpeaker(engine, speechSamples, settings)
                }
                if (settings.meOnly && source == Source.OTHER) {
                    val simText = similarity?.let { "%.2f".format(it) } ?: "-"
                    nextDebug = "다른 목소리로 제외됨 (유사도 $simText < ${"%.2f".format(settings.speakerThreshold)})"
                    return@withLock
                }
                val t = engine.transcribe(speechSamples)
                if (t.text.isBlank()) return@withLock

                val recScore = UtteranceFilter.scoreRecognition(
                    text = t.text,
                    durationSec = t.durationSec.takeIf { it > 0f } ?: durationSec,
                    audio = rawAudio,
                    fromMedia = fromMedia,
                    speakerSimilarity = similarity,
                )
                if (recScore.score < settings.minRecognitionScore) {
                    val why = recScore.reason?.let { " · $it" } ?: ""
                    nextDebug = "인식 점수 낮음 제외 (${"%.2f".format(recScore.score)} < ${"%.2f".format(settings.minRecognitionScore)}$why)"
                    return@withLock
                }

                acceptedText = t.text
                acceptedSource = source
                acceptedLang = t.lang
                nextDebug = buildString {
                    append("인식 ${"%.2f".format(recScore.score)}")
                    if (!fromMedia) append(" · 음량 ${"%.3f".format(rawAudio.speechRms)}")
                    if (similarity != null) append(" · 화자 ${"%.2f".format(similarity)}")
                    append(" · ${"%.1f".format(durationSec)}초")
                }
            }

            val text = acceptedText
            if (text != null) {
                ingestWithSentenceSplit(
                    newText = text,
                    source = acceptedSource,
                    lang = acceptedLang,
                    fromMedia = fromMedia,
                )
            }
            nextDebug?.let { _debugInfo.value = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _debugInfo.value = "인식 오류: ${e.message ?: e.toString()}"
        } finally {
            samples.fill(0f)
        }
    }

    /**
     * Stitches consecutive speech into rich 1-3 sentence context blocks (target 55..220 compact chars)
     * so connected Korean thoughts & YouTube lecture explanations stay intact instead of getting
     * chopped into tiny fragments. Still flushes cleanly after [SENTENCE_FLUSH_DELAY_MS] of silence.
     */
    private suspend fun ingestWithSentenceSplit(
        newText: String,
        source: String,
        lang: String,
        fromMedia: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val toInsert = ArrayList<Utterance>()
        var trailingToSchedule: PendingFragment? = null

        fun compactLen(s: String): Int =
            s.count { it in '가'..'힣' || it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

        bufferLock.withLock {
            val prev = if (fromMedia) pendingMedia else pendingMic
            val canMerge = prev != null &&
                prev.source == source &&
                (now - prev.updatedAt) <= SENTENCE_MERGE_WINDOW_MS &&
                (prev.text.length + newText.length) <= MAX_CONTEXT_MERGE_CHARS

            if (prev != null && !canMerge) {
                val cleanPrev = UtteranceFilter.cleanKoreanSurface(prev.text)
                if (UtteranceFilter.isMeaningful(cleanPrev)) {
                    toInsert.add(Utterance(text = cleanPrev, source = prev.source, lang = prev.lang, createdAt = prev.updatedAt))
                }
            }

            val combined = if (canMerge) "${prev.text} $newText" else newText
            val split = UtteranceFilter.splitCompletedSentences(combined)

            // Accumulate completed sentences into rich multi-clause / 2-sentence context blocks.
            val blockBuf = StringBuilder()
            for (sentence in split.completed) {
                val clean = UtteranceFilter.cleanKoreanSurface(sentence)
                if (clean.isBlank()) continue
                if (blockBuf.isNotEmpty() && blockBuf.length + 1 + clean.length > MAX_CONTEXT_BLOCK_CHARS) {
                    val readyBlock = blockBuf.toString().trim()
                    if (UtteranceFilter.isMeaningful(readyBlock)) {
                        toInsert.add(Utterance(text = readyBlock, source = source, lang = lang, createdAt = now))
                    }
                    blockBuf.clear()
                }
                if (blockBuf.isNotEmpty()) blockBuf.append(' ')
                blockBuf.append(clean)
                if (compactLen(blockBuf.toString()) >= TARGET_CONTEXT_MIN_CHARS) {
                    val readyBlock = blockBuf.toString().trim()
                    if (UtteranceFilter.isMeaningful(readyBlock)) {
                        toInsert.add(Utterance(text = readyBlock, source = source, lang = lang, createdAt = now))
                    }
                    blockBuf.clear()
                }
            }

            val tail = split.trailingIncomplete?.trim().orEmpty()
            val carried = buildString {
                if (blockBuf.isNotEmpty()) append(blockBuf.toString().trim())
                if (tail.isNotEmpty()) {
                    if (isNotEmpty()) append(' ')
                    append(tail)
                }
            }.trim()

            val nextPending = when {
                carried.isEmpty() -> null
                compactLen(carried) >= MAX_INCOMPLETE_COMPACT_CHARS -> {
                    val cleanCarried = UtteranceFilter.cleanKoreanSurface(carried)
                    if (UtteranceFilter.isMeaningful(cleanCarried)) {
                        toInsert.add(Utterance(text = cleanCarried, source = source, lang = lang, createdAt = now))
                    }
                    null
                }
                else -> PendingFragment(carried, source, lang, fromMedia, now)
            }

            if (fromMedia) {
                pendingMedia = nextPending
                mediaFlushJob?.cancel()
                mediaFlushJob = null
            } else {
                pendingMic = nextPending
                micFlushJob?.cancel()
                micFlushJob = null
            }
            trailingToSchedule = nextPending
        }

        if (toInsert.isNotEmpty()) {
            val dao = AppDatabase.get(this).utterances()
            for (u in toInsert) {
                dao.insert(u)
            }
            val last = toInsert.last()
            val prefix = if (fromMedia) "📺" else if (last.source == Source.ME) "🙋" else "👥"
            val suffix = if (toInsert.size > 1) " (+${toInsert.size - 1}문맥 저장)" else ""
            val line = "$prefix ${last.text.take(40)}$suffix"
            _status.value = "최근 수집: $line"
            lastCapturedLine = line
            refreshNotificationSilently()
        } else if (trailingToSchedule == null) {
            _debugInfo.value = "짧은 말/추임새 제외: ${newText.take(16)}"
        } else {
            _debugInfo.value = "문맥 이어듣는 중 (${trailingToSchedule.text.length}자): ${trailingToSchedule.text.take(28)}…"
        }

        trailingToSchedule?.let { frag ->
            val job = lifecycleScope.launch(Dispatchers.IO) {
                delay(SENTENCE_FLUSH_DELAY_MS)
                flushPending(fromMedia = frag.fromMedia, expectedUpdatedAt = frag.updatedAt)
            }
            if (fromMedia) mediaFlushJob = job else micFlushJob = job
        }
    }

    private suspend fun flushPending(fromMedia: Boolean, expectedUpdatedAt: Long? = null) {
        val frag = bufferLock.withLock {
            val cur = if (fromMedia) pendingMedia else pendingMic
            if (cur == null) return
            if (expectedUpdatedAt != null && cur.updatedAt != expectedUpdatedAt) return
            if (fromMedia) pendingMedia = null else pendingMic = null
            cur
        }
        if (UtteranceFilter.isMeaningful(frag.text)) {
            val u = Utterance(text = frag.text, source = frag.source, lang = frag.lang, createdAt = frag.updatedAt)
            AppDatabase.get(this).utterances().insert(u)
            val prefix = if (fromMedia) "📺" else if (u.source == Source.ME) "🙋" else "👥"
            val line = "$prefix ${u.text.take(40)}"
            _status.value = "최근 수집: $line"
            lastCapturedLine = line
            refreshNotificationSilently()
        }
    }

    private fun flushPendingAsync(fromMedia: Boolean) {
        shutdownScope.launch {
            runCatching { flushPending(fromMedia) }
        }
    }

    /**
     * Pure-software speech pre-conditioning for Whisper/SenseVoice (keeps raw AudioSource.MIC intact):
     * 1) Removes DC bias and <85 Hz rumble (AC/fan hum, hand/desk thumps) via 1st-order high-pass filter.
     * 2) Levels speech using active speech RMS (immune to 1ms plosive spikes!) + smooth tanh soft-limiter.
     */
    private fun enhanceSpeechForStt(samples: FloatArray, speechRms: Float, highBoost: Boolean) {
        if (samples.isEmpty()) return
        // 1. Remove DC offset + 85Hz high-pass filter (alpha = 0.967 at 16kHz)
        var mean = 0.0
        for (s in samples) mean += s
        val dc = (mean / samples.size).toFloat()
        val alpha = 0.967f
        var prevIn = samples[0] - dc
        var prevOut = 0f
        samples[0] = 0f
        for (i in 1 until samples.size) {
            val cur = samples[i] - dc
            val hp = alpha * (prevOut + cur - prevIn)
            samples[i] = hp
            prevIn = cur
            prevOut = hp
        }

        // 2. RMS-targeted automatic leveling + soft limiter (optimal Whisper RMS ~0.15f)
        if (speechRms > 0.003f) {
            val targetRms = if (highBoost) 0.19f else 0.15f
            val maxGain = if (highBoost) 8.5f else 6.0f
            val gain = (targetRms / speechRms).coerceIn(1.0f, maxGain)
            if (gain > 1.05f) {
                for (i in samples.indices) {
                    val v = samples[i] * gain
                    // Smooth soft-clip above ±0.80 so loud syllables never distort harshly
                    samples[i] = if (abs(v) > 0.80f) tanh(v.toDouble()).toFloat() else v
                }
            }
        }
    }

    private fun refreshNotificationSilently() {
        val mic = _micActive.value
        val media = _mediaActive.value
        if (!mic && !media) return
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(mic, media))
        }
    }

    private fun getCachedVoiceprint(settings: Settings): FloatArray? {
        val ver = Settings.voiceprintVersion
        if (cachedVoiceprintVersion != ver) {
            cachedVoiceprint = settings.voiceprint
            cachedVoiceprintVersion = ver
        }
        return cachedVoiceprint
    }

    private fun classifySpeaker(engine: SpeechEngine, samples: FloatArray, settings: Settings): Pair<String, Float?> {
        val voiceprint = getCachedVoiceprint(settings) ?: return Source.ME to null
        val similarity = SpeechEngine.cosine(engine.embed(samples), voiceprint)
        val source = if (similarity >= settings.speakerThreshold) Source.ME else Source.OTHER
        return source to similarity
    }

    override fun onDestroy() {
        onStudyPauseChanged = null
        runCatching { unregisterReceiver(screenReceiver) }
        stopMicCapture()
        stopPlaybackCapture()
        releaseWakeLock()
        _running.value = false
        if (!stoppedWithError) {
            _status.value = "중지됨"
        }
        // Offload native release off main thread to avoid ANR if an ASR decode is finishing.
        shutdownScope.launch { SpeechEngine.shutdown() }
        super.onDestroy()
    }

    private fun buildNotification(withMic: Boolean, withMedia: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "말소리 수집", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val togglePausePi = PendingIntent.getService(
            this,
            1,
            Intent(this, CaptureService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val refinePi = PendingIntent.getService(
            this,
            2,
            Intent(this, CaptureService::class.java).setAction(ACTION_REFINE_NOW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPi = PendingIntent.getService(
            this,
            3,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val title = when {
            screenOffPaused && withMic -> "EchoLingo 화면 꺼짐 일시중지"
            userPaused -> "EchoLingo 일시중지됨"
            withMic && withMedia -> "EchoLingo 수집 중 (마이크 + 폰 소리)"
            withMedia -> "EchoLingo 수집 중 (폰 소리)"
            builtInActive -> "EchoLingo 수집 중 (폰 기본 음성인식)"
            else -> "EchoLingo 수집 중 (마이크)"
        }
        val body = lastCapturedLine?.let { "최근: $it" }
            ?: "말소리를 텍스트로만 저장하고 오디오는 바로 폐기합니다"
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_echolingo)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        if (withMic) {
            builder.addAction(0, if (userPaused) "▶ 재개" else "⏸ 일시중지", togglePausePi)
        }
        builder.addAction(0, "🧩 패턴 만들기", refinePi)
        builder.addAction(0, "■ 중지", stopPi)
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1
        private const val SENTENCE_MERGE_WINDOW_MS = 10_000L
        private const val SENTENCE_FLUSH_DELAY_MS = 7_000L
        private const val TARGET_CONTEXT_MIN_CHARS = 55
        private const val MAX_CONTEXT_BLOCK_CHARS = 220
        private const val MAX_CONTEXT_MERGE_CHARS = 260
        private const val MAX_INCOMPLETE_COMPACT_CHARS = 110
        private const val EXTRA_CODE = "projection_code"
        private const val EXTRA_DATA = "projection_data"
        private const val ACTION_START_MIC = "com.jacob.echolingo.START_MIC"
        private const val ACTION_STOP_MIC = "com.jacob.echolingo.STOP_MIC"
        private const val ACTION_RESTART_MIC = "com.jacob.echolingo.RESTART_MIC"
        private const val ACTION_SYNC_SCREEN_OFF = "com.jacob.echolingo.SYNC_SCREEN_OFF"
        private const val ACTION_START_MEDIA = "com.jacob.echolingo.START_MEDIA"
        private const val ACTION_STOP_MEDIA = "com.jacob.echolingo.STOP_MEDIA"
        private const val ACTION_TOGGLE_PAUSE = "com.jacob.echolingo.TOGGLE_PAUSE"
        private const val ACTION_REFINE_NOW = "com.jacob.echolingo.REFINE_NOW"
        private const val ACTION_STOP_ALL = "com.jacob.echolingo.STOP_ALL"

        private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var studyMicPaused: Boolean = false

        @Volatile
        private var onStudyPauseChanged: ((Boolean) -> Unit)? = null

        private val _micHardwareHeld = MutableStateFlow(false)
        private val _running = MutableStateFlow(false)
        private val _micActive = MutableStateFlow(false)
        private val _mediaActive = MutableStateFlow(false)
        private val _status = MutableStateFlow("중지됨")
        private val _debugInfo = MutableStateFlow("")
        private val _micLevel = MutableStateFlow(0f)
        private val _micRms = MutableStateFlow(0f)
        private val _activeMicDevice = MutableStateFlow("")
        private val _mediaLevel = MutableStateFlow(0f)

        val running: StateFlow<Boolean> = _running
        val micActive: StateFlow<Boolean> = _micActive
        val mediaActive: StateFlow<Boolean> = _mediaActive
        val status: StateFlow<String> = _status
        val debugInfo: StateFlow<String> = _debugInfo
        val micLevel: StateFlow<Float> = _micLevel
        val micRms: StateFlow<Float> = _micRms
        val activeMicDevice: StateFlow<String> = _activeMicDevice
        val mediaLevel: StateFlow<Float> = _mediaLevel

        /** Temporarily pauses background mic capture while the learner speaks in Review/Talk screens. */
        fun setStudyMicPaused(paused: Boolean) {
            studyMicPaused = paused
            onStudyPauseChanged?.invoke(paused)
        }

        /**
         * Pauses background mic capture and suspends until AudioRecord / SpeechRecognizer has truly
         * released hardware microphone access so in-app speaking tests never suffer mic contention.
         */
        suspend fun pauseMicForStudyAndWait(timeoutMs: Long = 900L) {
            val wasActive = _micActive.value || _micHardwareHeld.value
            setStudyMicPaused(true)
            if (wasActive) {
                withTimeoutOrNull(timeoutMs) {
                    _micHardwareHeld.first { !it }
                }
                delay(180L)
            }
        }

        fun resumeMicFromStudy() {
            setStudyMicPaused(false)
        }

        fun startMic(context: Context) {
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_START_MIC)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopMic(context: Context) {
            if (!_running.value) return
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_STOP_MIC)
            context.startService(intent)
        }

        /** Hot-restarts active mic capture when STT model, Bluetooth toggle, or mic audio source changes. */
        fun restartMicIfActive(context: Context) {
            if (!_running.value || !_micActive.value) return
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_RESTART_MIC)
            context.startService(intent)
        }

        /** Applies updated screen-off capture policy (WakeLock + screen-off pause) immediately. */
        fun syncScreenOffPolicy(context: Context) {
            if (!_running.value) return
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_SYNC_SCREEN_OFF)
            context.startService(intent)
        }

        fun startMedia(context: Context, projectionCode: Int, projectionData: Intent) {
            val intent = Intent(context, CaptureService::class.java)
                .setAction(ACTION_START_MEDIA)
                .putExtra(EXTRA_CODE, projectionCode)
                .putExtra(EXTRA_DATA, projectionData)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopMedia(context: Context) {
            if (!_running.value) return
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_STOP_MEDIA)
            context.startService(intent)
        }

        fun stop(context: Context) {
            Settings(context).micKeepRunning = false
            context.stopService(Intent(context, CaptureService::class.java))
        }
    }
}
