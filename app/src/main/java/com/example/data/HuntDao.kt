package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface HuntDao {
    @Query("SELECT * FROM hunts ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<HuntEntity>>

    @Query("SELECT * FROM hunts WHERE id = :id LIMIT 1")
    fun observeById(id: Long): Flow<HuntEntity?>

    @Query("SELECT * FROM hunts WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): HuntEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(hunt: HuntEntity): Long

    @Update
    suspend fun update(hunt: HuntEntity)

    @Query("DELETE FROM hunts WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM hunts")
    suspend fun deleteAll()
}
