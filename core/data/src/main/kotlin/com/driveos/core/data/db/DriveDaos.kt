package com.driveos.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.driveos.core.model.DestinationKind
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM driver_profiles ORDER BY createdAtEpochMs ASC, id ASC")
    fun observeAll(): Flow<List<DriverProfileEntity>>

    @Query("SELECT * FROM driver_profiles ORDER BY createdAtEpochMs ASC, id ASC")
    suspend fun getAll(): List<DriverProfileEntity>

    @Query("SELECT * FROM driver_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DriverProfileEntity?

    @Query("SELECT COUNT(*) FROM driver_profiles")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: DriverProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(profiles: List<DriverProfileEntity>)

    @Query("DELETE FROM driver_profiles WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM driver_profiles")
    suspend fun deleteAll()

    @Transaction
    suspend fun replaceAll(profiles: List<DriverProfileEntity>) {
        deleteAll()
        upsertAll(profiles)
    }
}

@Dao
interface DestinationDao {
    @Query("SELECT * FROM destinations WHERE kind = :kind ORDER BY lastUsedEpochMs DESC LIMIT 1")
    fun observeSingleByKind(kind: String): Flow<DestinationEntity?>

    @Query("SELECT * FROM destinations WHERE kind = :kind ORDER BY lastUsedEpochMs DESC")
    fun observeByKind(kind: String): Flow<List<DestinationEntity>>

    @Query("SELECT * FROM destinations ORDER BY lastUsedEpochMs DESC")
    suspend fun getAll(): List<DestinationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(destination: DestinationEntity)

    @Query("DELETE FROM destinations WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM destinations WHERE kind = :kind")
    suspend fun deleteByKind(kind: String)

    @Query("DELETE FROM destinations")
    suspend fun deleteAll()

    @Query(
        """
        DELETE FROM destinations
        WHERE kind = :recentKind
        AND id NOT IN (
            SELECT id FROM destinations
            WHERE kind = :recentKind
            ORDER BY lastUsedEpochMs DESC
            LIMIT :maxCount
        )
        """,
    )
    suspend fun trimRecents(recentKind: String = DestinationKind.RECENT.name, maxCount: Int = MAX_RECENTS)

    @Transaction
    suspend fun saveDestination(entity: DestinationEntity) {
        if (entity.kind == DestinationKind.HOME.name || entity.kind == DestinationKind.WORK.name) {
            deleteByKind(entity.kind)
        }
        upsert(entity)
    }

    @Transaction
    suspend fun recordRecent(entity: DestinationEntity, maxRecents: Int = MAX_RECENTS) {
        upsert(entity)
        trimRecents(DestinationKind.RECENT.name, maxRecents)
    }

    @Transaction
    suspend fun replaceAllDestinations(entities: List<DestinationEntity>, merge: Boolean) {
        if (!merge) {
            deleteAll()
        }
        entities.forEach { saveDestination(it) }
        trimRecents(DestinationKind.RECENT.name, MAX_RECENTS)
    }

    companion object {
        const val MAX_RECENTS = 20
    }
}
