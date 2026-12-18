package com.jacob.echolingo.llm

import android.content.Context
import com.jacob.echolingo.data.Example
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Utterance
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.data.examples
import com.jacob.echolingo.data.parseExamples
import com.jacob.echolingo.data.toJson
import org.json.JSONArray
import org.json.JSONObject

data class Topic(val questionEn: String, val questionKo: String)

data class SentenceUnit(val source: String, val text: String)

data class ExtractionOutcome(
    val newPatterns: List<Pattern> = emptyList(),
    val boostedPatternIds: List<Long> = emptyList(),
    val hadParseFailure: Boolean = false,
)

class Coach(private val context: Context, private val settings: Settings) {

    private suspend fun complete(
        system: String,
        user: String,
        json: Boolean = false,
        maxOutputTokens: Int = 384,
    ): String = LocalLlmEngine.complete(
        context = context,
        modelId = settings.localLlmId,
        preferGpu = settings.localLlmUseGpu,
        system = system,
        user = user,
        json = json,
        maxOutputTokens = maxOutputTokens,
    )

    /**
     * Phase 1 (Korean-first cleaning): Reconstructs noisy STT Korean into 1 clean, natural Korean
     * sentence before any English translation runs, or returns null if the transcript is garbage.
     */
    suspend fun cleanKoreanSentence(rawKo: String): String? {
        val surface = UtteranceFilter.cleanKoreanSurface(rawKo)
        val units = splitIntoShortSentences(surface, maxLen = 75)
            .filter { UtteranceFilter.isMeaningful(it) }
        val target = units.maxByOrNull { it.length } ?: return null
        return repairKoreanUtterance(target)
    }

    /**
     * Phase 2 + 3: Extracts natural American English 1-blank pattern + 2 examples from an
     * already-cleaned Korean sentence, followed by Native-US proofreading and strict deterministic gating.
     */
    suspend fun extractPatternsFromCleanKorean(
        cleanKo: String,
        existingPatterns: List<Pattern>,
        repeatCount: Int = 1,
    ): ExtractionOutcome {
        if (!UtteranceFilter.isCleanKorean(cleanKo)) return ExtractionOutcome()

        val matchedByKo = existingPatterns.maxByOrNull {
            UtteranceFilter.koreanSimilarity(cleanKo, it.originKo)
        }
        if (matchedByKo != null && UtteranceFilter.koreanSimilarity(cleanKo, matchedByKo.originKo) >= 0.62f) {
            return ExtractionOutcome(boostedPatternIds = listOf(matchedByKo.id))
        }

        val knownTemplates = existingPatterns.mapTo(ArrayList()) { it.template }
        val now = System.currentTimeMillis()
        return when (val result = extractOneValidated(cleanKo, existingPatterns, knownTemplates, repeatCount, now)) {
            is SingleResult.ParseFailed -> ExtractionOutcome(hadParseFailure = true)
            is SingleResult.Skipped -> ExtractionOutcome()
            is SingleResult.BoostExisting -> ExtractionOutcome(boostedPatternIds = listOf(result.patternId))
            is SingleResult.Created -> ExtractionOutcome(newPatterns = listOf(result.pattern))
        }
    }

    /**
     * 3-Stage Native American Quality Pipeline for 2B-4B on-device models:
     * Stage 1: Reconstruct noisy Korean STT into 1 clean, natural Korean sentence (or drop nonsense).
     * Stage 2: Translate & extract ONE 1-blank everyday American spoken pattern + 2 short examples.
     * Stage 3: Dedicated Native-US English proofreader pass + strict deterministic grammar/Konglish gate.
     */
    suspend fun extractPatternsForCluster(
        utterance: Utterance,
        existingPatterns: List<Pattern>,
        repeatCount: Int = 1,
    ): ExtractionOutcome {
        val cleanKo = cleanKoreanSentence(utterance.text) ?: return ExtractionOutcome()
        return extractPatternsFromCleanKorean(cleanKo, existingPatterns, repeatCount)
    }

    /** Stage 1: Turns typo-ridden phone-mic/media Korean STT into 1 clean Korean sentence, or returns null if nonsense. */
    private suspend fun repairKoreanUtterance(rawKo: String): String? {
        val raw = runCatching {
            complete(
                system = REPAIR_KO_SYSTEM,
                user = "Raw STT Korean: $rawKo",
                json = true,
                maxOutputTokens = 120,
            )
        }.getOrNull() ?: return null

        val obj = parseSingleObjectResilient(raw) ?: return null
        if (!obj.optBoolean("ok", false)) return null
        val fixed = obj.optString("fixed_ko")
            .replace(SOURCE_TAG_PREFIX_REGEX, "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (!UtteranceFilter.isCleanKorean(fixed)) return null
        return fixed
    }

    private sealed interface SingleResult {
        data object ParseFailed : SingleResult
        data object Skipped : SingleResult
        data class BoostExisting(val patternId: Long) : SingleResult
        data class Created(val pattern: Pattern) : SingleResult
    }

    private suspend fun extractOneValidated(
        repairedKo: String,
        existingPatterns: List<Pattern>,
        knownTemplates: List<String>,
        repeatCount: Int,
        now: Long,
    ): SingleResult {
        val baseUser = "Clean Korean sentence: $repairedKo"
        var userPrompt = baseUser
        repeat(2) { attempt ->
            val raw = complete(EXTRACT_US_ENGLISH_SYSTEM, userPrompt, json = true, maxOutputTokens = 360)
            val obj = parseSingleObjectResilient(raw) ?: return SingleResult.ParseFailed
            if (obj.optBoolean("skip", false)) return SingleResult.Skipped

            val draft = sanitizePatternObject(obj, repairedKo)
            // Stage 3a: Dedicated Native American English proofread pass (catches Konglish & grammar errors!).
            val polished = proofreadAmericanEnglish(draft) ?: return SingleResult.Skipped
            // Stage 3b: Strict deterministic grammar, 1-blank, and Konglish gate.
            val reason = rejectReason(polished, repairedKo)
            if (reason == null) {
                val matchedExisting = existingPatterns.firstOrNull {
                    UtteranceFilter.isNearDuplicatePattern(polished.template, listOf(it.template))
                }
                if (matchedExisting != null) {
                    return SingleResult.BoostExisting(matchedExisting.id)
                }
                if (UtteranceFilter.isNearDuplicatePattern(polished.template, knownTemplates)) {
                    return SingleResult.Skipped
                }
                return SingleResult.Created(
                    Pattern(
                        template = polished.template,
                        meaningKo = polished.meaningKo,
                        originKo = repairedKo,
                        originEn = polished.originEn,
                        examplesJson = polished.examples.toJson(),
                        createdAt = now,
                        dueAt = now,
                        frequency = repeatCount.coerceAtLeast(1),
                    ),
                )
            }
            if (attempt == 0) {
                userPrompt = "$baseUser\n\nPrevious output rejected ($reason). Fix it: use EXACTLY ONE ___ blank (3-7 words), 100% grammatical everyday American English with contractions, NO Konglish, and BOTH examples must contain the exact pattern."
            }
        }
        return SingleResult.Skipped
    }

    /** Stage 3a: English-only Native American editor pass to eliminate awkward Konglish & grammar mistakes. */
    private suspend fun proofreadAmericanEnglish(candidate: PatternCandidate): PatternCandidate? {
        val ex0 = candidate.examples.getOrNull(0) ?: return null
        val ex1 = candidate.examples.getOrNull(1)
        val payload = buildString {
            appendLine("Korean meaning: ${candidate.originKo}")
            appendLine("pattern: ${candidate.template}")
            appendLine("origin_en: ${candidate.originEn}")
            appendLine("example_1: ${ex0.en}")
            if (ex1 != null) appendLine("example_2: ${ex1.en}")
        }
        val raw = runCatching {
            complete(
                system = PROOFREAD_US_SYSTEM,
                user = payload,
                json = true,
                maxOutputTokens = 260,
            )
        }.getOrNull() ?: return candidate

        val obj = parseSingleObjectResilient(raw) ?: return candidate
        if (!obj.optBoolean("keep", true)) return null

        val newPattern = obj.optString("pattern")
            .replace(BRACKET_SLOT_REGEX, "___")
            .replace(SLOT_SPACE_PUNCT_REGEX, "___$1")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { candidate.template }
        val newOriginEn = obj.optString("origin_en").replace(Regex("\\s+"), " ").trim()
            .ifBlank { candidate.originEn }
        val newEx1 = obj.optString("example_1").replace(Regex("\\s+"), " ").trim().ifBlank { ex0.en }
        val newEx2 = obj.optString("example_2").replace(Regex("\\s+"), " ").trim()

        val updatedExamples = buildList {
            add(Example(newEx1, ex0.ko))
            if (ex1 != null) {
                add(Example(newEx2.ifBlank { ex1.en }, ex1.ko))
            }
        }
        return candidate.copy(
            template = newPattern,
            originEn = newOriginEn,
            examples = updatedExamples,
        )
    }

    /** Re-polishes an already-saved pattern into natural, grammatical American English. */
    suspend fun repolishPattern(pattern: Pattern): Pattern? {
        val currentExamples = pattern.examples()
        val repairedKo = if (pattern.originKo.isNotBlank()) {
            repairKoreanUtterance(pattern.originKo) ?: pattern.originKo
        } else {
            pattern.meaningKo
        }

        // Re-extract cleanly from repaired Korean if current pattern fails our strict US English gate.
        val draft = PatternCandidate(
            template = pattern.template,
            meaningKo = pattern.meaningKo,
            originKo = repairedKo,
            originEn = pattern.originEn,
            examples = currentExamples,
        )
        val polished = proofreadAmericanEnglish(draft)
        if (polished != null && rejectReason(polished, repairedKo) == null) {
            return pattern.copy(
                template = polished.template,
                originKo = repairedKo,
                originEn = polished.originEn,
                examplesJson = polished.examples.toJson(),
            )
        }

        // If the saved pattern was too broken to patch, regenerate cleanly from the repaired Korean!
        val raw = complete(EXTRACT_US_ENGLISH_SYSTEM, "Clean Korean sentence: $repairedKo", json = true, maxOutputTokens = 360)
        val obj = parseSingleObjectResilient(raw) ?: return null
        if (obj.optBoolean("skip", false)) return null
        val fresh = proofreadAmericanEnglish(sanitizePatternObject(obj, repairedKo)) ?: return null
        if (rejectReason(fresh, repairedKo) != null) return null
        return pattern.copy(
            template = fresh.template,
            meaningKo = fresh.meaningKo,
            originKo = repairedKo,
            originEn = fresh.originEn,
            examplesJson = fresh.examples.toJson(),
        )
    }

    suspend fun feedback(pattern: Pattern, promptKo: String, referenceEn: String, answer: String): String =
        complete(
            FEEDBACK_SYSTEM,
            "Target pattern: ${pattern.template}\nKorean prompt: $promptKo\nReference answer: $referenceEn\nLearner said: $answer",
            maxOutputTokens = 280,
        ).trim()

    suspend fun pronunciationFeedback(pattern: Pattern, targetEn: String, wavBytes: ByteArray): String =
        LocalLlmEngine.completeWithAudio(
            context = context,
            modelId = settings.localLlmId,
            preferGpu = settings.localLlmUseGpu,
            system = PRONUNCIATION_SYSTEM,
            user = "Target English sentence: \"$targetEn\"\nTarget pattern: ${pattern.template}\nListen closely to the learner's English audio and give concise pronunciation & intonation coaching in Korean.",
            wavBytes = wavBytes,
            maxOutputTokens = 300,
        ).trim()

    suspend fun topic(patterns: List<Pattern>): Topic {
        val raw = complete(
            TOPIC_SYSTEM,
            patterns.joinToString("\n") { "- ${it.template}" },
            json = true,
            maxOutputTokens = 160,
        )
        val json = parseSingleObjectResilient(raw)
            ?: throw IllegalStateException("AI가 질문을 JSON으로 만들지 못했어요. 다시 시도하세요.")
        val en = json.optString("question_en").trim()
        val ko = json.optString("question_ko").trim()
        require(en.isNotBlank()) { "AI가 질문을 생성하지 못했어요. 다시 시도하세요." }
        return Topic(en, ko)
    }

    suspend fun evaluateTalk(topic: Topic, patterns: List<Pattern>, answer: String): String {
        val usedHint = patterns.joinToString("\n") { p ->
            val matched = matchesPattern(p.template, answer)
            "- ${p.template} (${if (matched) "used" else "not detected"})"
        }
        return complete(
            TALK_SYSTEM,
            "Question: ${topic.questionEn}\nPatterns to try:\n$usedHint\nLearner said: $answer",
            maxOutputTokens = 384,
        ).trim()
    }

    suspend fun moreExamples(pattern: Pattern, existing: List<Example>): List<Example> {
        val prompt = "Pattern: ${pattern.template}\nMeaning: ${pattern.meaningKo}"
        val raw = complete(EXAMPLES_SYSTEM, prompt, json = true, maxOutputTokens = 360)
        val json = parseSingleObjectResilient(raw) ?: return emptyList()
        val existingSet = existing.mapTo(HashSet()) { it.en.trim().lowercase() }
        return parseExamples(json.optJSONArray("examples") ?: JSONArray())
            .filter { it.en.trim().lowercase() !in existingSet }
            .filter { grammarErrorReason(it.en) == null && matchesPattern(pattern.template, it.en) }
    }

    internal data class PatternCandidate(
        val template: String,
        val meaningKo: String,
        val originKo: String,
        val originEn: String,
        val examples: List<Example>,
    )

    companion object {
        private val SENTENCE_SPLIT_REGEX = Regex("""(?<=[.!?。])\s+|\n+""")
        private val SOURCE_TAG_PREFIX_REGEX = Regex("""^\[(me|other|media)]\s*""", RegexOption.IGNORE_CASE)
        private val BRACKET_SLOT_REGEX = Regex("""\[[^\[\]]{1,24}]""")
        private val SLOT_SPACE_PUNCT_REGEX = Regex("""___\s+([,.!?])""")
        private val CLAUSE_BREAK_REGEX = Regex(
            """(거든|거든요|잖아|잖아요|는데|는데요|가지고|니까|니까요|서요|지만|어요|아요|해요|했어|됐어|였어|있어|없어|같아)\s+""",
        )

        // Deterministic English grammar & Konglish blocker (catches classic 2B/4B LLM errors in 0ms).
        private val BROKEN_AUX_VERB_REGEX = Regex(
            """\b(i'm|i am|he's|she's|it's|they're|we're|you're|is|are|was|were)\s+(go|come|eat|have|want|need|like|think|know|agree|work|sleep|buy|make|do|feel|try|get)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val KONGLISH_REGEX = Regex(
            """\b(eat\s+medicine|go\s+to\s+company|make\s+a\s+promise\s+with|hand\s*phone|aircon|do\s+a\s+mistake|discuss\s+about|marry\s+with|explain\s+me|very\s+(?:like|want|need|enjoy|hope|think)|more\s+better|most\s+best|didn't\s+went|don't\s+went|can\s+able\s+to)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val ORPHAN_SLOT_PATTERN_REGEX = Regex(
            """^(the|a|an)\s+___|\b___\s+(the|a|an)[.!?]?$""",
            RegexOption.IGNORE_CASE,
        )
        private val HAS_HANGUL_REGEX = Regex("""[가-힣ㄱ-ㅎㅏ-ㅣ]""")

        fun extractJson(text: String): JSONObject {
            val cleaned = text.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            require(start >= 0 && end > start) { "AI 응답에서 JSON을 찾지 못했어요" }
            return JSONObject(cleaned.substring(start, end + 1))
        }

        internal fun sanitizePatternObject(o: JSONObject, originKoFallback: String): PatternCandidate {
            val template = o.optString("pattern")
                .replace(BRACKET_SLOT_REGEX, "___")
                .replace(SLOT_SPACE_PUNCT_REGEX, "___$1")
                .replace(Regex("\\s+"), " ")
                .trim()
            val originEn = o.optString("origin_en").replace(Regex("\\s+"), " ").trim()
            val originKo = o.optString("origin_ko")
                .replace(SOURCE_TAG_PREFIX_REGEX, "")
                .trim()
                .ifBlank { originKoFallback }
            val meaningKo = o.optString("meaning_ko").replace(Regex("\\s+"), " ").trim()
            val examples = parseExamples(o.optJSONArray("examples") ?: JSONArray())
                .filter { it.en.isNotBlank() && it.ko.isNotBlank() }
                .filterNot { it.ko.trim() == originKo.trim() }
            return PatternCandidate(template, meaningKo, originKo, originEn, examples)
        }

        internal fun grammarErrorReason(sentence: String): String? {
            val s = sentence.trim()
            if (s.isBlank()) return "empty_en"
            if (HAS_HANGUL_REGEX.containsMatchIn(s)) return "hangul_leaked_in_en"
            if (s.contains("___") || s.contains('[') || s.contains(']')) return "unfilled_slot_in_sentence"
            val words = s.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.size !in 3..16) return "sentence_word_count_${words.size}"
            if (BROKEN_AUX_VERB_REGEX.containsMatchIn(s)) return "broken_aux_verb_grammar"
            if (KONGLISH_REGEX.containsMatchIn(s)) return "konglish_or_ungrammatical"
            return null
        }

        internal fun rejectReason(c: PatternCandidate, originKo: String): String? {
            if (c.template.isBlank() || c.originEn.isBlank()) return "missing_fields"
            if (HAS_HANGUL_REGEX.containsMatchIn(c.template)) return "hangul_in_pattern"
            val words = c.template.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.size !in 3..8) return "pattern_word_count_${words.size}"
            val slots = Regex("___").findAll(c.template).count()
            if (slots != 1) return "must_have_exactly_1_slot_$slots"
            if (ORPHAN_SLOT_PATTERN_REGEX.containsMatchIn(c.template)) return "awkward_orphan_slot"
            if (c.meaningKo.length < 4) return "missing_meaning_ko"
            if (c.examples.isEmpty()) return "no_valid_examples"

            grammarErrorReason(c.originEn)?.let { return "origin_$it" }
            for (ex in c.examples) {
                grammarErrorReason(ex.en)?.let { return "example_$it" }
            }

            val originWords = c.originEn.lowercase().split(Regex("[^a-z']+")).filter { it.isNotBlank() }.toSet()
            val fixedWords = c.template.lowercase()
                .replace("___", " ")
                .split(Regex("[^a-z']+"))
                .filter { it.length > 2 }
            if (fixedWords.isNotEmpty()) {
                val hits = fixedWords.count { it in originWords }
                if (hits * 2 < fixedWords.size) return "ungrounded_in_origin_en"
            }

            val matchedExamples = c.examples.count { matchesPattern(c.template, it.en) }
            if (matchedExamples < c.examples.size) return "examples_do_not_match_pattern"
            if (c.meaningKo.trim() == originKo.trim()) return "meaning_copied_origin"
            return null
        }

        internal fun matchesPattern(template: String, sentence: String): Boolean {
            val parts = template.split("___")
                .map { it.trim().trimEnd('.', '!', '?').trim() }
                .filter { it.isNotEmpty() }
            if (parts.isEmpty()) return false
            val regexStr = parts.joinToString(".+?") { Regex.escape(it) }
            return runCatching {
                Regex(regexStr, RegexOption.IGNORE_CASE).containsMatchIn(sentence)
            }.getOrDefault(false)
        }

        fun preprocessUtterances(batch: List<Utterance>, maxLen: Int = 75): List<SentenceUnit> = buildList {
            for (u in batch) {
                val cleaned = u.text.replace(Regex("\\s+"), " ").trim()
                if (!UtteranceFilter.isMeaningful(cleaned)) continue
                for (sentence in splitIntoShortSentences(cleaned, maxLen = maxLen)) {
                    val s = sentence.trim()
                    if (!UtteranceFilter.isMeaningful(s)) continue
                    add(SentenceUnit(u.source, s))
                }
            }
        }

        private fun splitIntoShortSentences(text: String, maxLen: Int): List<String> {
            val rough = UtteranceFilter.splitAllSentences(text)
                .flatMap { it.split(SENTENCE_SPLIT_REGEX) }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val result = ArrayList<String>()
            for (part in rough) {
                if (part.length <= maxLen) {
                    result.add(part)
                    continue
                }
                val clauses = part.replace(CLAUSE_BREAK_REGEX, "$1\n")
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (clauses.size > 1) {
                    val buf = StringBuilder()
                    for (c in clauses) {
                        if (buf.isNotEmpty() && buf.length + 1 + c.length > maxLen) {
                            result.add(buf.toString())
                            buf.clear()
                        }
                        if (c.length > maxLen) {
                            result.addAll(hardWrap(c, maxLen))
                        } else {
                            if (buf.isNotEmpty()) buf.append(' ')
                            buf.append(c)
                        }
                    }
                    if (buf.isNotEmpty()) result.add(buf.toString())
                } else {
                    result.addAll(hardWrap(part, maxLen))
                }
            }
            return result
        }

        private fun hardWrap(text: String, maxLen: Int): List<String> {
            val out = ArrayList<String>()
            var start = 0
            while (start < text.length) {
                val end = (start + maxLen).coerceAtMost(text.length)
                if (end == text.length) {
                    out.add(text.substring(start).trim())
                    break
                }
                val spaceIdx = text.lastIndexOf(' ', end)
                val cut = if (spaceIdx > start + maxLen / 2) spaceIdx else end
                out.add(text.substring(start, cut).trim())
                start = if (cut < text.length && text[cut] == ' ') cut + 1 else cut
            }
            return out.filter { it.isNotEmpty() }
        }

        fun parseSingleObjectResilient(raw: String): JSONObject? {
            runCatching { extractJson(raw) }.getOrNull()?.let { return it }
            val start = raw.indexOf('{')
            if (start < 0) return null
            var candidate = raw.substring(start)
                .replace(Regex(",\\s*([}\\]])"), "$1")
                .trim()
            val end = candidate.lastIndexOf('}')
            if (end > 0) candidate = candidate.substring(0, end + 1)
            runCatching { JSONObject(candidate) }.getOrNull()?.let { return it }
            var patched = candidate
            repeat(2) {
                patched += "}"
                runCatching { JSONObject(patched) }.getOrNull()?.let { return it }
            }
            return null
        }

        private val REPAIR_KO_SYSTEM = """
            You are a strict Korean speech-to-text cleaning and restoration specialist.
            The user gives ONE raw Korean transcript captured from a phone mic or YouTube audio.
            Your ONLY job BEFORE English translation:
            1. Fix phonetic STT typos, orphan Hangul jamo splits (e.g. "ㅅ시간장" -> "씨간장"), slurred endings (e.g. "마랄말이에요" -> "말란 말이에요"), spacing, and stammering/fillers into ONE clean, grammatical, natural everyday Korean sentence ("fixed_ko").
            2. Output {"ok":false} if:
               - It contains weird/corrupted non-words, distorted phonetic jargon, or garbled syllables whose real meaning is uncertain
               - It is cut off mid-thought or nonsensical to be 90% sure of what was meant
               - It is just random proper nouns, brand/channel names, YouTube/ad callouts, singing lyrics, profanity, or filler chatter with no useful everyday conversational idea
               - You would have to guess or invent a meaning
            Never leave stray jamo (ㄱ-ㅎ, ㅏ-ㅣ), made-up words, or broken spelling in fixed_ko.

            Examples:
            Input: "아 근대 오느르 좀 비곤하내 일찍 가야겟다"
            Output: {"ok":true,"fixed_ko":"오늘 좀 피곤하네, 일찍 들어가야겠다."}
            Input: "부르지 마랄말이에요"
            Output: {"ok":true,"fixed_ko":"부르지 말란 말이에요."}
            Input: "ㅅ시간장 사치부려볼까"
            Output: {"ok":true,"fixed_ko":"씨간장으로 사치 좀 부려볼까?"}
            Input: "비행기 표를 미히 예매해 둘걸 그래써"
            Output: {"ok":true,"fixed_ko":"비행기 표를 미리 예매해 둘걸 그랬어."}
            Input: "어 가나 다 마 뭐시깽이"
            Output: {"ok":false}
            Input: "그거 어제 그 아니 뭐였지"
            Output: {"ok":false}
            Input: "구독 좋아요 알림 설정까지 부탁드립니다"
            Output: {"ok":false}

            Output raw JSON only: {"ok":true,"fixed_ko":"..."} or {"ok":false}
        """.trimIndent()

        private val EXTRACT_US_ENGLISH_SYSTEM = """
            You are a native American English speaking coach from California/New York teaching a Korean adult.
            Given ONE clean Korean sentence:
            - If it has no useful everyday conversational idea, respond ONLY: {"skip":true}
            - Otherwise:
              1. Express the real conversational intent in 100% natural, casual spoken American English (origin_en, 5-13 words). Use natural US contractions (I'm, don't, didn't, should've, it's, can't, I'd).
              2. NEVER translate Korean literally (NO Konglish: never "eat medicine", "go to company", "make a promise with a friend", "hand phone", "I am go").
              3. Extract ONE short, reusable American speaking frame DIRECTLY from origin_en:
                 - 3 to 7 words total
                 - EXACTLY ONE ___ blank (never 2 blanks, never [brackets])
                 - Prefer real native chunks like: "I ended up ___.", "I'm thinking about ___.", "It turns out ___.", "I should've ___.", "I'm having a hard time ___.", "I feel like ___.", "I'm not sure if ___.", "Make sure you ___.", "I didn't mean to ___.", "Let me know if ___.", "I might as well ___.", "No wonder ___.", "I'd rather ___.", "Do you mind if ___?"
              4. Explain when Americans use this pattern in 1 short Korean sentence (meaning_ko).
              5. Write 2 short, punchy, 100% grammatical everyday American examples (5-12 words each) that literally contain the exact pattern words, with natural Korean translations.

            GOOD example:
            Input: "오늘 좀 피곤해서 일찍 들어가야겠다."
            Output: {"origin_en":"I'm pretty wiped out, so I should head home early.","pattern":"I should head ___ early.","meaning_ko":"피곤하거나 일정 때문에 일찍 자리에서 일어나야 할 때 쓰는 미국식 표현입니다.","examples":[{"en":"I should head to bed early tonight.","ko":"오늘 밤은 일찍 자야겠다."},{"en":"I should head into work early tomorrow.","ko":"내일은 회사에 일찍 출근해야겠어."}]}

            BAD example (NEVER DO THIS):
            - Konglish: "I am tired so I should go to company early."
            - Too many blanks: "I think I should ___ because ___."

            Output ONLY raw valid JSON (no markdown):
            {"origin_en":"...","pattern":"...","meaning_ko":"...","examples":[{"en":"...","ko":"..."},{"en":"...","ko":"..."}]}
        """.trimIndent()

        private val PROOFREAD_US_SYSTEM = """
            You are a strict native American English copy editor.
            Inspect the given spoken English pattern and sentences:
            - Fix ANY grammar error (verb tense, subject-verb agreement, articles a/the, prepositions, awkward Konglish, stiff textbook phrasing).
            - Rewrite into casual, 100% grammatical everyday American English (5-12 words per sentence).
            - Make sure "pattern" has EXACTLY ONE ___ blank (3-7 words), and BOTH example_1 and example_2 literally use the exact pattern words.
            - If the item is nonsensical or cannot be fixed cleanly, respond ONLY: {"keep":false}

            Output raw JSON only:
            {"keep":true,"pattern":"...","origin_en":"...","example_1":"...","example_2":"..."}
        """.trimIndent()

        private const val FEEDBACK_SYSTEM =
            "You are a concise native American English speaking coach for a Korean learner. Reply in Korean, at most 4 short lines: " +
                "1) 의미가 통했는지 2) 미국 원어민이 실제로 쓰는 자연스러운 한 문장(영어로) 3) 문법/패턴 체크 4) 한 가지 실전 팁. " +
                "Ignore small speech-recognition errors."

        private const val PRONUNCIATION_SYSTEM =
            "You are a warm, practical American English pronunciation coach for a Korean learner. Listen to the audio clip directly and reply in Korean in at most 4 short lines: " +
                "1) 실제로 들린 영어 문장 2) 발음·강세·연음에서 잘한 점과 고칠 단어 1~2개 3) 미국 원어민처럼 자연스럽게 읽는 짧은 팁 4) 전달력 점수 (?/10)."

        private const val TOPIC_SYSTEM =
            "You create one casual, personal conversation question in everyday American English that naturally invites the learner " +
                "to use the given patterns. Respond with JSON only: {\"question_en\":\"...\",\"question_ko\":\"...\"}"

        private const val TALK_SYSTEM =
            "You are a friendly native American English speaking coach for a Korean learner who answered a question out loud. " +
                "Reply in Korean, at most 6 short lines: 내용에 대한 짧은 반응, 어떤 패턴을 썼는지/못 썼는지, " +
                "답변 전체를 미국 원어민이 실제로 말하듯 자연스럽게 다듬은 영어 버전, 다음에 써볼 한 문장. Ignore small speech-recognition errors."

        private const val EXAMPLES_SYSTEM =
            "Write 3 new short, 100% grammatical, casual everyday American English example sentences (5-12 words each) that literally use the given pattern, " +
                "with natural Korean translations. No Konglish. Respond with JSON only: {\"examples\":[{\"en\":\"...\",\"ko\":\"...\"}]}"
    }
}
