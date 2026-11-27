package com.driveos.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        DriverProfileEntity::class,
        DestinationEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class DriveDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun destinationDao(): DestinationDao
}
