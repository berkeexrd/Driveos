package com.driveos.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.driveos.core.data.enumByNameOrDefault
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DriverProfile
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.NavApp
import com.driveos.core.model.SpeedAlertSettings
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.UnitSettings
import com.driveos.core.model.WidgetArrangement
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

internal val dataJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    allowStructuredMapKeys = true
}

@Entity(tableName = "driver_profiles")
data class DriverProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val vehicleName: String,
    val themeJson: String,
    val arrangementsJson: String,
    val preferredNavApp: String,
    val speedAlertEnabled: Boolean,
    val speedAlertToleranceKph: Int,
    val speedAlertAudioEnabled: Boolean,
    val speedUnit: String,
    val temperatureUnit: String,
    val use24HourClock: Boolean,
    val favoriteDestinationIdsJson: String,
    val favoriteContactsJson: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "destinations",
    indices = [
        Index(value = ["kind"]),
        Index(value = ["kind", "lastUsedEpochMs"]),
    ],
)
data class DestinationEntity(
    @PrimaryKey val id: String,
    val label: String,
    val lat: Double,
    val lon: Double,
    val kind: String,
    val address: String?,
    val lastUsedEpochMs: Long,
)

private val arrangementsSerializer = MapSerializer(LayoutMode.serializer(), WidgetArrangement.serializer())
private val stringListSerializer = ListSerializer(String.serializer())
private val contactsSerializer = ListSerializer(FavoriteContact.serializer())

internal fun DriverProfile.toEntity(): DriverProfileEntity {
    val norm = normalized()
    return DriverProfileEntity(
        id = norm.id,
        name = norm.name,
        vehicleName = norm.vehicleName,
        themeJson = dataJson.encodeToString(ThemeSettings.serializer(), norm.theme),
        arrangementsJson = dataJson.encodeToString(arrangementsSerializer, norm.arrangements),
        preferredNavApp = norm.preferredNavApp.name,
        speedAlertEnabled = norm.speedAlert.enabled,
        speedAlertToleranceKph = norm.speedAlert.toleranceKph,
        speedAlertAudioEnabled = norm.speedAlert.audioEnabled,
        speedUnit = norm.units.speed.name,
        temperatureUnit = norm.units.temperature.name,
        use24HourClock = norm.units.use24HourClock,
        favoriteDestinationIdsJson = dataJson.encodeToString(stringListSerializer, norm.favoriteDestinationIds),
        favoriteContactsJson = dataJson.encodeToString(contactsSerializer, norm.favoriteContacts),
        createdAtEpochMs = norm.createdAtEpochMs,
        updatedAtEpochMs = norm.updatedAtEpochMs,
    )
}

internal fun DriverProfileEntity.toDomain(): DriverProfile {
    val theme = runCatching { dataJson.decodeFromString(ThemeSettings.serializer(), themeJson) }
        .getOrDefault(ThemeSettings())
    val arrangements = runCatching { dataJson.decodeFromString(arrangementsSerializer, arrangementsJson) }
        .getOrDefault(emptyMap())
    val favDestIds = runCatching { dataJson.decodeFromString(stringListSerializer, favoriteDestinationIdsJson) }
        .getOrDefault(emptyList())
    val favContacts = runCatching { dataJson.decodeFromString(contactsSerializer, favoriteContactsJson) }
        .getOrDefault(emptyList())
    return DriverProfile(
        id = id,
        name = name,
        vehicleName = vehicleName,
        theme = theme,
        arrangements = arrangements,
        preferredNavApp = enumByNameOrDefault(preferredNavApp, NavApp.BUILT_IN),
        speedAlert = SpeedAlertSettings(
            enabled = speedAlertEnabled,
            toleranceKph = speedAlertToleranceKph,
            audioEnabled = speedAlertAudioEnabled,
        ),
        units = UnitSettings(
            speed = enumByNameOrDefault(speedUnit, SpeedUnit.KPH),
            temperature = enumByNameOrDefault(temperatureUnit, TemperatureUnit.CELSIUS),
            use24HourClock = use24HourClock,
        ),
        favoriteDestinationIds = favDestIds,
        favoriteContacts = favContacts,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    ).normalized()
}

internal fun Destination.toEntity(lastUsedEpochMs: Long): DestinationEntity = DestinationEntity(
    id = id,
    label = label,
    lat = point.lat,
    lon = point.lon,
    kind = kind.name,
    address = address,
    lastUsedEpochMs = lastUsedEpochMs,
)

internal fun DestinationEntity.toDomain(): Destination = Destination(
    id = id,
    label = label,
    point = GeoPoint(lat = lat.coerceIn(-90.0, 90.0), lon = lon.coerceIn(-180.0, 180.0)),
    kind = enumByNameOrDefault(kind, DestinationKind.FAVORITE),
    address = address,
)
