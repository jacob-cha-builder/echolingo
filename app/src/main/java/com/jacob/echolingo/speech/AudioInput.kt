package com.jacob.echolingo.speech

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import com.jacob.echolingo.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

private val FORMAT = AudioFormat.Builder()
    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
    .setSampleRate(SAMPLE_RATE)
    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
    .build()

// Skip Silero VAD ONNX inference during prolonged pure silence / DRM-muted 0-frames (~1s hangover).
private const val SILENCE_RMS_THRESHOLD = 0.0035f
private const val SILENCE_HANGOVER_FRAMES = 32

private fun bufferBytes(): Int {
    val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    return maxOf(min, SAMPLE_RATE * 2)
}

private fun AudioRecord.ensureInitialized(label: String): AudioRecord {
    if (state != AudioRecord.STATE_INITIALIZED) {
        release()
        throw IllegalStateException("$label 오디오 녹음을 초기화할 수 없습니다")
    }
    return this
}

@SuppressLint("MissingPermission")
fun micRecord(): AudioRecord = AudioRecord.Builder()
    .setAudioSource(MediaRecorder.AudioSource.MIC)
    .setAudioFormat(FORMAT)
    .setBufferSizeInBytes(bufferBytes())
    .build()
    .ensureInitialized("마이크")

@SuppressLint("MissingPermission")
fun playbackRecord(projection: MediaProjection): AudioRecord = AudioRecord.Builder()
    .setAudioFormat(FORMAT)
    .setBufferSizeInBytes(bufferBytes())
    .setAudioPlaybackCaptureConfig(
        AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build(),
    )
    .build()
    .ensureInitialized("폰 소리 캡처")

/**
 * Captures PCM audio, skips ONNX VAD during prolonged digital silence, accumulates exact
 * `VAD_WINDOW_SIZE` (512-sample) frames for Silero VAD, and dispatches segments asynchronously
 * so ASR inference never stalls `record.read()`.
 */
suspend fun streamSpeechSegments(
    record: AudioRecord,
    engine: SpeechEngine,
    vadThreshold: Float = 0.45f,
    minSilenceDuration: Float = 0.60f,
    isPaused: () -> Boolean = { false },
    onLevel: (Float) -> Unit = {},
    onSegment: suspend (FloatArray) -> Unit,
) = withContext(Dispatchers.IO) {
    val vad = engine.newVad(threshold = vadThreshold, minSilenceDuration = minSilenceDuration)
    val readBuf = ShortArray(VAD_WINDOW_SIZE * 2)
    val vadWindow = FloatArray(VAD_WINDOW_SIZE)
    var vadFilled = 0
    var activeHangover = 0
    val segments = Channel<FloatArray>(
        capacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { it.fill(0f) },
    )
    val cancelHandle = coroutineContext[Job]?.invokeOnCompletion {
        runCatching { record.stop() }
    }

    try {
        coroutineScope {
            val consumer = launch(Dispatchers.Default) {
                for (segment in segments) {
                    onSegment(segment)
                }
            }
            record.startRecording()
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = record.read(readBuf, 0, readBuf.size)
                    if (n < 0) {
                        currentCoroutineContext().ensureActive()
                        throw IllegalStateException("오디오 읽기 오류 (code=$n)")
                    }
                    if (n == 0) continue

                    if (isPaused()) {
                        onLevel(0f)
                        vadFilled = 0
                        activeHangover = 0
                        continue
                    }

                    var sumSq = 0.0
                    for (i in 0 until n) {
                        val s = readBuf[i] / 32768f
                        sumSq += (s * s).toDouble()
                    }
                    val rms = sqrt(sumSq / n).toFloat()
                    onLevel((rms * 4f).coerceIn(0f, 1f))

                    if (rms >= SILENCE_RMS_THRESHOLD) {
                        activeHangover = SILENCE_HANGOVER_FRAMES
                    } else if (activeHangover > 0) {
                        activeHangover--
                    } else {
                        // Prolonged digital silence: skip VAD inference to save CPU/battery.
                        vadFilled = 0
                        continue
                    }

                    for (i in 0 until n) {
                        vadWindow[vadFilled++] = readBuf[i] / 32768f
                        if (vadFilled == VAD_WINDOW_SIZE) {
                            vad.acceptWaveform(vadWindow)
                            vadFilled = 0
                            while (!vad.empty()) {
                                val segment = vad.front().samples
                                vad.pop()
                                segments.trySend(segment)
                            }
                        }
                    }
                }
            } finally {
                onLevel(0f)
                // Flush any trailing speech segment cleanly if stopping normally.
                runCatching {
                    vad.flush()
                    while (!vad.empty()) {
                        val segment = vad.front().samples
                        vad.pop()
                        segments.trySend(segment)
                    }
                }
                segments.close()
                consumer.cancel()
            }
        }
    } finally {
        cancelHandle?.dispose()
        readBuf.fill(0)
        vadWindow.fill(0f)
        runCatching { record.stop() }
        runCatching { record.release() }
        runCatching { vad.release() }
    }
}

@SuppressLint("MissingPermission")
suspend fun enrollVoice(context: Context, seconds: Int, onProgress: (Float) -> Unit): FloatArray =
    withContext(Dispatchers.IO) {
        val engine = SpeechEngine.get(context)
        val vad = engine.newVad()
        val record = micRecord()
        val speech = ArrayList<FloatArray>()
        val readBuf = ShortArray(VAD_WINDOW_SIZE * 2)
        val vadWindow = FloatArray(VAD_WINDOW_SIZE)
        var vadFilled = 0
        val target = SAMPLE_RATE * seconds
        var total = 0
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion {
            runCatching { record.stop() }
        }
        var all: FloatArray? = null
        record.startRecording()
        try {
            while (total < target) {
                currentCoroutineContext().ensureActive()
                val n = record.read(readBuf, 0, readBuf.size)
                if (n < 0) {
                    currentCoroutineContext().ensureActive()
                    throw IllegalStateException("마이크 읽기 오류 (code=$n)")
                }
                if (n == 0) continue
                total += n
                for (i in 0 until n) {
                    vadWindow[vadFilled++] = readBuf[i] / 32768f
                    if (vadFilled == VAD_WINDOW_SIZE) {
                        vad.acceptWaveform(vadWindow)
                        vadFilled = 0
                        while (!vad.empty()) {
                            speech += vad.front().samples
                            vad.pop()
                        }
                    }
                }
                onProgress((total.toFloat() / target).coerceIn(0f, 1f))
            }
            vad.flush()
            while (!vad.empty()) {
                speech += vad.front().samples
                vad.pop()
            }

            val joined = FloatArray(speech.sumOf { it.size })
            all = joined
            var offset = 0
            for (s in speech) {
                s.copyInto(joined, offset)
                offset += s.size
            }
            require(joined.size >= SAMPLE_RATE * 3) { "말소리가 충분하지 않아요. 조용한 곳에서 계속 말하며 다시 시도하세요." }
            val embedding = engine.embed(joined)
            require(embedding.isNotEmpty()) { "목소리 특징을 추출하지 못했어요. 다시 시도하세요." }
            embedding
        } finally {
            cancelHandle?.dispose()
            readBuf.fill(0)
            vadWindow.fill(0f)
            speech.forEach { it.fill(0f) }
            speech.clear()
            all?.fill(0f)
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { vad.release() }
        }
    }

data class EnrollUiState(
    val inProgress: Boolean = false,
    val progress: Float = 0f,
    val message: String? = null,
)

/** Process-scoped enrollment runner so switching tabs never cancels voice enrollment. */
object VoiceEnrollment {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(EnrollUiState())
    val state: StateFlow<EnrollUiState> = _state

    fun start(context: Context, seconds: Int = 10) {
        if (_state.value.inProgress) return
        val appContext = context.applicationContext
        _state.value = EnrollUiState(inProgress = true, progress = 0f, message = null)
        scope.launch {
            try {
                val embedding = enrollVoice(appContext, seconds) { p ->
                    _state.value = EnrollUiState(inProgress = true, progress = p)
                }
                Settings(appContext).voiceprint = embedding
                _state.value = EnrollUiState(inProgress = false, progress = 1f, message = "목소리를 등록했어요.")
            } catch (e: CancellationException) {
                _state.value = EnrollUiState()
                throw e
            } catch (e: Exception) {
                _state.value = EnrollUiState(inProgress = false, message = e.message ?: "목소리 등록에 실패했어요.")
            }
        }
    }

    fun clearMessage() {
        _state.value = _state.value.copy(message = null)
    }
}
