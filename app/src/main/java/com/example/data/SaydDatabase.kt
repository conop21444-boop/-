package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [HuntEntity::class], version = 1, exportSchema = false)
abstract class SaydDatabase : RoomDatabase() {
    abstract fun huntDao(): HuntDao

    companion object {
        @Volatile
        private var instance: SaydDatabase? = null

        fun getInstance(context: Context): SaydDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SaydDatabase::class.java,
                    "sayd_hunts.db"
                ).build().also { instance = it }
            }
        }
    }
}
