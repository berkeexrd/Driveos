package com.driveos.core.data.repository

import androidx.datastore.core.DataStore
import com.driveos.core.data.applyAppSettings
import com.driveos.core.data.proto.AppSettingsProto
import com.driveos.core.data.toDomainAppSettings
import com.driveos.core.model.AppSettings
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.NavApp
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.SpeedAlertSettings
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.UnitSettings
import com.driveos.core.model.WidgetArrangement
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    private val dataStore: DataStore<AppSettingsProto>,
    private val profileRepository: ProfileRepositoryImpl,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
) : SettingsRepository {

    override val appSettings: Flow<AppSettings> =
        dataStore.data
            .map { it.toDomainAppSettings() }
            .distinctUntilChanged()

    override val theme: Flow<ThemeSettings> =
        profileRepository.activeProfile
            .map { it.theme.normalized() }
            .distinctUntilChanged()

    override val arrangements: Flow<Map<LayoutMode, WidgetArrangement>> =
        profileRepository.activeProfile
            .map { profile ->
                LayoutMode.entries.associateWith { mode -> profile.arrangementFor(mode) }
            }
            .distinctUntilChanged()

    override val speedAlertSettings: Flow<SpeedAlertSettings> =
        profileRepository.activeProfile
            .map { it.speedAlert }
            .distinctUntilChanged()

    override val units: Flow<UnitSettings> =
        profileRepository.activeProfile
            .map { it.units }
            .distinctUntilChanged()

    override val preferredNavApp: Flow<NavApp> =
        profileRepository.activeProfile
            .map { it.preferredNavApp }
            .distinctUntilChanged()

    override fun arrangement(mode: LayoutMode): Flow<WidgetArrangement> =
        profileRepository.activeProfile
            .map { it.arrangementFor(mode) }
            .distinctUntilChanged()

    override suspend fun updateTheme(transform: (ThemeSettings) -> ThemeSettings) {
        profileRepository.updateActive { profile ->
            profile.copy(theme = transform(profile.theme).normalized())
        }
    }

    override suspend fun updateArrangement(arrangement: WidgetArrangement) {
        val norm = arrangement.normalized()
        profileRepository.updateActive { profile ->
            profile.copy(arrangements = profile.arrangements + (norm.mode to norm))
        }
    }

    override suspend fun resetArrangement(mode: LayoutMode) {
        profileRepository.updateActive { profile ->
            profile.copy(arrangements = profile.arrangements - mode)
        }
    }

    override suspend fun updateSpeedAlert(transform: (SpeedAlertSettings) -> SpeedAlertSettings) {
        profileRepository.updateActive { profile ->
            val updated = transform(profile.speedAlert)
            profile.copy(speedAlert = updated.copy(toleranceKph = updated.toleranceKph.coerceIn(0, 30)))
        }
    }

    override suspend fun updateUnits(transform: (UnitSettings) -> UnitSettings) {
        profileRepository.updateActive { profile ->
            profile.copy(units = transform(profile.units))
        }
    }

    override suspend fun setPreferredNavApp(app: NavApp) {
        profileRepository.updateActive { profile ->
            profile.copy(preferredNavApp = app)
        }
    }

    override suspend fun updateAppSettings(transform: (AppSettings) -> AppSettings) {
        withContext(ioDispatcher) {
            dataStore.updateData { proto ->
                val updated = transform(proto.toDomainAppSettings())
                proto.toBuilder().applyAppSettings(updated).build()
            }
        }
    }
}
