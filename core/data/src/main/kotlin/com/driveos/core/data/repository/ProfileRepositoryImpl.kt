package com.driveos.core.data.repository

import androidx.datastore.core.DataStore
import com.driveos.core.data.applyActiveProfileCache
import com.driveos.core.data.db.ProfileDao
import com.driveos.core.data.db.toDomain
import com.driveos.core.data.db.toEntity
import com.driveos.core.data.proto.AppSettingsProto
import com.driveos.core.data.toDomainAppSettings
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.DriverProfile
import com.driveos.core.model.ImportMode
import com.driveos.core.model.ImportSummary
import com.driveos.core.model.ProfileBackup
import com.driveos.core.model.ProfileBackupCodec
import com.driveos.core.model.ProfileRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class ProfileRepositoryImpl @Inject constructor(
    private val profileDao: ProfileDao,
    private val dataStore: DataStore<AppSettingsProto>,
    private val destinationRepository: DestinationRepository,
    private val clock: DriveClock,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val appScope: CoroutineScope,
) : ProfileRepository {

    private val mutex = Mutex()

    private suspend fun ensureDefaultProfileLocked(): List<DriverProfile> {
        val existing = profileDao.getAll().map { it.toDomain() }
        if (existing.isNotEmpty()) return existing
        val defaultProfile = DriverProfile.default(nowEpochMs = clock.nowEpochMs()).normalized()
        profileDao.upsert(defaultProfile.toEntity())
        dataStore.updateData { proto ->
            proto.toBuilder().applyActiveProfileCache(defaultProfile).build()
        }
        return listOf(defaultProfile)
    }

    override val profiles: Flow<List<DriverProfile>> =
        profileDao.observeAll()
            .onStart {
                withContext(ioDispatcher) {
                    mutex.withLock { ensureDefaultProfileLocked() }
                }
            }
            .map { entities ->
                if (entities.isEmpty()) {
                    listOf(DriverProfile.default())
                } else {
                    entities.map { it.toDomain() }
                }
            }
            .distinctUntilChanged()

    override val activeProfile: StateFlow<DriverProfile> =
        combine(
            profiles,
            dataStore.data.map { it.toDomainAppSettings().activeProfileId }.distinctUntilChanged(),
        ) { list, activeId ->
            list.firstOrNull { it.id == activeId } ?: list.firstOrNull() ?: DriverProfile.default()
        }
            .distinctUntilChanged()
            .stateIn(appScope, SharingStarted.WhileSubscribed(5_000L), DriverProfile.default())

    override suspend fun create(name: String, vehicleName: String): DriverProfile = withContext(ioDispatcher) {
        mutex.withLock {
            ensureDefaultProfileLocked()
            val now = clock.nowEpochMs()
            val profile = DriverProfile(
                id = UUID.randomUUID().toString(),
                name = name.trim().ifBlank { "Driver" },
                vehicleName = vehicleName.trim(),
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            ).normalized()
            profileDao.upsert(profile.toEntity())
            profile
        }
    }

    override suspend fun update(profile: DriverProfile) = withContext(ioDispatcher) {
        mutex.withLock {
            ensureDefaultProfileLocked()
            val normalized = profile.normalized().copy(updatedAtEpochMs = clock.nowEpochMs())
            profileDao.upsert(normalized.toEntity())
            val activeId = dataStore.data.first().toDomainAppSettings().activeProfileId
            if (activeId == normalized.id) {
                dataStore.updateData { proto ->
                    proto.toBuilder().applyActiveProfileCache(normalized).build()
                }
            }
        }
    }

    /** Atomically transforms the active profile in Room and mirrors it to Proto DataStore. */
    internal suspend fun updateActive(transform: (DriverProfile) -> DriverProfile): DriverProfile =
        withContext(ioDispatcher) {
            mutex.withLock {
                val all = ensureDefaultProfileLocked()
                val activeId = dataStore.data.first().toDomainAppSettings().activeProfileId
                val current = all.firstOrNull { it.id == activeId } ?: all.first()
                val updated = transform(current).copy(id = current.id, updatedAtEpochMs = clock.nowEpochMs()).normalized()
                profileDao.upsert(updated.toEntity())
                dataStore.updateData { proto ->
                    proto.toBuilder().applyActiveProfileCache(updated).build()
                }
                updated
            }
        }

    override suspend fun delete(profileId: String): Result<Unit> = withContext(ioDispatcher) {
        mutex.withLock {
            val all = ensureDefaultProfileLocked()
            if (all.size <= 1) {
                return@withLock Result.failure(IllegalStateException("Cannot delete the last driver profile"))
            }
            if (all.none { it.id == profileId }) {
                return@withLock Result.success(Unit)
            }
            profileDao.deleteById(profileId)
            val remaining = profileDao.getAll().map { it.toDomain() }
            val activeId = dataStore.data.first().toDomainAppSettings().activeProfileId
            if (activeId == profileId && remaining.isNotEmpty()) {
                val fallback = remaining.first()
                dataStore.updateData { proto ->
                    proto.toBuilder().applyActiveProfileCache(fallback).build()
                }
            }
            Result.success(Unit)
        }
    }

    override suspend fun setActive(profileId: String) = withContext(ioDispatcher) {
        mutex.withLock {
            ensureDefaultProfileLocked()
            val target = profileDao.getById(profileId)?.toDomain() ?: return@withLock
            dataStore.updateData { proto ->
                proto.toBuilder().applyActiveProfileCache(target).build()
            }
        }
    }

    override suspend fun exportJson(): String = withContext(ioDispatcher) {
        mutex.withLock {
            val allProfiles = ensureDefaultProfileLocked()
            val activeId = dataStore.data.first().toDomainAppSettings().activeProfileId
                .takeIf { id -> allProfiles.any { it.id == id } }
                ?: allProfiles.first().id
            val destinations = destinationRepository.all()
            val backup = ProfileBackup(
                schemaVersion = ProfileBackup.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = clock.nowEpochMs(),
                appVersion = APP_VERSION,
                activeProfileId = activeId,
                profiles = allProfiles,
                destinations = destinations,
            )
            ProfileBackupCodec.encode(backup)
        }
    }

    override suspend fun importJson(json: String, mode: ImportMode): Result<ImportSummary> =
        withContext(ioDispatcher) {
            val decoded = ProfileBackupCodec.decode(json)
            val backup = decoded.getOrElse { return@withContext Result.failure(it) }

            mutex.withLock {
                val normalizedProfiles = backup.profiles.map { it.normalized() }
                when (mode) {
                    ImportMode.REPLACE -> {
                        profileDao.replaceAll(normalizedProfiles.map { it.toEntity() })
                        destinationRepository.replaceAll(backup.destinations, merge = false)
                    }
                    ImportMode.MERGE -> {
                        ensureDefaultProfileLocked()
                        profileDao.upsertAll(normalizedProfiles.map { it.toEntity() })
                        destinationRepository.replaceAll(backup.destinations, merge = true)
                    }
                }
                val persisted = profileDao.getAll().map { it.toDomain() }
                val targetActive = backup.activeProfileId?.let { id -> persisted.firstOrNull { it.id == id } }
                    ?: persisted.first()
                dataStore.updateData { proto ->
                    proto.toBuilder().applyActiveProfileCache(targetActive).build()
                }
                Result.success(
                    ImportSummary(
                        profilesImported = normalizedProfiles.size,
                        destinationsImported = backup.destinations.size,
                        activeProfileId = targetActive.id,
                    ),
                )
            }
        }

    companion object {
        private const val APP_VERSION = "1.0.0"
    }
}
