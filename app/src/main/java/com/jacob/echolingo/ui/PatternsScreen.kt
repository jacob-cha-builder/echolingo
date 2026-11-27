package com.jacob.echolingo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.examples
import com.jacob.echolingo.data.toJson
import com.jacob.echolingo.llm.Coach
import kotlinx.coroutines.launch

@Composable
fun PatternsScreen(db: AppDatabase, coach: Coach, speak: (String) -> Unit) {
    val patterns by db.patterns().all().collectAsStateWithLifecycle(emptyList())
    var expanded by remember { mutableStateOf<Long?>(null) }

    LazyColumn(
        Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("내 패턴 ${patterns.size}개", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 16.dp)) }
        if (patterns.isEmpty()) item { InfoCard("아직 패턴이 없어요. 수집 탭에서 말소리를 모은 뒤 패턴화를 실행하세요.") }
        items(patterns, key = { it.id }) { p ->
            PatternCard(p, expanded == p.id, db, coach, speak) { expanded = if (expanded == p.id) null else p.id }
        }
    }
}

@Composable
private fun PatternCard(
    pattern: Pattern,
    open: Boolean,
    db: AppDatabase,
    coach: Coach,
    speak: (String) -> Unit,
    onToggle: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val examples = remember(pattern.examplesJson) { pattern.examples() }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Card(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(pattern.template, style = MaterialTheme.typography.titleMedium)
            Text(pattern.meaningKo, style = MaterialTheme.typography.bodySmall)
            if (open) {
                if (pattern.originKo.isNotBlank()) {
                    Text("내가 했던 말: ${pattern.originKo}", style = MaterialTheme.typography.bodySmall)
                    Text("→ ${pattern.originEn}", style = MaterialTheme.typography.bodyMedium)
                }
                examples.forEach { ex ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { speak(ex.en) }) { Text("▶") }
                        Column {
                            Text(ex.en, style = MaterialTheme.typography.bodyMedium)
                            Text(ex.ko, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !loading, onClick = {
                        scope.launch {
                            loading = true
                            error = null
                            runCatching {
                                val current = pattern.examples()
                                val more = coach.moreExamples(pattern, current)
                                db.patterns().update(pattern.copy(examplesJson = (current + more).toJson()))
                            }.onFailure { error = it.message }
                            loading = false
                        }
                    }) { Text(if (loading) "만드는 중…" else "예문 더 만들기") }
                    TextButton(onClick = { scope.launch { db.patterns().delete(pattern) } }) { Text("삭제") }
                }
            }
        }
    }
}
