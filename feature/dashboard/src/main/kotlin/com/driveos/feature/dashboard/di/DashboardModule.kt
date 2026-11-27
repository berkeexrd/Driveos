package com.driveos.feature.dashboard.di

import com.driveos.core.model.ExternalWidgetRepository
import com.driveos.feature.dashboard.widget.ExternalWidgetRepositoryImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DashboardModule {

    @Binds
    @Singleton
    abstract fun bindExternalWidgetRepository(
        impl: ExternalWidgetRepositoryImpl,
    ): ExternalWidgetRepository
}
