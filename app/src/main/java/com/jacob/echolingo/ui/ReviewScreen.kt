package com.jacob.echolingo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SuggestionChip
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
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.data.examples
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.study.Grade
import com.jacob.echolingo.study.review
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class PracticeMode(val label: String) {
    SPEAK("🎤 말하기"),
    BUILDER("🧩 블록 조립"),
    BLITZ("⚡ 60초 챌린지"),
    SHADOW("🎧 자동 쉐도잉"),
}

private data class WordChipItem(val id: Int, val word: String)

private data class BlitzQuestion(
    val pattern: Pattern,
    val promptKo: String,
    val correctEn: String,
    val choices: List<String>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReviewScreen(db: AppDatabase, settings: Settings, coach: Coach, speak: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var dailyCards by remember { mutableStateOf<List<DailyDeckManager.DailyCard>?>(null) }
    var allPatterns by remember { mutableStateOf<List<Pattern>>(emptyList()) }
    var mode by remember { mutableStateOf(PracticeMode.SPEAK) }

    // Gamification state backed by Settings
    var totalXp by remember { mutableIntStateOf(settings.totalXp) }
    var todayXp by remember { mutableIntStateOf(settings.todayXp()) }
    var streakDays by remember { mutableIntStateOf(settings.activeStreakDays()) }
    var combo by remember { mutableIntStateOf(0) }
    var lastXpBanner by remember { mutableStateOf<String?>(null) }

    fun gainXp(baseXp: Int, hit: Boolean) {
        if (hit) {
            combo++
            val bonus = ((combo - 1).coerceAtMost(5)) * 2
            val gained = baseXp + bonus
            totalXp = settings.awardXp(gained)
            todayXp = settings.todayXp()
            streakDays = settings.activeStreakDays()
            lastXpBanner = if (combo >= 2) "🔥 ${combo} COMBO! +${gained} XP" else "✨ +${gained} XP"
        } else {
            combo = 0
            lastXpBanner = null
        }
    }

    suspend fun loadToday(forceNewDeck: Boolean = false) {
        val loaded = DailyDeckManager.loadOrCreateToday(db, forceRefresh = forceNewDeck)
        dailyCards = loaded
        allPatterns = db.patterns().allOnce()
    }

    LaunchedEffect(Unit) { loadToday() }

    val cards = dailyCards
    val level = remember(totalXp) { settings.levelInfo() }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Compact Gamification Status Header
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "🔥 ${streakDays}일 연속 · Lv.${level.level} ${level.title}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        if (combo >= 2) "💥 ${combo} COMBO · 오늘 +${todayXp} XP" else "⚡ 오늘 +${todayXp} XP",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { level.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        lastXpBanner ?: "다음 레벨까지 ${level.xpToNext} XP",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (lastXpBanner != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("누적 ${totalXp} XP", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        when {
            cards == null -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("오늘의 10패턴 불러오는 중…")
                }
            }
            cards.isEmpty() -> {
                InfoCard(
                    "아직 오늘의 패턴이 없어요.\n수집 탭에서 말소리를 모으고 '지금 패턴화'를 누르면 매일 10패턴이 캐싱되어 4가지 재미있는 모드로 바로 연습할 수 있습니다.",
                )
                OutlinedButton(onClick = { scope.launch { loadToday() } }) { Text("새로고침") }
            }
            else -> {
                // Mode Selector Chips
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PracticeMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = { mode = m },
                            label = { Text(m.label) },
                        )
                    }
                }

                when (mode) {
                    PracticeMode.SPEAK -> SpeakPracticeMode(
                        db = db,
                        cards = cards,
                        coach = coach,
                        speak = speak,
                        onCardsUpdated = { dailyCards = it },
                        onReloadNewDeck = { scope.launch { loadToday(forceNewDeck = true) } },
                        onAwardXp = ::gainXp,
                    )
                    PracticeMode.BUILDER -> BlockBuilderMode(
                        db = db,
                        cards = cards,
                        speak = speak,
                        onCardsUpdated = { dailyCards = it },
                        onAwardXp = ::gainXp,
                    )
                    PracticeMode.BLITZ -> BlitzChallengeMode(
                        db = db,
                        settings = settings,
                        cards = cards,
                        allPatterns = allPatterns,
                        speak = speak,
                        onAwardXp = ::gainXp,
                    )
                    PracticeMode.SHADOW -> AutoShadowingMode(
                        db = db,
                        cards = cards,
                        speak = speak,
                        onAwardXp = ::gainXp,
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeakPracticeMode(
    db: AppDatabase,
    cards: List<DailyDeckManager.DailyCard>,
    coach: Coach,
    speak: (String) -> Unit,
    onCardsUpdated: (List<DailyDeckManager.DailyCard>) -> Unit,
    onReloadNewDeck: () -> Unit,
    onAwardXp: (Int, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var queue by remember(cards.map { it.pattern.id }) { mutableStateOf(cards) }
    var round by remember { mutableIntStateOf(1) }
    var cardEpoch by remember { mutableIntStateOf(0) }
    var grading by remember { mutableStateOf(false) }

    if (queue.isEmpty()) {
        val totalPractices = cards.sumOf { it.practiceCount }
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("🎉 오늘의 ${cards.size}패턴 ${round}회독 완료!", style = MaterialTheme.typography.titleLarge)
                Text(
                    "오늘 누적 ${totalPractices}회 연습했어요. 2회독 이상 소리 내어 말하거나 블록 조립·60초 챌린지로 굳혀보세요!",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = {
                    scope.launch {
                        val refreshed = DailyDeckManager.loadOrCreateToday(db)
                        onCardsUpdated(refreshed)
                        queue = refreshed.shuffled()
                        round++
                        cardEpoch++
                        onAwardXp(25, true)
                    }
                }) { Text("🔁 오늘의 ${cards.size}패턴 다시 연습 (${round + 1}회독 · +25 XP)") }
                OutlinedButton(onClick = onReloadNewDeck) { Text("다른 10패턴으로 새로 뽑기") }
            }
        }
        return
    }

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
                    onCardsUpdated(cards.map { if (it.pattern.id == updated.id) updatedCard else it })
                    when (grade) {
                        Grade.AGAIN -> onAwardXp(0, false)
                        Grade.HARD -> onAwardXp(8, true)
                        Grade.GOOD -> onAwardXp(12, true)
                        Grade.EASY -> onAwardXp(15, true)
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
    val example = remember { pickExample(pattern) }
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

/** Duolingo-style tap-to-build English sentence game (great in quiet places like subway/office). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlockBuilderMode(
    db: AppDatabase,
    cards: List<DailyDeckManager.DailyCard>,
    speak: (String) -> Unit,
    onCardsUpdated: (List<DailyDeckManager.DailyCard>) -> Unit,
    onAwardXp: (Int, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var index by remember { mutableIntStateOf(0) }
    var puzzleEpoch by remember { mutableIntStateOf(0) }
    val current = cards[index % cards.size]
    val example = remember(current.pattern.id, puzzleEpoch) { pickExample(current.pattern) }

    val targetWords = remember(example.en) { tokenizeSentence(example.en) }
    val allChips = remember(current.pattern.id, example.en, puzzleEpoch) {
        val distractors = cards
            .filter { it.pattern.id != current.pattern.id }
            .flatMap { tokenizeSentence(pickExample(it.pattern).en) }
            .filter { w -> targetWords.none { it.equals(w, ignoreCase = true) } }
            .distinct()
            .shuffled()
            .take(2)
        (targetWords + distractors).shuffled().mapIndexed { idx, w -> WordChipItem(idx, w) }
    }

    var selectedIds by remember(current.pattern.id, puzzleEpoch) { mutableStateOf<List<Int>>(emptyList()) }
    var resultState by remember(current.pattern.id, puzzleEpoch) { mutableStateOf<Boolean?>(null) }

    val selectedChips = selectedIds.mapNotNull { id -> allChips.firstOrNull { it.id == id } }
    val poolChips = allChips.filter { it.id !in selectedIds }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("🧩 단어 블록 조립 (${(index % cards.size) + 1}/${cards.size})", style = MaterialTheme.typography.labelLarge)
            Text("지하철·조용한 곳 추천", style = MaterialTheme.typography.labelSmall)
        }
        Text(example.ko.ifBlank { current.pattern.meaningKo }, style = MaterialTheme.typography.headlineSmall)
        Text("패턴 힌트: ${current.pattern.template}", style = MaterialTheme.typography.bodySmall)

        // Answer Tray
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("내 문장 (탭해서 취소)", style = MaterialTheme.typography.labelSmall)
                if (selectedChips.isEmpty()) {
                    Text(
                        "아래 단어 블록을 순서대로 눌러 문장을 완성해 보세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        selectedChips.forEach { chip ->
                            AssistChip(
                                onClick = {
                                    if (resultState == null) {
                                        selectedIds = selectedIds - chip.id
                                    }
                                },
                                label = { Text(chip.word) },
                            )
                        }
                    }
                }
            }
        }

        // Scrambled Word Pool
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            poolChips.forEach { chip ->
                SuggestionChip(
                    onClick = {
                        if (resultState == null) {
                            selectedIds = selectedIds + chip.id
                        }
                    },
                    label = { Text(chip.word) },
                )
            }
        }

        when (resultState) {
            null -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = selectedChips.isNotEmpty(),
                        onClick = {
                            val built = selectedChips.joinToString(" ") { it.word }
                            val ok = normalizeForCompare(built) == normalizeForCompare(targetWords.joinToString(" "))
                            resultState = ok
                            if (ok) {
                                speak(example.en)
                                onAwardXp(15, true)
                                scope.launch {
                                    DailyDeckManager.recordPractice(db, current.pattern.id)
                                    val updated = current.copy(practiceCount = current.practiceCount + 1)
                                    onCardsUpdated(cards.map { if (it.pattern.id == current.pattern.id) updated else it })
                                }
                            } else {
                                onAwardXp(0, false)
                            }
                        },
                    ) { Text("정답 확인") }
                    OutlinedButton(
                        enabled = selectedIds.isNotEmpty(),
                        onClick = { selectedIds = emptyList() },
                    ) { Text("비우기") }
                }
            }
            true -> {
                InfoCard("🎉 완벽해요! \"${example.en}\"")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { speak(example.en) }) { Text("▶ 다시 듣기") }
                    Button(onClick = {
                        index++
                        puzzleEpoch++
                    }) { Text("다음 문제 →") }
                }
            }
            false -> {
                InfoCard("❌ 아깝네요! 정답: \"${example.en}\"")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        selectedIds = emptyList()
                        resultState = null
                    }) { Text("다시 조립") }
                    OutlinedButton(onClick = { speak(example.en) }) { Text("▶ 발음 듣기") }
                    Button(onClick = {
                        index++
                        puzzleEpoch++
                    }) { Text("다음 →") }
                }
            }
        }
    }
}

/** 60-second arcade speed-matching blitz with combo multiplier and persisted personal high score. */
@Composable
private fun BlitzChallengeMode(
    db: AppDatabase,
    settings: Settings,
    cards: List<DailyDeckManager.DailyCard>,
    allPatterns: List<Pattern>,
    speak: (String) -> Unit,
    onAwardXp: (Int, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pool = remember(cards, allPatterns) {
        (cards.map { it.pattern } + allPatterns).distinctBy { it.id }
    }
    var running by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableIntStateOf(60) }
    var score by remember { mutableIntStateOf(0) }
    var hits by remember { mutableIntStateOf(0) }
    var blitzCombo by remember { mutableIntStateOf(0) }
    var maxCombo by remember { mutableIntStateOf(0) }
    var bestScore by remember { mutableIntStateOf(settings.blitzBestScore) }
    var newRecord by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf<BlitzQuestion?>(null) }
    var flashMsg by remember { mutableStateOf<String?>(null) }
    var locked by remember { mutableStateOf(false) }

    fun nextQuestion(): BlitzQuestion {
        val target = cards.random().pattern
        val ex = pickExample(target)
        val distractors = pool
            .filter { it.id != target.id }
            .map { pickExample(it).en }
            .filter { !it.equals(ex.en, ignoreCase = true) }
            .distinct()
            .shuffled()
            .take(3)
        return BlitzQuestion(
            pattern = target,
            promptKo = ex.ko.ifBlank { target.meaningKo },
            correctEn = ex.en,
            choices = (listOf(ex.en) + distractors).shuffled(),
        )
    }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        while (secondsLeft > 0 && running) {
            delay(1_000L)
            secondsLeft--
        }
        if (running) {
            running = false
            finished = true
            if (score > bestScore) {
                bestScore = score
                settings.blitzBestScore = score
                newRecord = true
            }
            if (score > 0) {
                onAwardXp((score / 5).coerceIn(10, 60), true)
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            !running && !finished -> {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("⚡ 60초 스피드 챌린지", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "한국어 문장을 보고 60초 안에 맞는 영어 표현을 최대한 빠르게 고르세요!\n연속 정답 시 콤보 보너스 점수가 붙습니다.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text("🏆 현재 최고 기록: ${bestScore}점", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = {
                            score = 0
                            hits = 0
                            blitzCombo = 0
                            maxCombo = 0
                            secondsLeft = 60
                            newRecord = false
                            flashMsg = null
                            locked = false
                            question = nextQuestion()
                            finished = false
                            running = true
                        }) { Text("🚀 60초 도전 시작!") }
                    }
                }
            }
            finished -> {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (newRecord) "🏆 신기록 달성! ${score}점!" else "🏁 타임업! 최종 ${score}점",
                            style = MaterialTheme.typography.headlineSmall,
                            color = if (newRecord) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            "정답 ${hits}개 · 최고 콤보 ${maxCombo}연속 · 최고 기록 ${bestScore}점",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = {
                            score = 0
                            hits = 0
                            blitzCombo = 0
                            maxCombo = 0
                            secondsLeft = 60
                            newRecord = false
                            flashMsg = null
                            locked = false
                            question = nextQuestion()
                            finished = false
                            running = true
                        }) { Text("🔥 다시 도전하기") }
                    }
                }
            }
            else -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("⏱ ${secondsLeft}초", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${score}점" + if (blitzCombo >= 2) " · 🔥${blitzCombo}콤보" else "",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { (secondsLeft / 60f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                flashMsg?.let { InfoCard(it) }

                val q = question
                if (q != null) {
                    Text(q.promptKo, style = MaterialTheme.typography.headlineSmall)
                    q.choices.forEach { choice ->
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !locked,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            onClick = {
                                locked = true
                                val isRight = choice == q.correctEn
                                scope.launch {
                                    if (isRight) {
                                        hits++
                                        blitzCombo++
                                        if (blitzCombo > maxCombo) maxCombo = blitzCombo
                                        val pts = 10 + ((blitzCombo - 1).coerceAtMost(5) * 3)
                                        score += pts
                                        flashMsg = "✅ 정답! +${pts}점"
                                        speak(q.correctEn)
                                        DailyDeckManager.recordPractice(db, q.pattern.id)
                                        delay(380L)
                                    } else {
                                        blitzCombo = 0
                                        flashMsg = "❌ 오답! 정답: ${q.correctEn}"
                                        delay(950L)
                                    }
                                    if (running) {
                                        question = nextQuestion()
                                        locked = false
                                    }
                                }
                            },
                        ) {
                            Text(choice, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                TextButton(onClick = { running = false; finished = true }) { Text("그만하기") }
            }
        }
    }
}

/** Hands-free listening & shadowing loop for walking, commuting, or driving. */
@Composable
private fun AutoShadowingMode(
    db: AppDatabase,
    cards: List<DailyDeckManager.DailyCard>,
    speak: (String) -> Unit,
    onAwardXp: (Int, Boolean) -> Unit,
) {
    var playing by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var phase by remember { mutableStateOf("대기 중") }
    var repeatCount by remember { mutableIntStateOf(2) }
    var revealEn by remember { mutableStateOf(false) }

    val current = cards[index % cards.size]
    val example = remember(current.pattern.id) { pickExample(current.pattern) }

    LaunchedEffect(playing, index, repeatCount) {
        if (!playing) {
            phase = "일시정지"
            return@LaunchedEffect
        }
        revealEn = false
        phase = "🤔 영어로 먼저 떠올려 보세요… (2.5초)"
        delay(2_500L)

        revealEn = true
        repeat(repeatCount) { r ->
            phase = "🔊 듣고 크게 따라 말하세요 (${r + 1}/${repeatCount})"
            speak(example.en)
            delay(3_200L)
        }
        DailyDeckManager.recordPractice(db, current.pattern.id)
        onAwardXp(5, true)
        index = (index + 1) % cards.size
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("🎧 핸즈프리 자동 쉐도잉 (${(index % cards.size) + 1}/${cards.size})", style = MaterialTheme.typography.labelLarge)
        Text("걸어가거나 운전할 때 켜두면 오늘의 10패턴을 자동으로 반복 재생합니다.", style = MaterialTheme.typography.bodySmall)

        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(phase, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(example.ko.ifBlank { current.pattern.meaningKo }, style = MaterialTheme.typography.headlineSmall)
                if (revealEn || !playing) {
                    HorizontalDivider()
                    Text(example.en, style = MaterialTheme.typography.titleLarge)
                    Text(current.pattern.template, style = MaterialTheme.typography.titleMedium)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                colors = if (playing) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary) else ButtonDefaults.buttonColors(),
                onClick = { playing = !playing },
            ) {
                Text(if (playing) "⏸ 일시정지" else "▶ 자동 쉐도잉 시작")
            }
            OutlinedButton(onClick = {
                revealEn = false
                index = (index + 1) % cards.size
            }) { Text("⏭ 다음") }
            OutlinedButton(onClick = { repeatCount = if (repeatCount == 2) 1 else 2 }) {
                Text("🔁 ${repeatCount}회 반복")
            }
        }
    }
}

private fun pickExample(pattern: Pattern): Example =
    pattern.examples().randomOrNull()
        ?: Example(pattern.originEn.ifBlank { pattern.template }, pattern.originKo.ifBlank { pattern.meaningKo })

private fun tokenizeSentence(sentence: String): List<String> =
    sentence.trim()
        .replace(Regex("[.!?]+$"), "")
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() }

private fun normalizeForCompare(s: String): String =
    s.lowercase().replace(Regex("[^a-z0-9'\\s]"), "").replace(Regex("\\s+"), " ").trim()

private fun formatIntervalHint(pattern: Pattern, grade: Grade): String {
    if (grade == Grade.AGAIN) return "10분"
    val days = pattern.review(grade, now = 0L).intervalDays
    return when {
        days < 1.0 -> "${(days * 24).roundToInt()}시간"
        else -> "${days.roundToInt()}일"
    }
}
