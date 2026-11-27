package com.driveos.app.di

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.driveos.core.projection.capture.ProjectionContentProvider
import com.driveos.feature.dashboard.DashboardRoute
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Provides the live adaptive [DashboardRoute] as the Compose content tree rendered inside the
 * Mode B1 `VirtualDisplay` `Presentation` on connected head units.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppProjectionModule {

    @Provides
    @Singleton
    fun provideProjectionContentProvider(): ProjectionContentProvider =
        ProjectionContentProvider { _, _ ->
            DashboardRoute(modifier = Modifier.fillMaxSize())
        }
}
