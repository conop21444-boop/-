package com.example

import com.example.ai.GeminiTranslationService
import com.example.ai.GroundedCandidate
import com.example.data.TranslatedWord
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiGroundingTest {

    private fun candidate(
        eng: String,
        spoken: String,
        confidence: String = "high",
        baladi: String = "معنى"
    ) = GroundedCandidate(
        word = TranslatedWord(
            englishWord = eng,
            baladiMeaning = baladi,
            fushaMeaning = baladi,
            simpleExplanation = "شرح بسيط"
        ),
        spokenForm = spoken,
        confidence = confidence
    )

    @Test
    fun `blocks hallucinated terms when heardText is empty`() {
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("Cash flow", "كاش فلو"), ""))
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("KPI", "KPI"), "   "))
    }

    @Test
    fun `blocks hallucinated term not present in heardText`() {
        val heard = "إحنا النهارده هنتكلم عن الشغل والوقت"
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("Branding", "براندنج"), heard))
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("Mindset", "مايندسيت"), heard))
    }

    @Test
    fun `blocks low confidence candidates even when spokenForm matches`() {
        val heard = "ممكن نعمل سكيلينج بعدين"
        assertFalse(
            GeminiTranslationService.isGroundedInTranscript(
                candidate("Scaling", "سكيلينج", confidence = "low"),
                heard
            )
        )
        assertTrue(
            GeminiTranslationService.isGroundedInTranscript(
                candidate("Scaling", "سكيلينج", confidence = "medium"),
                heard
            )
        )
    }

    @Test
    fun `blocks non-Latin englishWord entries`() {
        val heard = "النهارده بنتكلم عن مشروع"
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("مشروع", "مشروع"), heard))
    }

    @Test
    fun `allows Arabic-ized English via morphological stem matching`() {
        val heard = "هما بيفوكسوا على المنتج الجديد"
        assertTrue(GeminiTranslationService.isGroundedInTranscript(candidate("Focus", "فوكس"), heard))

        val heard2 = "لازم نهتم بالبراندنج بتاعنا"
        assertTrue(GeminiTranslationService.isGroundedInTranscript(candidate("Branding", "براندنج"), heard2))
    }

    @Test
    fun `allows direct English term with diacritic or case differences`() {
        val heard = "our main goal is customer RETENTION this quarter"
        assertTrue(GeminiTranslationService.isGroundedInTranscript(candidate("Retention", "retention"), heard))
    }

    @Test
    fun `rejects trivial filler words`() {
        val heard = "ok yes I know this is fine"
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("ok", "ok"), heard))
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("yes", "yes"), heard))
        assertFalse(GeminiTranslationService.isGroundedInTranscript(candidate("the", "the"), heard))
    }
}
