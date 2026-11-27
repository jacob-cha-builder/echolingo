package com.jacob.echolingo.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class GeminiModel(val id: String, val displayName: String)

class GeminiException(val code: Int, body: String) : Exception("Gemini API $code: ${body.take(300)}") {
    val retryable get() = code == 429 || code >= 500
}

class GeminiClient(private val apiKey: String, private val model: String) {

    suspend fun complete(system: String, user: String, json: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val cleanModel = model.trim().removePrefix("models/")
            require(cleanModel.isNotBlank()) { "Gemini 모델 이름을 입력하세요" }
            val generationConfig = JSONObject()
            if (json) generationConfig.put("responseMimeType", "application/json")
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user))),
                    ),
                )
                .put("generationConfig", generationConfig)
            val encodedModel = URLEncoder.encode(cleanModel, "UTF-8").replace("+", "%20")
            val url = URL("$BASE/$encodedModel:generateContent")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = 180_000
                setRequestProperty("content-type", "application/json; charset=utf-8")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) runCatching { conn.disconnect() }
            }
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code !in 200..299) throw GeminiException(code, text)
                responseText(JSONObject(text))
            } finally {
                cancelHandle?.dispose()
                conn.disconnect()
            }
        }

    private fun responseText(response: JSONObject): String {
        val candidate = response.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw IllegalStateException("Gemini가 응답을 거부했어요: ${response.optJSONObject("promptFeedback")}")
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
        val text = buildString {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (!part.optBoolean("thought")) append(part.optString("text"))
            }
        }
        check(text.isNotBlank()) { "Gemini 응답이 비어 있어요 (finishReason: ${candidate.optString("finishReason")})" }
        return text
    }

    companion object {
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models"
        private const val MAX_MODEL_PAGES = 5
        private val VERSION_REGEX = Regex("""gemini-(\d+(?:\.\d+)?)""")
        private val DATED_SUFFIX_REGEX = Regex("""-(\d{3}|\d{2}-\d{4}|\d{4})$""")
        private val EXCLUDED_KEYWORDS = listOf(
            "embedding", "imagen", "veo", "aqa", "lyria",
            "-tts", "image", "native-audio", "robotics", "computer-use", "deep-research",
        )

        suspend fun listModels(apiKey: String): List<GeminiModel> = withContext(Dispatchers.IO) {
            val trimmedKey = apiKey.trim()
            require(trimmedKey.isNotBlank()) { "먼저 Gemini API 키를 입력하세요" }

            val collected = LinkedHashMap<String, GeminiModel>()
            var pageToken: String? = null

            for (page in 0 until MAX_MODEL_PAGES) {
                val query = buildString {
                    append("pageSize=100")
                    if (!pageToken.isNullOrBlank()) {
                        append("&pageToken=")
                        append(URLEncoder.encode(pageToken, "UTF-8"))
                    }
                }
                val url = URL("$BASE?$query")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    setRequestProperty("x-goog-api-key", trimmedKey)
                }
                val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) runCatching { conn.disconnect() }
                }
                val text = try {
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                    if (code !in 200..299) throw GeminiException(code, body)
                    body
                } finally {
                    cancelHandle?.dispose()
                    conn.disconnect()
                }

                val root = JSONObject(text)
                val models = root.optJSONArray("models") ?: JSONArray()
                for (i in 0 until models.length()) {
                    val item = models.optJSONObject(i) ?: continue
                    val methods = item.optJSONArray("supportedGenerationMethods") ?: continue
                    var supportsGenerate = false
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "generateContent") {
                            supportsGenerate = true
                            break
                        }
                    }
                    if (!supportsGenerate) continue

                    val id = item.optString("name").removePrefix("models/").trim()
                    if (!id.startsWith("gemini", ignoreCase = true)) continue
                    val lower = id.lowercase()
                    if (EXCLUDED_KEYWORDS.any { lower.contains(it) }) continue

                    val displayName = item.optString("displayName").trim().ifBlank { id }
                    collected.putIfAbsent(id, GeminiModel(id = id, displayName = displayName))
                }

                pageToken = root.optString("nextPageToken").takeIf { it.isNotBlank() }
                if (pageToken == null) break
            }

            collected.values.sortedWith(
                compareByDescending<GeminiModel> { modelVersion(it.id) }
                    .thenBy { DATED_SUFFIX_REGEX.containsMatchIn(it.id) }
                    .thenBy { modelTierRank(it.id) }
                    .thenBy { it.id },
            )
        }

        private fun modelVersion(id: String): Double =
            VERSION_REGEX.find(id.lowercase())?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0

        private fun modelTierRank(id: String): Int {
            val lower = id.lowercase()
            return when {
                lower.contains("flash") && !lower.contains("lite") -> 0
                lower.contains("flash-lite") -> 1
                lower.contains("pro") -> 2
                else -> 3
            }
        }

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
    }
}
