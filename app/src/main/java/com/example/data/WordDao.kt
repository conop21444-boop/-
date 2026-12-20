package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WordDao {
    @Query("SELECT * FROM words ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<WordEntity>>

    @Query("SELECT * FROM words ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<WordEntity>>

    @Query(
        """
        SELECT * FROM words
        WHERE (:source IS NULL OR source = :source)
          AND (
              :query = ''
              OR LOWER(englishWord) LIKE '%' || LOWER(:query) || '%'
              OR baladiMeaning LIKE '%' || :query || '%'
              OR fushaMeaning LIKE '%' || :query || '%'
              OR simpleExplanation LIKE '%' || :query || '%'
          )
        ORDER BY createdAt DESC
        """
    )
    fun searchWords(query: String, source: String?): Flow<List<WordEntity>>

    @Query("SELECT * FROM words WHERE LOWER(englishWord) = LOWER(:englishWord) LIMIT 1")
    suspend fun findByEnglishWord(englishWord: String): WordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(word: WordEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(words: List<WordEntity>)

    @Query("DELETE FROM words WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM words")
    suspend fun clearAll()
}
