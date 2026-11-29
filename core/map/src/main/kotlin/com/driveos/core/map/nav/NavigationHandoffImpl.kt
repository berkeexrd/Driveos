package com.driveos.core.map.nav

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.driveos.core.model.Destination
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.HandoffResult
import com.driveos.core.model.NavApp
import com.driveos.core.model.NavigationHandoff
import com.driveos.core.model.NavigationRepository
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Pure URI builder for external navigation hand-off (ADR-010). Unit-testable without Android framework.
 */
object NavHandoffUris {
    fun primaryUri(destination: Destination, app: NavApp): String {
        val lat = destination.point.lat
        val lon = destination.point.lon
        return when (app) {
            NavApp.GOOGLE_MAPS -> String.format(Locale.ROOT, "google.navigation:q=%.6f,%.6f", lat, lon)
            NavApp.WAZE -> String.format(Locale.ROOT, "https://waze.com/ul?ll=%.6f,%.6f&navigate=yes", lat, lon)
            NavApp.YANDEX_NAVI -> String.format(
                Locale.ROOT,
                "yandexnavi://build_route_on_map?lat_to=%.6f&lon_to=%.6f",
                lat,
                lon,
            )
            NavApp.OSMAND -> String.format(Locale.ROOT, "osmand.navigation:q=%.6f,%.6f", lat, lon)
            NavApp.BUILT_IN -> geoFallbackUri(destination)
        }
    }

    fun geoFallbackUri(destination: Destination): String {
        val lat = destination.point.lat
        val lon = destination.point.lon
        val label = destination.label.trim()
        return if (label.isEmpty()) {
            String.format(Locale.ROOT, "geo:%.6f,%.6f?q=%.6f,%.6f", lat, lon, lat, lon)
        } else {
            val encoded = URLEncoder.encode(label, "UTF-8")
            String.format(Locale.ROOT, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)", lat, lon, lat, lon, encoded)
        }
    }
}

/**
 * External navigation app detector and deep-link launcher (ADR-010, COMPLIANCE §2.1 `<queries>`).
 */
@Singleton
class NavigationHandoffImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val navigationRepository: Lazy<NavigationRepository>,
    private val mapServiceSettings: com.driveos.core.map.settings.MapServiceSettings,
    @Dispatcher(DriveDispatchers.MAIN) private val main: CoroutineDispatcher,
) : NavigationHandoff {

    override suspend fun installedApps(): List<NavApp> {
        val out = ArrayList<NavApp>(NavApp.entries.size)
        out += NavApp.BUILT_IN
        for (app in NavApp.entries) {
            if (app == NavApp.BUILT_IN) continue
            if (findInstalledPackage(app) != null) out += app
        }
        return out
    }

    override suspend fun launch(destination: Destination, app: NavApp): HandoffResult {
        if (app == NavApp.BUILT_IN) {
            return navigationRepository.get().startRoute(destination).fold(
                onSuccess = { HandoffResult.Launched(NavApp.BUILT_IN) },
                onFailure = { HandoffResult.Failed(NavApp.BUILT_IN, it.message ?: "Route computation failed") },
            )
        }
        return withContext(main) {
            val pkg = findInstalledPackage(app) ?: return@withContext HandoffResult.AppNotInstalled(app)
            val splitFlags = launchFlags()
            val primary = Intent(Intent.ACTION_VIEW, Uri.parse(NavHandoffUris.primaryUri(destination, app)))
                .setPackage(pkg)
                .addFlags(splitFlags)
            if (canResolve(primary)) {
                return@withContext startOrFail(primary, app)
            }
            val geo = Intent(Intent.ACTION_VIEW, Uri.parse(NavHandoffUris.geoFallbackUri(destination)))
                .setPackage(pkg)
                .addFlags(splitFlags)
            if (canResolve(geo)) {
                return@withContext startOrFail(geo, app)
            }
            // Last resort: generic geo: chooser without package restriction.
            val genericGeo = Intent(Intent.ACTION_VIEW, Uri.parse(NavHandoffUris.geoFallbackUri(destination)))
                .addFlags(splitFlags)
            if (canResolve(genericGeo)) {
                startOrFail(genericGeo, app)
            } else {
                HandoffResult.Failed(app, "No activity can handle navigation intent for $pkg")
            }
        }
    }

    private fun launchFlags(): Int {
        var flags = Intent.FLAG_ACTIVITY_NEW_TASK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            mapServiceSettings.endpoints.value.splitScreenExternalNav
        ) {
            flags = flags or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
        }
        return flags
    }

    private fun startOrFail(intent: Intent, app: NavApp): HandoffResult = runCatching {
        context.startActivity(intent)
        HandoffResult.Launched(app)
    }.getOrElse { ex ->
        HandoffResult.Failed(app, ex.message ?: "Failed to launch navigation app")
    }

    private fun findInstalledPackage(app: NavApp): String? {
        val pm = context.packageManager ?: return null
        return app.packageNames.firstOrNull { pkg ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                true
            }.getOrDefault(false)
        }
    }

    private fun canResolve(intent: Intent): Boolean = runCatching {
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
    }.getOrDefault(false)
}
