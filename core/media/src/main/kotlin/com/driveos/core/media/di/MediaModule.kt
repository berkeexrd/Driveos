package com.driveos.core.media.di

import com.driveos.core.media.MediaRepositoryImpl
import com.driveos.core.media.artwork.MediaArtworkProviderImpl
import com.driveos.core.media.comms.CommsRepositoryImpl
import com.driveos.core.media.comms.SmartNotificationPriorityFilter
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.MediaArtworkProvider
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.NotificationPriorityFilter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class MediaModule {
    @Binds
    @Singleton
    abstract fun bindMediaRepository(impl: MediaRepositoryImpl): MediaRepository

    @Binds
    @Singleton
    abstract fun bindMediaArtworkProvider(impl: MediaArtworkProviderImpl): MediaArtworkProvider

    @Binds
    @Singleton
    abstract fun bindCommsRepository(impl: CommsRepositoryImpl): CommsRepository

    @Binds
    @Singleton
    abstract fun bindNotificationPriorityFilter(
        impl: SmartNotificationPriorityFilter,
    ): NotificationPriorityFilter
}
