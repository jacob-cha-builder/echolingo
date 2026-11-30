package com.jacob.echolingo.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.jacob.echolingo.llm.GeminiModel
import com.jacob.echolingo.llm.LlmProvider
import com.jacob.echolingo.llm.LocalLlmModels
import com.jacob.echolingo.speech.SttModel
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiKey: String
        get() {
            val encrypted = prefs.getString(KEY_API_ENCRYPTED, null)
            if (!encrypted.isNullOrBlank()) {
                ApiKeyCipher.decrypt(encrypted)?.let { return it }
            }
            val legacy = prefs.getString(KEY_API_LEGACY, null)?.trim().orEmpty()
            if (legacy.isNotEmpty()) {
                // Migrate legacy plaintext key if Keystore succeeds.
                ApiKeyCipher.encrypt(legacy)?.let { enc ->
                    prefs.edit().putString(KEY_API_ENCRYPTED, enc).remove(KEY_API_LEGACY).apply()
                }
            }
            return legacy
        }
        set(v) {
            val trimmed = v.trim()
            if (trimmed.isEmpty()) {
                prefs.edit().remove(KEY_API_ENCRYPTED).remove(KEY_API_LEGACY).apply()
                return
            }
            val encrypted = ApiKeyCipher.encrypt(trimmed)
                ?: throw IllegalStateException("Android Keystore 암호화에 실패해 API 키를 저장할 수 없습니다.")
            prefs.edit().putString(KEY_API_ENCRYPTED, encrypted).remove(KEY_API_LEGACY).apply()
        }

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL)?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v.trim()).apply()

    var sttModel: SttModel
        get() = SttModel.fromId(prefs.getString("stt_model", null))
        set(v) = prefs.edit().putString("stt_model", v.id).apply()

    var llmProvider: LlmProvider
        get() = LlmProvider.fromId(prefs.getString("llm_provider", null))
        set(v) = prefs.edit().putString("llm_provider", v.id).apply()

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

    var includeMedia: Boolean
        get() = prefs.getBoolean("include_media", false)
        set(v) = prefs.edit().putBoolean("include_media", v).apply()

    var speakerThreshold: Float
        get() = prefs.getFloat("speaker_threshold", 0.5f).coerceIn(0.3f, 0.8f)
        set(v) = prefs.edit().putFloat("speaker_threshold", v.coerceIn(0.3f, 0.8f)).apply()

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

    var cachedModels: List<GeminiModel>
        get() {
            val raw = prefs.getString(KEY_CACHED_MODELS, null)
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id").trim()
                        if (id.isNotBlank()) {
                            add(GeminiModel(id = id, displayName = o.optString("name").ifBlank { id }))
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.displayName)) }
            prefs.edit().putString(KEY_CACHED_MODELS, arr.toString()).apply()
        }

    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        private const val KEY_API_LEGACY = "api_key"
        private const val KEY_API_ENCRYPTED = "api_key_enc"
        private const val KEY_CACHED_MODELS = "cached_models"

        @Volatile
        var voiceprintVersion: Int = 0
            private set
    }
}

private object ApiKeyCipher {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "echolingo_api_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private const val PREFIX = "v1:"

    @Synchronized
    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    fun encrypt(plain: String): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        "$PREFIX$iv:$ct"
    }.getOrNull()

    fun decrypt(encoded: String): String? = runCatching {
        if (!encoded.startsWith(PREFIX)) return null
        val parts = encoded.removePrefix(PREFIX).split(':')
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    }.getOrNull()
}
