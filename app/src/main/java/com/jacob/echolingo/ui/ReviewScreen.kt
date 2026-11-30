package com.jacob.echolingo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import com.jacob.echolingo.data.Example
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.data.examples
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.study.Grade
import com.jacob.echolingo.study.review
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ReviewScreen(db: AppDatabase, coach: Coach, speak: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var dailyCards by remember { mutableStateOf<List<DailyDeckManager.DailyCard>?>(null) }
    var queue by remember { mutableStateOf<List<DailyDeckManager.DailyCard>>(emptyList()) }
    var round by remember { mutableIntStateOf(1) }
    var cardEpoch by remember { mutableIntStateOf(0) }
    var grading by remember { mutableStateOf(false) }

    suspend fun loadToday(forceNewDeck: Boolean = false) {
        val loaded = DailyDeckManager.loadOrCreateToday(db, forceRefresh = forceNewDeck)
        dailyCards = loaded
        queue = loaded
        round = 1
        cardEpoch++
    }

    LaunchedEffect(Unit) { loadToday() }

    val cards = dailyCards
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            cards == null -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("오늘의 10패턴 불러오는 중…")
                }
            }
            cards.isEmpty() -> {
                InfoCard(
                    "아직 오늘의 패턴이 없어요.\n수집 탭에서 말소리를 모으고 '지금 패턴화'를 누르면 매일 10패턴이 캐싱되어 바로 연습할 수 있습니다.",
                )
                OutlinedButton(onClick = { scope.launch { loadToday() } }) { Text("새로고침") }
            }
            queue.isEmpty() -> {
                val totalPractices = cards.sumOf { it.practiceCount }
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("🎉 오늘의 ${cards.size}패턴 ${round}회독 완료!", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "오늘 누적 ${totalPractices}회 연습했어요. 같은 10패턴을 여러 번 소리 내어 말하면 입에 확 붙습니다.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = {
                            scope.launch {
                                val refreshed = DailyDeckManager.loadOrCreateToday(db)
                                dailyCards = refreshed
                                queue = refreshed.shuffled()
                                round++
                                cardEpoch++
                            }
                        }) { Text("🔁 오늘의 ${cards.size}패턴 다시 연습 (${round + 1}회독)") }
                        OutlinedButton(onClick = {
                            scope.launch { loadToday(forceNewDeck = true) }
                        }) { Text("다른 10패턴으로 새로 뽑기") }
                    }
                }
            }
            else -> {
                val current = queue.first()
                val doneInRound = (cards.size - queue.size).coerceAtLeast(0)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "오늘의 ${cards.size}패턴 · ${round}회독 (${doneInRound + 1}/${cards.size})",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text("오늘 ${current.practiceCount}회 연습", style = MaterialTheme.typography.labelMedium)
                }
                LinearProgressIndicator(
                    progress = { (doneInRound.toFloat() / cards.size.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )

                key(current.pattern.id, cardEpoch) {
                    ReviewCard(
                        card = current,
                        coach = coach,
                        speak = speak,
                        grading = grading,
                    ) { grade ->
                        if (grading) return@ReviewCard
                        grading = true
                        scope.launch {
                            try {
                                val updated = current.pattern.review(grade)
                                db.patterns().update(updated)
                                DailyDeckManager.recordPractice(db, updated.id)
                                val updatedCard = current.copy(
                                    pattern = updated,
                                    practiceCount = current.practiceCount + 1,
                                )
                                dailyCards = dailyCards?.map {
                                    if (it.pattern.id == updated.id) updatedCard else it
                                }
                                queue = queue.drop(1) + if (grade == Grade.AGAIN) listOf(updatedCard) else emptyList()
                                cardEpoch++
                            } finally {
                                grading = false
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewCard(
    card: DailyDeckManager.DailyCard,
    coach: Coach,
    speak: (String) -> Unit,
    grading: Boolean,
    onGrade: (Grade) -> Unit,
) {
    val pattern = card.pattern
    val scope = rememberCoroutineScope()
    val busyStatus by LocalLlmEngine.busyStatus.collectAsStateWithLifecycle()
    val example = remember {
        pattern.examples().randomOrNull()
            ?: Example(pattern.originEn.ifBlank { pattern.template }, pattern.originKo.ifBlank { pattern.meaningKo })
    }
    var showHint by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var quickCheck by remember { mutableStateOf<UtteranceFilter.QuickCheckResult?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    val listen = rememberSpeechInput { spoken ->
        answer = spoken
        quickCheck = UtteranceFilter.quickCheckAnswer(pattern.template, example.en, spoken)
        revealed = true
    }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (pattern.frequency >= 2) {
            Text(
                "🔥 자주 쓰는 말 (×${pattern.frequency}) — 집중 연습",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text("이 말을 영어로 해보세요", style = MaterialTheme.typography.labelLarge)
        Text(example.ko.ifBlank { pattern.meaningKo }, style = MaterialTheme.typography.headlineSmall)
        if (pattern.originKo.isNotBlank() && pattern.originKo != example.ko) {
            Text("내 원래 발화: ${pattern.originKo}", style = MaterialTheme.typography.bodySmall)
        }
        if (showHint) {
            Text("패턴: ${pattern.template}", style = MaterialTheme.typography.titleMedium)
        } else {
            TextButton(onClick = { showHint = true }) { Text("패턴 힌트 보기") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = listen) { Text("🎤 말하기") }
            OutlinedButton(onClick = { revealed = true }) { Text("정답 보기") }
        }
        answer?.let { Text("내 답: $it", style = MaterialTheme.typography.bodyLarge) }
        quickCheck?.let { InfoCard(it.summary) }

        if (revealed) {
            HorizontalDivider()
            Text(example.en, style = MaterialTheme.typography.titleLarge)
            Text(pattern.template, style = MaterialTheme.typography.titleMedium)
            Text(pattern.meaningKo, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { speak(example.en) }) { Text("▶ 듣고 따라하기") }
                val spoken = answer
                if (spoken != null) {
                    OutlinedButton(enabled = !loading, onClick = {
                        scope.launch {
                            loading = true
                            feedback = try {
                                coach.feedback(pattern, example.ko, example.en, spoken)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                "오류: ${e.message ?: e.toString()}"
                            }
                            loading = false
                        }
                    }) {
                        if (loading) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(6.dp))
                            Text(busyStatus ?: "AI 분석 중…")
                        } else {
                            Text("AI 상세 피드백")
                        }
                    }
                }
            }
            feedback?.let { InfoCard(it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Grade.entries.forEach { g ->
                    val hint = remember(pattern.id, pattern.reps, pattern.intervalDays, g) {
                        formatIntervalHint(pattern, g)
                    }
                    Button(
                        enabled = !grading,
                        onClick = { onGrade(g) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(g.label, maxLines = 1)
                            Text(hint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

private fun formatIntervalHint(pattern: Pattern, grade: Grade): String {
    if (grade == Grade.AGAIN) return "10분"
    val days = pattern.review(grade, now = 0L).intervalDays
    return when {
        days < 1.0 -> "${(days * 24).roundToInt()}시간"
        else -> "${days.roundToInt()}일"
    }
}
