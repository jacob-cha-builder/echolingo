package com.jacob.echolingo.study

import com.jacob.echolingo.data.Pattern

enum class Grade(val label: String) { AGAIN("다시"), HARD("어려움"), GOOD("좋음"), EASY("쉬움") }

private const val DAY_MS = 86_400_000L

// SM-2 style scheduling: ease grows with good recalls, AGAIN resets the card to 10 minutes.
fun Pattern.review(grade: Grade, now: Long = System.currentTimeMillis()): Pattern {
    if (grade == Grade.AGAIN) {
        return copy(
            reps = 0,
            lapses = lapses + 1,
            ease = (ease - 0.2).coerceAtLeast(1.3),
            intervalDays = 0.0,
            dueAt = now + 10 * 60_000L,
        )
    }
    val newEase = (ease + when (grade) {
        Grade.HARD -> -0.15
        Grade.EASY -> 0.15
        else -> 0.0
    }).coerceAtLeast(1.3)
    val interval = when (reps) {
        0 -> if (grade == Grade.EASY) 3.0 else 1.0
        1 -> if (grade == Grade.HARD) 2.0 else 4.0
        else -> intervalDays * newEase * when (grade) {
            Grade.HARD -> 0.6
            Grade.EASY -> 1.3
            else -> 1.0
        }
    }
    return copy(reps = reps + 1, ease = newEase, intervalDays = interval, dueAt = now + (interval * DAY_MS).toLong())
}
