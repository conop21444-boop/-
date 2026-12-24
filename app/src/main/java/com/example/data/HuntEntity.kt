package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "hunts")
data class HuntEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val url: String = "",
    val domain: String = "",
    val ocrText: String = "",
    val searchQuery: String = "",
    val summary: String = "",
    val status: String = HuntStatus.PROCESSING.name,
    val candidatesJson: String = "[]",
    val httpStatus: Int? = null,
    val sourceType: String = "none",
    val thumbnailPath: String? = null,
    val frameCount: Int = 1,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val statusEnum: HuntStatus
        get() = HuntStatus.fromName(status)

    val candidates: List<CandidateLink>
        get() = CandidateCodec.decode(candidatesJson)
}
