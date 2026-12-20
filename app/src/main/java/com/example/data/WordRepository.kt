package com.example.data

import kotlinx.coroutines.flow.Flow

class WordRepository(private val dao: WordDao) {
    val allWords: Flow<List<WordEntity>> = dao.observeAll()

    fun recentWords(limit: Int = 5): Flow<List<WordEntity>> = dao.observeRecent(limit)

    fun searchWords(query: String, source: WordSource?): Flow<List<WordEntity>> =
        dao.searchWords(query.trim(), source?.storageKey)

    suspend fun saveTranslatedWords(
        words: List<TranslatedWord>,
        source: WordSource,
        contextNote: String = ""
    ) {
        if (words.isEmpty()) return
        val now = System.currentTimeMillis()
        words.forEachIndexed { index, item ->
            val cleanedEnglish = item.englishWord.trim()
            val cleanedBaladi = item.baladiMeaning.trim()
            val cleanedFusha = item.fushaMeaning.trim()
            val cleanedExplanation = item.simpleExplanation.trim()
            if (cleanedEnglish.isEmpty() || (cleanedBaladi.isEmpty() && cleanedFusha.isEmpty())) {
                return@forEachIndexed
            }
            val existing = dao.findByEnglishWord(cleanedEnglish)
            val entity = WordEntity(
                id = existing?.id ?: 0L,
                englishWord = cleanedEnglish,
                baladiMeaning = cleanedBaladi.ifEmpty { cleanedFusha },
                fushaMeaning = cleanedFusha.ifEmpty { cleanedBaladi },
                simpleExplanation = cleanedExplanation.ifEmpty { existing?.simpleExplanation.orEmpty() },
                source = source.storageKey,
                contextNote = contextNote.take(160),
                createdAt = now + (words.size - index)
            )
            dao.insert(entity)
        }
    }

    suspend fun deleteById(id: Long) = dao.deleteById(id)

    suspend fun clearAll() = dao.clearAll()
}
