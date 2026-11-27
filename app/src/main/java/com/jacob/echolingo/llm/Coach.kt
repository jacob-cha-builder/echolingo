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

class Coach(private val context: Context, private val settings: Settings) {

    private suspend fun complete(system: String, user: String, json: Boolean = false): String =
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
                )
            }
        }

    /**
     * Preprocesses raw ASR utterances (filters fillers, splits long run-ons into sentences)
     * and runs chunked pattern extraction sized for the active LLM's context & output budget.
     */
    suspend fun extractPatterns(batch: List<Utterance>, existing: List<String>): List<Pattern> {
        val isLocal = settings.llmProvider == LlmProvider.LOCAL_LITERT
        val units = preprocessUtterances(batch)
        if (units.isEmpty()) return emptyList()

        val maxChunkChars = if (isLocal) 550 else 5_500
        val maxChunkSentences = if (isLocal) 6 else 60
        val chunks = chunkSentences(units, maxChunkChars, maxChunkSentences)

        val seen = existing.mapTo(HashSet()) { normalizeTemplate(it) }
        val knownTemplates = ArrayList(existing)
        val collected = ArrayList<Pattern>()
        val now = System.currentTimeMillis()

        for (chunk in chunks) {
            val user = buildString {
                // Omit EXISTING PATTERNS for small 2B-4B local models: they tend to copy
                // "do not repeat" items verbatim ("pink elephant" effect); we deduplicate in code.
                if (!isLocal && knownTemplates.isNotEmpty()) {
                    appendLine("EXISTING PATTERNS (do not repeat):")
                    knownTemplates.takeLast(300).forEach { appendLine("- $it") }
                    appendLine()
                }
                appendLine("UTTERANCES:")
                chunk.forEachIndexed { i, u -> appendLine("${i + 1}. [${u.source}] ${u.text}") }
            }
            val system = if (isLocal) EXTRACT_SYSTEM_LOCAL else EXTRACT_SYSTEM_CLOUD
            val raw = complete(system, user, json = true)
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
        ).trim()

    suspend fun topic(patterns: List<Pattern>): Topic {
        val json = GeminiClient.extractJson(
            complete(TOPIC_SYSTEM, patterns.joinToString("\n") { "- ${it.template}" }, json = true),
        )
        val en = json.optString("question_en").trim()
        val ko = json.optString("question_ko").trim()
        require(en.isNotBlank()) { "AI가 질문을 생성하지 못했어요. 다시 시도하세요." }
        return Topic(en, ko)
    }

    suspend fun evaluateTalk(topic: Topic, patterns: List<Pattern>, answer: String): String =
        complete(
            TALK_SYSTEM,
            "Question: ${topic.questionEn}\nPatterns to try:\n" +
                patterns.joinToString("\n") { "- ${it.template}" } + "\nLearner said: $answer",
        ).trim()

    suspend fun moreExamples(pattern: Pattern, existing: List<Example>): List<Example> {
        val json = GeminiClient.extractJson(
            complete(
                EXAMPLES_SYSTEM,
                "Pattern: ${pattern.template}\nAlready used:\n" + existing.joinToString("\n") { "- ${it.en}" },
                json = true,
            ),
        )
        return parseExamples(json.optJSONArray("examples") ?: JSONArray())
    }

    companion object {
        private val SENTENCE_SPLIT_REGEX = Regex("""(?<=[.!?。])\s+|\n+""")
        private val FILLER_ONLY_REGEX = Regex("""^[음어아네예응헐음….\s,!?~ㅋㅎ]+$""")
        private val SOURCE_TAG_PREFIX_REGEX = Regex("""^\[(me|other|media)]\s*""", RegexOption.IGNORE_CASE)
        private val BRACKET_SLOT_REGEX = Regex("""\[[^\[\]]{1,24}]""")
        private val CLAUSE_BREAK_REGEX = Regex(
            """(거든|거든요|잖아|잖아요|는데|는데요|가지고|니까|니까요|서요|지만|어요|아요|해요|했어|됐어|였어|있어|없어|같아)\s+""",
        )

        /**
         * Cleans ASR output, drops filler-only noise, and splits long monologues into
         * digestible sentence units (<= ~100 chars each) so small local LLMs never overflow.
         */
        fun preprocessUtterances(batch: List<Utterance>): List<SentenceUnit> = buildList {
            for (u in batch) {
                val cleaned = u.text.replace(Regex("\\s+"), " ").trim()
                if (cleaned.length < 4 || FILLER_ONLY_REGEX.matches(cleaned)) continue
                for (sentence in splitIntoShortSentences(cleaned, maxLen = 100)) {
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
                // Try splitting on natural Korean clause endings first.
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

        /**
         * Parses `{"patterns": [...]}` normally first, and if a local LLM truncated mid-array
         * (e.g. `Unterminated array at character ...`), salvages every complete pattern JSON object
         * emitted before the cutoff.
         */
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

        // Translate-first schema tested on Gemma 4 E2B: achieves 100% strict JSON and diverse patterns.
        private val EXTRACT_SYSTEM_LOCAL = """
            You are an English speaking coach for a Korean learner.
            Pick up to 3 useful Korean utterances below (prioritize [${Source.ME}]). For each one:
            1. Clean the Korean sentence (origin_ko, fix obvious ASR typos, no [me]/[media] tags).
            2. Translate it into natural spoken English (origin_en).
            3. Extract ONE short, reusable spoken English pattern (3 to 8 words, using ___ for blanks, NEVER [brackets]) directly from origin_en (pattern).
            4. Explain the pattern nuance in 1 short Korean sentence (meaning_ko).
            5. Write 2 new everyday example sentences using that exact pattern (examples).

            Output ONLY valid raw JSON matching this schema (no markdown, no extra text):
            {"patterns":[{"origin_ko":"...","origin_en":"...","pattern":"...","meaning_ko":"...","examples":[{"en":"...","ko":"..."},{"en":"...","ko":"..."}]}]}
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
