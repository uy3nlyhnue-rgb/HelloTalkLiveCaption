package com.hellotalk.livecaption.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedPhraseDao {
    @Query("SELECT * FROM saved_phrases ORDER BY timestamp DESC")
    fun getAllPhrases(): Flow<List<SavedPhrase>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(phrase: SavedPhrase): Long

    @Delete
    suspend fun delete(phrase: SavedPhrase)

    @Query("DELETE FROM saved_phrases WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM saved_phrases")
    suspend fun clearAll()
}
