package com.driveos.core.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import androidx.room.Room
import com.driveos.core.data.AppSettingsSerializer
import com.driveos.core.data.db.DestinationDao
import com.driveos.core.data.db.DriveDatabase
import com.driveos.core.data.db.ProfileDao
import com.driveos.core.data.proto.AppSettingsProto
import com.driveos.core.data.repository.DestinationRepositoryImpl
import com.driveos.core.data.repository.ProfileRepositoryImpl
import com.driveos.core.data.repository.SettingsRepositoryImpl
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.ProfileRepository
import com.driveos.core.model.SettingsRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

@Module
@InstallIn(SingletonComponent::class)
object DataStorageModule {

    private const val SETTINGS_PROTO_FILE = "driveos_app_settings.pb"
    private const val DATABASE_NAME = "driveos.db"

    @Provides
    @Singleton
    fun provideAppSettingsDataStore(
        @ApplicationContext context: Context,
        serializer: AppSettingsSerializer,
        @Dispatcher(DriveDispatchers.IO) ioDispatcher: CoroutineDispatcher,
    ): DataStore<AppSettingsProto> = DataStoreFactory.create(
        serializer = serializer,
        corruptionHandler = ReplaceFileCorruptionHandler { AppSettingsProto.getDefaultInstance() },
        scope = CoroutineScope(SupervisorJob() + ioDispatcher),
        produceFile = { context.dataStoreFile(SETTINGS_PROTO_FILE) },
    )

    @Provides
    @Singleton
    fun provideDriveDatabase(
        @ApplicationContext context: Context,
    ): DriveDatabase = Room.databaseBuilder(
        context,
        DriveDatabase::class.java,
        DATABASE_NAME,
    ).build()

    @Provides
    fun provideProfileDao(db: DriveDatabase): ProfileDao = db.profileDao()

    @Provides
    fun provideDestinationDao(db: DriveDatabase): DestinationDao = db.destinationDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DataRepositoryModule {

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindProfileRepository(impl: ProfileRepositoryImpl): ProfileRepository

    @Binds
    @Singleton
    abstract fun bindDestinationRepository(impl: DestinationRepositoryImpl): DestinationRepository
}
