package com.motionscout.gallery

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

/**
 * Phase 7 (D-050): one captured object of the SeenGallery, as Room keeps it. Positions are in the work frame's
 * normalised units (0–1) at the time [lastTimeNs] (elapsedRealtime clock); after an app restart they no longer line up
 * with the camera (SeenGallery treats them as unknown then).
 */
@Entity(tableName = "seen")
data class SeenEntity(
    @PrimaryKey val key: String,
    val session: Long,
    val trackId: Int,
    val family: String,
    val cls: String,
    /** L2-normalised embedding, little-endian float32. */
    val embedding: ByteArray,
    val samples: Int,
    val cx: Double, val cy: Double, val w: Double, val h: Double,
    val vx: Double, val vy: Double,
    val lastTimeNs: Long,
    val capturedFile: String?,
    val capturedWallMs: Long,
) {
    override fun equals(other: Any?) = other is SeenEntity && other.key == key && other.embedding.contentEquals(embedding) && other.lastTimeNs == lastTimeNs
    override fun hashCode() = key.hashCode()
}

@Dao
interface SeenDao {
    @Query("SELECT * FROM seen WHERE session = :session")
    fun bySession(session: Long): List<SeenEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(e: SeenEntity)

    @Query("DELETE FROM seen WHERE session = :session")
    fun clearSession(session: Long): Int

    @Query("SELECT COUNT(*) FROM seen")
    fun count(): Int
}

@Database(entities = [SeenEntity::class], version = 1, exportSchema = true)
abstract class SeenDatabase : RoomDatabase() {
    abstract fun seen(): SeenDao

    companion object {
        const val NAME = "seen_gallery.db"
        fun open(context: Context): SeenDatabase = Room.databaseBuilder(context.applicationContext, SeenDatabase::class.java, NAME).build()
    }
}
