package com.jacob.echolingo.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import com.jacob.echolingo.speech.Models
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val version: String,
    val tag: String,
    val notes: String,
    val apkName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val patchName: String? = null,
    val patchUrl: String? = null,
    val patchSizeBytes: Long = 0L,
)

data class UpdateUiState(
    val checking: Boolean = false,
    val available: ReleaseInfo? = null,
    val upToDate: Boolean = false,
    val downloading: Boolean = false,
    val stage: String = "",
    val progress: Float = 0f,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 0f,
    val downloadedApk: File? = null,
    val message: String? = null,
)

object AppUpdater {
    const val REPO = "jacob-cha-builder/echolingo"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state
    private var downloadJob: Job? = null
    private var autoChecked = false

    fun currentVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull()
            .orEmpty()

    fun checkIfNeeded(context: Context) {
        if (autoChecked) return
        autoChecked = true
        cleanupInstalledApks(context)
        check(context, silent = true)
    }

    /** Deletes any cached update APK whose version is already installed (or older) to reclaim storage. */
    fun cleanupInstalledApks(context: Context) {
        val appContext = context.applicationContext
        val current = currentVersion(appContext)
        if (current.isBlank()) return
        scope.launch {
            val dir = File(appContext.cacheDir, "updates")
            if (!dir.isDirectory) return@launch
            val versionRegex = Regex("""v?(\d+(?:\.\d+)+)""")
            dir.listFiles()?.forEach { file ->
                if (file.name.endsWith(".part", ignoreCase = true)) {
                    file.delete()
                } else if (file.name.endsWith(".apk", ignoreCase = true)) {
                    val v = versionRegex.find(file.name)?.groupValues?.getOrNull(1)
                    if (v == null || !isNewer(v, current)) {
                        file.delete()
                    }
                }
            }
        }
    }

    fun check(context: Context, silent: Boolean = false) {
        if (_state.value.checking || _state.value.downloading) return
        val appContext = context.applicationContext
        val current = currentVersion(appContext)
        _state.value = _state.value.copy(checking = true, upToDate = false, message = if (silent) _state.value.message else null)
        scope.launch {
            try {
                val release = fetchLatestRelease(current)
                if (release != null && isNewer(release.version, current)) {
                    val existingApk = apkFile(appContext, release.apkName)
                        .takeIf { it.length() > 1_000_000L && (release.sizeBytes <= 0 || it.length() == release.sizeBytes) }
                    _state.value = UpdateUiState(
                        available = release,
                        downloadedApk = existingApk,
                    )
                } else {
                    _state.value = UpdateUiState(
                        upToDate = !silent,
                        message = if (silent) null else "최신 버전입니다 (v$current).",
                    )
                }
            } catch (e: CancellationException) {
                _state.value = _state.value.copy(checking = false)
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    checking = false,
                    message = if (silent) null else "업데이트 확인 실패: ${e.message ?: e.toString()}",
                )
            }
        }
    }

    fun startDownload(context: Context, release: ReleaseInfo) {
        if (_state.value.downloading) return
        val appContext = context.applicationContext
        val oldApk = runCatching { File(appContext.applicationInfo.sourceDir) }.getOrNull()
        val canUsePatch = release.patchUrl != null && release.patchName != null && oldApk?.canRead() == true
        val initialTotalBytes = if (canUsePatch && release.patchSizeBytes > 0L) release.patchSizeBytes else release.sizeBytes
        _state.value = _state.value.copy(
            downloading = true,
            stage = if (canUsePatch) "초경량 패치 내려받는 중…" else "업데이트 내려받는 중…",
            progress = 0f,
            downloadedMb = 0f,
            totalMb = initialTotalBytes / (1024f * 1024f),
            message = null,
        )
        downloadJob = scope.launch {
            try {
                val dir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                // Clean up older cached APKs/patches before downloading.
                dir.listFiles()?.forEach { if (it.name != release.apkName) it.delete() }
                val target = File(dir, release.apkName)

                var patchedOk = false
                if (canUsePatch) {
                    val patchUrl = release.patchUrl
                    val patchName = release.patchName
                    val baseApk = oldApk
                    val patchFile = File(dir, patchName)
                    try {
                        Models.downloadFile(
                            url = patchUrl,
                            target = patchFile,
                            minBytes = 128L,
                        ) { p, doneMb, totalMb ->
                            _state.value = _state.value.copy(
                                downloading = true,
                                stage = "초경량 패치 내려받는 중…",
                                progress = p * 0.7f,
                                downloadedMb = doneMb,
                                totalMb = totalMb,
                            )
                        }
                        _state.value = _state.value.copy(
                            downloading = true,
                            stage = "패치 적용 및 무결성(SHA-256) 검증 중…",
                            progress = 0.75f,
                        )
                        ApkPatcher.applyPatch(baseApk, patchFile, target) { p ->
                            _state.value = _state.value.copy(
                                downloading = true,
                                stage = "패치 적용 및 무결성(SHA-256) 검증 중…",
                                progress = 0.75f + p * 0.25f,
                            )
                        }
                        patchedOk = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Seamless fallback to full APK if base APK hash differs or patch fails.
                        target.delete()
                    } finally {
                        patchFile.delete()
                    }
                }

                if (!patchedOk) {
                    _state.value = _state.value.copy(
                        downloading = true,
                        stage = "전체 APK 내려받는 중…",
                        progress = 0f,
                        downloadedMb = 0f,
                        totalMb = release.sizeBytes / (1024f * 1024f),
                    )
                    Models.downloadFile(
                        url = release.downloadUrl,
                        target = target,
                        minBytes = 1_000_000L,
                    ) { p, doneMb, totalMb ->
                        _state.value = _state.value.copy(
                            downloading = true,
                            stage = "전체 APK 내려받는 중…",
                            progress = p,
                            downloadedMb = doneMb,
                            totalMb = totalMb,
                        )
                    }
                }

                _state.value = _state.value.copy(
                    downloading = false,
                    stage = "",
                    progress = 1f,
                    downloadedApk = target,
                )
                withContext(Dispatchers.Main) {
                    launchInstaller(appContext, target)
                }
            } catch (e: CancellationException) {
                _state.value = _state.value.copy(downloading = false, stage = "")
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    downloading = false,
                    stage = "",
                    message = "업데이트 다운로드 실패: ${e.message ?: e.toString()}",
                )
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun launchInstaller(context: Context, apk: File) {
        if (!apk.exists()) {
            _state.value = _state.value.copy(downloadedApk = null, message = "다운로드된 설치 파일이 없습니다.")
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.value = _state.value.copy(
                message = "'알 수 없는 앱 설치' 권한을 허용한 뒤 다시 '지금 설치'를 누르세요.",
            )
            val permIntent = Intent(
                AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    private fun apkFile(context: Context, name: String): File = File(File(context.cacheDir, "updates"), name)

    private suspend fun fetchLatestRelease(currentVersion: String): ReleaseInfo? = withContext(Dispatchers.IO) {
        val conn = (URL(LATEST_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "EchoLingo-Android")
        }
        try {
            val code = conn.responseCode
            if (code == 404) return@withContext null
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("GitHub API HTTP $code")
            val json = JSONObject(body)
            val tag = json.optString("tag_name").trim()
            val version = tag.removePrefix("v").removePrefix("V").trim()
            val notes = json.optString("body").trim()
            val assets = json.optJSONArray("assets") ?: JSONArray()

            var apkName: String? = null
            var apkUrl: String? = null
            var apkSize = 0L
            val expectedPatchName = if (currentVersion.isNotBlank()) {
                "patch-from-v$currentVersion-to-v$version.elpatch"
            } else {
                null
            }
            var patchName: String? = null
            var patchUrl: String? = null
            var patchSize = 0L

            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name").trim()
                val url = a.optString("browser_download_url").trim()
                val size = a.optLong("size", 0L)
                if (url.isBlank()) continue
                if (apkName == null && name.endsWith(".apk", ignoreCase = true)) {
                    apkName = name
                    apkUrl = url
                    apkSize = size
                } else if (expectedPatchName != null && name.equals(expectedPatchName, ignoreCase = true)) {
                    patchName = name
                    patchUrl = url
                    patchSize = size
                }
            }
            if (apkName != null && apkUrl != null) {
                ReleaseInfo(
                    version = version,
                    tag = tag,
                    notes = notes,
                    apkName = apkName,
                    downloadUrl = apkUrl,
                    sizeBytes = apkSize,
                    patchName = patchName,
                    patchUrl = patchUrl,
                    patchSizeBytes = patchSize,
                )
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    internal fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val l = local.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val max = maxOf(r.size, l.size)
        for (i in 0 until max) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }
}
