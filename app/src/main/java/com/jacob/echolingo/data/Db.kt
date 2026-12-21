package com.jacob.echolingo.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

object Source {
    const val ME = "me"
    const val OTHER = "other"
    const val MEDIA = "media"
    const val LECTURE = "lecture"
}

/** One transcribed speech segment. The audio itself is never stored. */
@Entity(
    tableName = "utterances",
    indices = [
        Index(value = ["processed", "createdAt"]),
        Index(value = ["createdAt"]),
    ],
)
data class Utterance(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val source: String,
    val lang: String,
    val createdAt: Long,
    val processed: Boolean = false,
    val attempts: Int = 0,
)

@Entity(
    tableName = "patterns",
    indices = [
        Index(value = ["template"], unique = true),
        Index(value = ["dueAt"]),
        Index(value = ["createdAt"]),
        Index(value = ["frequency"]),
    ],
)
data class Pattern(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val template: String,
    val meaningKo: String,
    val originKo: String,
    val originEn: String,
    val examplesJson: String,
    val createdAt: Long,
    val dueAt: Long,
    val intervalDays: Double = 0.0,
    val ease: Double = 2.5,
    val reps: Int = 0,
    val lapses: Int = 0,
    /** How many times the user repeated this expression (higher = focus more!). */
    val frequency: Int = 1,
    /** Common Konglish / literal Korean-to-English mistake learners frequently make. */
    val commonMistakeEn: String = "",
    /** 1-minute Korean mini-lecture note explaining why Koreans get tripped up and the native principle. */
    val lectureNoteKo: String = "",
    /** Trap category tag (e.g., 직역 함정, 어순 전환, 시제·조동사, 전치사·동사, 긴 문장 연결). */
    val trapCategory: String = "",
)

/** Pre-cached daily 10-pattern practice deck so Study/Review loads in 0ms and can be drilled repeatedly. */
@Entity(
    tableName = "daily_deck",
    primaryKeys = ["dateKey", "patternId"],
    indices = [Index(value = ["dateKey", "slotIndex"])],
)
data class DailyDeckEntry(
    val dateKey: String,
    val patternId: Long,
    val slotIndex: Int,
    val practiceCount: Int = 0,
)

/** Pre-cached free-talk prompts generated in background while local LLM is warm (0ms load in TalkScreen). */
@Entity(
    tableName = "daily_topics",
    indices = [Index(value = ["dateKey"])],
)
data class DailyTopic(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dateKey: String,
    val questionEn: String,
    val questionKo: String,
    val patternIdsJson: String,
    val usedCount: Int = 0,
)

data class Example(val en: String, val ko: String)

fun todayKey(): String = LocalDate.now().toString()

fun Pattern.examples(): List<Example> = runCatching {
    parseExamples(JSONArray(examplesJson))
}.getOrDefault(emptyList())

fun parseExamples(a: JSONArray): List<Example> = buildList {
    for (i in 0 until a.length()) {
        val o = a.optJSONObject(i) ?: continue
        val en = o.optString("en").trim()
        val ko = o.optString("ko").trim()
        if (en.isNotBlank()) add(Example(en, ko))
    }
}

fun normalizeTemplate(template: String): String = template
    .trim()
    .lowercase()
    .replace(Regex("\\s+"), " ")
    .trimEnd('.', '!', '?')

fun List<Example>.toJson(): String = JSONArray().also { arr ->
    forEach { arr.put(JSONObject().put("en", it.en).put("ko", it.ko)) }
}.toString()

fun List<Long>.toIdJson(): String = JSONArray().also { arr -> forEach { arr.put(it) } }.toString()

fun parseIdJson(raw: String): List<Long> = runCatching {
    val arr = JSONArray(raw)
    List(arr.length()) { arr.optLong(it, -1L) }.filter { it > 0L }
}.getOrDefault(emptyList())

@Dao
interface UtteranceDao {
    @Insert
    suspend fun insert(u: Utterance): Long

    @Query(
        """
        SELECT * FROM utterances
        WHERE processed = 0 AND attempts < 3
          AND (:includeMedia = 1 OR source != 'media')
        ORDER BY CASE WHEN source = 'lecture' THEN 0 WHEN source = 'me' THEN 1 WHEN source = 'other' THEN 2 ELSE 3 END, createdAt ASC
        LIMIT :limit
        """,
    )
    suspend fun unprocessed(limit: Int, includeMedia: Boolean = true): List<Utterance>

    @Query("SELECT * FROM utterances WHERE processed = 0")
    suspend fun allUnprocessed(): List<Utterance>

    @Query("SELECT COUNT(*) FROM utterances WHERE processed = 0 AND attempts < 3")
    fun unprocessedCount(): Flow<Int>

    @Query(
        """
        SELECT COUNT(*) FROM utterances
        WHERE processed = 0 AND attempts < 3
          AND (:includeMedia = 1 OR source != 'media')
        """,
    )
    suspend fun unprocessedCountNow(includeMedia: Boolean = true): Int

    @Query("UPDATE utterances SET processed = 1 WHERE id IN (:ids)")
    suspend fun markProcessed(ids: List<Long>)

    @Query("UPDATE utterances SET attempts = attempts + 1 WHERE id IN (:ids)")
    suspend fun incrementAttempts(ids: List<Long>)

    @Query("DELETE FROM utterances WHERE (processed = 1 OR attempts >= 3) AND createdAt < :before")
    suspend fun prune(before: Long)

    @Query("SELECT * FROM utterances ORDER BY createdAt DESC LIMIT 100")
    fun recent(): Flow<List<Utterance>>

    @Query("SELECT * FROM utterances ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentOnce(limit: Int = 50): List<Utterance>

    @Query("SELECT COUNT(*) FROM utterances")
    fun totalCount(): Flow<Int>

    @Query("UPDATE utterances SET text = :text WHERE id = :id")
    suspend fun updateText(id: Long, text: String)

    @Query("UPDATE utterances SET text = :text, processed = 0, attempts = 0 WHERE id = :id")
    suspend fun updateTextAndRequeue(id: Long, text: String)

    @Query("DELETE FROM utterances WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM utterances WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM utterances WHERE processed = 0")
    suspend fun deleteAllUnprocessed(): Int

    @Query("DELETE FROM utterances")
    suspend fun deleteAll(): Int
}

@Dao
interface PatternDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(patterns: List<Pattern>): List<Long>

    @Update
    suspend fun update(p: Pattern)

    @Delete
    suspend fun delete(p: Pattern)

    @Query("DELETE FROM patterns")
    suspend fun deleteAll(): Int

    @Query("SELECT * FROM patterns ORDER BY frequency DESC, createdAt DESC")
    fun all(): Flow<List<Pattern>>

    @Query("SELECT * FROM patterns ORDER BY frequency DESC, createdAt DESC")
    suspend fun allOnce(): List<Pattern>

    @Query("SELECT * FROM patterns WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<Pattern>

    @Query("SELECT * FROM patterns WHERE dueAt <= :now ORDER BY frequency DESC, dueAt ASC LIMIT :limit")
    suspend fun dueNow(now: Long, limit: Int = 30): List<Pattern>

    @Query("SELECT COUNT(*) FROM patterns WHERE dueAt <= :now")
    suspend fun dueCount(now: Long): Int

    @Query("SELECT template FROM patterns ORDER BY createdAt DESC")
    suspend fun templates(): List<String>

    @Query("UPDATE patterns SET frequency = frequency + :delta, dueAt = MIN(dueAt, :now) WHERE id = :id")
    suspend fun boostFrequency(id: Long, delta: Int, now: Long)

    @Query("SELECT * FROM patterns WHERE reps > 0 ORDER BY frequency DESC, RANDOM() LIMIT :n")
    suspend fun randomLearned(n: Int): List<Pattern>

    @Query("SELECT * FROM patterns ORDER BY frequency DESC, RANDOM() LIMIT :n")
    suspend fun random(n: Int): List<Pattern>
}

@Dao
interface DailyDeckDao {
    @Query("SELECT * FROM daily_deck WHERE dateKey = :dateKey ORDER BY slotIndex ASC")
    suspend fun entriesForDate(dateKey: String): List<DailyDeckEntry>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entries: List<DailyDeckEntry>)

    @Query("UPDATE daily_deck SET practiceCount = practiceCount + 1 WHERE dateKey = :dateKey AND patternId = :patternId")
    suspend fun incrementPractice(dateKey: String, patternId: Long)

    @Query("DELETE FROM daily_deck WHERE dateKey != :keepDateKey")
    suspend fun pruneOld(keepDateKey: String)

    @Query("DELETE FROM daily_deck WHERE dateKey = :dateKey")
    suspend fun clearDate(dateKey: String)

    @Query("DELETE FROM daily_deck")
    suspend fun clearAll()
}

@Dao
interface DailyTopicDao {
    @Query("SELECT * FROM daily_topics WHERE dateKey = :dateKey ORDER BY usedCount ASC, id ASC")
    suspend fun topicsForDate(dateKey: String): List<DailyTopic>

    @Query("SELECT COUNT(*) FROM daily_topics WHERE dateKey = :dateKey")
    suspend fun countForDate(dateKey: String): Int

    @Insert
    suspend fun insert(topic: DailyTopic): Long

    @Query("UPDATE daily_topics SET usedCount = usedCount + 1 WHERE id = :id")
    suspend fun markUsed(id: Long)

    @Query("DELETE FROM daily_topics WHERE dateKey != :keepDateKey")
    suspend fun pruneOld(keepDateKey: String)

    @Query("DELETE FROM daily_topics")
    suspend fun clearAll()
}

/** Ensures today's 10-pattern practice deck is cached in DB (0ms load on ReviewScreen). */
object DailyDeckManager {
    const val DAILY_LIMIT = 10

    data class DailyCard(
        val pattern: Pattern,
        val practiceCount: Int,
    )

    suspend fun loadOrCreateToday(db: AppDatabase, forceRefresh: Boolean = false): List<DailyCard> {
        val dateKey = todayKey()
        if (forceRefresh) {
            db.dailyDeck().clearDate(dateKey)
        }
        db.dailyDeck().pruneOld(dateKey)

        var entries = db.dailyDeck().entriesForDate(dateKey)
        val existingById = if (entries.isNotEmpty()) {
            db.patterns().byIds(entries.map { it.patternId }).associateBy { it.id }
        } else {
            emptyMap()
        }

        // Fill up to DAILY_LIMIT if deck is empty or new patterns were added today.
        val validEntries = entries.filter { it.patternId in existingById }
        if (validEntries.size < DAILY_LIMIT) {
            val all = db.patterns().allOnce()
            if (all.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val alreadyIds = validEntries.mapTo(HashSet()) { it.patternId }
                val candidates = all
                    .filter { it.id !in alreadyIds }
                    .sortedWith(
                        // 1) Repeated expressions (frequency desc) that aren't mastered yet
                        // 2) Due now first
                        // 3) Fewer reps first
                        compareByDescending<Pattern> { it.frequency }
                            .thenBy { if (it.dueAt <= now) 0 else 1 }
                            .thenBy { it.reps }
                            .thenByDescending { it.createdAt },
                    )
                    .take(DAILY_LIMIT - validEntries.size)

                var nextSlot = (validEntries.maxOfOrNull { it.slotIndex } ?: -1) + 1
                val newEntries = candidates.map { p ->
                    DailyDeckEntry(dateKey = dateKey, patternId = p.id, slotIndex = nextSlot++)
                }
                if (newEntries.isNotEmpty()) {
                    db.dailyDeck().insertAll(newEntries)
                    entries = db.dailyDeck().entriesForDate(dateKey)
                }
            }
        }

        if (entries.isEmpty()) return emptyList()
        val patternMap = db.patterns().byIds(entries.map { it.patternId }).associateBy { it.id }
        return entries.mapNotNull { e ->
            patternMap[e.patternId]?.let { DailyCard(it, e.practiceCount) }
        }
    }

    suspend fun recordPractice(db: AppDatabase, patternId: Long) {
        db.dailyDeck().incrementPractice(todayKey(), patternId)
    }
}

@Database(
    entities = [Utterance::class, Pattern::class, DailyDeckEntry::class, DailyTopic::class],
    version = 4,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun utterances(): UtteranceDao
    abstract fun patterns(): PatternDao
    abstract fun dailyDeck(): DailyDeckDao
    abstract fun dailyTopics(): DailyTopicDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE utterances ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_utterances_processed_createdAt ON utterances (processed, createdAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_utterances_createdAt ON utterances (createdAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_patterns_dueAt ON patterns (dueAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_patterns_createdAt ON patterns (createdAt)")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patterns ADD COLUMN frequency INTEGER NOT NULL DEFAULT 1")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_patterns_frequency ON patterns (frequency)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS daily_deck (
                        dateKey TEXT NOT NULL,
                        patternId INTEGER NOT NULL,
                        slotIndex INTEGER NOT NULL,
                        practiceCount INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(dateKey, patternId)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_daily_deck_dateKey_slotIndex ON daily_deck (dateKey, slotIndex)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS daily_topics (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        dateKey TEXT NOT NULL,
                        questionEn TEXT NOT NULL,
                        questionKo TEXT NOT NULL,
                        patternIdsJson TEXT NOT NULL,
                        usedCount INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_daily_topics_dateKey ON daily_topics (dateKey)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patterns ADD COLUMN commonMistakeEn TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE patterns ADD COLUMN lectureNoteKo TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE patterns ADD COLUMN trapCategory TEXT NOT NULL DEFAULT ''")
            }
        }

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "echolingo.db",
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
                .also { instance = it }
        }
    }
}
