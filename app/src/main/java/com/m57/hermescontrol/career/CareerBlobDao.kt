package com.m57.hermescontrol.career

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query

/** A null cacheBytes marks durable local state, which is never eligible for pruning. */
@Entity(tableName = "career_blobs")
data class CareerBlob(
    @PrimaryKey val key: String,
    val payload: String,
    val cacheBytes: Int? = null,
    val writtenAt: Long = 0,
)

data class CareerCacheEntry(
    val key: String,
    val cacheBytes: Int,
)

@Dao
interface CareerBlobDao {
    @Query("SELECT payload FROM career_blobs WHERE `key` = :key")
    suspend fun read(key: String): String?

    @Query("SELECT `key` FROM career_blobs WHERE instr(`key`, :prefix) = 1 AND substr(`key`, -6) = '/coach'")
    suspend fun coachKeys(prefix: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun importLegacy(row: CareerBlob)

    @Query(
        "INSERT INTO career_blobs (`key`, payload, cacheBytes, writtenAt) " +
            "VALUES (:key, :payload, :cacheBytes, :writtenAt) " +
            "ON CONFLICT(`key`) DO UPDATE SET payload = excluded.payload, " +
            "cacheBytes = excluded.cacheBytes, writtenAt = excluded.writtenAt " +
            "WHERE payload != excluded.payload",
    )
    suspend fun write(
        key: String,
        payload: String,
        cacheBytes: Int?,
        writtenAt: Long,
    )

    @Query("DELETE FROM career_blobs WHERE `key` IN (:keys)")
    suspend fun remove(keys: List<String>)

    @Query(
        "SELECT `key`, cacheBytes FROM career_blobs WHERE cacheBytes IS NOT NULL ORDER BY writtenAt DESC, `key` DESC",
    )
    suspend fun cacheEntries(): List<CareerCacheEntry>
}
