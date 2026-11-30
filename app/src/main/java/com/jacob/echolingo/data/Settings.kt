package com.jacob.echolingo.data

import android.content.Context
import com.jacob.echolingo.llm.LocalLlmModels
import com.jacob.echolingo.speech.SttModel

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

    companion object {
        @Volatile
        var voiceprintVersion: Int = 0
            private set
    }
}
