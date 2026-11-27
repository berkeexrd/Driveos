package com.driveos.core.data.repository

import com.driveos.core.data.db.DestinationDao
import com.driveos.core.data.db.toDomain
import com.driveos.core.data.db.toEntity
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class DestinationRepositoryImpl @Inject constructor(
    private val dao: DestinationDao,
    private val clock: DriveClock,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
) : DestinationRepository {

    override val home: Flow<Destination?> =
        dao.observeSingleByKind(DestinationKind.HOME.name)
            .map { it?.toDomain() }
            .distinctUntilChanged()

    override val work: Flow<Destination?> =
        dao.observeSingleByKind(DestinationKind.WORK.name)
            .map { it?.toDomain() }
            .distinctUntilChanged()

    override val favorites: Flow<List<Destination>> =
        dao.observeByKind(DestinationKind.FAVORITE.name)
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()

    override val recents: Flow<List<Destination>> =
        dao.observeByKind(DestinationKind.RECENT.name)
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()

    override suspend fun save(destination: Destination) = withContext(ioDispatcher) {
        dao.saveDestination(destination.toEntity(lastUsedEpochMs = clock.nowEpochMs()))
    }

    override suspend fun recordRecent(destination: Destination) = withContext(ioDispatcher) {
        val recentId = if (destination.kind == DestinationKind.RECENT) {
            destination.id
        } else {
            "recent:${destination.id}"
        }
        val recentDest = destination.copy(id = recentId, kind = DestinationKind.RECENT)
        dao.recordRecent(recentDest.toEntity(lastUsedEpochMs = clock.nowEpochMs()))
    }

    override suspend fun remove(destinationId: String) = withContext(ioDispatcher) {
        dao.deleteById(destinationId)
    }

    override suspend fun all(): List<Destination> = withContext(ioDispatcher) {
        dao.getAll().map { it.toDomain() }
    }

    override suspend fun replaceAll(destinations: List<Destination>, merge: Boolean) = withContext(ioDispatcher) {
        val baseTime = clock.nowEpochMs()
        val entities = destinations.mapIndexed { idx, dest ->
            dest.toEntity(lastUsedEpochMs = baseTime - idx)
        }
        dao.replaceAllDestinations(entities, merge = merge)
    }
}
