package com.example.data

enum class WordSource(val storageKey: String, val labelAr: String) {
    AUDIO("audio", "فيديو");

    companion object {
        fun fromKey(@Suppress("UNUSED_PARAMETER") key: String): WordSource = AUDIO
    }
}

enum class DisplayDialect(val storageKey: String, val labelAr: String) {
    BALADI("baladi", "بالبلدي"),
    FUSHA("fusha", "فصحى");

    companion object {
        fun fromKey(key: String): DisplayDialect =
            entries.firstOrNull { it.storageKey == key } ?: BALADI
    }

    fun toggle(): DisplayDialect = if (this == BALADI) FUSHA else BALADI
}

data class TranslatedWord(
    val englishWord: String,
    val baladiMeaning: String,
    val fushaMeaning: String,
    val simpleExplanation: String = ""
)
