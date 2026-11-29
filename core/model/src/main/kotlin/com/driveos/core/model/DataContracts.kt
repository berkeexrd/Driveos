package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * Persistence contracts implemented in :core:data (Proto DataStore + Room), bound via Hilt @Binds @Singleton.
 * All writes are atomic and main-safe; flows emit the persisted value (distinctUntilChanged).
 */

/** App-global (non-profile) settings. */
@Immutable
data class AppSettings(
    val activeProfileId: String = DriverProfile.DEFAULT_ID,
    val onboardingCompleted: Boolean = false,
    val telemetryEnabled: Boolean = false,
    /** Dock destination selected last; restored on start. */
    val lastDockDestination: DockDestination = DockDestination.NAVIGATION,
    /** When false (default), destination address search keyboard remains usable while driving (passenger use). */
    val lockSearchWhileDriving: Boolean = false,
)

/**
 * Settings facade over the *active* [DriverProfile] plus [AppSettings]. Every update targets the active
 * profile and bumps its `updatedAtEpochMs`. Theme writes are cheap enough for live preview (debounce sliders
 * in the UI, ~150 ms).
 */
interface SettingsRepository {
    val appSettings: Flow<AppSettings>

    /** Active profile's normalized theme. */
    val theme: Flow<ThemeSettings>

    /** Active profile's arrangements for all modes (defaults filled in, normalized). */
    val arrangements: Flow<Map<LayoutMode, WidgetArrangement>>

    val speedAlertSettings: Flow<SpeedAlertSettings>

    val units: Flow<UnitSettings>

    val preferredNavApp: Flow<NavApp>

    fun arrangement(mode: LayoutMode): Flow<WidgetArrangement>

    suspend fun updateTheme(transform: (ThemeSettings) -> ThemeSettings)

    /** Persists `arrangement.normalized()` for `arrangement.mode`. */
    suspend fun updateArrangement(arrangement: WidgetArrangement)

    suspend fun resetArrangement(mode: LayoutMode)

    suspend fun updateSpeedAlert(transform: (SpeedAlertSettings) -> SpeedAlertSettings)

    suspend fun updateUnits(transform: (UnitSettings) -> UnitSettings)

    suspend fun setPreferredNavApp(app: NavApp)

    suspend fun updateAppSettings(transform: (AppSettings) -> AppSettings)
}

/**
 * Driver/vehicle profiles + JSON backup (uses [ProfileBackupCodec]).
 * Invariant: there is always at least one profile; on first launch [DriverProfile.default] is created.
 */
interface ProfileRepository {
    val profiles: Flow<List<DriverProfile>>

    /** Currently active profile (hot; initial value is the default profile until storage is read). */
    val activeProfile: StateFlow<DriverProfile>

    /** Creates a profile with default theme/arrangements (new UUID id) and returns it. */
    suspend fun create(name: String, vehicleName: String): DriverProfile

    /** Replaces the profile with the same id (stored normalized). */
    suspend fun update(profile: DriverProfile)

    /** Deletes a profile; fails with IllegalStateException when it is the last one. Active falls back to first. */
    suspend fun delete(profileId: String): Result<Unit>

    suspend fun setActive(profileId: String)

    /** Full backup (all profiles + saved destinations) as JSON. */
    suspend fun exportJson(): String

    /** Imports a backup; failures carry a [ProfileImportException]. */
    suspend fun importJson(json: String, mode: ImportMode = ImportMode.MERGE): Result<ImportSummary>
}

/**
 * Saved and recent destinations (Room). HOME and WORK are unique (setting a new one replaces the old).
 * Recents are capped (e.g. 20, LRU by last use).
 */
interface DestinationRepository {
    val home: Flow<Destination?>

    val work: Flow<Destination?>

    val favorites: Flow<List<Destination>>

    val recents: Flow<List<Destination>>

    /** Inserts or updates by id; for HOME/WORK replaces the previous one of that kind. */
    suspend fun save(destination: Destination)

    suspend fun recordRecent(destination: Destination)

    suspend fun remove(destinationId: String)

    /** All saved destinations (for backups). */
    suspend fun all(): List<Destination>

    /** Bulk insert/replace (used by profile import). */
    suspend fun replaceAll(destinations: List<Destination>, merge: Boolean)
}
