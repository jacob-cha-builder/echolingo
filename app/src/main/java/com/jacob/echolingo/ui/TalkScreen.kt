package com.jacob.echolingo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.DailyDeckManager
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.data.parseIdJson
import com.jacob.echolingo.data.todayKey
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.llm.Topic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TalkState {
    var patterns by mutableStateOf<List<Pattern>>(emptyList())
    var topic by mutableStateOf<Topic?>(null)
    var fromCache by mutableStateOf(false)
    var answer by mutableStateOf<String?>(null)
    var feedback by mutableStateOf<String?>(null)
    var loadingTopic by mutableStateOf(false)
    var loadingEval by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

@Composable
fun TalkScreen(db: AppDatabase, coach: Coach, speak: (String) -> Unit, state: TalkState) {
    val scope = rememberCoroutineScope()
    val busyStatus by LocalLlmEngine.busyStatus.collectAsStateWithLifecycle()
    var showTypingBox by remember { mutableStateOf(false) }
    var typedAnswer by remember { mutableStateOf("") }
    val speechInput = rememberSpeechInputController(language = "en-US") {
        state.answer = it
        typedAnswer = it
        state.feedback = null
    }

    fun loadTopic(forceAi: Boolean = false) = scope.launch {
        state.loadingTopic = true
        state.error = null
        state.answer = null
        state.feedback = null
        try {
            if (!forceAi) {
                val cached = db.dailyTopics().topicsForDate(todayKey()).firstOrNull()
                if (cached != null) {
                    val ids = parseIdJson(cached.patternIdsJson)
                    val picked = if (ids.isNotEmpty()) db.patterns().byIds(ids) else emptyList()
                    val fallback = picked.ifEmpty { DailyDeckManager.loadOrCreateToday(db).map { it.pattern }.take(3) }
                    if (fallback.isNotEmpty()) {
                        db.dailyTopics().markUsed(cached.id)
                        state.patterns = fallback
                        state.topic = Topic(cached.questionEn, cached.questionKo)
                        state.fromCache = true
                        return@launch
                    }
                }
            }
            val daily = DailyDeckManager.loadOrCreateToday(db).map { it.pattern }
            val picked = daily.shuffled().take(3).ifEmpty {
                db.patterns().randomLearned(3).ifEmpty { db.patterns().random(3) }
            }
            require(picked.isNotEmpty()) { "아직 패턴이 없어요. 수집 탭에서 먼저 패턴을 만드세요." }
            state.patterns = picked
            state.topic = coach.topic(picked)
            state.fromCache = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message ?: e.toString()
        } finally {
            state.loadingTopic = false
        }
    }

    LaunchedEffect(Unit) {
        if (state.topic == null && !state.loadingTopic) {
            // Auto-load a cached daily topic in 0ms if one is already pre-generated.
            val cached = db.dailyTopics().topicsForDate(todayKey()).firstOrNull()
            if (cached != null) loadTopic(forceAi = false)
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("자유 말하기", style = MaterialTheme.typography.titleLarge)
        Text("오늘의 10패턴을 섞어서 질문에 길게 답해보세요.", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = !state.loadingTopic && !state.loadingEval, onClick = { loadTopic(forceAi = false) }) {
                if (state.loadingTopic) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                    Text(busyStatus ?: "질문 준비 중…")
                } else {
                    Text("새 질문 받기")
                }
            }
            if (state.topic != null) {
                OutlinedButton(
                    enabled = !state.loadingTopic && !state.loadingEval,
                    onClick = { loadTopic(forceAi = true) },
                ) { Text("AI로 새 질문") }
            }
        }
        state.error?.let { InfoCard(it) }

        state.topic?.let { t ->
            if (state.fromCache) {
                Text("⚡ 오늘 미리 캐싱된 질문 (즉시 로드)", style = MaterialTheme.typography.labelSmall)
            }
            Text(t.questionEn, style = MaterialTheme.typography.headlineSmall)
            Text(t.questionKo, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { speak(t.questionEn) }) { Text("▶ 질문 듣기") }
            Text("써볼 패턴", style = MaterialTheme.typography.labelLarge)
            state.patterns.forEach { p ->
                val spoken = state.answer
                val used = spoken != null && UtteranceFilter.quickCheckAnswer(p.template, p.originEn, spoken).patternMatched
                val mark = when {
                    spoken == null -> "•"
                    used -> "✅"
                    else -> "○"
                }
                val freqTag = if (p.frequency >= 2) " 🔥×${p.frequency}" else ""
                Column(Modifier.fillMaxWidth()) {
                    Text("$mark ${p.template}$freqTag", style = MaterialTheme.typography.bodyMedium)
                    if (p.meaningKo.isNotBlank()) {
                        Text("   ${p.meaningKo}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (speechInput.listening) {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = { speechInput.stop() },
                    ) { Text("■ 답하기 완료") }
                } else {
                    Button(onClick = { speechInput.start() }) { Text("🎤 답하기") }
                }
                OutlinedButton(
                    onClick = {
                        if (!showTypingBox && typedAnswer.isBlank() && !state.answer.isNullOrBlank()) {
                            typedAnswer = state.answer.orEmpty()
                        }
                        showTypingBox = !showTypingBox
                    },
                ) { Text("⌨️ 입력") }
                val spoken = state.answer
                if (spoken != null && !speechInput.listening) {
                    OutlinedButton(enabled = !state.loadingEval && !state.loadingTopic, onClick = {
                        scope.launch {
                            state.loadingEval = true
                            state.feedback = try {
                                coach.evaluateTalk(t, state.patterns, spoken)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                "오류: ${e.message ?: e.toString()}"
                            }
                            state.loadingEval = false
                        }
                    }) {
                        if (state.loadingEval) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(6.dp))
                            Text(busyStatus ?: "평가 중…")
                        } else {
                            Text("AI 상세 평가")
                        }
                    }
                }
            }
            if (showTypingBox) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = typedAnswer,
                        onValueChange = { typedAnswer = it },
                        placeholder = { Text("영어 답변을 직접 입력하거나 수정…") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = typedAnswer.trim().isNotEmpty(),
                        onClick = {
                            state.answer = typedAnswer.trim()
                            state.feedback = null
                            showTypingBox = false
                        },
                    ) { Text("답변 적용") }
                }
            }
            if (speechInput.listening) {
                Text(
                    if (speechInput.partialText.isNotBlank()) {
                        "🎙 듣는 중: ${speechInput.partialText}"
                    } else {
                        "🎙 영어로 길게 답해 보세요… (말이 끝나면 자동 입력)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                LinearProgressIndicator(progress = { speechInput.level }, modifier = Modifier.fillMaxWidth())
            }
            speechInput.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            state.answer?.let { Text("내 답: $it", style = MaterialTheme.typography.bodyLarge) }
            state.feedback?.let { InfoCard(it) }
        }
    }
}
