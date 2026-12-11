package ai.opencode.mobilepro.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "sessions", primaryKeys = ["id", "serverId"])
data class CachedSession(
    val id: String,
    val title: String,
    val parentID: String?,
    val directory: String?,
    val timeUpdated: Long,
    val archived: Boolean,
    val cost: Double,
    val tokensInput: Long,
    val tokensOutput: Long,
    val serverId: String
)

@Entity(tableName = "messages")
data class CachedMessage(
    @PrimaryKey val id: String,
    val sessionID: String,
    val role: String,
    val text: String,
    val timeCreated: Long,
    val serverId: String
)

@Entity(tableName = "parts")
data class CachedPart(
    @PrimaryKey val id: String,
    val messageID: String,
    val type: String,
    val textSummary: String?,
    val tool: String?,
    val state: String?,
    val serverId: String
)

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions WHERE serverId = :serverId ORDER BY timeUpdated DESC")
    fun sessions(serverId: String): Flow<List<CachedSession>>

    @Query("SELECT * FROM sessions WHERE serverId = :serverId ORDER BY timeUpdated DESC")
    fun getSessions(serverId: String): Flow<List<CachedSession>>

    @Query("SELECT * FROM sessions ORDER BY timeUpdated DESC")
    fun allSessions(): Flow<List<CachedSession>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSessions(sessions: List<CachedSession>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: CachedSession)

    @Query("DELETE FROM sessions WHERE serverId = :serverId AND id = :id")
    suspend fun delete(serverId: String, id: String)

    @Query("DELETE FROM sessions WHERE serverId = :serverId")
    suspend fun clear(serverId: String)

    @Query("DELETE FROM sessions")
    suspend fun clearAll()
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE sessionID = :sessionID AND serverId = :serverId ORDER BY timeCreated ASC")
    fun messages(sessionID: String, serverId: String): Flow<List<CachedMessage>>

    @Query("SELECT * FROM messages WHERE sessionID = :sessionID AND serverId = :serverId ORDER BY timeCreated ASC")
    fun getMessages(sessionID: String, serverId: String): Flow<List<CachedMessage>>

    @Query("SELECT * FROM messages WHERE sessionID = :sessionID ORDER BY timeCreated ASC")
    fun messagesForSession(sessionID: String): Flow<List<CachedMessage>>

    @Query("SELECT * FROM messages WHERE sessionID = :sessionID AND serverId = :serverId ORDER BY timeCreated ASC LIMIT :limit OFFSET :offset")
    fun messagesPaged(sessionID: String, limit: Int, offset: Int, serverId: String): Flow<List<CachedMessage>>

    @Query("SELECT * FROM messages WHERE sessionID = :sessionID ORDER BY timeCreated ASC LIMIT :limit OFFSET :offset")
    fun messagesPaged(sessionID: String, limit: Int, offset: Int): Flow<List<CachedMessage>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessages(messages: List<CachedMessage>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: CachedMessage)

    @Query("DELETE FROM messages WHERE sessionID = :sessionID AND serverId = :serverId")
    suspend fun clear(sessionID: String, serverId: String)

    @Query("DELETE FROM messages WHERE sessionID = :sessionID")
    suspend fun clearSession(sessionID: String)
}

@Dao
interface PartDao {
    @Query("SELECT * FROM parts WHERE messageID = :messageID AND serverId = :serverId")
    fun parts(messageID: String, serverId: String): Flow<List<CachedPart>>

    @Query("SELECT * FROM parts WHERE messageID = :messageID AND serverId = :serverId")
    fun getParts(messageID: String, serverId: String): Flow<List<CachedPart>>

    @Query("SELECT * FROM parts WHERE messageID = :messageID")
    fun partsForMessage(messageID: String): Flow<List<CachedPart>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertParts(parts: List<CachedPart>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPart(part: CachedPart)

    @Query("DELETE FROM parts WHERE messageID = :messageID AND serverId = :serverId")
    suspend fun clear(messageID: String, serverId: String)

    @Query("DELETE FROM parts WHERE messageID = :messageID")
    suspend fun clearMessage(messageID: String)
}

@Database(entities = [CachedSession::class, CachedMessage::class, CachedPart::class], version = 1, exportSchema = false)
abstract class OpenCodeDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun messageDao(): MessageDao
    abstract fun partDao(): PartDao
}

object DatabaseFactory {
    private var instance: OpenCodeDatabase? = null

    fun create(ctx: Context): OpenCodeDatabase {
        return instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(ctx, OpenCodeDatabase::class.java, "opencode-cache.db")
                .allowMainThreadQueries()
                .build()
                .also { instance = it }
        }
    }

    fun resetForTest() {
        synchronized(this) { instance?.close(); instance = null }
    }
}
