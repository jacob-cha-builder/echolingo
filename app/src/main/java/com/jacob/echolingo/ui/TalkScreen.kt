package com.jacob.echolingo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.Topic
import kotlinx.coroutines.launch

class TalkState {
    var patterns by mutableStateOf<List<Pattern>>(emptyList())
    var topic by mutableStateOf<Topic?>(null)
    var answer by mutableStateOf<String?>(null)
    var feedback by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

@Composable
fun TalkScreen(db: AppDatabase, coach: Coach, speak: (String) -> Unit, state: TalkState) {
    val scope = rememberCoroutineScope()
    val listen = rememberSpeechInput { state.answer = it; state.feedback = null }

    fun newTopic() = scope.launch {
        state.loading = true
        state.error = null
        state.answer = null
        state.feedback = null
        runCatching {
            val picked = db.patterns().randomLearned(3).ifEmpty { db.patterns().random(3) }
            require(picked.isNotEmpty()) { "아직 패턴이 없어요. 수집 탭에서 먼저 패턴을 만드세요." }
            state.patterns = picked
            state.topic = coach.topic(picked)
        }.onFailure { state.error = it.message }
        state.loading = false
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("자유 말하기", style = MaterialTheme.typography.titleLarge)
        Text("내가 배운 패턴을 섞어서 질문에 길게 답해보세요.", style = MaterialTheme.typography.bodyMedium)
        Button(enabled = !state.loading, onClick = { newTopic() }) {
            Text(if (state.loading) "준비 중…" else "새 질문 받기")
        }
        state.error?.let { InfoCard(it) }

        state.topic?.let { t ->
            Text(t.questionEn, style = MaterialTheme.typography.headlineSmall)
            Text(t.questionKo, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { speak(t.questionEn) }) { Text("▶ 질문 듣기") }
            Text("써볼 패턴", style = MaterialTheme.typography.labelLarge)
            state.patterns.forEach { Text("• ${it.template}") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = listen) { Text("🎤 답하기") }
                val spoken = state.answer
                if (spoken != null) {
                    OutlinedButton(enabled = !state.loading, onClick = {
                        scope.launch {
                            state.loading = true
                            state.feedback = runCatching { coach.evaluateTalk(t, state.patterns, spoken) }
                                .getOrElse { "오류: ${it.message}" }
                            state.loading = false
                        }
                    }) { Text("평가 받기") }
                }
            }
            state.answer?.let { Text("내 답: $it", style = MaterialTheme.typography.bodyLarge) }
            state.feedback?.let { InfoCard(it) }
        }
    }
}
