package com.televault.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        MediaItemEntity::class,
        DriveFolderEntity::class,
        DriveFileEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class TeleVaultDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun driveFolderDao(): DriveFolderDao
    abstract fun driveFileDao(): DriveFileDao

    companion object {
        private const val DB_NAME = "televault.db"

        fun create(context: Context): TeleVaultDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                TeleVaultDatabase::class.java,
                DB_NAME
            )
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
