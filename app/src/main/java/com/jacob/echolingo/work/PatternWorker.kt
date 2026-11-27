package com.jacob.echolingo.work

import android.content.Context
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.GeminiException
import com.jacob.echolingo.llm.LlmProvider
import com.jacob.echolingo.llm.LocalLlmModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.TimeUnit

class PatternWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val settings = Settings(applicationContext)
        when (settings.llmProvider) {
            LlmProvider.GEMINI_API -> {
                if (settings.apiKey.isBlank()) {
                    return Result.failure(workDataOf(KEY_ERROR to "Gemini API 키가 없습니다"))
                }
            }
            LlmProvider.LOCAL_LITERT -> {
                if (!LocalLlmModels.ready(applicationContext, settings.localLlmId)) {
                    val preset = LocalLlmModels.presetById(settings.localLlmId)
                    return Result.failure(workDataOf(KEY_ERROR to "로컬 모델(${preset.displayName})을 먼저 내려받으세요"))
                }
            }
        }
        val db = AppDatabase.get(applicationContext)
        val minBatch = if (inputData.getBoolean(KEY_FORCE, false)) 1 else MIN_BATCH
        val batchSize = if (settings.llmProvider == LlmProvider.LOCAL_LITERT) LOCAL_BATCH_SIZE else CLOUD_BATCH_SIZE
        var added = 0
        try {
            runLock.withLock {
                val coach = Coach(applicationContext, settings)
                while (true) {
                    val batch = db.utterances().unprocessed(batchSize)
                    if (batch.size < minBatch) break
                    val patterns = coach.extractPatterns(batch, db.patterns().templates())
                    db.withTransaction {
                        added += db.patterns().insertAll(patterns).count { it != -1L }
                        db.utterances().markProcessed(batch.map { it.id })
                    }
                    if (batch.size < batchSize) break
                }
                db.utterances().prune(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(KEEP_DAYS))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GeminiException) {
            return if (e.retryable) Result.retry() else Result.failure(workDataOf(KEY_ERROR to e.message))
        } catch (e: IOException) {
            return Result.retry()
        } catch (e: Exception) {
            return Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.toString())))
        }
        return Result.success(workDataOf(KEY_ADDED to added))
    }

    companion object {
        const val KEY_ADDED = "added"
        const val KEY_ERROR = "error"
        const val NOW_WORK = "patterns-now"
        private const val KEY_FORCE = "force"
        private const val CLOUD_BATCH_SIZE = 80
        private const val LOCAL_BATCH_SIZE = 6
        private const val MIN_BATCH = 8
        private const val KEEP_DAYS = 14L

        // Serializes periodic and manual runs so the same utterance batch is never sent twice.
        private val runLock = Mutex()
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<PatternWorker>(1, TimeUnit.HOURS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("patterns", ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun runNow(context: Context) {
            val settings = Settings(context)
            val builder = OneTimeWorkRequestBuilder<PatternWorker>()
                .setInputData(workDataOf(KEY_FORCE to true))
            if (settings.llmProvider == LlmProvider.GEMINI_API) {
                builder.setConstraints(network)
            }
            WorkManager.getInstance(context)
                .enqueueUniqueWork(NOW_WORK, ExistingWorkPolicy.KEEP, builder.build())
        }
    }
}
