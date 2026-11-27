package com.driveos.feature.dashboard.widget

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import com.driveos.core.model.DriveClock
import com.driveos.core.model.ExternalWidgetCard
import com.driveos.core.model.ExternalWidgetRepository
import com.driveos.core.model.HostedAppWidget
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Pure-Kotlin parser extracting sanitized [ExternalWidgetCard] metadata from third-party DriveOS
 * widget plugin services (`com.driveos.plugin.WIDGET`).
 *
 * Enforces strict length caps and strips control characters/newlines so external apps cannot
 * inject arbitrary text walls or distracting content into the driving UI.
 */
object WidgetPluginBundleParser {
    const val ACTION_DRIVEOS_WIDGET_PLUGIN = "com.driveos.plugin.WIDGET"

    const val META_TITLE = "com.driveos.plugin.widget.TITLE"
    const val META_PRIMARY_VALUE = "com.driveos.plugin.widget.PRIMARY_VALUE"
    const val META_SUBTITLE = "com.driveos.plugin.widget.SUBTITLE"
    const val META_ACCENT_ARGB = "com.driveos.plugin.widget.ACCENT_ARGB"
    const val META_DRIVING_SAFE = "com.driveos.plugin.widget.DRIVING_SAFE"

    const val MAX_TITLE_LENGTH = 32
    const val MAX_PRIMARY_VALUE_LENGTH = 24
    const val MAX_SUBTITLE_LENGTH = 48

    fun parse(
        packageName: String,
        serviceName: String,
        fallbackLabel: String,
        metaData: Map<String, Any?>,
        nowEpochMs: Long = 0L,
    ): ExternalWidgetCard? {
        val cleanPkg = packageName.trim()
        val cleanService = serviceName.trim()
        if (cleanPkg.isEmpty() || cleanService.isEmpty()) return null

        val rawTitle = metaData[META_TITLE]?.toString().orEmpty().ifBlank { fallbackLabel }
        val title = sanitizeAndCap(rawTitle, MAX_TITLE_LENGTH)
        if (title.isEmpty()) return null

        val rawPrimary = metaData[META_PRIMARY_VALUE]?.toString().orEmpty().ifBlank { "—" }
        val primaryValue = sanitizeAndCap(rawPrimary, MAX_PRIMARY_VALUE_LENGTH)

        val subtitle = sanitizeAndCap(metaData[META_SUBTITLE]?.toString().orEmpty(), MAX_SUBTITLE_LENGTH)
        val accentArgb = parseAccentArgb(metaData[META_ACCENT_ARGB])
        val drivingSafe = parseBoolean(metaData[META_DRIVING_SAFE])

        return ExternalWidgetCard(
            pluginId = "$cleanPkg/$cleanService",
            packageName = cleanPkg,
            serviceName = cleanService,
            title = title,
            primaryValue = primaryValue,
            subtitle = subtitle,
            accentArgb = accentArgb,
            drivingSafe = drivingSafe,
            updatedAtEpochMs = nowEpochMs,
        )
    }

    fun parseFromBundle(
        packageName: String,
        serviceName: String,
        fallbackLabel: String,
        bundle: Bundle?,
        nowEpochMs: Long = 0L,
    ): ExternalWidgetCard? {
        val map = buildMap<String, Any?> {
            if (bundle != null) {
                for (key in bundle.keySet()) {
                    @Suppress("DEPRECATION")
                    put(key, bundle.get(key))
                }
            }
        }
        return parse(
            packageName = packageName,
            serviceName = serviceName,
            fallbackLabel = fallbackLabel,
            metaData = map,
            nowEpochMs = nowEpochMs,
        )
    }

    internal fun sanitizeAndCap(raw: String, maxLength: Int): String {
        val normalized = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .filter { !it.isISOControl() }
            .replace(Regex("\\s+"), " ")
            .trim()
        if (normalized.length <= maxLength) return normalized
        if (maxLength <= 1) return normalized.take(maxLength)
        return normalized.take(maxLength - 1).trimEnd() + "…"
    }

    internal fun parseAccentArgb(raw: Any?): Long? = when (raw) {
        is Long -> raw and 0xFFFFFFFFL
        is Int -> raw.toLong() and 0xFFFFFFFFL
        is String -> {
            val cleaned = raw.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
            when (cleaned.length) {
                6 -> cleaned.toLongOrNull(16)?.let { 0xFF000000L or it }
                8 -> cleaned.toLongOrNull(16)
                else -> null
            }
        }
        else -> null
    }

    private fun parseBoolean(raw: Any?): Boolean = when (raw) {
        is Boolean -> raw
        is String -> raw.equals("true", ignoreCase = true)
        else -> false
    }
}

/**
 * Wraps Android's `AppWidgetHost` and `AppWidgetManager` for parked-only system widgets.
 *
 * Per `COMPLIANCE.md`, hosted third-party Android AppWidgets are strictly hidden while
 * `DrivingState.MOVING` or `DrivingState.UNKNOWN`.
 */
@Singleton
class AndroidAppWidgetHostBridge @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val appWidgetManager: AppWidgetManager? by lazy {
        runCatching { AppWidgetManager.getInstance(context) }.getOrNull()
    }
    private val appWidgetHost: AppWidgetHost? by lazy {
        runCatching { AppWidgetHost(context, DRIVEOS_APP_WIDGET_HOST_ID) }.getOrNull()
    }

    @Volatile
    private var listening: Boolean = false

    val isSupported: Boolean
        get() = appWidgetManager != null && appWidgetHost != null

    fun startListening() {
        if (listening) return
        runCatching {
            appWidgetHost?.startListening()
            listening = true
        }
    }

    fun stopListening() {
        if (!listening) return
        runCatching {
            appWidgetHost?.stopListening()
        }
        listening = false
    }

    fun allocateAppWidgetId(): Int? = runCatching {
        appWidgetHost?.allocateAppWidgetId()
    }.getOrNull()

    fun deleteAppWidgetId(appWidgetId: Int) {
        runCatching { appWidgetHost?.deleteAppWidgetId(appWidgetId) }
    }

    fun createHostView(hostContext: Context, appWidgetId: Int): AppWidgetHostView? = runCatching {
        val info = appWidgetManager?.getAppWidgetInfo(appWidgetId) ?: return null
        appWidgetHost?.createView(hostContext, appWidgetId, info)?.apply {
            setAppWidget(appWidgetId, info)
        }
    }.getOrNull()

    companion object {
        const val DRIVEOS_APP_WIDGET_HOST_ID = 0x445256 // "DRV"
    }
}

/**
 * Discovers installed third-party DriveOS glanceable widget plugins (`com.driveos.plugin.WIDGET`)
 * via [PackageManager.queryIntentServices] and manages parked-only Android `AppWidgetHost` bindings.
 */
@Singleton
class ExternalWidgetRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: DriveClock,
    val appWidgetHostBridge: AndroidAppWidgetHostBridge,
) : ExternalWidgetRepository {

    private val _pluginCards = MutableStateFlow<List<ExternalWidgetCard>>(emptyList())
    override val pluginCards: StateFlow<List<ExternalWidgetCard>> = _pluginCards.asStateFlow()

    private val _hostedAppWidgets = MutableStateFlow<List<HostedAppWidget>>(emptyList())
    override val hostedAppWidgets: StateFlow<List<HostedAppWidget>> = _hostedAppWidgets.asStateFlow()

    init {
        refreshPlugins()
    }

    override fun refreshPlugins() {
        val now = clock.nowEpochMs()
        val discovered = runCatching {
            val pm = context.packageManager
            val intent = Intent(WidgetPluginBundleParser.ACTION_DRIVEOS_WIDGET_PLUGIN)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
            }
            resolved.mapNotNull { info ->
                val svc = info.serviceInfo ?: return@mapNotNull null
                val fallback = runCatching { info.loadLabel(pm)?.toString() }.getOrNull().orEmpty()
                WidgetPluginBundleParser.parseFromBundle(
                    packageName = svc.packageName.orEmpty(),
                    serviceName = svc.name.orEmpty(),
                    fallbackLabel = fallback.ifBlank { svc.packageName.orEmpty() },
                    bundle = svc.metaData,
                    nowEpochMs = now,
                )
            }
                .distinctBy { it.pluginId }
                .sortedWith(compareByDescending<ExternalWidgetCard> { it.drivingSafe }.thenBy { it.title.lowercase() })
        }.getOrDefault(emptyList())

        _pluginCards.value = discovered
    }

    override fun registerAppWidget(widget: HostedAppWidget) {
        _hostedAppWidgets.update { current ->
            (current.filterNot { it.appWidgetId == widget.appWidgetId } + widget)
                .sortedBy { it.label.lowercase() }
        }
    }

    override fun removeAppWidget(appWidgetId: Int) {
        _hostedAppWidgets.update { current ->
            current.filterNot { it.appWidgetId == appWidgetId }
        }
        appWidgetHostBridge.deleteAppWidgetId(appWidgetId)
    }

    companion object {
        const val ACTION_DRIVEOS_WIDGET_PLUGIN = WidgetPluginBundleParser.ACTION_DRIVEOS_WIDGET_PLUGIN
    }
}
