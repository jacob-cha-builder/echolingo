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
import com.jacob.echolingo.capture.CaptureService
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.GeminiException
import com.jacob.echolingo.llm.LlmProvider
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.llm.LocalLlmModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.TimeUnit

class PatternWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val settings = Settings(applicationContext)
        val force = inputData.getBoolean(KEY_FORCE, false)
        val isLocal = settings.llmProvider == LlmProvider.LOCAL_LITERT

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
                // Avoid STT + 2.6GB LLM OOM collision during automatic background runs.
                if (!force && CaptureService.running.value) {
                    return Result.success(workDataOf(KEY_ADDED to 0))
                }
            }
        }

        val db = AppDatabase.get(applicationContext)
        val includeMedia = if (isLocal) settings.localIncludeMedia else true
        val minBatch = if (force) 1 else MIN_BATCH
        var added = 0
        val deadline = System.currentTimeMillis() + MAX_RUN_MS

        try {
            runLock.withLock {
                // Check total pending count BEFORE fetching sub-batches so local batch size < MIN_BATCH never starves!
                val totalPending = db.utterances().unprocessedCountNow(includeMedia)
                if (totalPending < minBatch) {
                    return Result.success(workDataOf(KEY_ADDED to 0))
                }

                val coach = Coach(applicationContext, settings)
                if (isLocal) {
                    var processedInRun = 0
                    while (processedInRun < MAX_LOCAL_UTTERANCES_PER_RUN && System.currentTimeMillis() < deadline) {
                        val next = db.utterances().unprocessed(limit = 1, includeMedia = includeMedia)
                        val u = next.firstOrNull() ?: break
                        try {
                            val outcome = coach.extractPatternsLocalSingle(u, db.patterns().templates())
                            db.withTransaction {
                                if (outcome.patterns.isNotEmpty()) {
                                    added += db.patterns().insertAll(outcome.patterns).count { it != -1L }
                                }
                                if (outcome.hadParseFailure) {
                                    db.utterances().incrementAttempts(listOf(u.id))
                                } else {
                                    db.utterances().markProcessed(listOf(u.id))
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: IllegalStateException) {
                            // Low-memory or missing-model errors should fail loudly rather than quarantine utterances.
                            throw e
                        } catch (_: Exception) {
                            db.utterances().incrementAttempts(listOf(u.id))
                        }
                        processedInRun++
                    }
                } else {
                    while (System.currentTimeMillis() < deadline) {
                        val batch = db.utterances().unprocessed(limit = CLOUD_BATCH_SIZE, includeMedia = true)
                        if (batch.isEmpty()) break
                        val patterns = coach.extractPatterns(batch, db.patterns().templates())
                        db.withTransaction {
                            added += db.patterns().insertAll(patterns).count { it != -1L }
                            db.utterances().markProcessed(batch.map { it.id })
                        }
                        if (batch.size < CLOUD_BATCH_SIZE) break
                    }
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
        } finally {
            if (isLocal) {
                LocalLlmEngine.unload()
            }
        }
        return Result.success(workDataOf(KEY_ADDED to added))
    }

    companion object {
        const val KEY_ADDED = "added"
        const val KEY_ERROR = "error"
        const val NOW_WORK = "patterns-now"
        private const val KEY_FORCE = "force"
        private const val CLOUD_BATCH_SIZE = 80
        private const val MAX_LOCAL_UTTERANCES_PER_RUN = 12
        private const val MAX_RUN_MS = 4 * 60_000L
        private const val MIN_BATCH = 8
        private const val KEEP_DAYS = 14L

        // Serializes periodic and manual runs so the same utterance batch is never processed twice.
        private val runLock = Mutex()
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(context: Context) {
            val settings = Settings(context)
            val constraints = when (settings.llmProvider) {
                LlmProvider.GEMINI_API -> network
                LlmProvider.LOCAL_LITERT -> Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .setRequiresCharging(settings.localChargingOnly)
                    .build()
            }
            val request = PeriodicWorkRequestBuilder<PatternWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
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
