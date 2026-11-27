package com.driveos.core.camera

import android.content.Context
import android.content.SharedPreferences
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.CameraFeedConfig
import com.driveos.core.model.CameraFeedState
import com.driveos.core.model.CameraFeedType
import com.driveos.core.model.CameraRepository
import com.driveos.core.model.DrivingState
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.Gear
import com.driveos.core.model.VehicleRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Lightweight persistence contract for user-configured IP/RTSP camera feeds. */
internal interface RtspFeedStore {
    fun load(): List<CameraFeedConfig>
    fun save(feeds: List<CameraFeedConfig>)
}

/**
 * SharedPreferences-backed RTSP feed store using a simple escaped line-delimited format
 * (zero JSON library dependency, instant read/write, safe on every Android API 26–35).
 */
internal class SharedPrefsRtspFeedStore(
    private val prefs: SharedPreferences,
) : RtspFeedStore {

    override fun load(): List<CameraFeedConfig> {
        val raw = prefs.getString(KEY_RTSP_FEEDS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return deserialize(raw)
    }

    override fun save(feeds: List<CameraFeedConfig>) {
        prefs.edit().putString(KEY_RTSP_FEEDS, serialize(feeds)).apply()
    }

    companion object {
        const val PREFS_NAME = "driveos_camera_prefs"
        private const val KEY_RTSP_FEEDS = "rtsp_feeds_v1"

        internal fun serialize(feeds: List<CameraFeedConfig>): String =
            feeds.joinToString("\n") { feed ->
                listOf(
                    escape(feed.id),
                    escape(feed.label),
                    escape(feed.rtspUrl.orEmpty()),
                    feed.isReverseCamera.toString(),
                    feed.showGuidelines.toString(),
                ).joinToString("\t")
            }

        internal fun deserialize(raw: String): List<CameraFeedConfig> =
            raw.lineSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size < 5) return@mapNotNull null
                    val id = unescape(parts[0])
                    val label = unescape(parts[1])
                    val url = unescape(parts[2])
                    val isReverse = parts[3].toBooleanStrictOrNull() ?: false
                    val guidelines = parts[4].toBooleanStrictOrNull() ?: isReverse
                    if (id.isBlank() || url.isBlank()) return@mapNotNull null
                    CameraFeedConfig(
                        id = id,
                        label = label.ifBlank { if (isReverse) "RTSP Reverse Camera" else "RTSP Dashcam" },
                        type = CameraFeedType.IP_RTSP,
                        cameraId = null,
                        rtspUrl = url,
                        isReverseCamera = isReverse,
                        showGuidelines = guidelines,
                    )
                }
                .toList()

        private fun escape(s: String): String =
            s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

        private fun unescape(s: String): String {
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        't' -> out.append('\t')
                        'n' -> out.append('\n')
                        '\\' -> out.append('\\')
                        else -> out.append(s[i + 1])
                    }
                    i += 2
                } else {
                    out.append(c)
                    i++
                }
            }
            return out.toString()
        }
    }
}

/**
 * Production [CameraRepository] combining Camera2 USB UVC / rear dashcam discovery with persisted
 * RTSP streams, Gear.R auto-triggering, and driving-state video lockout enforcement.
 */
@Singleton
class CameraRepositoryImpl internal constructor(
    private val scanner: CameraHardwareScanner,
    private val rtspStore: RtspFeedStore,
    private val vehicleRepository: VehicleRepository,
    private val drivingStateRepository: DrivingStateRepository,
    appScope: CoroutineScope,
    private val appContext: Context? = null,
) : CameraRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        vehicleRepository: VehicleRepository,
        drivingStateRepository: DrivingStateRepository,
        @ApplicationScope appScope: CoroutineScope,
    ) : this(
        scanner = Camera2Discovery(context.applicationContext),
        rtspStore = SharedPrefsRtspFeedStore(
            context.applicationContext.getSharedPreferences(SharedPrefsRtspFeedStore.PREFS_NAME, Context.MODE_PRIVATE),
        ),
        vehicleRepository = vehicleRepository,
        drivingStateRepository = drivingStateRepository,
        appScope = appScope,
        appContext = context.applicationContext,
    )

    private val lock = Any()
    private val guidelineOverrides = HashMap<String, Boolean>()

    private var hardwareFeeds: List<CameraFeedConfig> = emptyList()
    private var rtspFeeds: List<CameraFeedConfig> = emptyList()
    private var preReverseFeedId: String? = null
    private var reportedStreamState: CameraFeedState = CameraFeedState.Idle

    private val _availableFeeds = MutableStateFlow<List<CameraFeedConfig>>(emptyList())
    override val availableFeeds: StateFlow<List<CameraFeedConfig>> = _availableFeeds.asStateFlow()

    private val _activeFeed = MutableStateFlow<CameraFeedConfig?>(null)
    override val activeFeed: StateFlow<CameraFeedConfig?> = _activeFeed.asStateFlow()

    private val _feedState = MutableStateFlow<CameraFeedState>(CameraFeedState.Idle)
    override val feedState: StateFlow<CameraFeedState> = _feedState.asStateFlow()

    private val _reverseAutoTriggered = MutableStateFlow(false)
    override val reverseAutoTriggered: StateFlow<Boolean> = _reverseAutoTriggered.asStateFlow()

    init {
        synchronized(lock) {
            rtspFeeds = rtspStore.load()
            hardwareFeeds = scanner.discover()
            rebuildFeedsLocked()
            if (_availableFeeds.value.isNotEmpty()) {
                _activeFeed.value = _availableFeeds.value.first()
                reportedStreamState = CameraFeedState.Connecting
            }
            recomputeStateLocked()
        }

        appScope.launch {
            vehicleRepository.vehicleState.collect { vehicle ->
                synchronized(lock) {
                    onGearChangedLocked(vehicle.gear)
                }
            }
        }

        appScope.launch {
            drivingStateRepository.drivingState.collect {
                synchronized(lock) {
                    recomputeStateLocked()
                }
            }
        }
    }

    override fun selectFeed(feedId: String?) {
        synchronized(lock) {
            if (feedId == null) {
                _activeFeed.value = null
                _reverseAutoTriggered.value = false
                preReverseFeedId = null
                reportedStreamState = CameraFeedState.Idle
                recomputeStateLocked()
                return
            }
            val found = _availableFeeds.value.firstOrNull { it.id == feedId } ?: return
            val changed = _activeFeed.value?.id != found.id
            _activeFeed.value = found
            if (vehicleRepository.vehicleState.value.gear != Gear.R) {
                _reverseAutoTriggered.value = false
                preReverseFeedId = null
            }
            if (changed) {
                reportedStreamState = CameraFeedState.Connecting
            }
            recomputeStateLocked()
        }
    }

    override fun addOrUpdateRtspFeed(
        label: String,
        rtspUrl: String,
        isReverseCamera: Boolean,
    ): Result<CameraFeedConfig> {
        val validated = when (val result = RtspUrlValidator.validate(rtspUrl)) {
            is RtspUrlValidator.ValidationResult.Valid -> result
            is RtspUrlValidator.ValidationResult.Invalid ->
                return Result.failure(IllegalArgumentException(result.reason))
        }

        val cleanLabel = label.trim().ifBlank {
            if (isReverseCamera) {
                appContext?.getString(R.string.camera_label_rtsp_reverse) ?: "RTSP Reverse Camera"
            } else {
                appContext?.getString(R.string.camera_label_rtsp_dashcam) ?: "RTSP Dashcam"
            }
        }

        synchronized(lock) {
            val existing = rtspFeeds.firstOrNull { it.rtspUrl.equals(validated.normalizedUrl, ignoreCase = true) }
            val feedId = existing?.id ?: "rtsp-${validated.normalizedUrl.hashCode().toUInt().toString(16)}"
            val config = CameraFeedConfig(
                id = feedId,
                label = cleanLabel,
                type = CameraFeedType.IP_RTSP,
                cameraId = null,
                rtspUrl = validated.normalizedUrl,
                isReverseCamera = isReverseCamera,
                showGuidelines = existing?.showGuidelines ?: isReverseCamera,
            )

            rtspFeeds = if (existing != null) {
                rtspFeeds.map { if (it.id == feedId) config else it }
            } else {
                rtspFeeds + config
            }
            rtspStore.save(rtspFeeds)
            rebuildFeedsLocked()

            if (_activeFeed.value == null || _activeFeed.value?.id == feedId) {
                _activeFeed.value = config
                reportedStreamState = CameraFeedState.Connecting
            } else if (_reverseAutoTriggered.value && isReverseCamera && _activeFeed.value?.isReverseCamera != true) {
                _activeFeed.value = config
                reportedStreamState = CameraFeedState.Connecting
            }
            recomputeStateLocked()
            return Result.success(config)
        }
    }

    override fun removeRtspFeed(feedId: String) {
        synchronized(lock) {
            val updated = rtspFeeds.filterNot { it.id == feedId }
            if (updated.size == rtspFeeds.size) return
            rtspFeeds = updated
            guidelineOverrides.remove(feedId)
            rtspStore.save(rtspFeeds)
            rebuildFeedsLocked()

            if (_activeFeed.value?.id == feedId) {
                _activeFeed.value = _availableFeeds.value.firstOrNull()
                reportedStreamState = if (_activeFeed.value != null) CameraFeedState.Connecting else CameraFeedState.Idle
            }
            recomputeStateLocked()
        }
    }

    override fun toggleGuidelines() {
        synchronized(lock) {
            val current = _activeFeed.value ?: return
            val toggled = current.copy(showGuidelines = !current.showGuidelines)
            guidelineOverrides[current.id] = toggled.showGuidelines
            if (current.type == CameraFeedType.IP_RTSP) {
                rtspFeeds = rtspFeeds.map { if (it.id == current.id) toggled else it }
                rtspStore.save(rtspFeeds)
            }
            rebuildFeedsLocked()
            _activeFeed.value = _availableFeeds.value.firstOrNull { it.id == current.id } ?: toggled
        }
    }

    override fun refreshCameras() {
        synchronized(lock) {
            hardwareFeeds = scanner.discover()
            rebuildFeedsLocked()

            val currentId = _activeFeed.value?.id
            val feeds = _availableFeeds.value
            if (currentId != null) {
                val stillPresent = feeds.firstOrNull { it.id == currentId }
                if (stillPresent != null) {
                    _activeFeed.value = stillPresent
                } else {
                    _activeFeed.value = feeds.firstOrNull()
                    reportedStreamState = if (_activeFeed.value != null) CameraFeedState.Connecting else CameraFeedState.Idle
                }
            } else if (feeds.isNotEmpty()) {
                _activeFeed.value = feeds.first()
                reportedStreamState = CameraFeedState.Connecting
            }
            recomputeStateLocked()
        }
    }

    override fun reportStreamState(state: CameraFeedState) {
        synchronized(lock) {
            reportedStreamState = state
            recomputeStateLocked()
        }
    }

    private fun onGearChangedLocked(gear: Gear) {
        if (gear == Gear.R) {
            if (!_reverseAutoTriggered.value) {
                preReverseFeedId = _activeFeed.value?.id
                _reverseAutoTriggered.value = true
            }
            val reverseFeed = _availableFeeds.value.firstOrNull { it.isReverseCamera }
            if (reverseFeed != null && _activeFeed.value?.id != reverseFeed.id) {
                _activeFeed.value = reverseFeed
                reportedStreamState = CameraFeedState.Connecting
            }
        } else if (_reverseAutoTriggered.value) {
            _reverseAutoTriggered.value = false
            val restoreId = preReverseFeedId
            preReverseFeedId = null
            if (restoreId != null) {
                val restored = _availableFeeds.value.firstOrNull { it.id == restoreId }
                if (restored != null && _activeFeed.value?.id != restored.id) {
                    _activeFeed.value = restored
                    reportedStreamState = CameraFeedState.Connecting
                }
            }
        }
        recomputeStateLocked()
    }

    private fun rebuildFeedsLocked() {
        val merged = (hardwareFeeds + rtspFeeds).map { feed ->
            val override = guidelineOverrides[feed.id]
            if (override != null && override != feed.showGuidelines) {
                feed.copy(showGuidelines = override)
            } else {
                feed
            }
        }
        _availableFeeds.value = merged
    }

    private fun recomputeStateLocked() {
        val feeds = _availableFeeds.value
        val active = _activeFeed.value
        val driving = drivingStateRepository.drivingState.value

        if (feeds.isEmpty()) {
            _feedState.value = CameraFeedState.Unavailable(
                appContext?.getString(R.string.camera_repo_none_detected)
                    ?: "No camera detected. Connect a USB UVC camera or add an RTSP stream.",
            )
            return
        }

        if (_reverseAutoTriggered.value && feeds.none { it.isReverseCamera }) {
            _feedState.value = CameraFeedState.Unavailable(
                appContext?.getString(R.string.camera_repo_no_reverse)
                    ?: "Reverse gear engaged, but no reverse camera is connected or configured.",
            )
            return
        }

        if (active == null) {
            _feedState.value = CameraFeedState.Idle
            return
        }

        // Safety compliance: non-reverse dashcams are locked whenever MOVING or UNKNOWN.
        if (!active.isReverseCamera && driving != DrivingState.PARKED) {
            _feedState.value = CameraFeedState.LockedWhileMoving(
                appContext?.getString(R.string.camera_repo_dashcam_locked)
                    ?: "Dashcam video preview is locked while driving. Shift to Park to view.",
            )
            return
        }

        // Honest hardware/permission check for Camera2 feeds.
        val isCamera2 = active.type == CameraFeedType.USB_UVC_EXTERNAL || active.type == CameraFeedType.DEVICE_BACK
        if (isCamera2 && !scanner.hasCameraPermission()) {
            _feedState.value = CameraFeedState.Unavailable(
                appContext?.getString(R.string.camera_preview_permission_required, active.label)
                    ?: "Camera permission is required to preview ${active.label}.",
            )
            return
        }

        _feedState.value = reportedStreamState
    }
}
