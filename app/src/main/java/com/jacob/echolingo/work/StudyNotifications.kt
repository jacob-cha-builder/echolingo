package com.jacob.echolingo.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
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
import com.jacob.echolingo.data.examples
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.TimeUnit

object StudyNotifications {
    private const val CHANNEL_ID = "study_alerts"
    private const val NOTIF_NEW_PATTERNS = 201
    private const val NOTIF_DAILY_QUIZ = 202

    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return true
    }

    private fun ensureChannel(context: Context): NotificationManager {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "학습 · 새 패턴 알림", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "새로 정제된 영어 패턴 도착 및 오늘의 1분 복습 퀴즈 알림"
            },
        )
        return nm
    }

    private fun openReviewPendingIntent(context: Context, reqCode: Int): PendingIntent {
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
        val sampleKo = sample?.examples()?.firstOrNull()?.ko?.ifBlank { sample.originKo }
            ?: sample?.originKo.orEmpty()
        val body = if (sample != null && sampleKo.isNotBlank()) {
            "이 말을 영어로? \"$sampleKo\"\n💡 힌트: ${sample.template}"
        } else {
            "오늘의 10패턴이 업데이트됐어요. 지금 1분만 연습해 보세요!"
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_echolingo)
            .setContentTitle(title)
            .setContentText(if (sampleKo.isNotBlank()) "이 말을 영어로? \"$sampleKo\"" else body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(0, "바로 연습하기", openPi)
            .build()
        nm.notify(NOTIF_NEW_PATTERNS, notif)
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
        val sampleKo = sample?.examples()?.firstOrNull()?.ko?.ifBlank { sample.originKo }
            ?: sample?.originKo.orEmpty()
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

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_echolingo)
            .setContentTitle(title)
            .setContentText(shortText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expanded))
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(0, "바로 연습하기", openPi)
            .build()
        nm.notify(NOTIF_DAILY_QUIZ, notif)
        return true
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
