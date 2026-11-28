package com.driveos.core.map.di

import com.driveos.core.map.nav.NavigationHandoffImpl
import com.driveos.core.map.nav.NavigationRepositoryImpl
import com.driveos.core.map.settings.MapServiceSettings
import com.driveos.core.map.settings.SharedPrefsMapServiceSettings
import com.driveos.core.map.voice.NavVoiceController
import com.driveos.core.map.voice.NavigationVoiceEngine
import com.driveos.core.model.NavigationHandoff
import com.driveos.core.model.NavigationRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MapModule {
    @Binds
    @Singleton
    abstract fun bindNavigationRepository(impl: NavigationRepositoryImpl): NavigationRepository

    @Binds
    @Singleton
    abstract fun bindNavigationHandoff(impl: NavigationHandoffImpl): NavigationHandoff

    @Binds
    @Singleton
    abstract fun bindMapServiceSettings(impl: SharedPrefsMapServiceSettings): MapServiceSettings

    @Binds
    @Singleton
    abstract fun bindNavVoiceController(impl: NavigationVoiceEngine): NavVoiceController
}
