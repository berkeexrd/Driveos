package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Display unit preferences (internal values always metric). */
@Immutable
@Serializable
data class UnitSettings(
    val speed: SpeedUnit = SpeedUnit.KPH,
    val temperature: TemperatureUnit = TemperatureUnit.CELSIUS,
    val use24HourClock: Boolean = true,
)

/**
 * A per-driver / per-vehicle profile: everything the customization engine persists.
 *
 * @property arrangements user overrides per [LayoutMode]; missing modes fall back to
 *   [WidgetArrangement.default] (use [arrangementFor]).
 * @property favoriteDestinationIds ids of saved [Destination]s (stored by [DestinationRepository]).
 * @property favoriteContacts quick-call favorites (embedded so they travel with backups).
 */
@Immutable
@Serializable
data class DriverProfile(
    val id: String,
    val name: String,
    val vehicleName: String = "",
    val theme: ThemeSettings = ThemeSettings(),
    val arrangements: Map<LayoutMode, WidgetArrangement> = emptyMap(),
    val preferredNavApp: NavApp = NavApp.BUILT_IN,
    val speedAlert: SpeedAlertSettings = SpeedAlertSettings(),
    val units: UnitSettings = UnitSettings(),
    val favoriteDestinationIds: List<String> = emptyList(),
    val favoriteContacts: List<FavoriteContact> = emptyList(),
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
) {
    fun arrangementFor(mode: LayoutMode): WidgetArrangement =
        arrangements[mode]?.takeIf { it.mode == mode }?.normalized() ?: WidgetArrangement.default(mode)

    /** Canonical copy: theme clamped, arrangements normalized and keyed consistently. */
    fun normalized(): DriverProfile = copy(
        theme = theme.normalized(),
        arrangements = arrangements.mapValues { (mode, a) -> a.copy(mode = mode).normalized() },
    )

    companion object {
        const val DEFAULT_ID = "default"

        fun default(nowEpochMs: Long = 0L): DriverProfile = DriverProfile(
            id = DEFAULT_ID,
            name = "Driver",
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs,
        )
    }
}

/**
 * Versioned JSON backup of all profiles (+ saved destinations so Home/Work survive a restore).
 *
 * Schema policy: [schemaVersion] increments on any breaking change; [ProfileBackupCodec.decode] accepts
 * versions `1..CURRENT_SCHEMA_VERSION` (migrating older ones) and rejects newer ones. Additive optional
 * fields do NOT bump the version (unknown keys are ignored on import).
 */
@Immutable
@Serializable
data class ProfileBackup(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val appVersion: String,
    val activeProfileId: String?,
    val profiles: List<DriverProfile>,
    val destinations: List<Destination> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val FORMAT: String = "driveos.profile-backup"
    }
}

/** Errors produced by [ProfileBackupCodec.decode]. */
sealed class ProfileImportException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class MalformedJson(cause: Throwable) : ProfileImportException("Backup is not valid DriveOS JSON", cause)
    class MissingSchemaVersion : ProfileImportException("Backup has no schemaVersion")
    class UnsupportedSchemaVersion(val found: Int, val supported: Int) :
        ProfileImportException("Backup schema v$found is newer than supported v$supported")
    class Invalid(reason: String) : ProfileImportException(reason)
}

/** How [ProfileRepository.importJson] combines a backup with existing data. */
enum class ImportMode {
    /** Profiles with the same id are overwritten, others are added. */
    MERGE,

    /** All existing profiles are replaced by the backup's profiles. */
    REPLACE,
}

/** Outcome of a successful import. */
@Immutable
data class ImportSummary(val profilesImported: Int, val destinationsImported: Int, val activeProfileId: String?)

/**
 * Pure (de)serialization of [ProfileBackup]. Used by [ProfileRepository] implementations; no I/O here.
 */
object ProfileBackupCodec {
    @PublishedApi
    internal val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
        allowStructuredMapKeys = true
    }

    @Serializable
    private data class Envelope(
        @SerialName("format") val format: String = ProfileBackup.FORMAT,
        @SerialName("backup") val backup: ProfileBackup,
    )

    /** Encodes a backup as pretty-printed JSON wrapped in a `{ "format", "backup" }` envelope. */
    fun encode(backup: ProfileBackup): String = json.encodeToString(Envelope.serializer(), Envelope(backup = backup))

    /**
     * Decodes and validates a backup. Never throws: failures are returned as
     * `Result.failure(ProfileImportException)`. Profiles are returned [DriverProfile.normalized].
     */
    fun decode(text: String): Result<ProfileBackup> {
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: SerializationException) {
            return Result.failure(ProfileImportException.MalformedJson(e))
        } catch (e: IllegalArgumentException) {
            return Result.failure(ProfileImportException.MalformedJson(e))
        }
        val format = root["format"]?.jsonPrimitive?.content
        if (format != ProfileBackup.FORMAT) {
            return Result.failure(ProfileImportException.Invalid("Not a DriveOS profile backup (format=$format)"))
        }
        val backupElement = root["backup"]?.let {
            runCatching { it.jsonObject }.getOrNull()
        } ?: return Result.failure(ProfileImportException.Invalid("Missing backup object"))
        val version = backupElement["schemaVersion"]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
            ?: return Result.failure(ProfileImportException.MissingSchemaVersion())
        if (version > ProfileBackup.CURRENT_SCHEMA_VERSION) {
            return Result.failure(
                ProfileImportException.UnsupportedSchemaVersion(version, ProfileBackup.CURRENT_SCHEMA_VERSION),
            )
        }
        if (version < 1) return Result.failure(ProfileImportException.Invalid("Invalid schemaVersion $version"))
        // Future: migrate(version -> CURRENT) on the JsonObject before decoding.
        val backup = try {
            json.decodeFromJsonElement(ProfileBackup.serializer(), backupElement)
        } catch (e: SerializationException) {
            return Result.failure(ProfileImportException.MalformedJson(e))
        } catch (e: IllegalArgumentException) {
            return Result.failure(ProfileImportException.Invalid(e.message ?: "Invalid backup content"))
        }
        if (backup.profiles.isEmpty()) return Result.failure(ProfileImportException.Invalid("Backup has no profiles"))
        val ids = backup.profiles.map { it.id }
        if (ids.any { it.isBlank() } || ids.toSet().size != ids.size) {
            return Result.failure(ProfileImportException.Invalid("Profile ids must be unique and non-blank"))
        }
        return Result.success(
            backup.copy(
                schemaVersion = ProfileBackup.CURRENT_SCHEMA_VERSION,
                profiles = backup.profiles.map { it.normalized() },
                activeProfileId = backup.activeProfileId?.takeIf { it in ids } ?: ids.first(),
            ),
        )
    }

    /** Reads the schema version without full decoding (null if absent/unparseable). */
    fun peekSchemaVersion(text: String): Int? = runCatching {
        json.parseToJsonElement(text).jsonObject["backup"]!!.jsonObject["schemaVersion"]!!.jsonPrimitive.int
    }.getOrNull()
}
