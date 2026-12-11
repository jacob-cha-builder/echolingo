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
import com.jacob.echolingo.R
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Source
import com.jacob.echolingo.data.Utterance
import com.jacob.echolingo.data.UtteranceFilter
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private var lastCapturedLine: String? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val settings = Settings(this)

        when (intent?.action) {
            ACTION_STOP_MIC -> {
                settings.micKeepRunning = false
                userPaused = false
                stopMicCapture()
                updateForegroundOrStop()
                return if (_micActive.value) START_STICKY else START_NOT_STICKY
            }
            ACTION_STOP_MEDIA -> {
                stopPlaybackCapture()
                updateForegroundOrStop()
                return if (_micActive.value) START_STICKY else START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                userPaused = !userPaused
                _status.value = if (userPaused) "⏸ 상단 알림에서 일시중지됨" else activeStatusText()
                updateForegroundNotification()
                return if (_micActive.value) START_STICKY else START_NOT_STICKY
            }
            ACTION_REFINE_NOW -> {
                PatternWorker.runNow(this)
                _status.value = "🧩 상단 알림에서 패턴 정제 시작됨"
                updateForegroundNotification()
                return if (_micActive.value) START_STICKY else START_NOT_STICKY
            }
            ACTION_STOP_ALL -> {
                settings.micKeepRunning = false
                userPaused = false
                stopSelf()
                return START_NOT_STICKY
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
            val route = acquirePreferredMicRoute(this@CaptureService, Settings(this@CaptureService).preferExternalMic)
            _activeMicDevice.value = route.deviceLabel
            try {
                streamSpeechSegments(
                    record = micRecord(route.preferredInput),
                    engine = engine,
                    vadThreshold = 0.38f,
                    minSilenceDuration = 0.60f,
                    useNoiseSuppressor = false,
                    isPaused = { studyMicPaused || userPaused },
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

    private fun stopMicCapture() {
        micJob?.cancel()
        micJob = null
        micFlushJob?.cancel()
        micFlushJob = null
        flushPendingAsync(fromMedia = false)
        _micActive.value = false
        _micLevel.value = 0f
        _micRms.value = 0f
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
                    vadThreshold = 0.40f,
                    minSilenceDuration = 0.65f,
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
                // Optional software neural speech denoiser (GTCRN / DPDFNet4 — runs AFTER raw MIC capture, never affects AGC).
                val denoiserMode = settings.denoiserMode
                val speechSamples = if (!fromMedia && denoiserMode != com.jacob.echolingo.data.DenoiserMode.OFF && Models.denoiserReady(this, denoiserMode)) {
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
     * Stitches brief mid-sentence pauses and splits immediately whenever a sentence completes,
     * saving each complete sentence as its own clean Utterance row.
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

        bufferLock.withLock {
            val prev = if (fromMedia) pendingMedia else pendingMic
            val canMerge = prev != null &&
                prev.source == source &&
                (now - prev.updatedAt) <= SENTENCE_MERGE_WINDOW_MS &&
                (prev.text.length + newText.length) <= 150

            if (prev != null && !canMerge) {
                if (UtteranceFilter.isMeaningful(prev.text)) {
                    toInsert.add(Utterance(text = prev.text, source = prev.source, lang = prev.lang, createdAt = prev.updatedAt))
                }
            }

            val combined = if (canMerge) "${prev.text} $newText" else newText
            val split = UtteranceFilter.splitCompletedSentences(combined)

            for (sentence in split.completed) {
                if (UtteranceFilter.isMeaningful(sentence)) {
                    toInsert.add(Utterance(text = sentence, source = source, lang = lang, createdAt = now))
                }
            }

            val tail = split.trailingIncomplete?.trim().orEmpty()
            val tailCompactLen = tail.count { it in '가'..'힣' || it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            val nextPending = when {
                tail.isEmpty() -> null
                tailCompactLen >= 38 -> {
                    // Long enough clause without terminal ending: save immediately so nothing lags.
                    if (UtteranceFilter.isMeaningful(tail)) {
                        toInsert.add(Utterance(text = tail, source = source, lang = lang, createdAt = now))
                    }
                    null
                }
                else -> PendingFragment(tail, source, lang, fromMedia, now)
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
            val suffix = if (toInsert.size > 1) " (+${toInsert.size - 1}문장 분리)" else ""
            val line = "$prefix ${last.text.take(36)}$suffix"
            _status.value = "최근 수집: $line"
            lastCapturedLine = line
            refreshNotificationSilently()
        } else if (trailingToSchedule == null) {
            _debugInfo.value = "짧은 말/추임새 제외: ${newText.take(16)}"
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
            userPaused -> "EchoLingo 일시중지됨"
            withMic && withMedia -> "EchoLingo 수집 중 (마이크 + 폰 소리)"
            withMedia -> "EchoLingo 수집 중 (폰 소리)"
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
        builder.addAction(0, "🧩 지금 정제", refinePi)
        builder.addAction(0, "■ 중지", stopPi)
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1
        private const val SENTENCE_MERGE_WINDOW_MS = 5_500L
        private const val SENTENCE_FLUSH_DELAY_MS = 4_500L
        private const val EXTRA_CODE = "projection_code"
        private const val EXTRA_DATA = "projection_data"
        private const val ACTION_START_MIC = "com.jacob.echolingo.START_MIC"
        private const val ACTION_STOP_MIC = "com.jacob.echolingo.STOP_MIC"
        private const val ACTION_START_MEDIA = "com.jacob.echolingo.START_MEDIA"
        private const val ACTION_STOP_MEDIA = "com.jacob.echolingo.STOP_MEDIA"
        private const val ACTION_TOGGLE_PAUSE = "com.jacob.echolingo.TOGGLE_PAUSE"
        private const val ACTION_REFINE_NOW = "com.jacob.echolingo.REFINE_NOW"
        private const val ACTION_STOP_ALL = "com.jacob.echolingo.STOP_ALL"

        private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var studyMicPaused: Boolean = false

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
