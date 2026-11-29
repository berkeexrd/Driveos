package com.driveos.core.media

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.getSystemService
import com.driveos.core.media.listener.NotificationListenerBridge
import com.driveos.core.media.session.ControllerSelector
import com.driveos.core.media.session.MediaStateMapper
import com.driveos.core.media.session.MetadataSnapshot
import com.driveos.core.media.session.SessionCandidate
import com.driveos.core.media.session.SessionSnapshots
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.MediaState
import com.driveos.core.model.PlaybackStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Universal media controller over other apps' sessions (ADR-011).
 *
 * - With notification-listener access: `MediaSessionManager.getActiveSessions(listener component)` +
 *   `OnActiveSessionsChangedListener`, one [MediaController.Callback] per session; the controlled session is chosen by
 *   [ControllerSelector]. Registration is lazy: it starts with the first subscriber of [state]/[sources] and stops
 *   [STOP_TIMEOUT_MS] after the last one leaves (WhileSubscribed semantics).
 * - Without access (degraded, documented): [state] stays [MediaState.Empty]; Play/Pause/Toggle/Next/Previous are
 *   dispatched as media key events via [AudioManager.dispatchMediaKeyEvent] (routed by the system to the current
 *   media-button receiver; outcome cannot be verified); SeekTo returns false.
 *
 * All controller bookkeeping is confined to the main thread. Flows never throw.
 */
@Singleton
class MediaRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accessChecker: NotificationAccessChecker,
    private val bridge: NotificationListenerBridge,
    private val clock: DriveClock,
    @ApplicationScope private val appScope: CoroutineScope,
    @Dispatcher(DriveDispatchers.MAIN) private val mainDispatcher: CoroutineDispatcher,
) : MediaRepository {

    private val sessionManager: MediaSessionManager? = context.getSystemService()
    private val audioManager: AudioManager? = context.getSystemService()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(MediaState.Empty)
    override val state: StateFlow<MediaState> = _state.asStateFlow()

    private val _access = MutableStateFlow(accessOf(accessChecker.isGranted()))
    override val accessState: StateFlow<MediaAccessState> = _access.asStateFlow()

    private val _sources = MutableStateFlow<List<MediaSourceInfo>>(emptyList())
    override val sources: StateFlow<List<MediaSourceInfo>> = _sources.asStateFlow()

    // ---- main-thread confined state ----
    private val tracked = LinkedHashMap<MediaSession.Token, Tracked>()
    private var registered = false
    private var pinnedPackage: String? = null
    private var selected: Tracked? = null
    private val labelCache = HashMap<String, String>()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        onSessionsChanged(controllers.orEmpty())
    }

    init {
        appScope.launch(mainDispatcher) {
            val subscribers = combine(_state.subscriptionCount, _sources.subscriptionCount) { a, b -> a + b }
                .stateIn(this)
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS).command(subscribers)
                .map { it == SharingCommand.START }
                .combine(_access) { active, access -> active && access == MediaAccessState.GRANTED }
                .distinctUntilChanged()
                .collect { run -> if (run) register() else unregister() }
        }
        // Listener (re)binding is the most reliable signal that access changed (e.g. returning from Settings).
        appScope.launch(mainDispatcher) {
            bridge.connected.collect { refreshAccess() }
        }
        // When Spotify/YouTube Music updates its media notification cover art shortly after a track change,
        // refresh tracked sessions that lacked embedded MediaMetadata artwork so the UI fetches the cover immediately.
        appScope.launch(mainDispatcher) {
            bridge.mediaArtworkRevision.collect { rev ->
                if (rev <= 0L || !registered) return@collect
                var changed = false
                for (t in tracked.values) {
                    val snap = t.metadata ?: continue
                    if (snap.artworkToken == null && bridge.findMediaNotification(t.packageName) != null) {
                        val updatedKey = MediaStateMapper.artworkKey(t.packageName, snap, notifRevision = rev)
                        if (updatedKey != t.artworkKey) {
                            t.artworkKey = updatedKey
                            changed = true
                        }
                    }
                }
                if (changed) recompute()
            }
        }
    }

    override fun refreshAccess() {
        _access.value = accessOf(accessChecker.isGranted())
    }

    override suspend fun selectSource(packageName: String) = withContext(mainDispatcher) {
        pinnedPackage = packageName
        recompute()
    }

    override suspend fun send(command: MediaCommand): Boolean = withContext(mainDispatcher) {
        try {
            if (_access.value != MediaAccessState.GRANTED) refreshAccess()
            if (_access.value != MediaAccessState.GRANTED) return@withContext sendMediaKey(command)
            val controller = (if (registered) selected?.controller else selectOnDemand())
                ?: return@withContext false
            execute(controller, command)
        } catch (e: SecurityException) {
            _access.value = MediaAccessState.NOT_GRANTED
            false
        } catch (e: RuntimeException) {
            // DeadObjectException wrappers etc. when the player process died mid-call.
            Log.w(TAG, "send($command) failed", e)
            false
        }
    }

    internal data class ArtworkLookup(
        val packageName: String,
        val title: String?,
        val artist: String?,
        val album: String?,
        val metadata: MediaMetadata?,
    )

    /**
     * Resolves the current session metadata & track identifiers for [artworkKey] on the main thread.
     * Falls back to matching package + title/artist on the active session so re-parcelled HARDWARE bitmaps or
     * notification-revision bumps never drop a valid cover lookup.
     */
    internal suspend fun lookupForArtwork(artworkKey: String): ArtworkLookup? = withContext(mainDispatcher) {
        try {
            val parts = artworkKey.split("|")
            val keyPkg = parts.getOrNull(0)?.takeIf { it.isNotBlank() }
            val keyTitle = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
            val keyArtist = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
            val keyAlbum = parts.getOrNull(3)?.takeIf { it.isNotBlank() }

            val matchedTracked = if (registered) {
                tracked.values.firstOrNull { it.artworkKey == artworkKey }
                    ?: selected?.takeIf { keyPkg == null || it.packageName == keyPkg }
                    ?: tracked.values.firstOrNull { keyPkg != null && it.packageName == keyPkg }
            } else {
                null
            }
            if (matchedTracked != null) {
                val liveMeta = runCatching { matchedTracked.controller.metadata }.getOrNull()
                val snap = matchedTracked.metadata
                return@withContext ArtworkLookup(
                    packageName = matchedTracked.packageName,
                    title = snap?.title ?: snap?.displayTitle ?: keyTitle,
                    artist = snap?.artist ?: snap?.albumArtist ?: snap?.displaySubtitle ?: keyArtist,
                    album = snap?.album ?: keyAlbum,
                    metadata = liveMeta,
                )
            }

            val controllers = activeSessionsOrNull().orEmpty()
            val chosen = controllers.firstOrNull { c ->
                val m = c.metadata ?: return@firstOrNull false
                MediaStateMapper.artworkKey(c.packageName, SessionSnapshots.metadata(m)) == artworkKey
            } ?: controllers.firstOrNull { keyPkg != null && it.packageName == keyPkg }

            if (chosen != null) {
                val m = runCatching { chosen.metadata }.getOrNull()
                val snap = SessionSnapshots.metadata(m)
                return@withContext ArtworkLookup(
                    packageName = chosen.packageName,
                    title = snap?.title ?: snap?.displayTitle ?: keyTitle,
                    artist = snap?.artist ?: snap?.albumArtist ?: snap?.displaySubtitle ?: keyArtist,
                    album = snap?.album ?: keyAlbum,
                    metadata = m,
                )
            }

            if (keyPkg != null && (keyTitle != null || keyArtist != null)) {
                ArtworkLookup(keyPkg, keyTitle, keyArtist, keyAlbum, metadata = null)
            } else {
                null
            }
        } catch (e: RuntimeException) {
            null
        }
    }

    internal suspend fun metadataForArtwork(artworkKey: String): MediaMetadata? =
        lookupForArtwork(artworkKey)?.metadata

    // ---------------------------------------------------------------------------------------------------------------

    private fun register() {
        if (registered) return
        val manager = sessionManager ?: return
        try {
            manager.addOnActiveSessionsChangedListener(sessionsListener, accessChecker.listenerComponent, mainHandler)
            registered = true
            onSessionsChanged(manager.getActiveSessions(accessChecker.listenerComponent).orEmpty())
        } catch (e: SecurityException) {
            Log.i(TAG, "Media session access denied; waiting for notification-listener access")
            registered = false
            _access.value = MediaAccessState.NOT_GRANTED
            clearAll()
        }
    }

    private fun unregister() {
        if (registered) {
            runCatching { sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
            registered = false
        }
        tracked.values.forEach { it.release() }
        tracked.clear()
        selected = null
        // Keep the last values while merely idle (re-registration recomputes immediately); clear when access is gone.
        if (_access.value != MediaAccessState.GRANTED) clearAll()
    }

    private fun clearAll() {
        tracked.values.forEach { it.release() }
        tracked.clear()
        selected = null
        _state.value = MediaState.Empty
        _sources.value = emptyList()
    }

    private fun onSessionsChanged(controllers: List<MediaController>) {
        val incoming = LinkedHashMap<MediaSession.Token, MediaController>()
        controllers.forEach { incoming.putIfAbsent(it.sessionToken, it) }
        // Unregister callbacks of sessions that disappeared.
        val gone = tracked.keys - incoming.keys
        gone.forEach { tracked.remove(it)?.release() }
        // Rebuild in system order, reusing existing trackers (keeps their activity timestamps).
        val rebuilt = LinkedHashMap<MediaSession.Token, Tracked>()
        incoming.entries.forEachIndexed { index, (token, controller) ->
            val t = tracked[token] ?: Tracked(controller).also { it.attach() }
            t.order = index
            rebuilt[token] = t
        }
        tracked.clear()
        tracked.putAll(rebuilt)
        if (pinnedPackage != null && tracked.values.none { it.packageName == pinnedPackage }) pinnedPackage = null
        recompute()
    }

    private fun recompute() {
        val list = tracked.values.toList()
        val chosen = ControllerSelector.select(
            list.mapIndexed { i, t -> t.candidate(i) },
            pinnedPackage,
        )
        selected = chosen?.let { list[it.id] }
        _sources.value = list.map { it.packageName }.distinct().map { MediaSourceInfo(it, label(it)) }
        _state.value = selected?.let { mapState(it) } ?: MediaState.Empty
    }

    private fun mapState(t: Tracked): MediaState = MediaStateMapper.map(
        source = MediaSourceInfo(t.packageName, label(t.packageName)),
        metadata = t.metadata,
        playback = SessionSnapshots.playback(t.playbackState),
        artworkKey = t.artworkKey,
        nowElapsedMs = clock.elapsedRealtimeMs(),
    )

    /** Selection when nobody is subscribed (no registered callbacks): one-off fetch of the active sessions. */
    private fun selectOnDemand(): MediaController? {
        val controllers = activeSessionsOrNull() ?: return null
        val candidates = controllers.mapIndexed { i, c ->
            val p = c.playbackState
            SessionCandidate(
                id = i,
                packageName = c.packageName,
                status = p?.let { MediaStateMapper.status(it.state) } ?: PlaybackStatus.NONE,
                lastActiveElapsedMs = p?.lastPositionUpdateTime ?: 0L,
                order = i,
            )
        }
        return ControllerSelector.select(candidates, pinnedPackage)?.let { controllers[it.id] }
    }

    private fun activeSessionsOrNull(): List<MediaController>? = try {
        sessionManager?.getActiveSessions(accessChecker.listenerComponent)
    } catch (e: SecurityException) {
        _access.value = MediaAccessState.NOT_GRANTED
        null
    }

    private fun execute(controller: MediaController, command: MediaCommand): Boolean {
        val playback = SessionSnapshots.playback(controller.playbackState)
        val caps = MediaStateMapper.capabilities(playback)
        val controls = controller.transportControls
        return when (command) {
            MediaCommand.Play -> caps.canPlayPause.also { if (it) controls.play() }
            MediaCommand.Pause -> caps.canPlayPause.also { if (it) controls.pause() }
            MediaCommand.TogglePlayPause -> caps.canPlayPause.also {
                if (it) {
                    val status = playback?.let { p -> MediaStateMapper.status(p.state) }
                    if (status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING) {
                        controls.pause()
                    } else {
                        controls.play()
                    }
                }
            }
            MediaCommand.Next -> caps.canSkipNext.also { if (it) controls.skipToNext() }
            MediaCommand.Previous -> caps.canSkipPrevious.also { if (it) controls.skipToPrevious() }
            is MediaCommand.SeekTo -> caps.canSeek.also { if (it) controls.seekTo(command.positionMs.coerceAtLeast(0L)) }
        }
    }

    /** Degraded path without listener access: key events only, no feedback, no seeking. */
    private fun sendMediaKey(command: MediaCommand): Boolean {
        val am = audioManager ?: return false
        val code = when (command) {
            MediaCommand.Play -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaCommand.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaCommand.TogglePlayPause -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaCommand.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaCommand.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            is MediaCommand.SeekTo -> return false
        }
        return try {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "dispatchMediaKeyEvent failed", e)
            false
        }
    }

    private fun label(packageName: String): String = labelCache.getOrPut(packageName) {
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().ifBlank { packageName }
        } catch (e: PackageManager.NameNotFoundException) {
            // Not visible to us (package visibility) or uninstalled: fall back to the package name.
            packageName
        }
    }

    /** One tracked session (main thread). Keeps small snapshots, never the session's bitmaps. */
    private inner class Tracked(val controller: MediaController) {
        val packageName: String = controller.packageName
        var order: Int = 0
        var playbackState: PlaybackState? = null
        var metadata: MetadataSnapshot? = null
        var artworkKey: String? = null
        var lastActiveElapsedMs: Long = 0L
        private var lastStatus: PlaybackStatus = PlaybackStatus.NONE

        private val callback = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                val newStatus = state?.let { MediaStateMapper.status(it.state) } ?: PlaybackStatus.NONE
                if (newStatus != lastStatus) {
                    lastActiveElapsedMs = clock.elapsedRealtimeMs()
                    // Playback started in another app: stop following an older manual pin.
                    if (newStatus == PlaybackStatus.PLAYING && pinnedPackage != null && pinnedPackage != packageName) {
                        pinnedPackage = null
                    }
                }
                lastStatus = newStatus
                playbackState = state
                recompute()
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                updateMetadata(metadata)
                recompute()
            }

            override fun onSessionDestroyed() {
                val token = controller.sessionToken
                tracked.remove(token)?.release()
                recompute()
            }
        }

        fun attach() {
            try {
                playbackState = controller.playbackState
                updateMetadata(controller.metadata)
                lastStatus = playbackState?.let { MediaStateMapper.status(it.state) } ?: PlaybackStatus.NONE
                lastActiveElapsedMs = playbackState?.lastPositionUpdateTime ?: 0L
                controller.registerCallback(callback, mainHandler)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not attach to session of $packageName", e)
            }
        }

        fun release() {
            runCatching { controller.unregisterCallback(callback) }
        }

        fun candidate(id: Int) = SessionCandidate(
            id = id,
            packageName = packageName,
            status = lastStatus,
            lastActiveElapsedMs = lastActiveElapsedMs,
            order = order,
        )

        private fun updateMetadata(m: MediaMetadata?) {
            val snapshot = SessionSnapshots.metadata(m)
            metadata = snapshot
            artworkKey = MediaStateMapper.artworkKey(
                packageName = packageName,
                metadata = snapshot,
                notifRevision = bridge.mediaArtworkRevision.value,
            )
        }
    }

    private companion object {
        const val TAG = "DriveMediaRepo"
        const val STOP_TIMEOUT_MS = 5_000L

        fun accessOf(granted: Boolean) = if (granted) MediaAccessState.GRANTED else MediaAccessState.NOT_GRANTED
    }
}
