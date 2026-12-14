package com.jacob.echolingo.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.jacob.echolingo.capture.CaptureService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun rememberTts(): (String) -> Unit {
    val context = LocalContext.current
    val holder = remember { arrayOfNulls<TextToSpeech>(1) }
    val ready = remember { booleanArrayOf(false) }
    DisposableEffect(Unit) {
        var initializedSync = false
        val tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready[0] = true
                val instance = holder[0]
                if (instance != null) {
                    instance.language = Locale.US
                } else {
                    initializedSync = true
                }
            }
        }
        holder[0] = tts
        if (initializedSync) {
            tts.language = Locale.US
        }
        onDispose {
            ready[0] = false
            holder[0] = null
            tts.stop()
            tts.shutdown()
        }
    }
    return { text ->
        val tts = holder[0]
        if (tts != null && ready[0]) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "echo")
        }
    }
}

@Stable
class SpeechInputController internal constructor() {
    var listening by mutableStateOf(false)
        internal set
    var partialText by mutableStateOf("")
        internal set
    var level by mutableFloatStateOf(0f)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set

    internal var onStart: () -> Unit = {}
    internal var onStop: () -> Unit = {}
    internal var onCancel: () -> Unit = {}

    fun start() = onStart()
    fun stop() = onStop()
    fun cancel() = onCancel()
}

/**
 * Native in-app speech recognition (no external Google Voice Input popup!).
 * Safely pauses and waits for CaptureService to release the hardware mic before listening,
 * streams real-time partial results and mic level directly in Compose, and restores background
 * mic capture cleanly when done.
 */
@Composable
fun rememberSpeechInputController(
    language: String = "en-US",
    onResult: (String) -> Unit,
): SpeechInputController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val callback = rememberUpdatedState(onResult)
    val langState = rememberUpdatedState(language)

    val controller = remember { SpeechInputController() }
    val holder = remember { arrayOfNulls<SpeechRecognizer>(1) }
    val startJobHolder = remember { arrayOfNulls<Job>(1) }
    val pausedBgHolder = remember { booleanArrayOf(false) }
    val lastPartialHolder = remember { arrayOf("") }

    fun cleanup(resumeBackground: Boolean) {
        startJobHolder[0]?.cancel()
        startJobHolder[0] = null
        runCatching {
            holder[0]?.cancel()
            holder[0]?.destroy()
        }
        holder[0] = null
        lastPartialHolder[0] = ""
        controller.listening = false
        controller.level = 0f
        if (resumeBackground && pausedBgHolder[0]) {
            pausedBgHolder[0] = false
            CaptureService.resumeMicFromStudy()
        }
    }

    fun startInternal() {
        if (controller.listening) return
        controller.error = null
        controller.partialText = ""
        controller.level = 0f
        lastPartialHolder[0] = ""
        controller.listening = true

        startJobHolder[0]?.cancel()
        startJobHolder[0] = scope.launch {
            try {
                pausedBgHolder[0] = true
                CaptureService.pauseMicForStudyAndWait()

                val sr = runCatching {
                    when {
                        SpeechRecognizer.isRecognitionAvailable(context) ->
                            SpeechRecognizer.createSpeechRecognizer(context)
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ->
                            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                        else -> null
                    }
                }.getOrNull()

                if (sr == null) {
                    cleanup(resumeBackground = true)
                    controller.error = "이 기기에서 음성 인식을 시작할 수 없어요. (Google 음성 서비스 확인 필요)"
                    return@launch
                }

                holder[0] = sr
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        controller.error = null
                    }

                    override fun onBeginningOfSpeech() {}

                    override fun onRmsChanged(rmsdB: Float) {
                        if (!controller.listening) return
                        controller.level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        controller.level = 0f
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotBlank()) {
                            lastPartialHolder[0] = partial
                            controller.partialText = partial
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val text = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                            .ifBlank { lastPartialHolder[0].trim() }
                        cleanup(resumeBackground = true)
                        if (text.isNotBlank()) {
                            controller.partialText = ""
                            callback.value(text)
                        } else {
                            controller.error = "음성이 인식되지 않았어요. 영어로 조금 더 또박또박 말해 보세요."
                        }
                    }

                    override fun onError(error: Int) {
                        val rescued = lastPartialHolder[0].trim()
                        cleanup(resumeBackground = true)
                        if (rescued.isNotBlank() &&
                            (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        ) {
                            controller.partialText = ""
                            callback.value(rescued)
                            return
                        }
                        controller.partialText = ""
                        controller.error = speechErrorMessage(error)
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val currentLang = langState.value
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLang)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, currentLang)
                    putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1600L)
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                }
                sr.startListening(intent)
            } catch (e: CancellationException) {
                cleanup(resumeBackground = true)
                throw e
            } catch (e: Exception) {
                cleanup(resumeBackground = true)
                controller.error = "음성 인식 오류: ${e.message ?: e.toString()}"
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startInternal()
        } else {
            controller.error = "말하기 연습을 위해 마이크 권한이 필요합니다."
        }
    }

    controller.onStart = {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            startInternal()
        } else {
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    controller.onStop = {
        val sr = holder[0]
        if (sr != null) {
            runCatching { sr.stopListening() }
        } else {
            cleanup(resumeBackground = true)
        }
    }
    controller.onCancel = {
        cleanup(resumeBackground = true)
        controller.partialText = ""
    }

    DisposableEffect(Unit) {
        onDispose { cleanup(resumeBackground = true) }
    }

    return controller
}

private fun speechErrorMessage(code: Int): String = when (code) {
    SpeechRecognizer.ERROR_NO_MATCH -> "음성이 인식되지 않았어요. 영어로 조금 더 또박또박 말해 보세요."
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말소리가 들리지 않아 종료되었어요. 버튼을 누르고 바로 말해 보세요."
    SpeechRecognizer.ERROR_AUDIO -> "마이크 입력을 받지 못했어요. 잠시 후 다시 시도해 주세요."
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "음성 인식기가 바빠요. 1초 후 다시 시도해 주세요."
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 필요합니다."
    SpeechRecognizer.ERROR_NETWORK,
    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "네트워크 또는 오프라인 영어 음성팩을 확인해 주세요."
    SpeechRecognizer.ERROR_CLIENT -> "음성 인식 연결이 끊겼어요. 다시 눌러주세요."
    else -> "음성 인식에 실패했어요 (code=$code). 다시 시도해 주세요."
}

@Composable
fun InfoCard(text: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
