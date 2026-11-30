package com.jacob.echolingo.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.jacob.echolingo.MainActivity
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Source
import com.jacob.echolingo.data.Utterance
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.speech.Models
import com.jacob.echolingo.speech.SAMPLE_RATE
import com.jacob.echolingo.speech.SpeechEngine
import com.jacob.echolingo.speech.micRecord
import com.jacob.echolingo.speech.playbackRecord
import com.jacob.echolingo.speech.streamSpeechSegments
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
import kotlin.math.abs

class CaptureService : LifecycleService() {

    private var projection: MediaProjection? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var micJob: Job? = null
    private var playbackJob: Job? = null
    private var stoppedWithError = false
    private val asrLock = Mutex()
    private var cachedVoiceprintVersion = -1
    private var cachedVoiceprint: FloatArray? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val settings = Settings(this)

        when (intent?.action) {
            ACTION_STOP_MIC -> {
                settings.micKeepRunning = false
                stopMicCapture()
                updateForegroundOrStop()
                return if (_micActive.value) START_STICKY else START_NOT_STICKY
            }
            ACTION_STOP_MEDIA -> {
                stopPlaybackCapture()
                updateForegroundOrStop()
                return if (_micActive.value) START_STICKY else START_NOT_STICKY
            }
        }

        // Handle OS sticky restart (intent == null) by resuming mic if user had kept it ON.
        val stickyRestartMic = intent == null && settings.micKeepRunning
        val wantsMic = intent?.action == ACTION_START_MIC || stickyRestartMic
        val projectionData = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val projectionCode = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val wantsMedia = intent?.action == ACTION_START_MEDIA && projectionData != null

        if (!wantsMic && !wantsMedia) {
            updateForegroundOrStop()
            return START_NOT_STICKY
        }

        val willHaveMic = wantsMic || micJob?.isActive == true
        val willHaveMedia = wantsMedia || projection != null
        val types = foregroundTypes(willHaveMic, willHaveMedia)

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(willHaveMic, willHaveMedia), types)
        } catch (e: Exception) {
            stoppedWithError = true
            _status.value = "포그라운드 서비스 시작 오류: ${e.message ?: e.toString()}"
            if (micJob == null && playbackJob == null) stopSelf()
            return START_NOT_STICKY
        }

        if (!Models.ready(this)) {
            stoppedWithError = true
            _status.value = "음성 모델이 없습니다. 먼저 모델을 내려받으세요."
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWakeLock()
        val engine = SpeechEngine.get(this)
        stoppedWithError = false

        if (wantsMic) {
            settings.micKeepRunning = true
            if (micJob?.isActive != true) {
                startMicCapture(engine)
            }
        }
        if (wantsMedia) {
            startPlaybackCapture(engine, projectionCode, projectionData)
        }

        syncRunningState()
        return if (_micActive.value) START_STICKY else START_NOT_STICKY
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

    private fun startMicCapture(engine: SpeechEngine) {
        stopMicCapture()
        _micActive.value = true
        _running.value = true
        _status.value = activeStatusText()
        micJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                streamSpeechSegments(
                    record = micRecord(),
                    engine = engine,
                    isPaused = { studyMicPaused },
                    onLevel = { _micLevel.value = it },
                ) { handleSegment(engine, it, fromMedia = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _micActive.value = false
                _micLevel.value = 0f
                micJob = null
                _status.value = "마이크 오류: ${e.message ?: e.toString()}"
                if (!_mediaActive.value) {
                    stoppedWithError = true
                    stopSelf()
                }
            }
        }
    }

    private fun stopMicCapture() {
        micJob?.cancel()
        micJob = null
        _micActive.value = false
        _micLevel.value = 0f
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
                    record = playbackRecord(mp),
                    engine = engine,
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
        _micActive.value && _mediaActive.value -> "수집 중 (🎙 마이크 + 📺 폰 소리)"
        _micActive.value -> "수집 중 (🎙 마이크만)"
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
        var utteranceToInsert: Utterance? = null
        var nextStatus: String? = null
        var nextDebug: String? = null

        try {
            // Boost quiet arm's-length microphone speech gently so ASR matches digital playback clarity.
            if (!fromMedia) {
                normalizeQuietMic(samples)
            }
            asrLock.withLock {
                val (source, similarity) = if (fromMedia) {
                    Source.MEDIA to null
                } else {
                    classifySpeaker(engine, samples, settings)
                }
                if (settings.meOnly && source == Source.OTHER) {
                    val simText = similarity?.let { "%.2f".format(it) } ?: "-"
                    nextDebug = "다른 목소리로 제외됨 (유사도 $simText < ${"%.2f".format(settings.speakerThreshold)})"
                    return@withLock
                }
                val t = engine.transcribe(samples)
                if (!UtteranceFilter.isMeaningful(t.text)) {
                    nextDebug = "짧은 말/추임새 제외: ${t.text.take(16)}"
                    return@withLock
                }
                utteranceToInsert = Utterance(
                    text = t.text,
                    source = source,
                    lang = t.lang,
                    createdAt = System.currentTimeMillis(),
                )
                val prefix = if (fromMedia) "📺" else if (source == Source.ME) "🙋" else "👥"
                nextStatus = "최근 수집: $prefix ${t.text.take(40)}"
                nextDebug = if (similarity != null) {
                    "화자 유사도 ${"%.2f".format(similarity)} · ${"%.1f".format(samples.size.toFloat() / SAMPLE_RATE)}초"
                } else {
                    "${if (fromMedia) "폰 소리" else "마이크"} · ${"%.1f".format(samples.size.toFloat() / SAMPLE_RATE)}초"
                }
            }
            // DB write outside asrLock to keep ASR lock contention minimal.
            utteranceToInsert?.let { AppDatabase.get(this).utterances().insert(it) }
            nextStatus?.let { _status.value = it }
            nextDebug?.let { _debugInfo.value = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _debugInfo.value = "인식 오류: ${e.message ?: e.toString()}"
        } finally {
            samples.fill(0f)
        }
    }

    private fun normalizeQuietMic(samples: FloatArray) {
        var peak = 0f
        for (s in samples) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        if (peak in 0.015f..0.35f) {
            val gain = (0.55f / peak).coerceAtMost(4.0f)
            for (i in samples.indices) {
                samples[i] = (samples[i] * gain).coerceIn(-1f, 1f)
            }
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
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val title = when {
            withMic && withMedia -> "EchoLingo 수집 중 (마이크 + 폰 소리)"
            withMedia -> "EchoLingo 수집 중 (폰 소리)"
            else -> "EchoLingo 수집 중 (마이크)"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText("말소리를 텍스트로만 저장하고 오디오는 바로 폐기합니다")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_CODE = "projection_code"
        private const val EXTRA_DATA = "projection_data"
        private const val ACTION_START_MIC = "com.jacob.echolingo.START_MIC"
        private const val ACTION_STOP_MIC = "com.jacob.echolingo.STOP_MIC"
        private const val ACTION_START_MEDIA = "com.jacob.echolingo.START_MEDIA"
        private const val ACTION_STOP_MEDIA = "com.jacob.echolingo.STOP_MEDIA"

        private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var studyMicPaused: Boolean = false

        private val _running = MutableStateFlow(false)
        private val _micActive = MutableStateFlow(false)
        private val _mediaActive = MutableStateFlow(false)
        private val _status = MutableStateFlow("중지됨")
        private val _debugInfo = MutableStateFlow("")
        private val _micLevel = MutableStateFlow(0f)
        private val _mediaLevel = MutableStateFlow(0f)

        val running: StateFlow<Boolean> = _running
        val micActive: StateFlow<Boolean> = _micActive
        val mediaActive: StateFlow<Boolean> = _mediaActive
        val status: StateFlow<String> = _status
        val debugInfo: StateFlow<String> = _debugInfo
        val micLevel: StateFlow<Float> = _micLevel
        val mediaLevel: StateFlow<Float> = _mediaLevel

        /** Temporarily pauses background mic capture while the learner speaks in Review/Talk screens. */
        fun setStudyMicPaused(paused: Boolean) {
            studyMicPaused = paused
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
