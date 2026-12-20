package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "words")
data class WordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val englishWord: String,
    val baladiMeaning: String,
    val fushaMeaning: String,
    val simpleExplanation: String = "",
    val source: String,
    val contextNote: String = "",
    val createdAt: Long = System.currentTimeMillis()
) {
    fun meaningFor(dialect: DisplayDialect): String =
        if (dialect == DisplayDialect.BALADI) baladiMeaning else fushaMeaning

    val wordSource: WordSource
        get() = WordSource.fromKey(source)
}
