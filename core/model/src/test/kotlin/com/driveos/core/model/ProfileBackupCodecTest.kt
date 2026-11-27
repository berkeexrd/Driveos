package com.driveos.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProfileBackupCodecTest {

    private val profile = DriverProfile(
        id = "p1",
        name = "Berke",
        vehicleName = "Civic",
        theme = ThemeSettings(accentArgb = 0xFF00FF00.toInt(), fontScale = 1.1f),
        arrangements = mapOf(
            LayoutMode.PORTRAIT to WidgetArrangement.default(LayoutMode.PORTRAIT).hide(DashboardWidget.MEDIA_PLAYER),
        ),
        preferredNavApp = NavApp.WAZE,
        favoriteContacts = listOf(FavoriteContact("c1", "Mom", "+900000000")),
    )
    private val backup = ProfileBackup(
        exportedAtEpochMs = 1_700_000_000_000,
        appVersion = "1.0.0",
        activeProfileId = "p1",
        profiles = listOf(profile),
        destinations = listOf(Destination("h", "Home", GeoPoint(41.0, 29.0), DestinationKind.HOME)),
    )

    @Test
    fun roundTrip_preservesEverything() {
        val decoded = ProfileBackupCodec.decode(ProfileBackupCodec.encode(backup)).getOrThrow()
        assertThat(decoded).isEqualTo(backup.copy(profiles = listOf(profile.normalized())))
        assertThat(decoded.profiles.single().arrangementFor(LayoutMode.PORTRAIT).isVisible(DashboardWidget.MEDIA_PLAYER))
            .isFalse()
    }

    @Test
    fun newerSchema_isRejected() {
        val json = ProfileBackupCodec.encode(backup.copy(schemaVersion = ProfileBackup.CURRENT_SCHEMA_VERSION + 1))
        val error = ProfileBackupCodec.decode(json).exceptionOrNull()
        assertThat(error).isInstanceOf(ProfileImportException.UnsupportedSchemaVersion::class.java)
        assertThat(ProfileBackupCodec.peekSchemaVersion(json)).isEqualTo(ProfileBackup.CURRENT_SCHEMA_VERSION + 1)
    }

    @Test
    fun missingSchemaVersion_isRejected() {
        val json = """{"format":"driveos.profile-backup","backup":{"exportedAtEpochMs":1,"appVersion":"x","profiles":[]}}"""
        assertThat(ProfileBackupCodec.decode(json).exceptionOrNull())
            .isInstanceOf(ProfileImportException.MissingSchemaVersion::class.java)
    }

    @Test
    fun malformedJson_andForeignFormat_areRejected() {
        assertThat(ProfileBackupCodec.decode("{not json").exceptionOrNull())
            .isInstanceOf(ProfileImportException.MalformedJson::class.java)
        assertThat(ProfileBackupCodec.decode("""{"format":"other","backup":{}}""").exceptionOrNull())
            .isInstanceOf(ProfileImportException.Invalid::class.java)
    }

    @Test
    fun unknownKeys_ignored_minimalProfile_getsDefaults_andValuesClamped() {
        val json = """
            {"format":"driveos.profile-backup","futureField":true,
             "backup":{"schemaVersion":1,"exportedAtEpochMs":1,"appVersion":"x","activeProfileId":"missing",
               "profiles":[{"id":"a","name":"A","theme":{"fontScale":9.0,"cornerRadiusScale":0.0}}]}}
        """.trimIndent()
        val decoded = ProfileBackupCodec.decode(json).getOrThrow()
        val p = decoded.profiles.single()
        assertThat(p.theme.fontScale).isEqualTo(ThemeSettings.FONT_SCALE_RANGE.endInclusive)
        assertThat(p.theme.cornerRadiusScale).isEqualTo(ThemeSettings.CORNER_SCALE_RANGE.start)
        assertThat(p.theme.accentArgb).isEqualTo(ThemeSettings.DEFAULT_ACCENT_ARGB)
        assertThat(decoded.activeProfileId).isEqualTo("a")
    }

    @Test
    fun duplicateIds_andInvalidCoordinates_areRejected() {
        val dup = ProfileBackupCodec.encode(backup.copy(profiles = listOf(profile, profile)))
        assertThat(ProfileBackupCodec.decode(dup).exceptionOrNull()).isInstanceOf(ProfileImportException.Invalid::class.java)
        val badPoint = ProfileBackupCodec.encode(backup).replace("\"lat\": 41.0", "\"lat\": 141.0")
        assertThat(ProfileBackupCodec.decode(badPoint).exceptionOrNull()).isInstanceOf(ProfileImportException::class.java)
    }
}
