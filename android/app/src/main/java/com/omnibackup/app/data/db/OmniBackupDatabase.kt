package com.omnibackup.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    @TypeConverter
    fun fromBackupStatus(value: BackupStatus): String = value.name

    @TypeConverter
    fun toBackupStatus(value: String): BackupStatus = BackupStatus.valueOf(value)

    @TypeConverter
    fun fromLogLevel(value: LogLevel): String = value.name

    @TypeConverter
    fun toLogLevel(value: String): LogLevel = LogLevel.valueOf(value)

    @TypeConverter
    fun fromLogCategory(value: LogCategory): String = value.name

    @TypeConverter
    fun toLogCategory(value: String): LogCategory = LogCategory.valueOf(value)
}

@Database(
    entities = [
        MediaItemEntity::class,
        FolderRuleEntity::class,
        BackupLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class OmniBackupDatabase : RoomDatabase() {
    abstract fun mediaItemDao(): MediaItemDao
    abstract fun folderRuleDao(): FolderRuleDao
    abstract fun backupLogDao(): BackupLogDao

    companion object {
        @Volatile
        private var INSTANCE: OmniBackupDatabase? = null

        fun getInstance(context: Context): OmniBackupDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    OmniBackupDatabase::class.java,
                    "omnibackup.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
