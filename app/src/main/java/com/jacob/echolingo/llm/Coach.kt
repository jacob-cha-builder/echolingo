package com.jacob.echolingo.llm

import android.content.Context
import com.jacob.echolingo.data.Example
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.Source
import com.jacob.echolingo.data.Utterance
import com.jacob.echolingo.data.normalizeTemplate
import com.jacob.echolingo.data.parseExamples
import com.jacob.echolingo.data.toJson
import org.json.JSONArray
import org.json.JSONObject

data class Topic(val questionEn: String, val questionKo: String)

data class SentenceUnit(val source: String, val text: String)

data class ExtractionOutcome(
    val patterns: List<Pattern>,
    val hadParseFailure: Boolean = false,
)

class Coach(private val context: Context, private val settings: Settings) {

    private suspend fun complete(
        system: String,
        user: String,
        json: Boolean = false,
        maxOutputTokens: Int = 768,
    ): String =
        when (settings.llmProvider) {
            LlmProvider.GEMINI_API -> {
                require(settings.apiKey.isNotBlank()) { "수집 탭 설정에서 Gemini API 키를 입력하세요" }
                GeminiClient(settings.apiKey, settings.model).complete(system, user, json)
            }
            LlmProvider.LOCAL_LITERT -> {
                LocalLlmEngine.complete(
                    context = context,
                    modelId = settings.localLlmId,
                    preferGpu = settings.localLlmUseGpu,
                    system = system,
                    user = user,
                    json = json,
                    maxOutputTokens = maxOutputTokens,
                )
            }
        }

    /**
     * Single-utterance extraction for small 2B-4B on-device models:
     * splits long run-ons into concise units, extracts 1 pattern per unit with deterministic
     * grounding & format validation + 1 retry on rejection.
     */
    suspend fun extractPatternsLocalSingle(
        utterance: Utterance,
        existing: List<String>,
    ): ExtractionOutcome {
        val units = preprocessUtterances(listOf(utterance), maxLen = 75)
        if (units.isEmpty()) return ExtractionOutcome(emptyList(), hadParseFailure = false)

        val seen = existing.mapTo(HashSet()) { normalizeTemplate(it) }
        val collected = ArrayList<Pattern>()
        val now = System.currentTimeMillis()
        var anyFailure = false

        // Cap at 2 sentence units per raw utterance so 1 long clip stays fast and high-signal.
        for (unit in units.take(2)) {
            val baseUser = "Source: [${unit.source}]\nKorean utterance: ${unit.text}"
            val result = extractOneValidated(baseUser, unit.text, seen, now)
            if (result == null) {
                anyFailure = true
            } else if (result.pattern != null) {
                collected.add(result.pattern)
            }
        }
        return ExtractionOutcome(collected, hadParseFailure = anyFailure && collected.isEmpty())
    }

    private data class SingleAttempt(val pattern: Pattern?)

    private suspend fun extractOneValidated(
        baseUser: String,
        originKoFallback: String,
        seen: MutableSet<String>,
        now: Long,
    ): SingleAttempt? {
        var userPrompt = baseUser
        repeat(2) { attempt ->
            val raw = complete(EXTRACT_SYSTEM_LOCAL_SINGLE, userPrompt, json = true, maxOutputTokens = 512)
            val obj = parseSingleObjectResilient(raw) ?: return null
            if (obj.optBoolean("skip", false)) return SingleAttempt(null)

            val candidate = sanitizePatternObject(obj, originKoFallback)
            val reason = rejectReason(candidate, originKoFallback)
            if (reason == null) {
                val template = candidate.template
                if (!seen.add(normalizeTemplate(template))) return SingleAttempt(null)
                return SingleAttempt(
                    Pattern(
                        template = template,
                        meaningKo = candidate.meaningKo,
                        originKo = candidate.originKo,
                        originEn = candidate.originEn,
                        examplesJson = candidate.examples.toJson(),
                        createdAt = now,
                        dueAt = now,
                    ),
                )
            }
            if (attempt == 0) {
                userPrompt = "$baseUser\n\nPrevious output rejected ($reason). Fix it: pattern MUST be 3-9 words with 1-2 ___ blanks directly taken from origin_en, and examples must use that exact pattern."
            }
        }
        return SingleAttempt(null)
    }

    /** Cloud batch extraction (Gemini API). */
    suspend fun extractPatterns(batch: List<Utterance>, existing: List<String>): List<Pattern> {
        val units = preprocessUtterances(batch, maxLen = 100)
        if (units.isEmpty()) return emptyList()

        val chunks = chunkSentences(units, maxChars = 5_500, maxCount = 60)
        val seen = existing.mapTo(HashSet()) { normalizeTemplate(it) }
        val knownTemplates = ArrayList(existing)
        val collected = ArrayList<Pattern>()
        val now = System.currentTimeMillis()

        for (chunk in chunks) {
            val user = buildString {
                if (knownTemplates.isNotEmpty()) {
                    appendLine("EXISTING PATTERNS (do not repeat):")
                    knownTemplates.takeLast(300).forEach { appendLine("- $it") }
                    appendLine()
                }
                appendLine("UTTERANCES:")
                chunk.forEachIndexed { i, u -> appendLine("${i + 1}. [${u.source}] ${u.text}") }
            }
            val raw = complete(EXTRACT_SYSTEM_CLOUD, user, json = true, maxOutputTokens = 2048)
            val arr = parsePatternsResilient(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val template = o.optString("pattern")
                    .replace(BRACKET_SLOT_REGEX, "___")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (template.isBlank()) continue
                if (!seen.add(normalizeTemplate(template))) continue
                knownTemplates.add(template)
                collected.add(
                    Pattern(
                        template = template,
                        meaningKo = o.optString("meaning_ko").trim(),
                        originKo = o.optString("origin_ko").replace(SOURCE_TAG_PREFIX_REGEX, "").trim(),
                        originEn = o.optString("origin_en").trim(),
                        examplesJson = parseExamples(o.optJSONArray("examples") ?: JSONArray()).toJson(),
                        createdAt = now,
                        dueAt = now,
                    ),
                )
            }
        }
        return collected
    }

    suspend fun feedback(pattern: Pattern, promptKo: String, referenceEn: String, answer: String): String =
        complete(
            FEEDBACK_SYSTEM,
            "Target pattern: ${pattern.template}\nKorean prompt: $promptKo\nReference answer: $referenceEn\nLearner said: $answer",
            maxOutputTokens = 384,
        ).trim()

    suspend fun topic(patterns: List<Pattern>): Topic {
        val raw = complete(
            TOPIC_SYSTEM,
            patterns.joinToString("\n") { "- ${it.template}" },
            json = true,
            maxOutputTokens = 200,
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
            maxOutputTokens = 512,
        ).trim()
    }

    suspend fun moreExamples(pattern: Pattern, existing: List<Example>): List<Example> {
        val isLocal = settings.llmProvider == LlmProvider.LOCAL_LITERT
        val prompt = if (isLocal) {
            "Pattern: ${pattern.template}\nMeaning: ${pattern.meaningKo}"
        } else {
            "Pattern: ${pattern.template}\nAlready used:\n" + existing.joinToString("\n") { "- ${it.en}" }
        }
        val raw = complete(EXAMPLES_SYSTEM, prompt, json = true, maxOutputTokens = 512)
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
        private val FILLER_ONLY_REGEX = Regex("""^[음어아네예응헐음….\s,!?~ㅋㅎ]+$""")
        private val SOURCE_TAG_PREFIX_REGEX = Regex("""^\[(me|other|media)]\s*""", RegexOption.IGNORE_CASE)
        private val BRACKET_SLOT_REGEX = Regex("""\[[^\[\]]{1,24}]""")
        private val SLOT_SPACE_PUNCT_REGEX = Regex("""___\s+([,.!?])""")
        private val CLAUSE_BREAK_REGEX = Regex(
            """(거든|거든요|잖아|잖아요|는데|는데요|가지고|니까|니까요|서요|지만|어요|아요|해요|했어|됐어|였어|있어|없어|같아)\s+""",
        )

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

        /**
         * Deterministic quality gate to stop small local LLMs from storing hallucinated,
         * overly long, or ungrounded English patterns.
         */
        internal fun rejectReason(c: PatternCandidate, originKo: String): String? {
            if (c.template.isBlank() || c.originEn.isBlank()) return "missing_fields"
            val words = c.template.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.size !in 3..10) return "pattern_word_count_${words.size}"
            val slots = Regex("___").findAll(c.template).count()
            if (slots !in 1..2) return "slot_count_$slots"
            if (c.meaningKo.length < 4) return "missing_meaning_ko"
            if (c.examples.isEmpty()) return "no_valid_examples"

            // Grounding check: >= 50% of fixed content words (>2 chars) must appear in origin_en.
            val originWords = c.originEn.lowercase().split(Regex("[^a-z']+")).filter { it.isNotBlank() }.toSet()
            val fixedWords = c.template.lowercase()
                .replace("___", " ")
                .split(Regex("[^a-z']+"))
                .filter { it.length > 2 }
            if (fixedWords.isNotEmpty()) {
                val hits = fixedWords.count { it in originWords }
                if (hits * 2 < fixedWords.size) return "ungrounded_in_origin_en"
            }

            // Reject if no example actually uses the pattern frame.
            val matchedExamples = c.examples.count { matchesPattern(c.template, it.en) }
            if (matchedExamples == 0) return "examples_do_not_match_pattern"

            // Guard against copying the raw Korean utterance as meaning.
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

        fun preprocessUtterances(batch: List<Utterance>, maxLen: Int = 100): List<SentenceUnit> = buildList {
            for (u in batch) {
                val cleaned = u.text.replace(Regex("\\s+"), " ").trim()
                if (cleaned.length < 4 || FILLER_ONLY_REGEX.matches(cleaned)) continue
                for (sentence in splitIntoShortSentences(cleaned, maxLen = maxLen)) {
                    val s = sentence.trim()
                    if (s.length < 4 || FILLER_ONLY_REGEX.matches(s)) continue
                    add(SentenceUnit(u.source, s))
                }
            }
        }

        private fun splitIntoShortSentences(text: String, maxLen: Int): List<String> {
            val rough = text.split(SENTENCE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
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

        fun chunkSentences(
            units: List<SentenceUnit>,
            maxChars: Int,
            maxCount: Int,
        ): List<List<SentenceUnit>> {
            val chunks = ArrayList<List<SentenceUnit>>()
            var current = ArrayList<SentenceUnit>()
            var currentChars = 0
            for (u in units) {
                val cost = u.text.length + 12
                if (current.isNotEmpty() && (current.size >= maxCount || currentChars + cost > maxChars)) {
                    chunks.add(current)
                    current = ArrayList()
                    currentChars = 0
                }
                current.add(u)
                currentChars += cost
            }
            if (current.isNotEmpty()) chunks.add(current)
            return chunks
        }

        fun parseSingleObjectResilient(raw: String): JSONObject? {
            runCatching { GeminiClient.extractJson(raw) }.getOrNull()?.let { return it }
            // Attempt minor repair: remove trailing commas before } or ] and append missing }.
            val start = raw.indexOf('{')
            if (start < 0) return null
            var candidate = raw.substring(start)
                .replace(Regex(",\\s*([}\\]])"), "$1")
                .trim()
            val end = candidate.lastIndexOf('}')
            if (end > 0) candidate = candidate.substring(0, end + 1)
            runCatching { JSONObject(candidate) }.getOrNull()?.let { return it }
            // Try closing 1-2 unclosed braces.
            var patched = candidate
            repeat(2) {
                patched += "}"
                runCatching { JSONObject(patched) }.getOrNull()?.let { return it }
            }
            return null
        }

        fun parsePatternsResilient(raw: String): JSONArray {
            runCatching {
                GeminiClient.extractJson(raw).optJSONArray("patterns")
            }.getOrNull()?.let { return it }

            val keyIdx = raw.indexOf("\"patterns\"")
            val arrayStart = if (keyIdx >= 0) raw.indexOf('[', keyIdx) else raw.indexOf('[')
            if (arrayStart < 0) return JSONArray()

            val recovered = JSONArray()
            var i = arrayStart + 1
            var depth = 0
            var objStart = -1
            var inString = false
            var escaped = false

            while (i < raw.length) {
                val c = raw[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{' -> {
                            if (depth == 0) objStart = i
                            depth++
                        }
                        '}' -> {
                            if (depth > 0) {
                                depth--
                                if (depth == 0 && objStart >= 0) {
                                    val candidate = raw.substring(objStart, i + 1)
                                    runCatching { JSONObject(candidate) }.getOrNull()?.let { obj ->
                                        if (obj.optString("pattern").isNotBlank()) {
                                            recovered.put(obj)
                                        }
                                    }
                                    objStart = -1
                                }
                            }
                        }
                        ']' -> if (depth == 0) break
                    }
                }
                i++
            }
            return recovered
        }

        private val EXTRACT_SYSTEM_CLOUD = """
            You are an English speaking coach for a Korean adult learner.
            You receive sentences the learner said or heard today, transcribed by on-device speech recognition, so expect recognition errors.
            Source tags: [${Source.ME}] = the learner said it, [${Source.OTHER}] = someone near the learner said it, [${Source.MEDIA}] = audio the learner watched or listened to.
            Turn them into reusable English speaking patterns so the learner can say these things freely in English.
            Rules:
            - Infer what each utterance meant. Ignore fillers, fragments and recognition garbage.
            - A pattern is a reusable spoken chunk with slots written as ___, e.g. "I was going to ___, but ___."
            - Prioritize what the learner actually wanted to express ([${Source.ME}] first). Use natural, everyday spoken English, not textbook phrasing.
            - Merge similar ideas. Never repeat anything in EXISTING PATTERNS.
            - At most 8 patterns. If nothing is useful, return an empty list.
            Respond with JSON only, no prose:
            {"patterns":[{"pattern":"...","meaning_ko":"이 패턴의 뉘앙스와 쓰임을 한국어 한 문장으로","origin_ko":"원래 발화를 정리한 한국어","origin_en":"그 발화를 자연스러운 영어로","examples":[{"en":"...","ko":"..."}]}]}
            Give exactly 4 examples per pattern, each in a different everyday situation.
        """.trimIndent()

        // 1-shot single-utterance prompt calibrated for 2B-4B local models (Gemma 4 / Qwen3).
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
