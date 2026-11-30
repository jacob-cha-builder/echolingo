package com.jacob.echolingo.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.widget.Toast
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jacob.echolingo.capture.CaptureService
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

@Composable
fun rememberSpeechInput(onResult: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val callback = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        CaptureService.setStudyMicPaused(false)
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { callback.value(it) }
    }
    DisposableEffect(Unit) {
        onDispose { CaptureService.setStudyMicPaused(false) }
    }
    return {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "영어로 말해보세요")
        CaptureService.setStudyMicPaused(true)
        try {
            launcher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            CaptureService.setStudyMicPaused(false)
            Toast.makeText(context, "음성 인식 앱이 없습니다 (Google 앱 필요)", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
fun InfoCard(text: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
