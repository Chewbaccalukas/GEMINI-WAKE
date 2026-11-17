package com.example.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.model.ChatCacheEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for the SQLite Disk Cache (`chat_cache_messages`) in [GemiLocalDatabase].
 * Supports `suspend` insert, delete, keyset/OFFSET paginated fetch queries, and background
 * Chrome sync relay state updates while retaining synced rows for offline pagination.
 */
@Dao
interface GemiChatCacheDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCachedMessage(entity: ChatCacheEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCachedMessages(entities: List<ChatCacheEntity>): List<Long>

    @Delete
    suspend fun deleteCachedMessage(entity: ChatCacheEntity)

    @Query("DELETE FROM chat_cache_messages WHERE id = :id")
    suspend fun deleteCachedMessageById(id: Long)

    @Query("DELETE FROM chat_cache_messages WHERE chatId = :chatId")
    suspend fun deleteCachedMessagesForChat(chatId: Long)

    @Query("DELETE FROM chat_cache_messages")
    suspend fun clearAllCachedMessages()

    @Query(
        """
        SELECT * FROM chat_cache_messages
        WHERE chatId = :chatId
        ORDER BY timestamp DESC, id DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getPaginatedCachedMessages(
        chatId: Long,
        limit: Int = 30,
        offset: Int = 0
    ): List<ChatCacheEntity>

    @Query(
        """
        SELECT * FROM chat_cache_messages
        WHERE chatId = :chatId AND timestamp < :beforeTimestamp
        ORDER BY timestamp DESC, id DESC
        LIMIT :limit
        """
    )
    suspend fun getCachedMessagesBeforeTimestamp(
        chatId: Long,
        beforeTimestamp: Long,
        limit: Int = 30
    ): List<ChatCacheEntity>

    @Query(
        """
        SELECT * FROM chat_cache_messages
        WHERE chatId = :chatId
        ORDER BY timestamp ASC, id ASC
        """
    )
    fun observeCachedMessagesForChat(chatId: Long): Flow<List<ChatCacheEntity>>

    @Query(
        """
        SELECT * FROM chat_cache_messages
        WHERE isSynced = 0
        ORDER BY timestamp ASC, id ASC
        LIMIT :limit
        """
    )
    suspend fun getUnsyncedCachedMessages(limit: Int = 50): List<ChatCacheEntity>

    @Query(
        """
        UPDATE chat_cache_messages
        SET isSynced = 1, syncedAt = :syncedAt, relayAttemptCount = relayAttemptCount + 1
        WHERE id IN (:ids)
        """
    )
    suspend fun markCachedMessagesSynced(
        ids: List<Long>,
        syncedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE chat_cache_messages
        SET relayAttemptCount = relayAttemptCount + 1
        WHERE id IN (:ids)
        """
    )
    suspend fun incrementRelayAttemptCount(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM chat_cache_messages WHERE chatId = :chatId")
    suspend fun getCachedMessageCountForChat(chatId: Long): Int

    @Query("SELECT COUNT(*) FROM chat_cache_messages WHERE isSynced = 0")
    suspend fun getUnsyncedCachedMessageCount(): Int
}

/**
 * Lightweight SQLite Disk Cache Room database (`GemiLocalDatabase`) storing messages
 * evicted from the 30-message active RAM window (`ChatCacheEntity`, including multimodal
 * audio/image URI references) for offline pagination and background Chrome relay sync.
 */
@Database(
    entities = [ChatCacheEntity::class],
    version = 1,
    exportSchema = false
)
abstract class GemiLocalDatabase : RoomDatabase() {

    abstract fun chatDao(): GemiChatCacheDao

    companion object {
        const val DATABASE_NAME = "gemi_local_cache_database"

        @Volatile
        private var INSTANCE: GemiLocalDatabase? = null

        fun getDatabase(context: Context): GemiLocalDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GemiLocalDatabase::class.java,
                    DATABASE_NAME
                )
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        fun buildInMemory(
            context: Context,
            allowMainThreadQueries: Boolean = true
        ): GemiLocalDatabase {
            val builder = Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                GemiLocalDatabase::class.java
            )
            if (allowMainThreadQueries) {
                builder.allowMainThreadQueries()
            }
            return builder.build().also { INSTANCE = it }
        }

        fun clearInstanceForTesting() {
            synchronized(this) {
                runCatching { INSTANCE?.close() }
                INSTANCE = null
            }
        }
    }
}
