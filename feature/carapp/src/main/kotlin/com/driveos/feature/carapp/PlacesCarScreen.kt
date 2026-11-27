package com.driveos.feature.carapp

import android.text.Spannable
import android.text.SpannableString
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarLocation
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.Metadata
import androidx.car.app.model.Place
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.SpeedUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Mode D saved places screen (`PlaceListNavigationTemplate`) displaying Home, Work, Favorites,
 * and Recents while strictly honoring the host's [ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST].
 */
class PlacesCarScreen(
    carContext: CarContext,
    private val deps: CarAppDependencies,
) : Screen(carContext) {

    @Volatile
    private var destinations: List<Destination> = emptyList()

    @Volatile
    private var loaded: Boolean = false

    private var collectorJob: Job? = null

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    collectorJob?.cancel()
                    collectorJob = lifecycleScope.launch {
                        combine(
                            deps.destinationRepository.home,
                            deps.destinationRepository.work,
                            deps.destinationRepository.favorites,
                            deps.destinationRepository.recents,
                        ) { home, work, favorites, recents ->
                            buildOrderedPlaces(home, work, favorites, recents)
                        }.collect { list ->
                            destinations = list
                            loaded = true
                            runCatching { invalidate() }
                        }
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    collectorJob?.cancel()
                    collectorJob = null
                }
            },
        )
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder()
            .setTitle("Saved Places")
            .setStartHeaderAction(Action.BACK)
            .build()
        val builder = PlaceListNavigationTemplate.Builder()
            .setHeader(header)

        if (!loaded) {
            return builder.setLoading(true).build()
        }

        val limit = resolvePlaceListLimit()
        return builder
            .setItemList(buildPlacesItemList(limit))
            .build()
    }

    internal fun buildPlacesItemList(limit: Int): ItemList {
        val currentLocation = deps.vehicleRepository.vehicleState.value.location
        val items = destinations.take(limit)
        val listBuilder = ItemList.Builder()
            .setNoItemsMessage("No saved places yet. Add Home, Work, or favorites in DriveOS.")

        items.forEach { dest ->
            val place = Place.Builder(CarLocation.create(dest.point.lat, dest.point.lon)).build()
            val subtitle = dest.address?.takeIf { it.isNotBlank() } ?: kindLabel(dest.kind)
            val rowBuilder = Row.Builder()
                .setTitle(dest.label)
                .setMetadata(Metadata.Builder().setPlace(place).build())
                .setBrowsable(true)
                .setOnClickListener {
                    lifecycleScope.launch {
                        deps.navigationRepository.startRoute(dest)
                        runCatching { screenManager.pop() }
                    }
                }

            if (currentLocation != null) {
                val meters = haversineMeters(currentLocation, dest.point)
                val distText = formatDistanceSubtitle(meters, subtitle)
                rowBuilder.addText(distText)
            } else {
                rowBuilder.addText(subtitle)
            }
            listBuilder.addItem(rowBuilder.build())
        }
        return listBuilder.build()
    }

    internal fun resolvePlaceListLimit(): Int {
        val hostLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST)
        }.getOrDefault(DEFAULT_PLACE_LIMIT)
        return hostLimit.coerceAtLeast(1)
    }

    companion object {
        private const val DEFAULT_PLACE_LIMIT = 6
        private const val EARTH_RADIUS_M = 6_371_000.0

        internal fun buildOrderedPlaces(
            home: Destination?,
            work: Destination?,
            favorites: List<Destination>,
            recents: List<Destination>,
        ): List<Destination> {
            val seen = LinkedHashSet<String>()
            val out = ArrayList<Destination>()
            fun addIfNew(d: Destination?) {
                if (d != null && seen.add(d.id)) out += d
            }
            addIfNew(home)
            addIfNew(work)
            favorites.forEach(::addIfNew)
            recents.forEach(::addIfNew)
            return out
        }

        internal fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val sinLat = sin(dLat / 2.0)
            val sinLon = sin(dLon / 2.0)
            val h = sinLat * sinLat + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sinLon * sinLon
            return 2.0 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
        }

        private fun formatDistanceSubtitle(meters: Double, subtitle: String): CharSequence {
            val text = "  · $subtitle"
            val span = DistanceSpan.create(ManeuverMapper.toCarDistance(meters, SpeedUnit.KPH))
            return runCatching {
                SpannableString(text).apply {
                    setSpan(span, 0, 1, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
                }
            }.getOrDefault(subtitle)
        }

        private fun kindLabel(kind: DestinationKind): String = when (kind) {
            DestinationKind.HOME -> "Home"
            DestinationKind.WORK -> "Work"
            DestinationKind.FAVORITE -> "Favorite"
            DestinationKind.RECENT -> "Recent"
            DestinationKind.SEARCH -> "Saved"
        }
    }
}
