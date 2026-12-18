package com.jacob.echolingo.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.DailyDeckManager
import com.jacob.echolingo.data.Example
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.PracticeDifficulty
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.data.examples
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.speech.recordShortWavInMemory
import com.jacob.echolingo.study.Grade
import com.jacob.echolingo.study.review
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class PracticeMode(val label: String) {
    SPEAK("🎤 말하기"),
    BUILDER("🧩 블록 조립"),
    BLITZ("⚡ 스피드 챌린지"),
    SHADOW("🎧 자동 쉐도잉"),
}

private data class WordChipItem(val id: Int, val text: String)

private data class BlitzQuestion(
    val pattern: Pattern,
    val promptKo: String,
    val hintTemplate: String,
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
    var difficulty by remember { mutableStateOf(settings.practiceDifficulty) }

    // Gamification state backed by Settings
    var totalXp by remember { mutableIntStateOf(settings.totalXp) }
    var todayXp by remember { mutableIntStateOf(settings.todayXp()) }
    var streakDays by remember { mutableIntStateOf(settings.activeStreakDays()) }
    var combo by remember { mutableIntStateOf(0) }
    var lastXpBanner by remember { mutableStateOf<String?>(null) }

    fun gainXp(baseXp: Int, hit: Boolean) {
        if (hit) {
            combo++
            val diffBonus = when (difficulty) {
                PracticeDifficulty.EASY -> 0
                PracticeDifficulty.NORMAL -> 2
                PracticeDifficulty.HARD -> 5
            }
            val comboBonus = ((combo - 1).coerceAtMost(5)) * 2
            val gained = baseXp + diffBonus + comboBonus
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

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Compact Gamification Status Header
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    "아직 오늘의 패턴이 없어요.\n수집 탭에서 말소리를 모으고 '지금 패턴화'를 누르면 매일 10패턴이 캐싱되어 4가지 모드로 바로 연습할 수 있습니다.",
                )
                OutlinedButton(onClick = { scope.launch { loadToday() } }) { Text("새로고침") }
            }
            else -> {
                // Mode Selector Chips
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    PracticeMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = { mode = m },
                            label = { Text(m.label) },
                        )
                    }
                }

                // Difficulty Selector Row (adapts existing sentences in 0ms!)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PracticeDifficulty.entries.forEach { d ->
                        FilterChip(
                            selected = difficulty == d,
                            onClick = {
                                difficulty = d
                                settings.practiceDifficulty = d
                            },
                            label = { Text(d.label) },
                        )
                    }
                }
                Text(
                    "난이도: ${difficulty.hint}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                when (mode) {
                    PracticeMode.SPEAK -> SpeakPracticeMode(
                        db = db,
                        cards = cards,
                        difficulty = difficulty,
                        coach = coach,
                        speak = speak,
                        onCardsUpdated = { dailyCards = it },
                        onReloadNewDeck = { scope.launch { loadToday(forceNewDeck = true) } },
                        onAwardXp = ::gainXp,
                    )
                    PracticeMode.BUILDER -> BlockBuilderMode(
                        db = db,
                        cards = cards,
                        difficulty = difficulty,
                        speak = speak,
                        onCardsUpdated = { dailyCards = it },
                        onAwardXp = ::gainXp,
                    )
                    PracticeMode.BLITZ -> BlitzChallengeMode(
                        db = db,
                        settings = settings,
                        cards = cards,
                        allPatterns = allPatterns,
                        difficulty = difficulty,
                        speak = speak,
                        onAwardXp = ::gainXp,
                    )
                    PracticeMode.SHADOW -> AutoShadowingMode(
                        db = db,
                        cards = cards,
                        difficulty = difficulty,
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
    difficulty: PracticeDifficulty,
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
                    "오늘 누적 ${totalPractices}회 연습했어요. 난이도를 올리거나 블록 조립·스피드 챌린지로 굳혀보세요!",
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

    key(current.pattern.id, cardEpoch, difficulty) {
        ReviewCard(
            card = current,
            difficulty = difficulty,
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
    difficulty: PracticeDifficulty,
    coach: Coach,
    speak: (String) -> Unit,
    grading: Boolean,
    onGrade: (Grade) -> Unit,
) {
    val context = LocalContext.current
    val pattern = card.pattern
    val scope = rememberCoroutineScope()
    val busyStatus by LocalLlmEngine.busyStatus.collectAsStateWithLifecycle()
    val example = remember(pattern.id, difficulty) { pickExampleForDifficulty(pattern, difficulty) }
    var showHint by remember(difficulty) { mutableStateOf(difficulty == PracticeDifficulty.EASY) }
    var revealed by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var showTypingBox by remember { mutableStateOf(false) }
    var typedAnswer by remember { mutableStateOf("") }
    var quickCheck by remember { mutableStateOf<UtteranceFilter.QuickCheckResult?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var recordingPron by remember { mutableStateOf(false) }
    var stopPronRequested by remember { mutableStateOf(false) }
    var pronLevel by remember { mutableFloatStateOf(0f) }

    fun startPronunciationCoaching() {
        if (recordingPron || loading) return
        stopPronRequested = false
        recordingPron = true
        feedback = null
        scope.launch {
            try {
                val wavBytes = recordShortWavInMemory(
                    context = context,
                    maxSeconds = 6,
                    shouldStop = { stopPronRequested },
                    onLevel = { pronLevel = it },
                )
                recordingPron = false
                revealed = true
                loading = true
                feedback = coach.pronunciationFeedback(pattern, example.en, wavBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordingPron = false
                feedback = "발음 분석 안내: ${e.message ?: e.toString()}"
            } finally {
                recordingPron = false
                loading = false
                pronLevel = 0f
            }
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startPronunciationCoaching()
        } else {
            feedback = "발음 정밀 코칭을 위해 마이크 권한이 필요합니다."
        }
    }

    val speechInput = rememberSpeechInputController(language = "en-US") { spoken ->
        answer = spoken
        typedAnswer = spoken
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
            Text("💡 패턴: ${pattern.template}", style = MaterialTheme.typography.titleMedium)
        } else if (difficulty != PracticeDifficulty.HARD) {
            TextButton(onClick = { showHint = true }) { Text("패턴 힌트 보기") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (speechInput.listening) {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = { speechInput.stop() },
                ) { Text("■ 말하기 완료") }
            } else {
                Button(
                    enabled = !recordingPron,
                    onClick = { speechInput.start() },
                ) { Text("🎤 말하기") }
            }
            OutlinedButton(
                onClick = {
                    if (!showTypingBox && typedAnswer.isBlank() && !answer.isNullOrBlank()) {
                        typedAnswer = answer.orEmpty()
                    }
                    showTypingBox = !showTypingBox
                },
            ) { Text("⌨️ 입력") }
            OutlinedButton(onClick = { revealed = true }) { Text("정답 보기") }
        }
        if (showTypingBox) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = typedAnswer,
                    onValueChange = { typedAnswer = it },
                    placeholder = { Text("영어로 직접 입력하거나 수정…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = typedAnswer.trim().isNotEmpty(),
                    onClick = {
                        val submitted = typedAnswer.trim()
                        answer = submitted
                        quickCheck = UtteranceFilter.quickCheckAnswer(pattern.template, example.en, submitted)
                        revealed = true
                        showTypingBox = false
                    },
                ) { Text("확인") }
            }
        }
        if (speechInput.listening) {
            Text(
                if (speechInput.partialText.isNotBlank()) {
                    "🎙 듣는 중: ${speechInput.partialText}"
                } else {
                    "🎙 영어로 말해 보세요… (말이 끝나면 자동 입력)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            LinearProgressIndicator(progress = { speechInput.level }, modifier = Modifier.fillMaxWidth())
        }
        speechInput.error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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
                if (recordingPron) {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = { stopPronRequested = true },
                    ) { Text("■ 녹음 완료·분석") }
                } else {
                    OutlinedButton(
                        enabled = !loading,
                        onClick = {
                            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            if (hasMic) startPronunciationCoaching() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                    ) { Text("🎙 Gemma 4 발음 코칭") }
                }
            }
            if (recordingPron) {
                Text("🎙 영어로 또박또박 읽어보세요 (최대 6초 · 완료 버튼으로 즉시 분석)", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = { pronLevel }, modifier = Modifier.fillMaxWidth())
            }
            val spoken = answer
            if (spoken != null && !recordingPron) {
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
                        Text("AI 텍스트 피드백")
                    }
                }
            } else if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(busyStatus ?: "Gemma 4 발음 분석 중…", style = MaterialTheme.typography.bodySmall)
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

/** Duolingo-style tap-to-build English sentence game adapted by difficulty using existing sentences. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlockBuilderMode(
    db: AppDatabase,
    cards: List<DailyDeckManager.DailyCard>,
    difficulty: PracticeDifficulty,
    speak: (String) -> Unit,
    onCardsUpdated: (List<DailyDeckManager.DailyCard>) -> Unit,
    onAwardXp: (Int, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var index by remember { mutableIntStateOf(0) }
    var puzzleEpoch by remember { mutableIntStateOf(0) }
    val current = cards[index % cards.size]
    val example = remember(current.pattern.id, puzzleEpoch, difficulty) {
        pickExampleForDifficulty(current.pattern, difficulty)
    }

    // Easy: chunk pairs (3-4 easy blocks, 0 distractors, first chunk prefilled)
    // Normal: single words + 1 distractor; Hard: single words + 3 distractors & no hint!
    val targetBlocks = remember(example.en, difficulty) {
        val words = tokenizeSentence(example.en)
        if (difficulty == PracticeDifficulty.EASY && words.size >= 4) {
            words.chunked(2).map { it.joinToString(" ") }
        } else {
            words
        }
    }
    val allChips = remember(current.pattern.id, example.en, puzzleEpoch, difficulty) {
        val distractorCount = when (difficulty) {
            PracticeDifficulty.EASY -> 0
            PracticeDifficulty.NORMAL -> 1
            PracticeDifficulty.HARD -> 3
        }
        val distractors = if (distractorCount == 0) {
            emptyList()
        } else {
            cards
                .filter { it.pattern.id != current.pattern.id }
                .flatMap { tokenizeSentence(pickExampleForDifficulty(it.pattern, difficulty).en) }
                .filter { w -> targetBlocks.none { it.equals(w, ignoreCase = true) } }
                .distinct()
                .shuffled()
                .take(distractorCount)
        }
        if (difficulty == PracticeDifficulty.EASY && targetBlocks.size >= 2) {
            // Keep first chunk pinned at id=0 so Easy mode pre-fills the opening block!
            val first = WordChipItem(0, targetBlocks.first())
            val rest = targetBlocks.drop(1).shuffled().mapIndexed { idx, w -> WordChipItem(idx + 1, w) }
            listOf(first) + rest
        } else {
            (targetBlocks + distractors).shuffled().mapIndexed { idx, w -> WordChipItem(idx, w) }
        }
    }

    var selectedIds by remember(current.pattern.id, puzzleEpoch, difficulty) {
        mutableStateOf(
            if (difficulty == PracticeDifficulty.EASY && targetBlocks.size >= 2) listOf(0) else emptyList(),
        )
    }
    var showHint by remember(current.pattern.id, puzzleEpoch, difficulty) {
        mutableStateOf(difficulty == PracticeDifficulty.EASY)
    }
    var resultState by remember(current.pattern.id, puzzleEpoch, difficulty) { mutableStateOf<Boolean?>(null) }

    val selectedChips = selectedIds.mapNotNull { id -> allChips.firstOrNull { it.id == id } }
    val poolChips = allChips.filter { it.id !in selectedIds }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("🧩 문장 블록 조립 (${(index % cards.size) + 1}/${cards.size})", style = MaterialTheme.typography.labelLarge)
            Text(
                when (difficulty) {
                    PracticeDifficulty.EASY -> "청크 모드 · 첫 블록 제공"
                    PracticeDifficulty.NORMAL -> "함정 단어 1개 포함"
                    PracticeDifficulty.HARD -> "함정 단어 3개 · 힌트 없음"
                },
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Text(example.ko.ifBlank { current.pattern.meaningKo }, style = MaterialTheme.typography.headlineSmall)
        if (showHint) {
            Text("💡 패턴 힌트: ${current.pattern.template}", style = MaterialTheme.typography.bodySmall)
        } else if (difficulty == PracticeDifficulty.NORMAL) {
            TextButton(onClick = { showHint = true }) { Text("패턴 힌트 보기") }
        }

        // Answer Tray
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("내 문장 (탭해서 취소)", style = MaterialTheme.typography.labelSmall)
                if (selectedChips.isEmpty()) {
                    Text(
                        "아래 블록을 순서대로 눌러 문장을 완성해 보세요.",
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
                                label = { Text(chip.text) },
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
                    label = { Text(chip.text) },
                )
            }
        }

        when (resultState) {
            null -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = selectedChips.isNotEmpty(),
                        onClick = {
                            val built = selectedChips.joinToString(" ") { it.text }
                            val ok = normalizeForCompare(built) == normalizeForCompare(targetBlocks.joinToString(" "))
                            resultState = ok
                            if (ok) {
                                speak(example.en)
                                onAwardXp(if (difficulty == PracticeDifficulty.HARD) 20 else 15, true)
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
                        selectedIds = if (difficulty == PracticeDifficulty.EASY && targetBlocks.size >= 2) listOf(0) else emptyList()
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

/** Time-attack speed-matching blitz adapted by difficulty (75s/3-choice, 60s/4-choice, 45s/1.5x). */
@Composable
private fun BlitzChallengeMode(
    db: AppDatabase,
    settings: Settings,
    cards: List<DailyDeckManager.DailyCard>,
    allPatterns: List<Pattern>,
    difficulty: PracticeDifficulty,
    speak: (String) -> Unit,
    onAwardXp: (Int, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pool = remember(cards, allPatterns) {
        (cards.map { it.pattern } + allPatterns).distinctBy { it.id }
    }
    val totalDuration = when (difficulty) {
        PracticeDifficulty.EASY -> 75
        PracticeDifficulty.NORMAL -> 60
        PracticeDifficulty.HARD -> 45
    }
    val choiceCount = if (difficulty == PracticeDifficulty.EASY) 3 else 4

    var running by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var secondsLeft by remember(totalDuration) { mutableIntStateOf(totalDuration) }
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
        val ex = pickExampleForDifficulty(target, difficulty)
        val rawDistractors = pool
            .filter { it.id != target.id }
            .map { pickExampleForDifficulty(it, difficulty).en }
            .filter { !it.equals(ex.en, ignoreCase = true) }
            .distinct()
        val distractors = if (difficulty == PracticeDifficulty.HARD) {
            // Prefer similar-length sentences as harder distractors!
            rawDistractors.sortedBy { abs(it.length - ex.en.length) }.take(6).shuffled().take(choiceCount - 1)
        } else {
            rawDistractors.shuffled().take(choiceCount - 1)
        }
        return BlitzQuestion(
            pattern = target,
            promptKo = ex.ko.ifBlank { target.meaningKo },
            hintTemplate = target.template,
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
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when {
            !running && !finished -> {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("⚡ ${totalDuration}초 스피드 챌린지 (${difficulty.label})", style = MaterialTheme.typography.titleLarge)
                        Text(
                            when (difficulty) {
                                PracticeDifficulty.EASY -> "75초 · 3지선다 · 패턴 힌트 제공으로 가볍게 워밍업!"
                                PracticeDifficulty.NORMAL -> "60초 · 4지선다 · 연속 정답 시 콤보 보너스!"
                                PracticeDifficulty.HARD -> "45초 · 비슷한 길이의 까다로운 4지선다 · 점수 1.5배!"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text("🏆 현재 최고 기록: ${bestScore}점", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = {
                            score = 0
                            hits = 0
                            blitzCombo = 0
                            maxCombo = 0
                            secondsLeft = totalDuration
                            newRecord = false
                            flashMsg = null
                            locked = false
                            question = nextQuestion()
                            finished = false
                            running = true
                        }) { Text("🚀 ${totalDuration}초 도전 시작!") }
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
                            secondsLeft = totalDuration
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
                    progress = { (secondsLeft.toFloat() / totalDuration).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                flashMsg?.let { InfoCard(it) }

                val q = question
                if (q != null) {
                    Text(q.promptKo, style = MaterialTheme.typography.headlineSmall)
                    if (difficulty == PracticeDifficulty.EASY) {
                        Text("💡 힌트: ${q.hintTemplate}", style = MaterialTheme.typography.bodySmall)
                    }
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
                                        val base = 10 + ((blitzCombo - 1).coerceAtMost(5) * 3)
                                        val pts = if (difficulty == PracticeDifficulty.HARD) (base * 1.5f).roundToInt() else base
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

/** Hands-free listening & shadowing loop adapted by difficulty (pause timing & blind listening). */
@Composable
private fun AutoShadowingMode(
    db: AppDatabase,
    cards: List<DailyDeckManager.DailyCard>,
    difficulty: PracticeDifficulty,
    speak: (String) -> Unit,
    onAwardXp: (Int, Boolean) -> Unit,
) {
    var playing by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    var phase by remember { mutableStateOf("대기 중") }
    var repeatCount by remember { mutableIntStateOf(2) }
    var revealEn by remember(difficulty) { mutableStateOf(difficulty == PracticeDifficulty.EASY) }

    val current = cards[index % cards.size]
    val example = remember(current.pattern.id, difficulty) { pickExampleForDifficulty(current.pattern, difficulty) }
    val thinkDelayMs = when (difficulty) {
        PracticeDifficulty.EASY -> 3_500L
        PracticeDifficulty.NORMAL -> 2_500L
        PracticeDifficulty.HARD -> 1_800L
    }

    LaunchedEffect(playing, index, repeatCount, difficulty) {
        if (!playing) {
            phase = "일시정지"
            return@LaunchedEffect
        }
        revealEn = difficulty == PracticeDifficulty.EASY
        phase = "🤔 영어로 먼저 떠올려 보세요… (${"%.1f".format(thinkDelayMs / 1000f)}초)"
        delay(thinkDelayMs)

        repeat(repeatCount) { r ->
            revealEn = difficulty != PracticeDifficulty.HARD || r == repeatCount - 1
            phase = if (!revealEn) {
                "👂 블라인드 리스닝 · 귀로 듣고 따라 말하세요 (${r + 1}/${repeatCount})"
            } else {
                "🔊 듣고 크게 따라 말하세요 (${r + 1}/${repeatCount})"
            }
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
                } else {
                    Text("🔒 고급 블라인드 모드: 귀로 먼저 듣고 따라 해보세요!", style = MaterialTheme.typography.bodySmall)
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
                revealEn = difficulty == PracticeDifficulty.EASY
                index = (index + 1) % cards.size
            }) { Text("⏭ 다음") }
            OutlinedButton(onClick = { repeatCount = if (repeatCount == 2) 1 else 2 }) {
                Text("🔁 ${repeatCount}회 반복")
            }
        }
    }
}

private fun pickExampleForDifficulty(pattern: Pattern, difficulty: PracticeDifficulty): Example {
    val candidates = buildList {
        addAll(pattern.examples())
        if (pattern.originEn.isNotBlank()) {
            val ko = pattern.originKo.ifBlank { pattern.meaningKo }
            if (none { it.en.equals(pattern.originEn, ignoreCase = true) }) {
                add(Example(pattern.originEn, ko))
            }
        }
    }.ifEmpty {
        listOf(Example(pattern.template, pattern.meaningKo))
    }
    return when (difficulty) {
        PracticeDifficulty.EASY -> candidates.minByOrNull { tokenizeSentence(it.en).size } ?: candidates.first()
        PracticeDifficulty.NORMAL -> candidates.random()
        PracticeDifficulty.HARD -> candidates.maxByOrNull { tokenizeSentence(it.en).size } ?: candidates.last()
    }
}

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
