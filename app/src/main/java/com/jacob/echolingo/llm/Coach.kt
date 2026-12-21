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
        maxOutputTokens: Int = 512,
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
     * Phase 1 (Long-context Korean-first cleaning): Preserves connected 1-3 sentence Korean thoughts
     * or YouTube lecture explanations (up to 260 chars) instead of slicing at 75 chars, restoring
     * phonetic STT typos using full surrounding context. Returns null if unsalvageable garbage.
     */
    suspend fun cleanKoreanSentence(rawKo: String): String? {
        val surface = UtteranceFilter.cleanKoreanSurface(rawKo)
        val trimmed = if (surface.length > 260) {
            hardWrap(surface, 260).firstOrNull().orEmpty()
        } else {
            surface
        }
        if (!UtteranceFilter.isMeaningful(trimmed)) return null
        return repairKoreanUtterance(trimmed)
    }

    /**
     * Phase 2 + 3: Builds a Korean-trap mini-lecture storytelling card (20-35 words, 2 connected US
     * English sentences + common Konglish mistake + 1-minute Korean lecture note + 2 storytelling examples)
     * from an already-cleaned Korean context block.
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
        if (matchedByKo != null && UtteranceFilter.koreanSimilarity(cleanKo, matchedByKo.originKo) >= 0.65f) {
            return ExtractionOutcome(boostedPatternIds = listOf(matchedByKo.id))
        }

        val knownTemplates = existingPatterns.mapTo(ArrayList()) { it.template }
        val now = System.currentTimeMillis()
        return when (
            val result = extractOneValidated(
                sourceText = cleanKo,
                systemPrompt = EXTRACT_US_ENGLISH_SYSTEM,
                userHeader = "Clean Korean context (1-3 sentences): ",
                existingPatterns = existingPatterns,
                knownTemplates = knownTemplates,
                repeatCount = repeatCount,
                now = now,
            )
        ) {
            is SingleResult.ParseFailed -> ExtractionOutcome(hadParseFailure = true)
            is SingleResult.Skipped -> ExtractionOutcome()
            is SingleResult.BoostExisting -> ExtractionOutcome(boostedPatternIds = listOf(result.patternId))
            is SingleResult.Created -> ExtractionOutcome(newPatterns = listOf(result.pattern))
        }
    }

    /**
     * Direct lecture-script / study-note card extractor. Accepts mixed Korean + English lecture
     * transcripts or notes (up to 420 chars) and turns the core Korean-confusion point into a
     * 20-35 word 2-sentence storytelling mini-lecture card.
     */
    suspend fun extractPatternFromLectureBlock(
        lectureBlock: String,
        existingPatterns: List<Pattern>,
        repeatCount: Int = 2,
    ): ExtractionOutcome {
        val cleaned = lectureBlock.replace(Regex("\\s+"), " ").trim().take(420)
        if (cleaned.length < 12) return ExtractionOutcome()

        val knownTemplates = existingPatterns.mapTo(ArrayList()) { it.template }
        val now = System.currentTimeMillis()
        return when (
            val result = extractOneValidated(
                sourceText = cleaned,
                systemPrompt = EXTRACT_LECTURE_NOTE_SYSTEM,
                userHeader = "English lecture note / transcript block:\n",
                existingPatterns = existingPatterns,
                knownTemplates = knownTemplates,
                repeatCount = repeatCount,
                now = now,
            )
        ) {
            is SingleResult.ParseFailed -> ExtractionOutcome(hadParseFailure = true)
            is SingleResult.Skipped -> ExtractionOutcome()
            is SingleResult.BoostExisting -> ExtractionOutcome(boostedPatternIds = listOf(result.patternId))
            is SingleResult.Created -> ExtractionOutcome(newPatterns = listOf(result.pattern))
        }
    }

    /**
     * 3-Stage Long-Sentence Storytelling & Korean-Trap Lecture Pipeline for 2B-4B on-device models:
     * Stage 1: Reconstruct noisy Korean STT context into clean connected Korean (or drop nonsense).
     * Stage 2: Build a 20-35 word 2-sentence American storytelling card targeting Korean traps + lecture note.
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

    /** Stage 1: Turns typo-ridden phone-mic/media Korean STT into clean 1-3 sentence Korean context. */
    private suspend fun repairKoreanUtterance(rawKo: String): String? {
        val raw = runCatching {
            complete(
                system = REPAIR_KO_SYSTEM,
                user = "Raw STT Korean context: $rawKo",
                json = true,
                maxOutputTokens = 220,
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
        sourceText: String,
        systemPrompt: String,
        userHeader: String,
        existingPatterns: List<Pattern>,
        knownTemplates: List<String>,
        repeatCount: Int,
        now: Long,
    ): SingleResult {
        val baseUser = "$userHeader$sourceText"
        var userPrompt = baseUser
        repeat(2) { attempt ->
            val raw = complete(systemPrompt, userPrompt, json = true, maxOutputTokens = 720)
            val obj = parseSingleObjectResilient(raw) ?: return SingleResult.ParseFailed
            if (obj.optBoolean("skip", false)) return SingleResult.Skipped

            val draft = sanitizePatternObject(obj, sourceText)
            // Stage 3a: Dedicated Native American English proofread pass (catches Konglish & grammar errors!).
            val polished = proofreadAmericanEnglish(draft) ?: return SingleResult.Skipped
            // Stage 3b: Strict deterministic grammar, 1-blank, and Konglish gate.
            val reason = rejectReason(polished, sourceText)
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
                        originKo = polished.originKo,
                        originEn = polished.originEn,
                        examplesJson = polished.examples.toJson(),
                        createdAt = now,
                        dueAt = now,
                        frequency = repeatCount.coerceAtLeast(1),
                        commonMistakeEn = polished.commonMistakeEn,
                        lectureNoteKo = polished.lectureNoteKo,
                        trapCategory = polished.trapCategory,
                    ),
                )
            }
            if (attempt == 0) {
                userPrompt = "$baseUser\n\nPrevious output rejected ($reason). Fix it: use EXACTLY ONE ___ blank (3-8 words), write natural 2-sentence connected American storytelling (18-35 words per English passage, natural contractions, NO Konglish), include common_mistake_en and lecture_note_ko, and make BOTH examples literally contain the exact pattern words."
            }
        }
        return SingleResult.Skipped
    }

    /** Stage 3a: English-only Native American editor pass to eliminate awkward Konglish & grammar mistakes. */
    private suspend fun proofreadAmericanEnglish(candidate: PatternCandidate): PatternCandidate? {
        val ex0 = candidate.examples.getOrNull(0) ?: return null
        val ex1 = candidate.examples.getOrNull(1)
        val payload = buildString {
            appendLine("Korean context: ${candidate.originKo}")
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
                maxOutputTokens = 540,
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

    /** Re-polishes an existing pattern into a 2-sentence storytelling mini-lecture card with Korean-trap notes. */
    suspend fun repolishPattern(pattern: Pattern): Pattern? {
        val currentExamples = pattern.examples()
        val repairedKo = if (pattern.originKo.isNotBlank()) {
            repairKoreanUtterance(pattern.originKo) ?: pattern.originKo
        } else {
            pattern.meaningKo
        }

        val needsLectureUpgrade = pattern.lectureNoteKo.isBlank() ||
            pattern.commonMistakeEn.isBlank() ||
            pattern.originEn.split(Regex("\\s+")).size < 14

        if (!needsLectureUpgrade) {
            val draft = PatternCandidate(
                template = pattern.template,
                meaningKo = pattern.meaningKo,
                originKo = repairedKo,
                originEn = pattern.originEn,
                examples = currentExamples,
                commonMistakeEn = pattern.commonMistakeEn,
                lectureNoteKo = pattern.lectureNoteKo,
                trapCategory = pattern.trapCategory,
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
        }

        // Regenerate as a full 2-sentence storytelling mini-lecture card from the repaired Korean context!
        val raw = complete(
            EXTRACT_US_ENGLISH_SYSTEM,
            "Clean Korean context (1-3 sentences): $repairedKo",
            json = true,
            maxOutputTokens = 720,
        )
        val obj = parseSingleObjectResilient(raw) ?: return null
        if (obj.optBoolean("skip", false)) return null
        val fresh = proofreadAmericanEnglish(sanitizePatternObject(obj, repairedKo)) ?: return null
        if (rejectReason(fresh, repairedKo) != null) return null
        return pattern.copy(
            template = fresh.template,
            meaningKo = fresh.meaningKo,
            originKo = fresh.originKo,
            originEn = fresh.originEn,
            examplesJson = fresh.examples.toJson(),
            commonMistakeEn = fresh.commonMistakeEn,
            lectureNoteKo = fresh.lectureNoteKo,
            trapCategory = fresh.trapCategory,
        )
    }

    suspend fun feedback(pattern: Pattern, promptKo: String, referenceEn: String, answer: String): String =
        complete(
            FEEDBACK_SYSTEM,
            buildString {
                appendLine("Target pattern: ${pattern.template}")
                if (pattern.lectureNoteKo.isNotBlank()) appendLine("Lecture focus: ${pattern.lectureNoteKo}")
                appendLine("Korean prompt: $promptKo")
                appendLine("Reference answer: $referenceEn")
                appendLine("Learner said: $answer")
            },
            maxOutputTokens = 320,
        ).trim()

    suspend fun pronunciationFeedback(pattern: Pattern, targetEn: String, wavBytes: ByteArray): String =
        LocalLlmEngine.completeWithAudio(
            context = context,
            modelId = settings.localLlmId,
            preferGpu = settings.localLlmUseGpu,
            system = PRONUNCIATION_SYSTEM,
            user = "Target English passage: \"$targetEn\"\nTarget pattern: ${pattern.template}\nListen closely to the learner's English audio and give concise pronunciation, chunking & intonation coaching in Korean.",
            wavBytes = wavBytes,
            maxOutputTokens = 320,
        ).trim()

    suspend fun topic(patterns: List<Pattern>): Topic {
        val raw = complete(
            TOPIC_SYSTEM,
            patterns.joinToString("\n") { "- ${it.template}" },
            json = true,
            maxOutputTokens = 180,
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
            maxOutputTokens = 420,
        ).trim()
    }

    suspend fun moreExamples(pattern: Pattern, existing: List<Example>): List<Example> {
        val prompt = buildString {
            appendLine("Pattern: ${pattern.template}")
            appendLine("Meaning: ${pattern.meaningKo}")
            if (pattern.lectureNoteKo.isNotBlank()) appendLine("Lecture note: ${pattern.lectureNoteKo}")
        }
        val raw = complete(EXAMPLES_SYSTEM, prompt, json = true, maxOutputTokens = 560)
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
        val commonMistakeEn: String = "",
        val lectureNoteKo: String = "",
        val trapCategory: String = "",
    )

    companion object {
        private val SENTENCE_SPLIT_REGEX = Regex("""(?<=[.!?。])\s+|\n+""")
        private val SOURCE_TAG_PREFIX_REGEX = Regex("""^\[(me|other|media|lecture)]\s*""", RegexOption.IGNORE_CASE)
        private val BRACKET_SLOT_REGEX = Regex("""\[[^\[\]]{1,24}]""")
        private val SLOT_SPACE_PUNCT_REGEX = Regex("""___\s+([,.!?])""")
        private val VALID_TRAP_CATEGORIES = setOf(
            "직역 함정",
            "어순 전환",
            "시제·조동사",
            "전치사·동사",
            "긴 문장 연결",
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
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { originKoFallback }
            val meaningKo = o.optString("meaning_ko").replace(Regex("\\s+"), " ").trim()
            val commonMistakeEn = o.optString("common_mistake_en")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(220)
            val lectureNoteKo = o.optString("lecture_note_ko")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(360)
            val rawCat = o.optString("trap_category").trim()
            val trapCategory = when {
                rawCat in VALID_TRAP_CATEGORIES -> rawCat
                rawCat.contains("직역") || rawCat.contains("콩글") -> "직역 함정"
                rawCat.contains("어순") -> "어순 전환"
                rawCat.contains("시제") || rawCat.contains("조동") -> "시제·조동사"
                rawCat.contains("전치") || rawCat.contains("동사") -> "전치사·동사"
                rawCat.contains("연결") || rawCat.contains("긴") -> "긴 문장 연결"
                else -> "긴 문장 연결"
            }
            val examples = parseExamples(o.optJSONArray("examples") ?: JSONArray())
                .filter { it.en.isNotBlank() && it.ko.isNotBlank() }
                .filterNot { it.ko.trim() == originKo.trim() }
            return PatternCandidate(
                template = template,
                meaningKo = meaningKo,
                originKo = originKo,
                originEn = originEn,
                examples = examples,
                commonMistakeEn = commonMistakeEn,
                lectureNoteKo = lectureNoteKo,
                trapCategory = trapCategory,
            )
        }

        internal fun grammarErrorReason(sentence: String): String? {
            val s = sentence.trim()
            if (s.isBlank()) return "empty_en"
            if (HAS_HANGUL_REGEX.containsMatchIn(s)) return "hangul_leaked_in_en"
            if (s.contains("___") || s.contains('[') || s.contains(']')) return "unfilled_slot_in_sentence"
            val words = s.split(Regex("\\s+")).filter { it.isNotBlank() }
            // Supports 20-35 word 2-sentence storytelling while rejecting tiny fragments or runaway rambles.
            if (words.size !in 6..48) return "sentence_word_count_${words.size}"
            if (BROKEN_AUX_VERB_REGEX.containsMatchIn(s)) return "broken_aux_verb_grammar"
            if (KONGLISH_REGEX.containsMatchIn(s)) return "konglish_or_ungrammatical"
            return null
        }

        internal fun rejectReason(c: PatternCandidate, originKo: String): String? {
            if (c.template.isBlank() || c.originEn.isBlank()) return "missing_fields"
            if (HAS_HANGUL_REGEX.containsMatchIn(c.template)) return "hangul_in_pattern"
            val words = c.template.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.size !in 3..9) return "pattern_word_count_${words.size}"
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

        fun preprocessUtterances(batch: List<Utterance>, maxLen: Int = 240): List<SentenceUnit> = buildList {
            for (u in batch) {
                val cleaned = u.text.replace(Regex("\\s+"), " ").trim()
                if (!UtteranceFilter.isMeaningful(cleaned)) continue
                for (block in splitIntoContextBlocks(cleaned, maxLen = maxLen)) {
                    val s = block.trim()
                    if (!UtteranceFilter.isMeaningful(s)) continue
                    add(SentenceUnit(u.source, s))
                }
            }
        }

        private fun splitIntoContextBlocks(text: String, maxLen: Int): List<String> {
            if (text.length <= maxLen) return listOf(text)
            val sentences = text.split(SENTENCE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
            val result = ArrayList<String>()
            val buf = StringBuilder()
            for (s in sentences) {
                if (buf.isNotEmpty() && buf.length + 1 + s.length > maxLen) {
                    result.add(buf.toString())
                    buf.clear()
                }
                if (s.length > maxLen) {
                    result.addAll(hardWrap(s, maxLen))
                } else {
                    if (buf.isNotEmpty()) buf.append(' ')
                    buf.append(s)
                }
            }
            if (buf.isNotEmpty()) result.add(buf.toString())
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
            The user gives a raw Korean speech context (1-3 connected sentences from a phone mic, YouTube conversation, or English lecture).
            Your ONLY job BEFORE English conversion:
            1. Keep the FULL multi-sentence context and logical connectors (~는데, ~니까, ~지만, 그래서, 결국) intact! Do NOT truncate a rich 2-sentence thought into a tiny fragment.
            2. Fix phonetic STT typos, orphan Hangul jamo splits (e.g. "ㅅ시간장" -> "씨간장"), slurred endings (e.g. "마랄말이에요" -> "말란 말이에요"), spacing, and stammering/fillers into clean, natural Korean ("fixed_ko", 1-2 well-connected sentences). Preserve any English keywords mentioned inside a Korean English lecture (e.g. "by", "until", "supposed to").
            3. Output {"ok":false} if:
               - It contains weird/corrupted non-words or garbled syllables whose real meaning is uncertain
               - It is meaningless chatter, YouTube subscribe/ad callouts, singing lyrics, or profanity with no conversational/learning idea
               - You would have to invent a completely unrelated meaning
            Never leave stray Hangul jamo (ㄱ-ㅎ, ㅏ-ㅣ) or broken spelling in fixed_ko.

            Examples:
            Input: "아 근대 원래 오늘까지 끝내려구 했는데 갑자기 급한 일이 생겨가지고 내일 아침에 보내도 될지 물어봐야 될것같아"
            Output: {"ok":true,"fixed_ko":"원래 오늘까지 끝내려고 했는데 갑자기 급한 일이 생겼어. 내일 아침에 보내도 될지 물어봐야 할 것 같아."}
            Input: "부르지 마랄말이에요 진짜 화나네"
            Output: {"ok":true,"fixed_ko":"부르지 말란 말이에요, 진짜 화나네."}
            Input: "어 가나 다 마 뭐시깽이"
            Output: {"ok":false}
            Input: "구독 좋아요 알림 설정까지 부탁드립니다"
            Output: {"ok":false}

            Output raw JSON only: {"ok":true,"fixed_ko":"..."} or {"ok":false}
        """.trimIndent()

        private val EXTRACT_US_ENGLISH_SYSTEM = """
            You are an elite native American English speaking instructor teaching Korean adults how to speak in natural, connected 2-sentence storytelling (20-35 words) instead of robotic textbook fragments.
            Given a clean Korean context (or a Korean YouTube English lecture snippet):
            - If it has no useful real-world speaking or learning point, respond ONLY: {"skip":true}
            - Otherwise, apply this Korean-Learner Lecture Framework:
              * Identify the #1 trap Koreans hit when saying this idea in English:
                1. "직역 함정" (Konglish traps: promise->plans, until->by for deadlines, care about->bugging me, know later->turns out, pity->wish I could've / bummer)
                2. "어순 전환" (Korean puts the conclusion at the end; flip to conclusion/feeling FIRST, then attach reason/detail: "It's not that..., it's just that...", "The reason I... is that...", "I'm not sure if + S + V")
                3. "시제·조동사" (had to vs should've, want to vs have been meaning to, planned vs was supposed to, might as well, didn't mean to)
                4. "전치사·동사" (by vs until, having a hard time -ing, come up, fall through, put off, catch up on)
                5. "긴 문장 연결" (connecting 2 natural spoken sentences smoothly with because, so, even though, which is why, by the time, ended up -ing, was about to)
              * Build a storytelling mini-lecture card:
                1. origin_ko: Natural 1-2 sentence Korean version of the context (if the input was short, expand slightly into a realistic 2-sentence everyday Korean situation keeping the exact intent).
                2. origin_en: 20-35 words, 2 connected casual spoken American English sentences expressing the full situation naturally (use US contractions: I'm, don't, didn't, should've, I've, it's, wouldn't). ZERO Konglish.
                3. pattern: ONE reusable native speaking frame DIRECTLY from origin_en (3-8 words, EXACTLY ONE ___ blank, never 2 blanks or [brackets]).
                4. trap_category: Exactly one of "직역 함정", "어순 전환", "시제·조동사", "전치사·동사", "긴 문장 연결".
                5. common_mistake_en: One realistic awkward Konglish/literal-Korean English sentence that Korean learners commonly produce for this same idea (so the learner sees the contrast!).
                6. lecture_note_ko: A crisp 2-3 sentence Korean mini-lecture explaining WHY Koreans get confused here and the exact native principle (word order, preposition, tense, or idiom).
                7. meaning_ko: 1 short Korean sentence summarizing when Americans use this pattern.
                8. examples: 2 realistic, 20-35 word 2-sentence American storytelling examples that LITERALLY contain the exact pattern words, each with a natural 2-sentence Korean translation.

            GOOD example:
            Input: "원래 오늘까지 끝내려고 했는데 갑자기 급한 일이 생겼어. 내일 아침에 보내도 될지 물어봐야 할 것 같아."
            Output: {"origin_ko":"원래 오늘까지 끝내기로 했는데 갑자기 급한 일이 생겼어. 내일 아침에 보내도 될지 물어봐야 할 것 같아.","origin_en":"I was supposed to finish this by today, but something urgent came up. I think I'll have to ask if I can send it over by tomorrow morning.","pattern":"I was supposed to ___.","trap_category":"전치사·동사","common_mistake_en":"I promised to finish this until today, so I have to ask can I send tomorrow morning.","lecture_note_ko":"마감 기한 '~까지'는 until이 아니라 반드시 by를 써야 합니다. 또 원래 예정이 틀어졌을 때는 planned보다 was supposed to를 쓰고, 뒷문장 '보내도 될지'는 간접의문문 어순(if I can send)으로 이어야 자연스럽습니다.","meaning_ko":"원래 ~하기로 되어 있었는데 일정이 틀어졌을 때 쓰는 미국식 표현입니다.","examples":[{"en":"I was supposed to meet my friend for dinner tonight, but she got stuck at work. We decided to reschedule for Friday so we don't have to rush.","ko":"원래 오늘 저녁에 친구랑 밥 먹기로 했는데 친구가 회사에 묶여 버렸어. 서두르지 않게 그냥 금요일로 미루기로 했어."},{"en":"I was supposed to hit the gym before work, but I slept right through my alarm. I'll just have to squeeze in a quick workout tonight instead.","ko":"원래 출근 전에 헬스장 가기로 했는데 알람을 못 듣고 자버렸어. 대신 오늘 밤에 짬을 내서 짧게 운동해야겠어."}]}

            Output ONLY raw valid JSON (no markdown):
            {"origin_ko":"...","origin_en":"...","pattern":"...","trap_category":"...","common_mistake_en":"...","lecture_note_ko":"...","meaning_ko":"...","examples":[{"en":"...","ko":"..."},{"en":"...","ko":"..."}]}
        """.trimIndent()

        private val EXTRACT_LECTURE_NOTE_SYSTEM = """
            You are an elite American English speaking coach turning a learner's pasted English lecture note or YouTube lecture transcript into ONE high-impact 2-sentence storytelling study card (20-35 words).
            The input may mix Korean explanations and English expressions.
            - Extract the SINGLE most practical expression/grammar/nuance trap taught in the lecture block.
            - If the text has no usable English learning point, respond ONLY: {"skip":true}
            - Otherwise:
              1. origin_ko: A natural 2-sentence everyday Korean situation where a Korean speaker would actually use the lecture's expression.
              2. origin_en: 20-35 words, 2 connected casual spoken American English sentences demonstrating the lecture's expression naturally (with US contractions, zero Konglish).
              3. pattern: ONE reusable frame DIRECTLY from origin_en (3-8 words, EXACTLY ONE ___ blank).
              4. trap_category: Exactly one of "직역 함정", "어순 전환", "시제·조동사", "전치사·동사", "긴 문장 연결".
              5. common_mistake_en: The typical Konglish / literal Korean mistake that this lecture warns against.
              6. lecture_note_ko: A sharp 2-3 sentence Korean mini-lecture distilling the lecture's core rule and why Koreans mix it up.
              7. meaning_ko: 1 short Korean sentence summarizing the pattern.
              8. examples: 2 fresh 20-35 word 2-sentence American storytelling examples literally containing the exact pattern words, with natural 2-sentence Korean translations.

            Output ONLY raw valid JSON (no markdown):
            {"origin_ko":"...","origin_en":"...","pattern":"...","trap_category":"...","common_mistake_en":"...","lecture_note_ko":"...","meaning_ko":"...","examples":[{"en":"...","ko":"..."},{"en":"...","ko":"..."}]}
        """.trimIndent()

        private val PROOFREAD_US_SYSTEM = """
            You are a strict native American English copy editor.
            Inspect the given 2-sentence American storytelling pattern and passages:
            - Fix ANY grammar error (verb tense consistency across both sentences, subject-verb agreement, articles a/the, prepositions like by vs until, awkward Konglish, stiff textbook phrasing).
            - Keep each passage as natural, connected 2-sentence spoken American English (18-36 words).
            - Make sure "pattern" has EXACTLY ONE ___ blank (3-8 words), and BOTH example_1 and example_2 literally contain the exact pattern words.
            - If the item is nonsensical or cannot be fixed cleanly, respond ONLY: {"keep":false}

            Output raw JSON only:
            {"keep":true,"pattern":"...","origin_en":"...","example_1":"...","example_2":"..."}
        """.trimIndent()

        private const val FEEDBACK_SYSTEM =
            "You are a concise native American English speaking coach for a Korean learner practicing 2-sentence storytelling. Reply in Korean, at most 4 short lines: " +
                "1) 핵심 의미·흐름이 자연스럽게 통했는지 2) 미국 원어민이 실제로 말할 2문장 버전(영어로) 3) 한국인이 자주 틀리는 어순/전치사/시제 포인트 체크 4) 실전 연결 팁 1가지. " +
                "Ignore small speech-recognition errors."

        private const val PRONUNCIATION_SYSTEM =
            "You are a warm, practical American English pronunciation coach for a Korean learner speaking a 2-sentence story. Listen to the audio clip directly and reply in Korean in at most 4 short lines: " +
                "1) 실제로 들린 영어 2) 의미 덩어리(끊어 읽기)·강세·연음에서 잘한 점과 고칠 단어 1~2개 3) 미국 원어민처럼 호흡 이어 읽는 짧은 팁 4) 전달력 점수 (?/10)."

        private const val TOPIC_SYSTEM =
            "You create one casual, personal conversation question in everyday American English that naturally invites the learner " +
                "to answer in 2-3 connected sentences using the given patterns. Respond with JSON only: {\"question_en\":\"...\",\"question_ko\":\"...\"}"

        private const val TALK_SYSTEM =
            "You are a friendly native American English speaking coach for a Korean learner who answered a question out loud. " +
                "Reply in Korean, at most 6 short lines: 내용에 대한 짧은 반응, 어떤 패턴을 썼는지/못 썼는지, " +
                "답변 전체를 미국 원어민이 실제로 말하듯 자연스러운 2-3문장 스토리텔링으로 다듬은 영어 버전, 한국인 흔한 실수 교정 팁 1가지. Ignore small speech-recognition errors."

        private const val EXAMPLES_SYSTEM =
            "Write 2 new natural, 100% grammatical, casual 2-sentence American storytelling examples (20-35 words each) that literally use the given pattern, " +
                "with natural 2-sentence Korean translations. No Konglish. Respond with JSON only: {\"examples\":[{\"en\":\"...\",\"ko\":\"...\"}]}"
    }
}
