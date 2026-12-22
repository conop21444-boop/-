package com.example

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiTranslationService
import com.example.data.AppDatabase
import com.example.data.AppSettings
import com.example.data.DisplayDialect
import com.example.data.TranslatedWord
import com.example.data.WordRepository
import com.example.data.WordSource
import com.example.service.CaptureOverlayService
import com.example.service.OverlayStateBus
import com.example.service.TOAST_DISPLAY_DURATION_MS
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppDatabaseAndOverlayTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: WordRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = WordRepository(db.wordDao())
        OverlayStateBus.startNewVideoSession()
        OverlayStateBus.resetStopped()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `room saves searches and preserves simpleExplanation`() = runTest {
        repository.saveTranslatedWords(
            words = listOf(
                TranslatedWord(
                    englishWord = "Burnout",
                    baladiMeaning = "اتحرقت من الشغل",
                    fushaMeaning = "إنهاك وظيفي",
                    simpleExplanation = "يعني تعب نفسي وجسدي جامد من ضغط الشغل المتواصل."
                ),
                TranslatedWord(
                    englishWord = "Algorithm",
                    baladiMeaning = "طريقة ترشيح التطبيق",
                    fushaMeaning = "خوارزمية",
                    simpleExplanation = "الحسبة اللي بتقرر إيه الفيديوهات اللي تطلعلك."
                ),
                TranslatedWord(
                    englishWord = "KPI",
                    baladiMeaning = "مقياس الشغل",
                    fushaMeaning = "مؤشر الأداء",
                    simpleExplanation = "الأرقام اللي الشركة بتقيم بيها شغلك ماشي إزاي."
                )
            ),
            source = WordSource.AUDIO,
            contextNote = "صوت الفيديو"
        )

        val all = repository.allWords.first()
        assertEquals(3, all.size)

        val explanationSearch = repository.searchWords("الفيديوهات", null).first()
        assertEquals(1, explanationSearch.size)
        assertEquals("Algorithm", explanationSearch.first().englishWord)

        // Updating same word without explanation preserves previous explanation
        repository.saveTranslatedWords(
            words = listOf(
                TranslatedWord(
                    englishWord = "burnout",
                    baladiMeaning = "استنزاف طاقة",
                    fushaMeaning = "إنهاك",
                    simpleExplanation = ""
                )
            ),
            source = WordSource.AUDIO
        )
        val afterUpsert = repository.allWords.first()
        assertEquals(3, afterUpsert.size)
        val updated = afterUpsert.first { it.englishWord.equals("burnout", ignoreCase = true) }
        assertTrue(updated.simpleExplanation.contains("تعب نفسي"))

        repository.deleteById(updated.id)
        assertEquals(2, repository.allWords.first().size)

        repository.clearAll()
        assertTrue(repository.allWords.first().isEmpty())
    }

    @Test
    fun `gemini json parser extracts explanations and deduplicates`() {
        val service = GeminiTranslationService()
        val raw = """
            {
              "words": [
                {
                  "englishWord": "Red flag",
                  "baladiMeaning": "علامة خطر",
                  "fushaMeaning": "مؤشر تحذيري",
                  "simpleExplanation": "تصرف يقولك خلي بالك الشخص ده ممكن يسبب مشكلة."
                },
                {
                  "englishWord": "red flag",
                  "baladiMeaning": "تحذير",
                  "fushaMeaning": "تحذير",
                  "simpleExplanation": "مكرر"
                }
              ]
            }
        """.trimIndent()
        val parsed = service.parseWordsJson(raw)
        assertEquals(1, parsed.size)
        assertEquals("Red flag", parsed.first().englishWord)
        assertTrue(parsed.first().simpleExplanation.contains("خلي بالك"))

        val empty = service.parseWordsJson("""{"words":[]}""")
        assertTrue(empty.isEmpty())

        val groundedRaw = """
            {
              "heardText": "لازم نحافظ على الـ Margin عالي",
              "topic": "بيزنس واستثمار",
              "words": [
                {
                  "englishWord": "Margin",
                  "spokenForm": "Margin",
                  "confidence": "high",
                  "baladiMeaning": "هامش الربح",
                  "fushaMeaning": "هامش الربح",
                  "simpleExplanation": "الفرق بين البيع والتكلفة."
                }
              ]
            }
        """.trimIndent()
        val grounded = service.parseResponseJson(groundedRaw)
        assertEquals("بيزنس واستثمار", grounded.topic)
        assertEquals(1, grounded.candidates.size)
        assertEquals("high", grounded.candidates.first().confidence)
    }

    @Test
    fun `overlay toast expires after 5s while circle panel keeps full video session until reset`() {
        assertEquals(3, AppSettings().vadSensitivity)
        val thresholds = (1..5).map { AppSettings(vadSensitivity = it).vadRmsThreshold() }
        assertEquals(listOf(450.0, 320.0, 200.0, 125.0, 75.0), thresholds)

        val t0 = 10_000L
        val words = (1..5).map { i ->
            TranslatedWord("Term$i", "معنى $i", "فصحى $i", "شرح $i")
        }
        OverlayStateBus.addWordsForCurrentVideo(words, nowMs = t0)

        // Toast is capped compactly at 3, while session keeps all 5 terms
        assertEquals(3, OverlayStateBus.state.value.toastTags.size)
        assertEquals(5, OverlayStateBus.state.value.sessionWords.size)

        // Still visible before 5 seconds
        OverlayStateBus.expireOldToasts(nowMs = t0 + TOAST_DISPLAY_DURATION_MS - 100L)
        assertEquals(3, OverlayStateBus.state.value.toastTags.size)

        // After 5 seconds, toast clears automatically, but circle panel still has all 5 terms!
        OverlayStateBus.expireOldToasts(nowMs = t0 + TOAST_DISPLAY_DURATION_MS + 100L)
        assertTrue(OverlayStateBus.state.value.toastTags.isEmpty())
        assertEquals(5, OverlayStateBus.state.value.sessionWords.size)

        // Manual toast dismiss & panel/dialect toggles
        val t1 = t0 + 10_000L
        OverlayStateBus.addWordsForCurrentVideo(
            listOf(TranslatedWord("Outro", "خاتمة", "خاتمة", "نهاية الفيديو")),
            nowMs = t1
        )
        assertEquals(1, OverlayStateBus.state.value.toastTags.size)
        val toastId = OverlayStateBus.state.value.toastTags.first().id
        OverlayStateBus.dismissToast(toastId)
        assertTrue(OverlayStateBus.state.value.toastTags.isEmpty())
        assertEquals(6, OverlayStateBus.state.value.sessionWords.size)

        val wasPanelOpen = OverlayStateBus.state.value.isPanelOpen
        OverlayStateBus.togglePanelOpen()
        assertEquals(!wasPanelOpen, OverlayStateBus.state.value.isPanelOpen)

        OverlayStateBus.update { it.copy(displayDialect = DisplayDialect.BALADI) }
        OverlayStateBus.toggleDialect()
        assertEquals(DisplayDialect.FUSHA, OverlayStateBus.state.value.displayDialect)

        // Switching to a new video clears session page and increments session number
        val prevSessionNumber = OverlayStateBus.state.value.videoSessionNumber
        OverlayStateBus.startNewVideoSession()
        assertTrue(OverlayStateBus.state.value.toastTags.isEmpty())
        assertTrue(OverlayStateBus.state.value.sessionWords.isEmpty())
        assertEquals(prevSessionNumber + 1, OverlayStateBus.state.value.videoSessionNumber)
    }

    @Test
    fun `manifest declares only internal audio permissions and excludes mic`() {
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
        )
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(perms.contains("android.permission.SYSTEM_ALERT_WINDOW"))
        assertTrue(perms.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"))
        assertTrue(perms.contains("android.permission.POST_NOTIFICATIONS"))
        assertFalse(perms.contains("android.permission.RECORD_AUDIO"))
        assertFalse(perms.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"))

        val serviceInfo = pm.getServiceInfo(
            ComponentName(context, CaptureOverlayService::class.java),
            0
        )
        assertNotNull(serviceInfo)
        assertFalse(serviceInfo.exported)
    }
}
