package com.jacob.echolingo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Example
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.examples
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.study.Grade
import com.jacob.echolingo.study.review
import kotlinx.coroutines.launch

@Composable
fun ReviewScreen(db: AppDatabase, coach: Coach, speak: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var queue by remember { mutableStateOf<List<Pattern>?>(null) }
    var cardEpoch by remember { mutableIntStateOf(0) }

    suspend fun reload() {
        queue = db.patterns().dueNow(System.currentTimeMillis())
        cardEpoch++
    }

    LaunchedEffect(Unit) { reload() }

    val q = queue
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            q == null -> Text("불러오는 중…")
            q.isEmpty() -> {
                InfoCard(
                    "지금 복습할 패턴이 없어요.\n수집 탭에서 말소리를 모으고 '지금 패턴화'를 누르면 내 말에서 나온 패턴이 여기에 쌓입니다.",
                )
                OutlinedButton(onClick = { scope.launch { reload() } }) { Text("새로고침") }
            }
            else -> key(q.first().id, cardEpoch) {
                ReviewCard(q.first(), q.size, coach, speak) { grade ->
                    scope.launch {
                        val updated = q.first().review(grade)
                        db.patterns().update(updated)
                        queue = q.drop(1) + if (grade == Grade.AGAIN) listOf(updated) else emptyList()
                        cardEpoch++
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewCard(
    pattern: Pattern,
    remaining: Int,
    coach: Coach,
    speak: (String) -> Unit,
    onGrade: (Grade) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val example = remember {
        pattern.examples().randomOrNull()
            ?: Example(pattern.originEn.ifBlank { pattern.template }, pattern.originKo.ifBlank { pattern.meaningKo })
    }
    var showHint by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val listen = rememberSpeechInput { answer = it; revealed = true }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("남은 패턴 ${remaining}개", style = MaterialTheme.typography.labelMedium)
        Text("이 말을 영어로 해보세요", style = MaterialTheme.typography.labelLarge)
        Text(example.ko.ifBlank { pattern.meaningKo }, style = MaterialTheme.typography.headlineSmall)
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

        if (revealed) {
            HorizontalDivider()
            Text(example.en, style = MaterialTheme.typography.titleLarge)
            Text(pattern.template, style = MaterialTheme.typography.titleMedium)
            Text(pattern.meaningKo, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { speak(example.en) }) { Text("▶ 듣고 따라하기") }
                val spoken = answer
                if (spoken != null) {
                    OutlinedButton(enabled = !loading, onClick = {
                        scope.launch {
                            loading = true
                            feedback = runCatching { coach.feedback(pattern, example.ko, example.en, spoken) }
                                .getOrElse { "오류: ${it.message}" }
                            loading = false
                        }
                    }) { Text(if (loading) "생각 중…" else "AI 피드백") }
                }
            }
            feedback?.let { InfoCard(it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Grade.entries.forEach { g ->
                    Button(
                        onClick = { onGrade(g) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                    ) { Text(g.label, maxLines = 1) }
                }
            }
        }
    }
}
