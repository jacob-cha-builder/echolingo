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
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

object Source {
    const val ME = "me"
    const val OTHER = "other"
    const val MEDIA = "media"
}

/** One transcribed speech segment. The audio itself is never stored. */
@Entity(tableName = "utterances")
data class Utterance(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val source: String,
    val lang: String,
    val createdAt: Long,
    val processed: Boolean = false,
)

@Entity(tableName = "patterns", indices = [Index(value = ["template"], unique = true)])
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
)

data class Example(val en: String, val ko: String)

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

@Dao
interface UtteranceDao {
    @Insert
    suspend fun insert(u: Utterance): Long

    @Query("SELECT * FROM utterances WHERE processed = 0 ORDER BY createdAt LIMIT :limit")
    suspend fun unprocessed(limit: Int): List<Utterance>

    @Query("SELECT COUNT(*) FROM utterances WHERE processed = 0")
    fun unprocessedCount(): Flow<Int>

    @Query("UPDATE utterances SET processed = 1 WHERE id IN (:ids)")
    suspend fun markProcessed(ids: List<Long>)

    @Query("DELETE FROM utterances WHERE processed = 1 AND createdAt < :before")
    suspend fun prune(before: Long)

    @Query("SELECT * FROM utterances ORDER BY createdAt DESC LIMIT 100")
    fun recent(): Flow<List<Utterance>>

    @Query("DELETE FROM utterances WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface PatternDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(patterns: List<Pattern>): List<Long>

    @Update
    suspend fun update(p: Pattern)

    @Delete
    suspend fun delete(p: Pattern)

    @Query("SELECT * FROM patterns ORDER BY createdAt DESC")
    fun all(): Flow<List<Pattern>>

    @Query("SELECT * FROM patterns WHERE dueAt <= :now ORDER BY dueAt LIMIT 30")
    suspend fun dueNow(now: Long): List<Pattern>

    @Query("SELECT template FROM patterns ORDER BY createdAt DESC LIMIT 300")
    suspend fun templates(): List<String>

    @Query("SELECT * FROM patterns WHERE reps > 0 ORDER BY RANDOM() LIMIT :n")
    suspend fun randomLearned(n: Int): List<Pattern>

    @Query("SELECT * FROM patterns ORDER BY RANDOM() LIMIT :n")
    suspend fun random(n: Int): List<Pattern>
}

@Database(entities = [Utterance::class, Pattern::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun utterances(): UtteranceDao
    abstract fun patterns(): PatternDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "echolingo.db",
            ).build().also { instance = it }
        }
    }
}
