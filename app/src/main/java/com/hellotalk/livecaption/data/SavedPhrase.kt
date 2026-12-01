package com.hellotalk.livecaption.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "saved_phrases")
data class SavedPhrase(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val englishText: String,
    val vietnameseText: String,
    val timestamp: Long = System.currentTimeMillis()
)
