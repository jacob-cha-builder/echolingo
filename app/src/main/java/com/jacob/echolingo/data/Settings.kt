package com.jacob.echolingo.data

import android.content.Context
import com.jacob.echolingo.llm.LocalLlmModels
import com.jacob.echolingo.speech.SttModel
import java.time.LocalDate

enum class MicSourcePreset(val id: String, val label: String, val androidSource: Int, val description: String) {
    MIC("mic", "기본 마이크 (권장)", android.media.MediaRecorder.AudioSource.MIC, "스마트폰 기본 마이크 입력을 그대로 사용합니다"),
    VOICE_COMM("voice_comm", "통화용 (울림 억제)", android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, "통화용 울림 제거·음성 강조 처리 (기기에 따라 음량이 달라질 수 있음)"),
    CAMCORDER("camcorder", "캠코더 (원거리)", android.media.MediaRecorder.AudioSource.CAMCORDER, "폰을 책상에 두고 쓸 때 상단·원거리 마이크를 우선합니다"),
    ;

    companion object {
        fun fromId(id: String?): MicSourcePreset = entries.firstOrNull { it.id == id } ?: MIC
    }
}

enum class DenoiserMode(val id: String, val label: String, val sizeHint: String, val description: String) {
    OFF("off", "끄기", "", "기본 저주파 잡음 제거와 자동 음량 보정만 사용합니다"),
    GTCRN("gtcrn", "GTCRN (가벼움)", "0.5MB", "매우 가볍고 빠르게 주변 소음을 줄입니다"),
    DPDFNET4("dpdfnet4", "DPDFNet4 (강력)", "11.2MB", "방 울림과 배경 소음을 강하게 줄입니다 (멀리서 말할 때 추천)"),
    ;

    companion object {
        fun fromId(id: String?): DenoiserMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}

enum class PracticeDifficulty(val id: String, val label: String, val hint: String) {
    EASY("easy", "🌱 입문", "큰 의미 덩어리 조립·첫 조각/힌트 제공·여유 시간"),
    NORMAL("normal", "🌿 중급", "자연스러운 의미 구절 조립·함정 1개·표준 60초"),
    HARD("hard", "🔥 고급", "긴 2문장 우선·세밀한 구절 조립·함정 2개·힌트 숨김"),
    ;

    companion object {
        fun fromId(id: String?): PracticeDifficulty = entries.firstOrNull { it.id == id } ?: NORMAL
    }
}

class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var sttModel: SttModel
        get() = SttModel.fromId(prefs.getString("stt_model", null))
        set(v) = prefs.edit().putString("stt_model", v.id).apply()

    var localLlmId: String
        get() = prefs.getString("local_llm_id", LocalLlmModels.DEFAULT_ID)
            ?.ifBlank { LocalLlmModels.DEFAULT_ID }
            ?: LocalLlmModels.DEFAULT_ID
        set(v) = prefs.edit().putString("local_llm_id", v.trim()).apply()

    var localLlmUseGpu: Boolean
        get() = prefs.getBoolean("local_llm_gpu", true)
        set(v) {
            prefs.edit().putBoolean("local_llm_gpu", v).apply()
            if (v) gpuDisabledByCrash = false
        }

    var localIncludeMedia: Boolean
        get() = prefs.getBoolean("local_include_media", true)
        set(v) = prefs.edit().putBoolean("local_include_media", v).apply()

    var localChargingOnly: Boolean
        get() = prefs.getBoolean("local_charging_only", true)
        set(v) = prefs.edit().putBoolean("local_charging_only", v).apply()

    var gpuInitInProgress: Boolean
        get() = prefs.getBoolean("gpu_init_in_progress", false)
        set(v) = prefs.edit().putBoolean("gpu_init_in_progress", v).commit().let {}

    var gpuDisabledByCrash: Boolean
        get() = prefs.getBoolean("gpu_disabled_by_crash", false)
        set(v) = prefs.edit().putBoolean("gpu_disabled_by_crash", v).apply()

    var meOnly: Boolean
        get() = prefs.getBoolean("me_only", false)
        set(v) = prefs.edit().putBoolean("me_only", v).apply()

    var speakerThreshold: Float
        get() = prefs.getFloat("speaker_threshold", 0.5f).coerceIn(0.3f, 0.8f)
        set(v) = prefs.edit().putFloat("speaker_threshold", v.coerceIn(0.3f, 0.8f)).apply()

    var minMicRms: Float
        get() = prefs.getFloat("min_mic_rms_v2", 0.010f).coerceIn(0.003f, 0.050f)
        set(v) = prefs.edit().putFloat("min_mic_rms_v2", v.coerceIn(0.003f, 0.050f)).apply()

    var minRecognitionScore: Float
        get() = prefs.getFloat("min_recognition_score", 0.55f).coerceIn(0.35f, 0.85f)
        set(v) = prefs.edit().putFloat("min_recognition_score", v.coerceIn(0.35f, 0.85f)).apply()

    // Opt-in high mic boost (default OFF per audio guardrail) for distant/quiet desk placement.
    var micHighBoost: Boolean
        get() = prefs.getBoolean("mic_high_boost", false)
        set(v) = prefs.edit().putBoolean("mic_high_boost", v).apply()

    // Opt-in software neural speech denoiser (default OFF per audio guardrail).
    var denoiserMode: DenoiserMode
        get() {
            val saved = prefs.getString("denoiser_mode", null)
            if (saved != null) return DenoiserMode.fromId(saved)
            return if (prefs.getBoolean("use_ai_denoiser", false)) DenoiserMode.GTCRN else DenoiserMode.OFF
        }
        set(v) {
            prefs.edit()
                .putString("denoiser_mode", v.id)
                .putBoolean("use_ai_denoiser", v != DenoiserMode.OFF)
                .apply()
        }

    // Opt-in software neural speech denoiser applied to phone media (YouTube BGM suppression, default OFF).
    var denoiseMedia: Boolean
        get() = prefs.getBoolean("denoise_media", false)
        set(v) = prefs.edit().putBoolean("denoise_media", v).apply()

    // Opt-in Bluetooth earbuds / USB-C external mic priority routing (default OFF per audio guardrail).
    var preferExternalMic: Boolean
        get() = prefs.getBoolean("prefer_external_mic", false)
        set(v) = prefs.edit().putBoolean("prefer_external_mic", v).apply()

    // Default MIC per audio guardrail; user can test VOICE_COMMUNICATION or CAMCORDER.
    var micSourcePreset: MicSourcePreset
        get() = MicSourcePreset.fromId(prefs.getString("mic_source_preset", null))
        set(v) = prefs.edit().putString("mic_source_preset", v.id).apply()

    // Explicit ON/OFF switch for screen-off capture (default OFF to protect battery!).
    var keepCaptureScreenOff: Boolean
        get() = prefs.getBoolean("keep_capture_screen_off", false)
        set(v) = prefs.edit().putBoolean("keep_capture_screen_off", v).apply()

    // Optional private GitHub log repo & user-supplied fine-grained PAT (stored locally on device only).
    var logGitRepo: String
        get() = prefs.getString("log_git_repo", "jacob-cha-builder/echolingo-logs") ?: "jacob-cha-builder/echolingo-logs"
        set(v) = prefs.edit().putString("log_git_repo", v.trim()).apply()

    var logGitToken: String
        get() = prefs.getString("log_git_token", "") ?: ""
        set(v) = prefs.edit().putString("log_git_token", v.trim()).apply()

    var practiceDifficulty: PracticeDifficulty
        get() = PracticeDifficulty.fromId(prefs.getString("practice_difficulty", null))
        set(v) = prefs.edit().putString("practice_difficulty", v.id).apply()

    var notificationsEnabled: Boolean
        get() = prefs.getBoolean("notifications_enabled", true)
        set(v) = prefs.edit().putBoolean("notifications_enabled", v).apply()

    var lastReminderDate: String
        get() = prefs.getString("last_reminder_date", "") ?: ""
        set(v) = prefs.edit().putString("last_reminder_date", v).apply()

    var voiceprint: FloatArray?
        get() {
            val raw = prefs.getString("voiceprint", null)
            if (raw.isNullOrBlank()) return null
            return runCatching {
                raw.split(',').map { it.toFloat() }.toFloatArray()
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        set(v) {
            val editor = prefs.edit()
            if (v == null || v.isEmpty()) {
                editor.remove("voiceprint")
            } else {
                editor.putString("voiceprint", v.joinToString(","))
            }
            editor.apply()
            voiceprintVersion++
        }

    var notificationPermissionAsked: Boolean
        get() = prefs.getBoolean("notification_permission_asked", false)
        set(v) = prefs.edit().putBoolean("notification_permission_asked", v).apply()

    var micKeepRunning: Boolean
        get() = prefs.getBoolean("mic_keep_running", false)
        set(v) = prefs.edit().putBoolean("mic_keep_running", v).apply()

    var lastSeenVersion: String
        get() = prefs.getString("last_seen_version", "") ?: ""
        set(v) = prefs.edit().putString("last_seen_version", v).apply()

    // Gamification: XP, daily streak & 60s blitz best score
    var totalXp: Int
        get() = prefs.getInt("total_xp", 0).coerceAtLeast(0)
        set(v) = prefs.edit().putInt("total_xp", v.coerceAtLeast(0)).apply()

    var streakDays: Int
        get() = prefs.getInt("streak_days", 0).coerceAtLeast(0)
        private set(v) = prefs.edit().putInt("streak_days", v.coerceAtLeast(0)).apply()

    var lastPracticeDate: String
        get() = prefs.getString("last_practice_date", "") ?: ""
        private set(v) = prefs.edit().putString("last_practice_date", v).apply()

    var blitzBestScore: Int
        get() = prefs.getInt("blitz_best_score", 0).coerceAtLeast(0)
        set(v) = prefs.edit().putInt("blitz_best_score", v.coerceAtLeast(0)).apply()

    fun todayXp(): Int {
        val today = LocalDate.now().toString()
        return if (prefs.getString("today_xp_date", "") == today) prefs.getInt("today_xp", 0) else 0
    }

    fun activeStreakDays(): Int {
        val last = lastPracticeDate
        if (last.isBlank()) return 0
        val today = LocalDate.now()
        val yesterday = today.minusDays(1).toString()
        return if (last == today.toString() || last == yesterday) streakDays else 0
    }

    /** Awards XP, updates today's XP and daily streak, and returns the new total XP. */
    fun awardXp(amount: Int): Int {
        val gain = amount.coerceAtLeast(1)
        val today = LocalDate.now()
        val todayStr = today.toString()
        val yesterdayStr = today.minusDays(1).toString()
        val prevDate = lastPracticeDate
        val newStreak = when (prevDate) {
            todayStr -> streakDays.coerceAtLeast(1)
            yesterdayStr -> streakDays + 1
            else -> 1
        }
        val newTodayXp = if (prefs.getString("today_xp_date", "") == todayStr) {
            prefs.getInt("today_xp", 0) + gain
        } else {
            gain
        }
        val newTotal = totalXp + gain
        prefs.edit()
            .putInt("total_xp", newTotal)
            .putInt("today_xp", newTodayXp)
            .putString("today_xp_date", todayStr)
            .putInt("streak_days", newStreak)
            .putString("last_practice_date", todayStr)
            .apply()
        return newTotal
    }

    data class LevelInfo(val level: Int, val title: String, val progress: Float, val xpToNext: Int)

    fun levelInfo(): LevelInfo {
        val xp = totalXp
        val xpPerLevel = 120
        val level = (xp / xpPerLevel) + 1
        val inLevel = xp % xpPerLevel
        val title = when {
            level <= 1 -> "워밍업"
            level <= 3 -> "말문 트임"
            level <= 6 -> "패턴 사냥꾼"
            level <= 10 -> "회화 러너"
            level <= 15 -> "스피킹 마스터"
            else -> "에코 네이티브"
        }
        return LevelInfo(
            level = level,
            title = title,
            progress = inLevel.toFloat() / xpPerLevel,
            xpToNext = xpPerLevel - inLevel,
        )
    }

    companion object {
        @Volatile
        var voiceprintVersion: Int = 0
            private set
    }
}
