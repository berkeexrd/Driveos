package com.driveos.core.projection.di

import com.driveos.core.model.ProjectionController
import com.driveos.core.model.ProjectionReceiver
import com.driveos.core.projection.capture.ProjectionContentProvider
import com.driveos.core.projection.session.ProjectionControllerImpl
import com.driveos.core.projection.session.ProjectionReceiverImpl
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt bindings for Mode B projection.
 *
 * `:app` may provide a `@Binds @Singleton` binding for [ProjectionContentProvider] (wrapping
 * `DashboardRoute`) to render the live DriveOS dashboard on the B1 virtual display; if omitted,
 * [ProjectionControllerImpl] falls back to `DefaultProjectionContentProvider`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ProjectionModule {
    @Binds
    @Singleton
    abstract fun bindProjectionController(impl: ProjectionControllerImpl): ProjectionController

    @Binds
    @Singleton
    abstract fun bindProjectionReceiver(impl: ProjectionReceiverImpl): ProjectionReceiver

    @BindsOptionalOf
    abstract fun optionalProjectionContentProvider(): ProjectionContentProvider
}
