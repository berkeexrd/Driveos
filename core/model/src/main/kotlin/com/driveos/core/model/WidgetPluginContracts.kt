package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/**
 * Glanceable data card provided by a third-party DriveOS widget plugin service
 * (`com.driveos.plugin.WIDGET` intent action). Rendered natively by DriveOS glass cards so foreign
 * apps cannot inject arbitrary distracting UI while driving.
 */
@Immutable
data class ExternalWidgetCard(
    val pluginId: String,
    val packageName: String,
    val serviceName: String,
    val title: String,
    val primaryValue: String,
    val subtitle: String = "",
    val accentArgb: Long? = null,
    val drivingSafe: Boolean = false,
    val updatedAtEpochMs: Long = 0L,
)

/** Host-bound Android AppWidget slot (shown only while PARKED per COMPLIANCE.md). */
@Immutable
data class HostedAppWidget(
    val appWidgetId: Int,
    val label: String,
    val packageName: String,
)

/**
 * Discovers installed DriveOS glanceable widget plugins (`com.driveos.plugin.WIDGET`) and tracks
 * parked-only Android `AppWidgetHost` bindings.
 */
interface ExternalWidgetRepository {
    val pluginCards: StateFlow<List<ExternalWidgetCard>>
    val hostedAppWidgets: StateFlow<List<HostedAppWidget>>

    fun refreshPlugins()
    fun registerAppWidget(widget: HostedAppWidget)
    fun removeAppWidget(appWidgetId: Int)
}
