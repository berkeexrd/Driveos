package com.driveos.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.driveos.core.data.db.DriveDatabase
import com.driveos.core.data.repository.DestinationRepositoryImpl
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DriveClock
import com.driveos.core.model.GeoPoint
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DestinationRepositoryTest {

    private lateinit var db: DriveDatabase
    private lateinit var clock: FakeClock
    private val dispatcher = StandardTestDispatcher()
    private lateinit var repo: DestinationRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DriveDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        clock = FakeClock(1_000L)
        repo = DestinationRepositoryImpl(db.destinationDao(), clock, dispatcher)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun homeAndWork_areUnique_replacingPreviousEntry() = runTest(dispatcher) {
        val home1 = Destination("h1", "Old Home", GeoPoint(41.0, 29.0), DestinationKind.HOME)
        val home2 = Destination("h2", "New Home", GeoPoint(41.1, 29.1), DestinationKind.HOME)
        val work1 = Destination("w1", "Office", GeoPoint(41.2, 29.2), DestinationKind.WORK)

        repo.save(home1)
        clock.advance(100)
        repo.save(home2)
        clock.advance(100)
        repo.save(work1)

        repo.home.test {
            assertThat(awaitItem()).isEqualTo(home2)
            cancelAndIgnoreRemainingEvents()
        }
        repo.work.test {
            assertThat(awaitItem()).isEqualTo(work1)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(repo.all().filter { it.kind == DestinationKind.HOME }).containsExactly(home2)
    }

    @Test
    fun recents_areCappedAt20Lru_andDoNotClobberHome() = runTest(dispatcher) {
        val home = Destination("home-id", "Home", GeoPoint(41.0, 29.0), DestinationKind.HOME)
        repo.save(home)
        repo.recordRecent(home)

        for (i in 1..25) {
            clock.advance(10)
            repo.recordRecent(
                Destination("r-$i", "Place $i", GeoPoint(41.0 + i * 0.001, 29.0), DestinationKind.SEARCH),
            )
        }

        repo.home.test {
            assertThat(awaitItem()).isEqualTo(home)
            cancelAndIgnoreRemainingEvents()
        }
        repo.recents.test {
            val items = awaitItem()
            assertThat(items).hasSize(20)
            assertThat(items.first().label).isEqualTo("Place 25")
            assertThat(items.last().label).isEqualTo("Place 6")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun favoritesAndReplaceAll_supportMergeAndReplace() = runTest(dispatcher) {
        val fav1 = Destination("f1", "Gym", GeoPoint(41.05, 29.01), DestinationKind.FAVORITE)
        val fav2 = Destination("f2", "Cafe", GeoPoint(41.06, 29.02), DestinationKind.FAVORITE)
        val fav3 = Destination("f3", "Park", GeoPoint(41.07, 29.03), DestinationKind.FAVORITE)

        repo.save(fav1)
        repo.replaceAll(listOf(fav2), merge = true)
        assertThat(repo.all().map { it.id }).containsExactly("f1", "f2")

        repo.replaceAll(listOf(fav3), merge = false)
        assertThat(repo.all().map { it.id }).containsExactly("f3")

        repo.remove("f3")
        assertThat(repo.all()).isEmpty()
    }
}

internal class FakeClock(private var now: Long = 1_000L, private var elapsed: Long = 100L) : DriveClock {
    override fun nowEpochMs(): Long = now
    override fun elapsedRealtimeMs(): Long = elapsed
    fun advance(ms: Long) {
        now += ms
        elapsed += ms
    }
}
