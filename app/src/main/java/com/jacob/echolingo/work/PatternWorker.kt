package com.jacob.echolingo.work

import android.app.ActivityManager
import android.content.Context
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jacob.echolingo.capture.CaptureService
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.DailyDeckManager
import com.jacob.echolingo.data.DailyTopic
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.data.toIdJson
import com.jacob.echolingo.data.todayKey
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.llm.LocalLlmEngine
import com.jacob.echolingo.llm.LocalLlmModels
import com.jacob.echolingo.speech.SttModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

data class PatternProgress(
    val running: Boolean = false,
    val stage: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val added: Int = 0,
    val boosted: Int = 0,
    val cleanedNoise: Int = 0,
)

class PatternWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val settings = Settings(applicationContext)
        val force = inputData.getBoolean(KEY_FORCE, false)

        if (!LocalLlmModels.ready(applicationContext, settings.localLlmId)) {
            val preset = LocalLlmModels.presetById(settings.localLlmId)
            return Result.failure(workDataOf(KEY_ERROR to "로컬 모델(${preset.displayName})을 먼저 내려받으세요"))
        }
        // Allow 30-min background refinement while capturing as long as free RAM is healthy.
        if (!force && CaptureService.running.value) {
            val am = applicationContext.getSystemService(ActivityManager::class.java)
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val minSafeBytes = if (settings.sttModel == SttModel.WHISPER_TURBO) 2_200_000_000L else 1_400_000_000L
            if (memInfo.availMem in 1L until minSafeBytes) {
                return Result.success(workDataOf(KEY_ADDED to 0, KEY_BOOSTED to 0))
            }
        }

        val db = AppDatabase.get(applicationContext)
        val includeMedia = settings.localIncludeMedia
        val minBatch = if (force) 1 else MIN_BATCH
        var added = 0
        var boosted = 0
        var cleanedNoise = 0
        val deadline = System.currentTimeMillis() + MAX_RUN_MS

        try {
            runLock.withLock {
                _progress.value = PatternProgress(running = true, stage = "쓸모없는 짧은 문장 정리 중…")

                // 1) Purge meaningless/short filler utterances before spending any LLM compute.
                cleanedNoise = purgeNoiseLocked(db)

                // 2) Check total pending count BEFORE clustering.
                val pending = db.utterances().unprocessed(limit = 60, includeMedia = includeMedia)
                if (pending.size < minBatch) {
                    DailyDeckManager.loadOrCreateToday(db)
                    return Result.success(workDataOf(KEY_ADDED to 0, KEY_BOOSTED to 0, KEY_CLEANED to cleanedNoise))
                }

                // 3) Cluster repeated utterances so frequently spoken ideas come FIRST!
                val clusters = UtteranceFilter.clusterByRepetition(pending).take(MAX_CLUSTERS_PER_RUN)
                val coach = Coach(applicationContext, settings)
                var done = 0

                for (cluster in clusters) {
                    if (System.currentTimeMillis() >= deadline) break
                    val repeatTag = if (cluster.repeatCount > 1) " (반복 ×${cluster.repeatCount})" else ""
                    _progress.value = PatternProgress(
                        running = true,
                        stage = "패턴 추출 중 (${done + 1}/${clusters.size})$repeatTag",
                        done = done,
                        total = clusters.size,
                        added = added,
                        boosted = boosted,
                        cleanedNoise = cleanedNoise,
                    )
                    val existingPatterns = db.patterns().allOnce()
                    val memberIds = cluster.members.map { it.id }
                    try {
                        val outcome = coach.extractPatternsForCluster(
                            utterance = cluster.representative,
                            existingPatterns = existingPatterns,
                            repeatCount = cluster.repeatCount,
                        )
                        val now = System.currentTimeMillis()
                        db.withTransaction {
                            if (outcome.newPatterns.isNotEmpty()) {
                                added += db.patterns().insertAll(outcome.newPatterns).count { it != -1L }
                            }
                            for (pid in outcome.boostedPatternIds) {
                                db.patterns().boostFrequency(pid, cluster.repeatCount, now)
                                boosted++
                            }
                            if (outcome.hadParseFailure) {
                                db.utterances().incrementAttempts(memberIds)
                            } else {
                                db.utterances().markProcessed(memberIds)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalStateException) {
                        throw e
                    } catch (_: Exception) {
                        db.utterances().incrementAttempts(memberIds)
                    }
                    done++
                }

                // 4) Build/refresh today's 10-pattern deck (0ms) and pre-cache daily Talk topics while LLM is warm!
                _progress.value = PatternProgress(
                    running = true,
                    stage = "오늘의 10패턴·말하기 질문 캐싱 중…",
                    done = done,
                    total = clusters.size,
                    added = added,
                    boosted = boosted,
                    cleanedNoise = cleanedNoise,
                )
                val dailyCards = DailyDeckManager.loadOrCreateToday(db)
                preCacheDailyTopics(db, coach, dailyCards.map { it.pattern }, deadline)

                if (added > 0 || boosted > 0) {
                    StudyNotifications.notifyNewPatterns(
                        context = applicationContext,
                        added = added,
                        boosted = boosted,
                        sample = dailyCards.firstOrNull()?.pattern,
                    )
                }

                db.utterances().prune(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(KEEP_DAYS))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.toString())))
        } finally {
            _progress.value = PatternProgress(running = false)
            LocalLlmEngine.unload()
        }
        return Result.success(
            workDataOf(
                KEY_ADDED to added,
                KEY_BOOSTED to boosted,
                KEY_CLEANED to cleanedNoise,
            ),
        )
    }

    private suspend fun preCacheDailyTopics(
        db: AppDatabase,
        coach: Coach,
        todayPatterns: List<com.jacob.echolingo.data.Pattern>,
        deadline: Long,
    ) {
        if (todayPatterns.isEmpty()) return
        val dateKey = todayKey()
        db.dailyTopics().pruneOld(dateKey)
        val existingCount = db.dailyTopics().countForDate(dateKey)
        val needed = (TARGET_DAILY_TOPICS - existingCount).coerceAtLeast(0)
        repeat(needed) {
            if (System.currentTimeMillis() >= deadline) return
            val picked = todayPatterns.shuffled().take(3)
            runCatching { coach.topic(picked) }.getOrNull()?.let { topic ->
                db.dailyTopics().insert(
                    DailyTopic(
                        dateKey = dateKey,
                        questionEn = topic.questionEn,
                        questionKo = topic.questionKo,
                        patternIdsJson = picked.map { it.id }.toIdJson(),
                    ),
                )
            }
        }
    }

    companion object {
        const val KEY_ADDED = "added"
        const val KEY_BOOSTED = "boosted"
        const val KEY_CLEANED = "cleaned"
        const val KEY_ERROR = "error"
        const val NOW_WORK = "patterns-now"
        private const val KEY_FORCE = "force"
        private const val MAX_CLUSTERS_PER_RUN = 10
        private const val TARGET_DAILY_TOPICS = 2
        private const val MAX_RUN_MS = 4 * 60_000L
        private const val MIN_BATCH = 3
        private const val KEEP_DAYS = 14L

        private val runLock = Mutex()
        private val _progress = MutableStateFlow(PatternProgress())
        val progress: StateFlow<PatternProgress> = _progress

        suspend fun purgeNoise(context: Context): Int = runLock.withLock {
            purgeNoiseLocked(AppDatabase.get(context))
        }

        private suspend fun purgeNoiseLocked(db: AppDatabase): Int {
            val all = db.utterances().allUnprocessed()
            val noiseIds = all.filterNot { UtteranceFilter.isMeaningful(it.text) }.map { it.id }
            if (noiseIds.isNotEmpty()) {
                db.utterances().deleteByIds(noiseIds)
            }
            return noiseIds.size
        }

        fun schedule(context: Context) {
            val settings = Settings(context)
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresCharging(settings.localChargingOnly)
                .build()
            val request = PeriodicWorkRequestBuilder<PatternWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("patterns", ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<PatternWorker>()
                .setInputData(workDataOf(KEY_FORCE to true))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(NOW_WORK, ExistingWorkPolicy.KEEP, request)
        }
    }
}
