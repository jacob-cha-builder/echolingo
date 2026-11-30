package com.jacob.echolingo.data

import kotlin.math.max

/**
 * Filters out meaningless/short ASR noise, clusters repeated utterances so frequently spoken
 * ideas get prioritized, and checks fuzzy structural similarity between English patterns.
 */
object UtteranceFilter {
    private val MULTI_SPACE = Regex("""\s+""")
    private val NON_WORD_KO_EN = Regex("""[^가-힣a-zA-Z0-9\s]""")
    private val REPEATED_CHAR = Regex("""^(.)\1{2,}$""")
    private val FILLER_ONLY = Regex(
        """^(음+|어+|아+|응+|네+|예+|야+|헐+|오+|우+|에+|와+|으+|흠+|뭐+|글쎄|잠깐|잠시만|아니|그래|그냥|진짜|정말|아네|네네|응응|어어|음음|아이고|에이|아이|어머|오케이|알았어|알겠어|괜찮아|고마워|미안해|감사합니다|안녕하세요|여보세요|좋아요|맞아요|그렇구나|그렇죠|그니까|그러니까|근데|그래서|그러면|왜냐면|있잖아|저기|일단|막|좀|되게|완전|그게|이거|저거|뭐야|뭔데|어디|언제|누구|왜요|네에|아하|오호|허허|하하|히히|호호|ㅋㅋ+|ㅎㅎ+|ㅠㅠ+|ㅜㅜ+)$""",
        RegexOption.IGNORE_CASE,
    )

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

    /** Returns true only if the transcribed utterance carries enough substance to learn from. */
    fun isMeaningful(raw: String): Boolean {
        val cleaned = raw.replace(MULTI_SPACE, " ").trim()
        if (cleaned.isEmpty()) return false
        val stripped = cleaned.replace(NON_WORD_KO_EN, "").replace(MULTI_SPACE, " ").trim()
        val compact = stripped.replace(" ", "")
        if (compact.length < 6) return false
        if (REPEATED_CHAR.matches(compact)) return false
        if (FILLER_ONLY.matches(compact)) return false

        // Drop utterances where every token is just a filler word or 1-char grunt.
        val tokens = stripped.split(' ').filter { it.isNotBlank() }
        val substantive = tokens.filter { it.length >= 2 && !FILLER_ONLY.matches(it) }
        if (substantive.isEmpty()) return false
        if (tokens.size == 1 && compact.length < 7) return false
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
    ) {
        val repeatCount: Int get() = members.size
        val hasMe: Boolean get() = members.any { it.source == Source.ME }
    }

    /**
     * Groups near-duplicate utterances together so repeated expressions are prioritized first
     * and processed once with boosted frequency instead of wasting LLM calls.
     */
    fun clusterByRepetition(utterances: List<Utterance>): List<UtteranceCluster> {
        val groups = ArrayList<MutableList<Utterance>>()
        for (u in utterances) {
            val match = groups.firstOrNull { g ->
                koreanSimilarity(g.first().text, u.text) >= 0.55f
            }
            if (match != null) {
                match.add(u)
            } else {
                groups.add(mutableListOf(u))
            }
        }
        return groups.map { members ->
            val rep = members
                .sortedWith(
                    compareBy<Utterance> { if (it.source == Source.ME) 0 else 1 }
                        .thenByDescending { it.text.length },
                )
                .first()
            UtteranceCluster(rep, members)
        }.sortedWith(
            // Prioritize repeated speech first, then user's own speech ([me]), then oldest.
            compareByDescending<UtteranceCluster> { it.repeatCount }
                .thenBy { if (it.hasMe) 0 else 1 }
                .thenBy { it.representative.createdAt },
        )
    }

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
