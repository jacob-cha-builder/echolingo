package com.jacob.echolingo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.jacob.echolingo.data.CuratedLecturePack
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.examples
import com.jacob.echolingo.data.toJson
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.LocalLlmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PatternsScreen(db: AppDatabase, coach: Coach, speak: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val patterns by db.patterns().all().collectAsStateWithLifecycle(emptyList())
    var expanded by remember { mutableStateOf<Long?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var showClearAllDialog by remember { mutableStateOf(false) }
    var batchPolishing by remember { mutableStateOf(false) }
    var batchDone by remember { mutableIntStateOf(0) }
    var batchTotal by remember { mutableIntStateOf(0) }
    var batchMsg by remember { mutableStateOf<String?>(null) }

    val filteredPatterns = remember(patterns, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            patterns
        } else {
            patterns.filter { p ->
                p.template.lowercase().contains(q) ||
                    p.meaningKo.lowercase().contains(q) ||
                    p.originKo.lowercase().contains(q) ||
                    p.originEn.lowercase().contains(q) ||
                    p.trapCategory.lowercase().contains(q) ||
                    p.lectureNoteKo.lowercase().contains(q) ||
                    p.commonMistakeEn.lowercase().contains(q)
            }
        }
    }

    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllDialog = false },
            title = { Text("영어 패턴 전체 삭제") },
            text = {
                Text(
                    "저장된 영어 패턴 ${patterns.size}개와 오늘의 연습 목록을 모두 비울까요?\n(수집된 한국어 문장은 그대로 남습니다.)",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearAllDialog = false
                        scope.launch {
                            val removed = db.patterns().deleteAll()
                            db.dailyDeck().clearAll()
                            db.dailyTopics().clearAll()
                            batchMsg = "영어 패턴 ${removed}개를 모두 비웠어요."
                        }
                    },
                ) { Text("전체 삭제 (${patterns.size}개)") }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllDialog = false }) { Text("취소") }
            },
        )
    }

    LazyColumn(
        Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "내 강의 패턴 ${patterns.size}개",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (patterns.isNotEmpty()) {
                        TextButton(
                            enabled = !batchPolishing,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            onClick = { showClearAllDialog = true },
                        ) { Text("🗑️ 전체 삭제") }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(
                        enabled = !batchPolishing,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        onClick = {
                            scope.launch {
                                val added = CuratedLecturePack.installIntoDb(db)
                                batchMsg = if (added > 0) {
                                    "🎓 한국인 헷갈림 필수 강의 팩 ${added}개를 추가했어요! 복습 탭에서 바로 연습해 보세요."
                                } else {
                                    "🎓 필수 강의 팩 16개가 이미 모두 들어 있어요."
                                }
                            }
                        },
                    ) { Text("🎓 필수 강의 팩 (${CuratedLecturePack.CARDS.size}개)") }

                    if (patterns.isNotEmpty()) {
                        OutlinedButton(
                            enabled = !batchPolishing,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            onClick = {
                                scope.launch {
                                    batchPolishing = true
                                    batchMsg = null
                                    val snapshot = patterns.take(15)
                                    batchTotal = snapshot.size
                                    batchDone = 0
                                    var updated = 0
                                    var removed = 0
                                    try {
                                        for (p in snapshot) {
                                            val polished = coach.repolishPattern(p)
                                            if (polished != null) {
                                                db.patterns().update(polished)
                                                updated++
                                            } else {
                                                db.patterns().delete(p)
                                                removed++
                                            }
                                            batchDone++
                                        }
                                        batchMsg = "긴 문장 강의식 업그레이드 완료: ${updated}개 다듬음 · ${removed}개 비문 정리"
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        batchMsg = "교정 오류: ${e.message ?: e.toString()}"
                                    } finally {
                                        batchPolishing = false
                                    }
                                }
                            },
                        ) {
                            Text(if (batchPolishing) "업그레이드 중 ($batchDone/$batchTotal)…" else "✨ 긴 문장 일괄 교정")
                        }
                    }
                }

                if (patterns.isNotEmpty()) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("영어 패턴 · 한국어 뜻 · 함정 유형 검색…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (batchPolishing && batchTotal > 0) {
                    LinearProgressIndicator(
                        progress = { batchDone.toFloat() / batchTotal },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                batchMsg?.let { InfoCard(it) }
            }
        }
        if (patterns.isEmpty()) {
            item {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("아직 패턴이 없어요", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "수집 탭에서 말소리·유튜브 강의·강의 노트를 추가하거나, 아래 버튼으로 한국인이 가장 많이 헷갈리는 2문장 스토리텔링 필수 강의 16개를 바로 불러와 연습해 보세요.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = {
                            scope.launch {
                                val added = CuratedLecturePack.installIntoDb(db)
                                batchMsg = "🎓 한국인 헷갈림 필수 강의 팩 ${added}개를 불러왔어요!"
                            }
                        }) {
                            Text("🎓 한국인 헷갈림 필수 강의 팩 바로 불러오기 (${CuratedLecturePack.CARDS.size}개)")
                        }
                    }
                }
            }
        } else if (filteredPatterns.isEmpty()) {
            item { InfoCard("'${searchQuery.trim()}'에 맞는 패턴이 없어요.") }
        }
        items(filteredPatterns, key = { it.id }) { p ->
            PatternCard(p, expanded == p.id, db, coach, speak, disabled = batchPolishing) {
                expanded = if (expanded == p.id) null else p.id
            }
        }
        item { Spacer(Modifier.padding(8.dp)) }
    }
}

@Composable
private fun PatternCard(
    pattern: Pattern,
    open: Boolean,
    db: AppDatabase,
    coach: Coach,
    speak: (String) -> Unit,
    disabled: Boolean,
    onToggle: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val busyStatus by LocalLlmEngine.busyStatus.collectAsStateWithLifecycle()
    val examples = remember(pattern.examplesJson) { pattern.examples() }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Card(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (pattern.trapCategory.isNotBlank()) {
                        Text(
                            "🎯 ${pattern.trapCategory}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(pattern.template, style = MaterialTheme.typography.titleMedium)
                }
                if (pattern.frequency >= 2) {
                    Text(
                        "🔥 ×${pattern.frequency}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(pattern.meaningKo, style = MaterialTheme.typography.bodySmall)
            if (open) {
                HorizontalDivider()
                if (pattern.originKo.isNotBlank()) {
                    Text("💬 상황 맥락", style = MaterialTheme.typography.labelMedium)
                    Text(pattern.originKo, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            onClick = { speak(pattern.originEn) },
                        ) { Text("▶") }
                        Text(
                            "✅ ${pattern.originEn}",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (pattern.commonMistakeEn.isNotBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "❌ 한국인이 흔히 하는 직역/실수",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Text(pattern.commonMistakeEn, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (pattern.lectureNoteKo.isNotBlank()) {
                    InfoCard("🎓 1분 핵심 강의\n${pattern.lectureNoteKo}")
                }
                if (examples.isNotEmpty()) {
                    Text("📖 긴 문장 실전 예문", style = MaterialTheme.typography.labelMedium)
                    examples.forEach { ex ->
                        Row(verticalAlignment = Alignment.Top) {
                            TextButton(
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                onClick = { speak(ex.en) },
                            ) { Text("▶") }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(ex.en, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    ex.ko,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !loading && !disabled, onClick = {
                        scope.launch {
                            loading = true
                            error = null
                            try {
                                val polished = coach.repolishPattern(pattern)
                                if (polished != null) {
                                    db.patterns().update(polished)
                                } else {
                                    error = "원문이 너무 불명확해 교정하지 못했어요. 삭제를 추천합니다."
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: e.toString()
                            }
                            loading = false
                        }
                    }) {
                        if (loading) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(6.dp))
                            Text(busyStatus ?: "교정 중…")
                        } else {
                            Text("✨ 강의식 교정")
                        }
                    }
                    OutlinedButton(enabled = !loading && !disabled, onClick = {
                        scope.launch {
                            loading = true
                            error = null
                            try {
                                val current = pattern.examples()
                                val more = coach.moreExamples(pattern, current)
                                db.patterns().update(pattern.copy(examplesJson = (current + more).toJson()))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: e.toString()
                            }
                            loading = false
                        }
                    }) { Text("긴 예문 더") }
                    TextButton(enabled = !loading && !disabled, onClick = { scope.launch { db.patterns().delete(pattern) } }) { Text("삭제") }
                }
            }
        }
    }
}
