package com.tribalflix.app.download

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [DownloadEntity::class], version = 2, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "tribalflix_downloads.db"
                )
                    // An explicit migration, never a destructive one: the
                    // fallback would silently wipe a user's downloads on any
                    // future version bump.
                    .addMigrations(DownloadMigration.MIGRATION_1_2)
                    .build().also { instance = it }
            }
    }
}
