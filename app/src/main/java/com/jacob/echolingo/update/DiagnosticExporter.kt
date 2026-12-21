package com.jacob.echolingo.update

import android.content.Context
import android.os.Build
import android.util.Base64
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.examples
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Exports recent utterances, extracted patterns, and audio/model settings for real-device
 * STT/LLM quality evaluation. Never touches the public EchoLingo repo — supports clipboard/share
 * export or uploading to a user-owned PRIVATE GitHub repository via a locally stored PAT.
 */
object DiagnosticExporter {
    private val FILE_TS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val ISO_TS: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    suspend fun buildReportJson(
        context: Context,
        db: AppDatabase,
        settings: Settings,
        maxUtterances: Int = 50,
        maxPatterns: Int = 25,
    ): String = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val now = Instant.now().atZone(zone)
        val utterances = db.utterances().recentOnce(maxUtterances)
        val patterns = db.patterns().allOnce().take(maxPatterns)

        val settingsJson = JSONObject()
            .put("sttModel", settings.sttModel.id)
            .put("micSourcePreset", settings.micSourcePreset.id)
            .put("denoiserMode", settings.denoiserMode.id)
            .put("preferExternalMic", settings.preferExternalMic)
            .put("micHighBoost", settings.micHighBoost)
            .put("minMicRms", settings.minMicRms.toDouble())
            .put("minRecognitionScore", settings.minRecognitionScore.toDouble())
            .put("meOnly", settings.meOnly)
            .put("keepCaptureScreenOff", settings.keepCaptureScreenOff)
            .put("localLlmId", settings.localLlmId)
            .put("localLlmUseGpu", settings.localLlmUseGpu)
            .put("localIncludeMedia", settings.localIncludeMedia)
            .put("localChargingOnly", settings.localChargingOnly)

        val uttArray = JSONArray()
        for (u in utterances) {
            uttArray.put(
                JSONObject()
                    .put("id", u.id)
                    .put("createdAt", Instant.ofEpochMilli(u.createdAt).atZone(zone).format(ISO_TS))
                    .put("source", u.source)
                    .put("lang", u.lang)
                    .put("processed", u.processed)
                    .put("attempts", u.attempts)
                    .put("text", u.text),
            )
        }

        val patArray = JSONArray()
        for (p in patterns) {
            val exArr = JSONArray()
            p.examples().forEach { ex ->
                exArr.put(JSONObject().put("en", ex.en).put("ko", ex.ko))
            }
            patArray.put(
                JSONObject()
                    .put("id", p.id)
                    .put("trapCategory", p.trapCategory)
                    .put("template", p.template)
                    .put("meaningKo", p.meaningKo)
                    .put("originKo", p.originKo)
                    .put("originEn", p.originEn)
                    .put("commonMistakeEn", p.commonMistakeEn)
                    .put("lectureNoteKo", p.lectureNoteKo)
                    .put("frequency", p.frequency)
                    .put("examples", exArr),
            )
        }

        val root = JSONObject()
            .put("exportedAt", now.format(ISO_TS))
            .put("appVersion", AppUpdater.currentVersion(context))
            .put(
                "device",
                JSONObject()
                    .put("manufacturer", Build.MANUFACTURER)
                    .put("model", Build.MODEL)
                    .put("sdkInt", Build.VERSION.SDK_INT),
            )
            .put("settings", settingsJson)
            .put("utteranceCount", utterances.size)
            .put("patternCount", patterns.size)
            .put("utterances", uttArray)
            .put("patterns", patArray)

        root.toString(2)
    }

    /**
     * Uploads [jsonReport] to a user-owned PRIVATE GitHub repository via GitHub Contents API:
     * `PUT https://api.github.com/repos/{owner}/{repo}/contents/logs/echolingo-log-{ts}.json`.
     * Returns the committed relative file path on success.
     */
    suspend fun uploadToPrivateGitHub(
        repo: String,
        token: String,
        jsonReport: String,
    ): String = withContext(Dispatchers.IO) {
        val cleanRepo = repo.trim().removePrefix("https://github.com/").trim('/')
        val cleanToken = token.trim()
        require(cleanRepo.contains('/') && cleanRepo.split('/').size == 2) {
            "레포 형식은 'owner/repo'여야 합니다 (예: jacob-cha-builder/echolingo-logs)"
        }
        require(cleanToken.isNotBlank()) { "GitHub Fine-grained PAT 토큰을 입력해 주세요." }

        // Guard against accidentally pushing personal speech logs to the public app repository!
        require(!cleanRepo.equals("jacob-cha-builder/echolingo", ignoreCase = true)) {
            "보안 보호: 공개 앱 레포(echolingo)에는 개인 로그를 올릴 수 없습니다. 비공개 레포(echolingo-logs)를 사용해 주세요."
        }

        val ts = Instant.now().atZone(ZoneId.systemDefault()).format(FILE_TS)
        val path = "logs/echolingo-log-$ts.json"
        val encoded = Base64.encodeToString(jsonReport.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        val payload = JSONObject()
            .put("message", "chore: upload EchoLingo device evaluation log ($ts)")
            .put("content", encoded)
            .toString()

        val url = URL("https://api.github.com/repos/$cleanRepo/contents/$path")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = 20_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Authorization", "Bearer $cleanToken")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "EchoLingo-Android")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader()?.readText()?.take(240)
                }.getOrNull().orEmpty()
                throw IOException("GitHub 업로드 실패 (HTTP $code): ${errBody.ifBlank { conn.responseMessage }}")
            }
            path
        } finally {
            conn.disconnect()
        }
    }
}
