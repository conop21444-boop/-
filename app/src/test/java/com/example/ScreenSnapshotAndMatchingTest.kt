package com.example

import com.example.voice.InstalledAppLauncher
import com.example.voice.ScreenSnapshotReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSnapshotAndMatchingTest {

    @Test
    fun sensitiveAppFilterBlocksBanksAndWalletsWithoutFalsePositives() {
        assertTrue(ScreenSnapshotReader.isSensitivePackage("com.egyptianbanks.instapay"))
        assertTrue(ScreenSnapshotReader.isSensitivePackage("com.cibeg.android.cib"))
        assertTrue(ScreenSnapshotReader.isSensitivePackage("com.paypal.android.p2pmobile"))
        assertTrue(ScreenSnapshotReader.isSensitivePackage("com.x8bit.bitwarden"))
        assertTrue(ScreenSnapshotReader.isSensitivePackage("com.binance.dev"))
        assertTrue(ScreenSnapshotReader.isSensitivePackage("com.fawry.myfawry"))

        // Safe everyday apps must NOT be falsely blocked
        assertFalse(ScreenSnapshotReader.isSensitivePackage("com.whatsapp"))
        assertFalse(ScreenSnapshotReader.isSensitivePackage("com.anthropic.claude"))
        assertFalse(ScreenSnapshotReader.isSensitivePackage("com.google.android.gm"))
        assertFalse(ScreenSnapshotReader.isSensitivePackage("com.google.android.youtube"))
        assertFalse(ScreenSnapshotReader.isSensitivePackage("com.openai.chatgpt"))
        assertFalse(ScreenSnapshotReader.isSensitivePackage("com.misrnews.app"))
    }

    @Test
    fun levenshteinDistanceHandlesSmallArabicTypos() {
        assertEquals(0, InstalledAppLauncher.levenshtein("كلود", "كلود"))
        assertEquals(1, InstalledAppLauncher.levenshtein("كلوود", "كلود"))
        assertEquals(1, InstalledAppLauncher.levenshtein("يوتوب", "يوتيوب"))
        assertEquals(1, InstalledAppLauncher.levenshtein("واتساب", "واتسأب"))
    }
}
