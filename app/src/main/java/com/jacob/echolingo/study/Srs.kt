package com.jacob.echolingo.study

import com.jacob.echolingo.data.Pattern

enum class Grade(val label: String) { AGAIN("다시"), HARD("어려움"), GOOD("좋음"), EASY("쉬움") }

private const val DAY_MS = 86_400_000L
private const val MAX_INTERVAL_DAYS = 3650.0

// SM-2 style scheduling: monotonic intervals across HARD < GOOD < EASY, capped ease & max interval.
fun Pattern.review(grade: Grade, now: Long = System.currentTimeMillis()): Pattern {
    if (grade == Grade.AGAIN) {
        return copy(
            reps = 0,
            lapses = lapses + 1,
            ease = (ease - 0.2).coerceIn(1.3, 3.0),
            intervalDays = 0.0,
            dueAt = now + 10 * 60_000L,
        )
    }
    val newEase = (ease + when (grade) {
        Grade.HARD -> -0.15
        Grade.EASY -> 0.15
        else -> 0.0
    }).coerceIn(1.3, 3.0)

    val base = intervalDays.coerceAtLeast(1.0)
    val interval = when (reps) {
        0 -> when (grade) {
            Grade.HARD -> 0.5
            Grade.GOOD -> 1.0
            Grade.EASY -> 3.0
            Grade.AGAIN -> 0.0
        }
        1 -> when (grade) {
            Grade.HARD -> 2.0
            Grade.GOOD -> 4.0
            Grade.EASY -> 6.0
            Grade.AGAIN -> 0.0
        }
        else -> when (grade) {
            // Never shrink interval on a passing HARD recall.
            Grade.HARD -> maxOf(base * 1.15, base * newEase * 0.65)
            Grade.GOOD -> base * newEase
            Grade.EASY -> base * newEase * 1.3
            Grade.AGAIN -> 0.0
        }
    }.coerceAtMost(MAX_INTERVAL_DAYS)

    return copy(
        reps = reps + 1,
        ease = newEase,
        intervalDays = interval,
        dueAt = now + (interval * DAY_MS).toLong(),
    )
}
