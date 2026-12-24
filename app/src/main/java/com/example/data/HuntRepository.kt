package com.example.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

class HuntRepository(
    private val context: Context,
    private val huntDao: HuntDao
) {
    val allHunts: Flow<List<HuntEntity>> = huntDao.observeAll()

    fun observeHunt(id: Long): Flow<HuntEntity?> = huntDao.observeById(id)

    suspend fun getHunt(id: Long): HuntEntity? = huntDao.getById(id)

    suspend fun insertHunt(hunt: HuntEntity): Long = huntDao.insert(hunt)

    suspend fun updateHunt(hunt: HuntEntity) = huntDao.update(hunt)

    suspend fun chooseCandidate(huntId: Long, candidate: CandidateLink) {
        val existing = huntDao.getById(huntId) ?: return
        huntDao.update(
            existing.copy(
                title = candidate.verifiedTitle ?: candidate.title,
                url = candidate.url,
                domain = candidate.domain,
                httpStatus = candidate.httpStatus,
                sourceType = "user_picked",
                status = HuntStatus.HIGH_CONFIDENCE.name,
                candidatesJson = CandidateCodec.encode(listOf(candidate)),
                summary = "تم اعتماد الرابط وتسميته وحفظه في المكتبة.",
                errorMessage = null,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun renameHunt(huntId: Long, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        val existing = huntDao.getById(huntId) ?: return
        huntDao.update(
            existing.copy(
                title = trimmed,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteHunt(id: Long) {
        val existing = huntDao.getById(id)
        huntDao.deleteById(id)
        existing?.thumbnailPath?.let { path ->
            withContext(Dispatchers.IO) {
                runCatching { File(path).delete() }
            }
        }
    }

    suspend fun clearAll() {
        huntDao.deleteAll()
        withContext(Dispatchers.IO) {
            runCatching {
                File(context.filesDir, "hunts").deleteRecursively()
            }
        }
    }
}
