package com.jacob.echolingo.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jacob.echolingo.MainActivity
import com.jacob.echolingo.R
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.DailyDeckManager
import com.jacob.echolingo.data.Pattern
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.data.UtteranceFilter
import com.jacob.echolingo.data.examples
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.TimeUnit

object StudyNotifications {
    internal const val CHANNEL_ID = "study_alerts"
    internal const val NOTIF_NEW_PATTERNS = 201
    internal const val NOTIF_DAILY_QUIZ = 202
    internal const val KEY_TEXT_REPLY = "key_quiz_reply"
    internal const val EXTRA_NOTIF_ID = "notif_id"
    internal const val EXTRA_PATTERN_ID = "pattern_id"
    internal const val EXTRA_TEMPLATE = "pattern_template"
    internal const val EXTRA_REFERENCE_EN = "reference_en"

    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return true
    }

    internal fun ensureChannel(context: Context): NotificationManager {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "학습 · 새 패턴 알림", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "새로 정제된 영어 패턴 도착 및 오늘의 1분 복습 퀴즈 알림"
            },
        )
        return nm
    }

    internal fun openReviewPendingIntent(context: Context, reqCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_TAB, 0)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun buildDirectReplyAction(
        context: Context,
        notifId: Int,
        pattern: Pattern,
        referenceEn: String,
    ): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("영어로 답해보세요…")
            .build()
        val replyIntent = Intent(context, NotificationReplyReceiver::class.java).apply {
            putExtra(EXTRA_NOTIF_ID, notifId)
            putExtra(EXTRA_PATTERN_ID, pattern.id)
            putExtra(EXTRA_TEMPLATE, pattern.template)
            putExtra(EXTRA_REFERENCE_EN, referenceEn)
        }
        // RemoteInput requires FLAG_MUTABLE on Android 12+ so the OS can attach the user's typed text!
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPi = PendingIntent.getBroadcast(context, notifId + 1000, replyIntent, flags)
        return NotificationCompat.Action.Builder(0, "✏️ 바로 답하기", replyPi)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()
    }

    fun notifyNewPatterns(context: Context, added: Int, boosted: Int, sample: Pattern?) {
        val settings = Settings(context)
        if (!settings.notificationsEnabled || !canPost(context)) return
        if (added <= 0 && boosted <= 0) return

        val nm = ensureChannel(context)
        val openPi = openReviewPendingIntent(context, 101)
        val title = when {
            added > 0 && boosted > 0 -> "🧩 새 영어 패턴 ${added}개 · 반복 강화 ${boosted}개!"
            added > 0 -> "🧩 새 영어 패턴 ${added}개가 준비됐어요!"
            else -> "🔥 자주 쓰는 패턴 ${boosted}개가 강화됐어요!"
        }
        val firstEx = sample?.examples()?.firstOrNull()
        val sampleKo = firstEx?.ko?.ifBlank { sample.originKo } ?: sample?.originKo.orEmpty()
        val sampleEn = firstEx?.en?.ifBlank { sample.originEn } ?: sample?.originEn.orEmpty()
        val body = if (sample != null && sampleKo.isNotBlank()) {
            "이 말을 영어로? \"$sampleKo\"\n💡 힌트: ${sample.template}"
        } else {
            "오늘의 10패턴이 업데이트됐어요. 지금 1분만 연습해 보세요!"
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_echolingo)
            .setContentTitle(title)
            .setContentText(if (sampleKo.isNotBlank()) "이 말을 영어로? \"$sampleKo\"" else body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openPi)
        if (sample != null && sampleEn.isNotBlank()) {
            builder.addAction(buildDirectReplyAction(context, NOTIF_NEW_PATTERNS, sample, sampleEn))
        }
        builder.addAction(0, "앱에서 연습", openPi)
        nm.notify(NOTIF_NEW_PATTERNS, builder.build())
    }

    fun notifyDailyQuiz(context: Context, sample: Pattern?, streakDays: Int, ignoreEnabledFlag: Boolean = false): Boolean {
        val settings = Settings(context)
        if ((!ignoreEnabledFlag && !settings.notificationsEnabled) || !canPost(context)) return false

        val nm = ensureChannel(context)
        val openPi = openReviewPendingIntent(context, 102)
        val title = if (streakDays >= 2) {
            "🔥 ${streakDays}일 연속 유지 · 오늘의 1분 영어 퀴즈"
        } else {
            "🧩 오늘의 1분 영어 패턴 퀴즈"
        }
        val firstEx = sample?.examples()?.firstOrNull()
        val sampleKo = firstEx?.ko?.ifBlank { sample.originKo } ?: sample?.originKo.orEmpty()
        val sampleEn = firstEx?.en?.ifBlank { sample.originEn } ?: sample?.originEn.orEmpty()
        val shortText = if (sampleKo.isNotBlank()) {
            "이 말을 영어로 해보세요: \"$sampleKo\""
        } else {
            "오늘의 10패턴으로 60초 챌린지·블록 조립을 해보세요!"
        }
        val expanded = if (sample != null && sampleKo.isNotBlank()) {
            "$shortText\n💡 패턴 힌트: ${sample.template}"
        } else {
            shortText
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_echolingo)
            .setContentTitle(title)
            .setContentText(shortText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expanded))
            .setAutoCancel(true)
            .setContentIntent(openPi)
        if (sample != null && sampleEn.isNotBlank()) {
            builder.addAction(buildDirectReplyAction(context, NOTIF_DAILY_QUIZ, sample, sampleEn))
        }
        builder.addAction(0, "앱에서 연습", openPi)
        nm.notify(NOTIF_DAILY_QUIZ, builder.build())
        return true
    }
}

/** Handles instant 0ms scoring & XP reward when the learner replies directly inside a top notification. */
class NotificationReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(StudyNotifications.KEY_TEXT_REPLY)
            ?.toString()
            ?.trim()
            .orEmpty()
        if (replyText.isBlank()) return

        val notifId = intent.getIntExtra(StudyNotifications.EXTRA_NOTIF_ID, StudyNotifications.NOTIF_DAILY_QUIZ)
        val patternId = intent.getLongExtra(StudyNotifications.EXTRA_PATTERN_ID, -1L)
        val template = intent.getStringExtra(StudyNotifications.EXTRA_TEMPLATE).orEmpty()
        val referenceEn = intent.getStringExtra(StudyNotifications.EXTRA_REFERENCE_EN).orEmpty()

        val check = UtteranceFilter.quickCheckAnswer(template, referenceEn, replyText)
        val settings = Settings(context)
        val xpGain = if (check.patternMatched) 15 else 8
        settings.awardXp(xpGain)
        val streak = settings.activeStreakDays()

        if (patternId > 0L) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    DailyDeckManager.recordPractice(AppDatabase.get(context), patternId)
                } finally {
                    pending.finish()
                }
            }
        }

        if (!StudyNotifications.canPost(context)) return
        val nm = StudyNotifications.ensureChannel(context)
        val openPi = StudyNotifications.openReviewPendingIntent(context, 103)
        val resultBody = buildString {
            append(check.summary)
            append("\n내 답: \"$replyText\"")
            if (referenceEn.isNotBlank()) append("\n예시: \"$referenceEn\"")
            append("\n⚡ +${xpGain} XP · 🔥 ${streak}일 연속!")
        }
        val updated = NotificationCompat.Builder(context, StudyNotifications.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_echolingo)
            .setContentTitle(if (check.patternMatched) "🎉 알림 퀴즈 정답! (+${xpGain} XP)" else "💡 알림 퀴즈 채점 (+${xpGain} XP)")
            .setContentText(check.summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(resultBody))
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(0, "다음 패턴 연습", openPi)
            .build()
        nm.notify(notifId, updated)
    }
}

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val settings = Settings(applicationContext)
        if (!settings.notificationsEnabled) return Result.success()

        // Only send gentle reminders during daytime hours (09:00 ~ 21:59)
        val hour = LocalTime.now().hour
        if (hour !in 9..21) return Result.success()

        val today = LocalDate.now().toString()
        if (settings.lastReminderDate == today) return Result.success()
        if (settings.todayXp() > 0) return Result.success()

        val db = AppDatabase.get(applicationContext)
        val todayCards = DailyDeckManager.loadOrCreateToday(db)
        val sample = todayCards.randomOrNull()?.pattern ?: return Result.success()
        if (StudyNotifications.notifyDailyQuiz(applicationContext, sample, settings.activeStreakDays())) {
            settings.lastReminderDate = today
        }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<ReminderWorker>(4, TimeUnit.HOURS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("daily-study-reminder", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
