package com.jacob.echolingo.llm

import android.content.Context
import com.jacob.echolingo.data.Example
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Utterance
import com.jacob.echolingo.data.UtteranceFilter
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
     * Single-cluster extraction for on-device 2B-4B models:
     * 1) Checks if the utterance closely matches an existing pattern's Korean origin -> boosts frequency in 0ms.
     * 2) Splits long run-ons and extracts validated patterns with fuzzy deduplication against existing patterns.
     * 3) If an extracted pattern is a near-duplicate of an existing one, boosts the existing pattern's frequency
     *    instead of creating clutter.
     */
    suspend fun extractPatternsForCluster(
        utterance: Utterance,
        existingPatterns: List<Pattern>,
        repeatCount: Int = 1,
    ): ExtractionOutcome {
        val units = preprocessUtterances(listOf(utterance), maxLen = 75)
        if (units.isEmpty()) return ExtractionOutcome()

        // Fast-path: if the Korean utterance closely matches an already learned pattern's origin, boost focus!
        val matchedByKo = existingPatterns.maxByOrNull {
            UtteranceFilter.koreanSimilarity(utterance.text, it.originKo)
        }
        if (matchedByKo != null && UtteranceFilter.koreanSimilarity(utterance.text, matchedByKo.originKo) >= 0.62f) {
            return ExtractionOutcome(boostedPatternIds = listOf(matchedByKo.id))
        }

        val knownTemplates = existingPatterns.mapTo(ArrayList()) { it.template }
        val newPatterns = ArrayList<Pattern>()
        val boostedIds = ArrayList<Long>()
        val now = System.currentTimeMillis()
        var anyFailure = false

        // Cap at 2 sentence units per cluster so long monologues stay fast and focused.
        for (unit in units.take(2)) {
            val baseUser = "Source: [${unit.source}]\nKorean utterance: ${unit.text}"
            val result = extractOneValidated(baseUser, unit.text, existingPatterns, knownTemplates, repeatCount, now)
            when (result) {
                is SingleResult.ParseFailed -> anyFailure = true
                is SingleResult.Skipped -> Unit
                is SingleResult.BoostExisting -> boostedIds.add(result.patternId)
                is SingleResult.Created -> {
                    knownTemplates.add(result.pattern.template)
                    newPatterns.add(result.pattern)
                }
            }
        }
        return ExtractionOutcome(
            newPatterns = newPatterns,
            boostedPatternIds = boostedIds.distinct(),
            hadParseFailure = anyFailure && newPatterns.isEmpty() && boostedIds.isEmpty(),
        )
    }

    private sealed interface SingleResult {
        data object ParseFailed : SingleResult
        data object Skipped : SingleResult
        data class BoostExisting(val patternId: Long) : SingleResult
        data class Created(val pattern: Pattern) : SingleResult
    }

    private suspend fun extractOneValidated(
        baseUser: String,
        originKoFallback: String,
        existingPatterns: List<Pattern>,
        knownTemplates: List<String>,
        repeatCount: Int,
        now: Long,
    ): SingleResult {
        var userPrompt = baseUser
        repeat(2) { attempt ->
            val raw = complete(EXTRACT_SYSTEM_LOCAL_SINGLE, userPrompt, json = true, maxOutputTokens = 384)
            val obj = parseSingleObjectResilient(raw) ?: return SingleResult.ParseFailed
            if (obj.optBoolean("skip", false)) return SingleResult.Skipped

            val candidate = sanitizePatternObject(obj, originKoFallback)
            val reason = rejectReason(candidate, originKoFallback)
            if (reason == null) {
                // Check fuzzy similarity against existing patterns: boost frequency instead of duplicating!
                val matchedExisting = existingPatterns.firstOrNull {
                    UtteranceFilter.isNearDuplicatePattern(candidate.template, listOf(it.template))
                }
                if (matchedExisting != null) {
                    return SingleResult.BoostExisting(matchedExisting.id)
                }
                if (UtteranceFilter.isNearDuplicatePattern(candidate.template, knownTemplates)) {
                    return SingleResult.Skipped
                }
                return SingleResult.Created(
                    Pattern(
                        template = candidate.template,
                        meaningKo = candidate.meaningKo,
                        originKo = candidate.originKo,
                        originEn = candidate.originEn,
                        examplesJson = candidate.examples.toJson(),
                        createdAt = now,
                        dueAt = now,
                        frequency = repeatCount.coerceAtLeast(1),
                    ),
                )
            }
            if (attempt == 0) {
                userPrompt = "$baseUser\n\nPrevious output rejected ($reason). Fix it: pattern MUST be 3-9 words with 1-2 ___ blanks directly from origin_en, and examples must use that exact pattern."
            }
        }
        return SingleResult.Skipped
    }

    suspend fun feedback(pattern: Pattern, promptKo: String, referenceEn: String, answer: String): String =
        complete(
            FEEDBACK_SYSTEM,
            "Target pattern: ${pattern.template}\nKorean prompt: $promptKo\nReference answer: $referenceEn\nLearner said: $answer",
            maxOutputTokens = 280,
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

        internal fun rejectReason(c: PatternCandidate, originKo: String): String? {
            if (c.template.isBlank() || c.originEn.isBlank()) return "missing_fields"
            val words = c.template.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.size !in 3..10) return "pattern_word_count_${words.size}"
            val slots = Regex("___").findAll(c.template).count()
            if (slots !in 1..2) return "slot_count_$slots"
            if (c.meaningKo.length < 4) return "missing_meaning_ko"
            if (c.examples.isEmpty()) return "no_valid_examples"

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
            if (matchedExamples == 0) return "examples_do_not_match_pattern"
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

        private val EXTRACT_SYSTEM_LOCAL_SINGLE = """
            You are an English speaking coach for a Korean adult learner.
            Given ONE Korean utterance (may have speech-recognition typos):
            - If it is meaningless noise/gibberish, respond ONLY: {"skip":true}
            - Otherwise:
              1. Translate its true meaning into natural spoken English (origin_en).
              2. Extract ONE short, reusable everyday English pattern DIRECTLY from origin_en: 3 to 9 words, 1 or 2 ___ blanks, NEVER [brackets], NEVER a full sentence template.
              3. Explain when to use this pattern in 1 short Korean sentence (meaning_ko).
              4. Write 2 new, everyday examples that literally use the exact pattern words, with accurate Korean translations.

            GOOD example:
            Input: "비행기 표를 미리 예매해 둘걸 그랬어."
            Output: {"origin_en":"I should have booked the flight ticket in advance.","pattern":"I should have ___ in advance.","meaning_ko":"미리 해두지 못한 일을 후회할 때 쓰는 표현입니다.","examples":[{"en":"I should have checked the weather in advance.","ko":"날씨를 미리 확인해 둘걸 그랬어."},{"en":"I should have reserved a table in advance.","ko":"테이블을 미리 예약해 둘걸 그랬어."}]}

            BAD pattern (NEVER do this): "Even if someone's ___ is a bit direct, I think it's best to ___ the parts that ___ first." (too long, too many blanks).

            Output ONLY raw valid JSON (no markdown):
            {"origin_en":"...","pattern":"...","meaning_ko":"...","examples":[{"en":"...","ko":"..."},{"en":"...","ko":"..."}]}
        """.trimIndent()

        private const val FEEDBACK_SYSTEM =
            "You are a concise English speaking coach for a Korean learner. Reply in Korean, at most 4 short lines: " +
                "1) 의미가 통했는지 2) 더 자연스러운 영어 문장(영어로) 3) 패턴을 제대로 썼는지 4) 한 가지 팁. " +
                "Ignore small speech-recognition errors."

        private const val TOPIC_SYSTEM =
            "You create one casual, personal conversation question in English that naturally invites the learner " +
                "to use the given patterns. Respond with JSON only: {\"question_en\":\"...\",\"question_ko\":\"...\"}"

        private const val TALK_SYSTEM =
            "You are a friendly English speaking coach for a Korean learner who answered a question out loud. " +
                "Reply in Korean, at most 6 short lines: 내용에 대한 짧은 반응, 어떤 패턴을 썼는지/못 썼는지, " +
                "답변 전체를 자연스럽게 다듬은 영어 버전, 다음에 써볼 한 문장. Ignore small speech-recognition errors."

        private const val EXAMPLES_SYSTEM =
            "Write 3 new natural spoken English example sentences for the given pattern, in new everyday situations, " +
                "each with a Korean translation. Respond with JSON only: {\"examples\":[{\"en\":\"...\",\"ko\":\"...\"}]}"
    }
}
