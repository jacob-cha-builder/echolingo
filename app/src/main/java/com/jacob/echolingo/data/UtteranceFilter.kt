package com.jacob.echolingo.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Filters out distant/low-confidence/short ASR noise, splits utterances at completed sentence
 * boundaries, clusters repeated utterances so frequently spoken ideas get prioritized, and checks
 * fuzzy structural similarity between English patterns.
 */
object UtteranceFilter {
    private val MULTI_SPACE = Regex("""\s+""")
    private val NON_WORD_KO_EN = Regex("""[^가-힣a-zA-Z0-9\s]""")
    private val LONE_JAMO_REGEX = Regex("""[ㄱ-ㅎㅏ-ㅣ]""")
    private val FOREIGN_SCRIPT_REGEX = Regex("""[\u4E00-\u9FFF\u3040-\u30FF\u0400-\u04FF\u0600-\u06FF\u0E00-\u0E7F]""")
    private val URL_OR_TECH_NOISE_REGEX = Regex("""(https?://|www\.|@\w+|\b\d{1,2}:\d{2}\b)""", RegexOption.IGNORE_CASE)
    private val REPEATED_CHAR = Regex("""^(.)\1{2,}$""")
    private val REPEATED_BIGRAM_LOOP = Regex("""(.{2,4})\1{2,}""")
    private val TRIPLE_SYLLABLE_REGEX = Regex("""([가-힣])\1{2,}""")
    private val TERMINAL_PUNCT_REGEX = Regex("""[.!?。]+$""")
    private val WHISPER_PHANTOM_REGEX = Regex(
        """^(시청\s*해\s*주셔서\s*감사합니다|구독과?\s*좋아요|좋아요와?\s*구독|알림\s*설정|댓글\s*남겨|고정\s*댓글|더보기란|MBC\s*뉴스|KBS\s*뉴스|SBS\s*뉴스|YTN\s*뉴스|JTBC\s*뉴스|한글\s*자막|자막\s*제공|이\s*영상은|유료\s*광고|다음\s*영상에서|thank\s+you\s+for\s+watching|please\s+subscribe|like\s+and\s+subscribe)[.!?\s]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val BROADCAST_BOILERPLATE_REGEX = Regex(
        """(구독과?\s*좋아요|좋아요와?\s*구독|알림\s*설정\s*(?:부탁|눌러)|고정\s*댓글|더보기란|시청\s*해\s*주셔서\s*감사|자막\s*제공\s*배달|유료\s*광고를?\s*포함|MBC\s*뉴스|KBS\s*뉴스|SBS\s*뉴스|YTN\s*뉴스|JTBC\s*뉴스)""",
        RegexOption.IGNORE_CASE,
    )
    private val FILLER_ONLY = Regex(
        """^(음+|어+|아+|응+|네+|예+|야+|헐+|오+|우+|에+|와+|으+|흠+|뭐+|글쎄|잠깐|잠시만|아니|그래|그냥|진짜|정말|아네|네네|응응|어어|음음|아이고|에이|아이|어머|오케이|알았어|알겠어|괜찮아|고마워|미안해|감사합니다|안녕하세요|여보세요|좋아요|맞아요|그렇구나|그렇죠|그니까|그러니까|근데|그래서|그러면|왜냐면|있잖아|저기|일단|막|좀|되게|완전|그게|이거|저거|뭐야|뭔데|어디|언제|누구|왜요|네에|아하|오호|허허|하하|히히|호호|ㅋㅋ+|ㅎㅎ+|ㅠㅠ+|ㅜㅜ+)$""",
        RegexOption.IGNORE_CASE,
    )

    // Unambiguous Korean sentence-final endings (종결어미) for punctuation-free ASR output.
    private val KO_SENTENCE_ENDINGS = listOf(
        // Formal / polite (longer suffixes first)
        "겠습니다", "었습니다", "았습니다", "였습니다", "습니다", "습니까", "읍니다", "입니다", "합니다", "됩니다", "갑니다", "옵니다", "봅니다", "줍니다", "니다",
        "겠어요", "었어요", "았어요", "였어요", "있어요", "없어요", "같아요", "싶어요",
        "잖아요", "거든요", "인가요", "할까요", "을까요", "볼까요", "줄까요",
        "을게요", "할게요", "갈게요", "볼게요", "줄게요", "올게요", "낼게요", "게요",
        "주세요", "하세요", "보세요", "드세요", "오세요", "가세요", "세요", "셔요",
        "어요", "아요", "여요", "해요", "돼요", "래요", "네요", "군요", "나요", "까요", "가요", "지요", "예요", "에요", "죠",
        // Casual spoken completed endings
        "겠어", "었어", "았어", "였어", "했어", "됐어", "갔어", "왔어", "봤어", "줬어", "났어", "졌어", "쳤어", "탔어",
        "있어", "없어", "같아", "싶어", "좋아", "싫어", "맞아", "몰라", "알아",
        "잖아", "거든", "구나", "더라", "더라고", "말이야", "아니야", "거야", "건가", "인가",
        "한다", "했다", "된다", "됐다", "있다", "없다", "같다", "싶다", "는다", "간다", "온다", "본다", "준다",
        "할게", "갈게", "볼게", "줄게", "올게", "할래", "갈래", "볼래", "먹을래", "할까", "을까",
        "하네", "되네", "있네", "없네", "생각해", "기억해", "이해해", "부탁해", "미안해", "고마워", "괜찮아",
    )

    // Korean auxiliary verbs that frequently attach after -어/-아 (do NOT split before these).
    private val KO_AUXILIARY_PREFIXES = listOf(
        "가지고", "갖고", "보여", "보이", "줘", "줄", "주세", "주지", "주더", "주네", "주었",
        "봐", "봤", "볼", "보지", "보네", "버렸", "버려", "버릴", "치웠", "놨", "뒀", "놓", "두",
        "대", "댔", "먹었", "있어", "있었", "있네", "있지", "있는", "싶어", "싶었", "싶은", "서", "도", "야", "요",
    )

    // Trailing words/endings that strongly indicate the user is still mid-sentence.
    private val KO_INCOMPLETE_ENDINGS = listOf(
        "다가", "면서", "는데", "는데도", "니까", "으니까", "어서", "아서", "해서", "지만", "려고", "으려고", "도록",
        "으면", "면", "거나", "든지", "인데", "인데도", "하고", "이고", "고",
        "근데", "그래서", "그리고", "그러면", "그런데", "왜냐면", "왜냐하면", "만약", "만약에", "혹시", "일단", "그냥", "약간", "좀",
    )

    data class AudioMetrics(
        val speechRms: Float,
        val noiseFloorRms: Float,
        val peak: Float,
        val snrRatio: Float,
    )

    data class RecognitionScore(
        val score: Float,
        val reason: String? = null,
    )

    data class SentenceSplitResult(
        val completed: List<String>,
        val trailingIncomplete: String?,
    )

    /** Measures raw microphone loudness & speech-to-noise contrast BEFORE any gain normalization. */
    fun measureAudioQuality(samples: FloatArray): AudioMetrics {
        if (samples.isEmpty()) return AudioMetrics(0f, 0f, 0f, 0f)
        val frameSize = 512
        val frameCount = max(1, samples.size / frameSize)
        val frameRms = FloatArray(frameCount)
        var peak = 0f

        for (f in 0 until frameCount) {
            val start = f * frameSize
            val end = minOf(samples.size, start + frameSize)
            var sumSq = 0.0
            for (i in start until end) {
                val v = samples[i]
                val a = abs(v)
                if (a > peak) peak = a
                sumSq += (v * v).toDouble()
            }
            frameRms[f] = sqrt(sumSq / max(1, end - start)).toFloat()
        }
        frameRms.sort()
        val noiseIdx = ((frameCount - 1) * 0.15f).toInt().coerceIn(0, frameCount - 1)
        val noiseFloor = frameRms[noiseIdx]
        val topStart = ((frameCount - 1) * 0.60f).toInt().coerceIn(0, frameCount - 1)
        var topSum = 0f
        var topCount = 0
        for (i in topStart until frameCount) {
            topSum += frameRms[i]
            topCount++
        }
        val speechRms = if (topCount > 0) topSum / topCount else frameRms.last()
        val snr = speechRms / (noiseFloor + 0.002f)
        return AudioMetrics(
            speechRms = speechRms,
            noiseFloorRms = noiseFloor,
            peak = peak,
            snrRatio = snr,
        )
    }

    /** Returns a human-readable rejection reason if a mic segment sounds too distant/reverberant. */
    fun isTooDistant(metrics: AudioMetrics, minMicRms: Float): String? {
        if (metrics.speechRms < minMicRms) {
            return "먼 목소리/음량 부족 (${"%.3f".format(metrics.speechRms)} < ${"%.3f".format(minMicRms)})"
        }
        val minPeak = (minMicRms * 1.8f).coerceAtLeast(0.022f)
        if (metrics.peak < minPeak) {
            return "피크 음량 부족 (${"%.3f".format(metrics.peak)} < ${"%.3f".format(minPeak)})"
        }
        if (metrics.snrRatio < 1.35f && metrics.speechRms < minMicRms * 1.4f) {
            return "주변 소음/울림 과다 (SNR ${"%.1f".format(metrics.snrRatio)})"
        }
        return null
    }

    /**
     * Computes a composite 0.0..1.0 recognition confidence score combining ASR linguistic coherence
     * (speech rate, fragmentation, repetition loops, stray scripts) and acoustic proximity/SNR.
     */
    fun scoreRecognition(
        text: String,
        durationSec: Float,
        audio: AudioMetrics?,
        fromMedia: Boolean,
        speakerSimilarity: Float? = null,
    ): RecognitionScore {
        val cleaned = text.replace(MULTI_SPACE, " ").trim()
        if (cleaned.isEmpty()) return RecognitionScore(0f, "빈 인식")
        if (WHISPER_PHANTOM_REGEX.matches(cleaned) || BROADCAST_BOILERPLATE_REGEX.containsMatchIn(cleaned)) {
            return RecognitionScore(0.10f, "유튜브·방송 멘트 제외")
        }
        if (LONE_JAMO_REGEX.containsMatchIn(cleaned)) return RecognitionScore(0.15f, "자모 깨짐")
        if (FOREIGN_SCRIPT_REGEX.containsMatchIn(cleaned)) return RecognitionScore(0.15f, "외국어 오인식")
        if (URL_OR_TECH_NOISE_REGEX.containsMatchIn(cleaned)) return RecognitionScore(0.15f, "링크·기호 잡음")

        val stripped = cleaned.replace(NON_WORD_KO_EN, "").replace(MULTI_SPACE, " ").trim()
        val compact = stripped.replace(" ", "")
        if (compact.length < 4) return RecognitionScore(0.20f, "너무 짧음")

        var textScore = 1.0f
        var topReason: String? = null
        fun penalize(amount: Float, reason: String) {
            textScore -= amount
            if (topReason == null) topReason = reason
        }

        // 1. Speech rate sanity (muffled distant speech often yields 1-2 chars over 3-5 seconds, or CTC bursts).
        if (durationSec >= 1.2f) {
            val cps = compact.length.toFloat() / durationSec
            when {
                cps < 1.4f -> penalize(0.42f, "발화 대비 텍스트 부족")
                cps < 2.1f -> penalize(0.20f, "인식 밀도 낮음")
                cps > 15.5f -> penalize(0.38f, "과다 출력 오인식")
            }
        }

        // 2. Fragmentation (distant noise often decodes into disconnected 1-char Korean syllables).
        val tokens = stripped.split(' ').filter { it.isNotBlank() }
        if (tokens.size >= 4) {
            val singleRatio = tokens.count { it.length == 1 }.toFloat() / tokens.size
            when {
                singleRatio >= 0.65f -> penalize(0.45f, "단음절 파편 오인식")
                singleRatio >= 0.50f -> penalize(0.22f, "문장 파편화")
            }
        }

        // 3. Repetition loop hallucination ("어 어 어", "그게 그게 그게", "가가가가").
        if (REPEATED_BIGRAM_LOOP.containsMatchIn(compact)) {
            penalize(0.42f, "반복 음절 오인식")
        } else if (tokens.size >= 4) {
            var maxRun = 1
            var run = 1
            for (i in 1 until tokens.size) {
                if (tokens[i].equals(tokens[i - 1], ignoreCase = true)) {
                    run++
                    if (run > maxRun) maxRun = run
                } else {
                    run = 1
                }
            }
            val uniqueRatio = tokens.map { it.lowercase() }.toSet().size.toFloat() / tokens.size
            if (maxRun >= 3 || (tokens.size >= 5 && uniqueRatio < 0.45f)) {
                penalize(0.42f, "반복 단어 오인식")
            }
        }

        // 4. Excessive non-word symbols/punctuation noise.
        val totalNoSpace = cleaned.replace(" ", "").length
        if (totalNoSpace > 0) {
            val symbolRatio = (totalNoSpace - compact.length).toFloat() / totalNoSpace
            if (symbolRatio > 0.35f) penalize(0.25f, "기호 잡음 과다")
        }

        textScore = textScore.coerceIn(0f, 1f)

        // Blend acoustic proximity score for microphone audio (media playback is clean digital PCM).
        val combined = if (!fromMedia && audio != null) {
            val rmsScore = ((audio.speechRms - 0.012f) / 0.045f).coerceIn(0f, 1f)
            val snrScore = ((audio.snrRatio - 1.3f) / 3.5f).coerceIn(0f, 1f)
            val audioScore = 0.60f * rmsScore + 0.40f * snrScore
            if (audioScore < 0.40f && topReason == null) topReason = "먼 목소리/약한 신호"
            var blended = textScore * 0.65f + audioScore * 0.35f
            if (textScore < 0.45f) blended = minOf(blended, textScore)
            if (speakerSimilarity != null && speakerSimilarity < 0.45f) {
                blended -= 0.12f
                if (topReason == null) topReason = "화자 불일치"
            }
            blended
        } else {
            textScore
        }

        return RecognitionScore(combined.coerceIn(0f, 1f), topReason)
    }

    /** Returns true if the text ends at a natural sentence completion (punctuation or Korean 종결어미). */
    fun isCompleteSentence(raw: String): Boolean {
        val text = raw.replace(MULTI_SPACE, " ").trim()
        if (text.isEmpty()) return false
        if (TERMINAL_PUNCT_REGEX.containsMatchIn(text)) return true
        val words = text.split(' ').filter { it.isNotBlank() }
        val lastWord = words.lastOrNull()?.trimEnd(',', ';', ':') ?: return false
        if (lastWord.length < 2) return false
        if (KO_INCOMPLETE_ENDINGS.any { lastWord == it || (lastWord.length > it.length && lastWord.endsWith(it)) }) {
            return false
        }
        return endsWithKoreanSentenceEnding(lastWord)
    }

    /**
     * Splits raw transcribed text at every completed sentence boundary (punctuation or Korean 종결어미).
     * Completed sentences go into [SentenceSplitResult.completed]; any unfinished trailing clause goes
     * into [SentenceSplitResult.trailingIncomplete] so CaptureService can stitch it with the next breath.
     */
    fun splitCompletedSentences(raw: String): SentenceSplitResult {
        val normalized = raw.replace(MULTI_SPACE, " ").trim()
        if (normalized.isEmpty()) return SentenceSplitResult(emptyList(), null)

        val completed = ArrayList<String>()
        val words = normalized.split(' ').filter { it.isNotBlank() }
        val buf = ArrayList<String>()

        fun currentCompactLen(): Int =
            buf.sumOf { w -> w.count { it in '가'..'힣' || it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }

        for (i in words.indices) {
            val word = words[i]
            buf.add(word)
            val nextWord = words.getOrNull(i + 1)

            // 1. Explicit sentence punctuation (skip numeric decimals like "3.5").
            val hasTerminalPunct = TERMINAL_PUNCT_REGEX.containsMatchIn(word) &&
                !(word.endsWith('.') && word.dropLast(1).all { it.isDigit() })
            if (hasTerminalPunct) {
                val sentence = buf.joinToString(" ").trim()
                if (sentence.isNotEmpty()) completed.add(sentence)
                buf.clear()
                continue
            }

            // 2. Punctuation-free Korean sentence-final ending followed by a new clause.
            // Require >= 14 compact chars before splitting so short remarks stay attached to full context.
            if (nextWord != null && currentCompactLen() >= 14) {
                val cleanWord = word.trimEnd(',', ';', ':')
                val cleanNext = nextWord.trimStart('"', '\'', '(')
                val nextIsAuxiliary = KO_AUXILIARY_PREFIXES.any { cleanNext.startsWith(it) }
                if (!nextIsAuxiliary && endsWithKoreanSentenceEnding(cleanWord)) {
                    val remainingCompactLen = words.subList(i + 1, words.size)
                        .sumOf { w -> w.count { it in '가'..'힣' || it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
                    if (remainingCompactLen >= 5) {
                        val sentence = buf.joinToString(" ").trim()
                        if (sentence.isNotEmpty()) completed.add(sentence)
                        buf.clear()
                    }
                }
            }
        }

        val tail = buf.joinToString(" ").trim()
        if (tail.isEmpty()) {
            return SentenceSplitResult(completed, null)
        }
        return if (isCompleteSentence(tail)) {
            completed.add(tail)
            SentenceSplitResult(completed, null)
        } else {
            SentenceSplitResult(completed, tail)
        }
    }

    /** Convenience helper returning all split sentences (completed + trailing) for offline preprocessing. */
    fun splitAllSentences(raw: String): List<String> {
        val res = splitCompletedSentences(raw)
        return buildList {
            addAll(res.completed)
            res.trailingIncomplete?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }

    private fun endsWithKoreanSentenceEnding(word: String): Boolean {
        if (word.length < 2) return false
        val lastChar = word.last()
        if (lastChar !in '가'..'힣') return false
        return KO_SENTENCE_ENDINGS.any { ending ->
            word.length >= ending.length && word.endsWith(ending)
        }
    }

    private val CONTRACTIONS = listOf(
        "shouldn't" to "should not",
        "wouldn't" to "would not",
        "couldn't" to "could not",
        "should've" to "should have",
        "would've" to "would have",
        "could've" to "could have",
        "didn't" to "did not",
        "doesn't" to "does not",
        "don't" to "do not",
        "won't" to "will not",
        "can't" to "can not",
        "isn't" to "is not",
        "aren't" to "are not",
        "wasn't" to "was not",
        "weren't" to "were not",
        "haven't" to "have not",
        "hasn't" to "has not",
        "i'm" to "i am",
        "i've" to "i have",
        "i'll" to "i will",
        "i'd" to "i would",
        "it's" to "it is",
        "that's" to "that is",
        "there's" to "there is",
        "you're" to "you are",
        "we're" to "we are",
        "they're" to "they are",
        "gonna" to "going to",
        "wanna" to "want to",
        "gotta" to "got to",
    )

    private val LEADING_FILLERS_REGEX = Regex(
        """^(?:(?:어+|음+|아+|으+|에+|그+|저기|아니|막|뭐야|있잖아|그러니까|그니까)[,.…\s]+)+""",
    )
    private val CONSECUTIVE_DUP_WORD_REGEX = Regex("""\b([가-힣a-zA-Z]{1,10})\s+\1\b""", RegexOption.IGNORE_CASE)

    /** Lightweight deterministic Korean surface cleanup before LLM repair. */
    fun cleanKoreanSurface(raw: String): String {
        var s = raw
            .replace(Regex("""[\u0000-\u001F]"""), " ")
            .replace(MULTI_SPACE, " ")
            .trim()
        val withoutFillers = s.replace(LEADING_FILLERS_REGEX, "").trim()
        val remainingCompact = withoutFillers.replace(NON_WORD_KO_EN, "").replace(" ", "")
        if (remainingCompact.length >= 6) {
            s = withoutFillers
        }
        repeat(2) {
            s = s.replace(CONSECUTIVE_DUP_WORD_REGEX, "$1")
        }
        return s.replace(MULTI_SPACE, " ").trim()
    }

    /** Strict gate for post-LLM repaired Korean (must have zero lone jamo / foreign scripts / boilerplate). */
    fun isCleanKorean(text: String): Boolean {
        val cleaned = text.replace(MULTI_SPACE, " ").trim()
        if (cleaned.isEmpty()) return false
        if (LONE_JAMO_REGEX.containsMatchIn(cleaned)) return false
        if (FOREIGN_SCRIPT_REGEX.containsMatchIn(cleaned)) return false
        if (URL_OR_TECH_NOISE_REGEX.containsMatchIn(cleaned)) return false
        if (WHISPER_PHANTOM_REGEX.matches(cleaned) || BROADCAST_BOILERPLATE_REGEX.containsMatchIn(cleaned)) return false
        if (TRIPLE_SYLLABLE_REGEX.containsMatchIn(cleaned)) return false
        return isMeaningful(cleaned)
    }

    /** Returns true only if the transcribed utterance carries enough substance to learn from. */
    fun isMeaningful(raw: String): Boolean {
        val cleaned = raw.replace(MULTI_SPACE, " ").trim()
        if (cleaned.isEmpty()) return false
        if (WHISPER_PHANTOM_REGEX.matches(cleaned) || BROADCAST_BOILERPLATE_REGEX.containsMatchIn(cleaned)) return false
        if (FOREIGN_SCRIPT_REGEX.containsMatchIn(cleaned)) return false
        if (URL_OR_TECH_NOISE_REGEX.containsMatchIn(cleaned)) return false

        val loneJamoCount = LONE_JAMO_REGEX.findAll(cleaned).count()
        val stripped = cleaned.replace(NON_WORD_KO_EN, "").replace(MULTI_SPACE, " ").trim()
        val compact = stripped.replace(" ", "")
        if (compact.length < 6) return false
        // Must contain actual Korean or alphabetic letters (drop pure numbers/codes).
        val letterCount = compact.count { it in '가'..'힣' || it in 'a'..'z' || it in 'A'..'Z' }
        if (letterCount < 5 || letterCount * 2 < compact.length) return false
        // Allow at most 1 salvageable stray jamo (e.g. "ㅅ시간장") for LLM repair; drop heavier corruption.
        if (loneJamoCount >= 2 || (loneJamoCount == 1 && compact.length < 7)) return false
        if (REPEATED_CHAR.matches(compact)) return false
        if (REPEATED_BIGRAM_LOOP.containsMatchIn(compact)) return false
        if (TRIPLE_SYLLABLE_REGEX.containsMatchIn(compact)) return false
        if (FILLER_ONLY.matches(compact)) return false

        // Drop utterances where every token is just a filler word or 1-char grunt.
        val tokens = stripped.split(' ').filter { it.isNotBlank() }
        val substantive = tokens.filter { it.length >= 2 && !FILLER_ONLY.matches(it) }
        if (substantive.isEmpty()) return false
        if (tokens.size == 1 && compact.length < 7) return false
        if (tokens.size >= 4) {
            val singleRatio = tokens.count { it.length == 1 }.toFloat() / tokens.size
            if (singleRatio >= 0.65f) return false
            var maxRun = 1
            var run = 1
            for (i in 1 until tokens.size) {
                if (tokens[i].equals(tokens[i - 1], ignoreCase = true)) {
                    run++
                    if (run > maxRun) maxRun = run
                } else {
                    run = 1
                }
            }
            val uniqueRatio = tokens.map { it.lowercase() }.toSet().size.toFloat() / tokens.size
            if (maxRun >= 3 || (tokens.size >= 5 && uniqueRatio < 0.45f)) return false
        }
        return true
    }

    /** Character 2-gram Jaccard similarity (0f..1f) — fast and resilient to Korean spacing/ASR typos. */
    fun koreanSimilarity(a: String, b: String): Float {
        val ca = a.replace(NON_WORD_KO_EN, "").replace(" ", "").lowercase()
        val cb = b.replace(NON_WORD_KO_EN, "").replace(" ", "").lowercase()
        if (ca.length < 4 || cb.length < 4) return 0f
        if (ca == cb) return 1f
        val sa = bigrams(ca)
        val sb = bigrams(cb)
        if (sa.isEmpty() || sb.isEmpty()) return 0f
        val inter = sa.count { it in sb }
        val union = sa.size + sb.size - inter
        return if (union == 0) 0f else inter.toFloat() / union.toFloat()
    }

    private fun bigrams(s: String): Set<String> {
        val out = HashSet<String>(s.length)
        for (i in 0 until s.length - 1) {
            out.add(s.substring(i, i + 2))
        }
        return out
    }

    /** Structural token similarity between two English pattern templates (0f..1f). */
    fun patternSimilarity(a: String, b: String): Float {
        val na = canonicalPatternTokens(a)
        val nb = canonicalPatternTokens(b)
        if (na.isEmpty() || nb.isEmpty()) return 0f
        if (na == nb) return 1f
        val setA = na.toSet()
        val setB = nb.toSet()
        val inter = setA.count { it in setB }
        val union = max(1, setA.size + setB.size - inter)
        return inter.toFloat() / union.toFloat()
    }

    fun isNearDuplicatePattern(candidate: String, existingTemplates: Collection<String>): Boolean {
        val normCand = normalizeTemplate(candidate)
        for (ex in existingTemplates) {
            if (normalizeTemplate(ex) == normCand) return true
            if (patternSimilarity(candidate, ex) >= 0.72f) return true
        }
        return false
    }

    private fun canonicalPatternTokens(template: String): List<String> {
        var s = template.lowercase().replace("___", " ")
        for ((short, full) in CONTRACTIONS) {
            s = s.replace(short, full)
        }
        return s.split(Regex("[^a-z]+")).filter { it.isNotBlank() }
    }

    data class UtteranceCluster(
        val representative: Utterance,
        val members: List<Utterance>,
        val mergedContext: String = representative.text,
    ) {
        val repeatCount: Int get() = members.size
        val hasMe: Boolean get() = members.any { it.source == Source.ME }
        val isLecture: Boolean get() = members.any { it.source == Source.LECTURE }
    }

    /**
     * Stitches adjacent short utterances spoken within [maxWindowMs] from the same source into rich
     * 1-3 sentence context blocks (up to [maxChars]), then clusters near-duplicate blocks so repeated
     * ideas are prioritized while preserving full conversational/lecture flow.
     */
    fun groupIntoContextClusters(
        utterances: List<Utterance>,
        maxWindowMs: Long = 25_000L,
        maxChars: Int = 240,
    ): List<UtteranceCluster> {
        if (utterances.isEmpty()) return emptyList()
        val chrono = utterances.sortedBy { it.createdAt }
        val contextBlocks = ArrayList<MutableList<Utterance>>()

        for (u in chrono) {
            val prevBlock = contextBlocks.lastOrNull()
            val prevLast = prevBlock?.lastOrNull()
            val canStitch = prevBlock != null &&
                prevLast != null &&
                prevLast.source == u.source &&
                u.source != Source.LECTURE &&
                (u.createdAt - prevLast.createdAt) in 0L..maxWindowMs &&
                prevBlock.size < 4 &&
                (prevBlock.sumOf { it.text.length + 1 } + u.text.length) <= maxChars &&
                koreanSimilarity(prevLast.text, u.text) < 0.55f

            if (canStitch) {
                prevBlock.add(u)
            } else {
                contextBlocks.add(mutableListOf(u))
            }
        }

        // Convert each stitched block into a single merged text + all underlying member rows.
        data class StitchedBlock(val text: String, val members: MutableList<Utterance>, var repeats: Int = 1)
        val mergedGroups = ArrayList<StitchedBlock>()
        for (block in contextBlocks) {
            val combinedText = block.joinToString(" ") { it.text.trim() }.replace(MULTI_SPACE, " ").trim()
            val existing = mergedGroups.firstOrNull { g ->
                koreanSimilarity(g.text, combinedText) >= 0.55f
            }
            if (existing != null) {
                existing.members.addAll(block)
                existing.repeats++
            } else {
                mergedGroups.add(StitchedBlock(combinedText, block.toMutableList(), repeats = 1))
            }
        }

        return mergedGroups.map { g ->
            val rep = g.members
                .sortedWith(
                    compareBy<Utterance> {
                        when (it.source) {
                            Source.LECTURE -> 0
                            Source.ME -> 1
                            else -> 2
                        }
                    }.thenByDescending { it.text.length },
                )
                .first()
            UtteranceCluster(
                representative = rep,
                members = g.members,
                mergedContext = g.text,
            )
        }.sortedWith(
            // Prioritize lecture notes, repeated ideas, user's own speech, and richer/longer context.
            compareBy<UtteranceCluster> { if (it.isLecture) 0 else 1 }
                .thenByDescending { it.repeatCount }
                .thenBy { if (it.hasMe) 0 else 1 }
                .thenByDescending { it.mergedContext.length }
                .thenBy { it.representative.createdAt },
        )
    }

    /**
     * Splits a pasted multi-paragraph lecture note or YouTube script into clean 120..420 char blocks
     * preserving full multi-sentence explanations for direct mini-lecture card extraction.
     */
    fun splitLectureScript(rawScript: String, maxBlockChars: Int = 420, maxBlocks: Int = 6): List<String> {
        val normalized = rawScript
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        if (normalized.isBlank()) return emptyList()

        val paragraphs = normalized
            .split(Regex("""\n{2,}"""))
            .map { it.replace(Regex("""\s+"""), " ").trim() }
            .filter { it.length >= 12 }

        val blocks = ArrayList<String>()
        val buf = StringBuilder()

        fun flushBuf() {
            val text = buf.toString().trim()
            if (text.length >= 12) blocks.add(text)
            buf.clear()
        }

        for (para in paragraphs) {
            if (para.length <= maxBlockChars) {
                if (buf.isNotEmpty() && buf.length + 1 + para.length > maxBlockChars) {
                    flushBuf()
                }
                if (buf.isNotEmpty()) buf.append(' ')
                buf.append(para)
                if (buf.length >= 160) flushBuf()
            } else {
                flushBuf()
                val sentences = para.split(Regex("""(?<=[.!?。])\s+""")).filter { it.isNotBlank() }
                for (s in sentences) {
                    if (buf.isNotEmpty() && buf.length + 1 + s.length > maxBlockChars) {
                        flushBuf()
                    }
                    if (s.length > maxBlockChars) {
                        blocks.add(s.take(maxBlockChars).trim())
                    } else {
                        if (buf.isNotEmpty()) buf.append(' ')
                        buf.append(s)
                    }
                }
                flushBuf()
            }
        }
        flushBuf()
        return blocks.take(maxBlocks)
    }

    /**
     * Groups near-duplicate utterances together so repeated expressions are prioritized first
     * and processed once with boosted frequency instead of wasting LLM calls.
     */
    fun clusterByRepetition(utterances: List<Utterance>): List<UtteranceCluster> =
        groupIntoContextClusters(utterances)

    /** Instant (<1ms) client-side speaking accuracy check against a target pattern & reference sentence. */
    data class QuickCheckResult(
        val patternMatched: Boolean,
        val wordMatchPercent: Int,
        val summary: String,
    )

    fun quickCheckAnswer(template: String, referenceEn: String, spoken: String): QuickCheckResult {
        val parts = template.split("___")
            .map { it.trim().trimEnd('.', '!', '?').trim() }
            .filter { it.isNotEmpty() }
        val patternMatched = parts.isNotEmpty() && runCatching {
            val rx = parts.joinToString(".+?") { Regex.escape(it) }
            Regex(rx, RegexOption.IGNORE_CASE).containsMatchIn(spoken)
        }.getOrDefault(false)

        val refWords = canonicalPatternTokens(referenceEn).toSet()
        val spokenWords = canonicalPatternTokens(spoken).toSet()
        val pct = if (refWords.isEmpty()) 0 else (refWords.count { it in spokenWords } * 100 / refWords.size)
        val summary = when {
            patternMatched && pct >= 70 -> "✅ 핵심 패턴 정확! (표현 일치도 ${pct}%)"
            patternMatched -> "✅ 패턴 구조를 잘 썼어요! (표현 일치도 ${pct}%)"
            pct >= 60 -> "🟡 의미는 통하지만 패턴 뼈대(${template})를 한 번 더 넣어보세요!"
            else -> "💡 패턴 뼈대(${template})를 보고 다시 말해 보세요!"
        }
        return QuickCheckResult(patternMatched, pct, summary)
    }
}
