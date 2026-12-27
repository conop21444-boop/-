package com.example.eye

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "YouTubeQualityCtrl"
const val YOUTUBE_PACKAGE = "com.google.android.youtube"

/**
 * Pure matching helper (unit-testable) that normalizes Arabic-Indic digits (١٤٤/٤٨٠/٧٢٠)
 * to Western digits (144/480/720) and checks YouTube quality labels reliably.
 */
object YouTubeQualityMatcher {

    fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '٠' -> sb.append('0')
                '١' -> sb.append('1')
                '٢' -> sb.append('2')
                '٣' -> sb.append('3')
                '٤' -> sb.append('4')
                '٥' -> sb.append('5')
                '٦' -> sb.append('6')
                '٧' -> sb.append('7')
                '٨' -> sb.append('8')
                '٩' -> sb.append('9')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun matchesQualityNumber(text: String, target: Int): Boolean {
        val norm = normalizeDigits(text).lowercase()
        // Match "144p", "144 p", "144 بكسل", or standalone token "144"
        val regex = Regex("""(^|[^0-9])${target}(\s*p|\s*بكسل|[^0-9]|$)""")
        return regex.containsMatchIn(norm)
    }

    fun extractQualityNumber(text: String): Int? {
        val norm = normalizeDigits(text).lowercase()
        val match = Regex("""(?:^|[^0-9])(144|240|360|480|720|1080|1440|2160)(?:\s*p|\s*بكسل|[^0-9]|$)""")
            .find(norm) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    fun isSettingsLabel(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return false
        return t == "settings" ||
            t == "الإعدادات" ||
            t == "الاعدادات" ||
            t == "إعدادات" ||
            t == "more options" ||
            t == "خيارات إضافية" ||
            t == "المزيد من الخيارات" ||
            t == "video settings" ||
            t == "إعدادات الفيديو"
    }

    fun isQualityLabel(text: String): Boolean {
        val t = text.trim().lowercase()
        return t.contains("quality") ||
            t.contains("الجودة") ||
            t.contains("الدقة")
    }

    fun isAdvancedLabel(text: String): Boolean {
        val t = text.trim().lowercase()
        return t.contains("advanced") ||
            t.contains("متقدمة") ||
            t.contains("متقدمه")
    }
}

/**
 * Automates YouTube's quality menu ONLY when the user explicitly triggers 3 blinks
 * while YouTube is the active foreground app:
 *   Settings gear -> Quality (الجودة) -> Advanced (خيارات متقدمة) -> 144p <-> 720p/480p.
 *
 * Strictly scoped to com.google.android.youtube — never inspects or reads any other app.
 */
class YouTubeQualityController(
    private val service: AccessibilityService,
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
) {
    private val running = AtomicBoolean(false)

    @Volatile
    private var lastSetLow: Boolean = false

    fun toggleQuality(
        preferredHighQuality: Int,
        screenWidth: Float,
        screenHeight: Float,
        onStatus: (message: String, isError: Boolean, completedLow: Boolean?) -> Unit
    ): Boolean {
        val root = service.rootInActiveWindow
        val pkg = root?.packageName?.toString()
        if (pkg != YOUTUBE_PACKAGE) {
            onStatus("الميزة دي بتشتغل جوه يوتيوب فقط", true, null)
            return false
        }
        if (!running.compareAndSet(false, true)) {
            return false
        }

        val targetLow = !lastSetLow
        val targetHigh = if (preferredHighQuality == 480) 480 else 720
        val startMsg = if (targetLow) "جاري تقليل الجودة إلى ١٤٤..." else "جاري رفع الجودة إلى $targetHigh..."
        onStatus(startMsg, false, null)

        // Start cleanly from step 1
        stepFindSettingsOrReveal(
            attempt = 0,
            targetLow = targetLow,
            preferredHigh = targetHigh,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            onStatus = onStatus
        )
        return true
    }

    private fun finish(
        message: String,
        isError: Boolean,
        newLowState: Boolean?,
        onStatus: (String, Boolean, Boolean?) -> Unit
    ) {
        if (newLowState != null) {
            lastSetLow = newLowState
            EyeControlStateBus.setYouTubeQualityLow(newLowState)
        }
        running.set(false)
        onStatus(message, isError, newLowState)
    }

    private fun activeYouTubeRoot(): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        return if (root.packageName?.toString() == YOUTUBE_PACKAGE) root else null
    }

    private fun stepFindSettingsOrReveal(
        attempt: Int,
        targetLow: Boolean,
        preferredHigh: Int,
        screenWidth: Float,
        screenHeight: Float,
        onStatus: (String, Boolean, Boolean?) -> Unit
    ) {
        val root = activeYouTubeRoot()
        if (root == null) {
            finish("خرجت من يوتيوب قبل تغيير الجودة", true, null, onStatus)
            return
        }

        // If user already has Quality/Advanced sheet open, skip straight ahead!
        if (findFirstNode(root) { YouTubeQualityMatcher.isAdvancedLabel(nodeLabel(it)) } != null) {
            stepOpenAdvanced(targetLow, preferredHigh, onStatus)
            return
        }
        if (findFirstNode(root) { YouTubeQualityMatcher.isQualityLabel(nodeLabel(it)) } != null) {
            stepOpenQuality(targetLow, preferredHigh, onStatus)
            return
        }

        val gearNode = findFirstNode(root) { node ->
            val label = nodeLabel(node)
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            YouTubeQualityMatcher.isSettingsLabel(label) ||
                id.contains("player_overflow_button") ||
                id.contains("settings_button")
        }

        if (gearNode != null) {
            val clicked = clickNodeOrCenter(gearNode)
            if (!clicked) {
                finish("تعذّر الضغط على زر إعدادات الفيديو", true, null, onStatus)
                return
            }
            mainHandler.postDelayed({
                stepOpenQuality(targetLow, preferredHigh, onStatus)
            }, 520L)
            return
        }

        // Player controls are auto-hidden while playing -> tap upper video area to reveal them
        if (attempt == 0) {
            val isLandscape = screenWidth > screenHeight
            val tapX = screenWidth * 0.50f
            val tapY = if (isLandscape) screenHeight * 0.45f else screenHeight * 0.20f
            dispatchTap(tapX, tapY)
            mainHandler.postDelayed({
                stepFindSettingsOrReveal(
                    attempt = 1,
                    targetLow = targetLow,
                    preferredHigh = preferredHigh,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    onStatus = onStatus
                )
            }, 460L)
        } else {
            finish("ما لقيتش زر الإعدادات في الفيديو، جرّب تاني والفيديو ظاهر", true, null, onStatus)
        }
    }

    private fun stepOpenQuality(
        targetLow: Boolean,
        preferredHigh: Int,
        onStatus: (String, Boolean, Boolean?) -> Unit
    ) {
        val root = activeYouTubeRoot()
        if (root == null) {
            finish("خرجت من يوتيوب", true, null, onStatus)
            return
        }

        if (findFirstNode(root) { YouTubeQualityMatcher.isAdvancedLabel(nodeLabel(it)) } != null) {
            stepOpenAdvanced(targetLow, preferredHigh, onStatus)
            return
        }

        val qualityNode = findFirstNode(root) { YouTubeQualityMatcher.isQualityLabel(nodeLabel(it)) }
        if (qualityNode == null) {
            finish("ما لقيتش خيار الجودة في قائمة يوتيوب", true, null, onStatus)
            return
        }

        if (!clickNodeOrCenter(qualityNode)) {
            finish("تعذّر فتح خيار الجودة", true, null, onStatus)
            return
        }

        mainHandler.postDelayed({
            stepOpenAdvanced(targetLow, preferredHigh, onStatus)
        }, 520L)
    }

    private fun stepOpenAdvanced(
        targetLow: Boolean,
        preferredHigh: Int,
        onStatus: (String, Boolean, Boolean?) -> Unit
    ) {
        val root = activeYouTubeRoot()
        if (root == null) {
            finish("خرجت من يوتيوب", true, null, onStatus)
            return
        }

        val advancedNode = findFirstNode(root) { YouTubeQualityMatcher.isAdvancedLabel(nodeLabel(it)) }
        if (advancedNode == null) {
            // Some videos or older layouts show 144p/720p immediately without an Advanced row
            stepPickResolution(targetLow, preferredHigh, onStatus)
            return
        }

        if (!clickNodeOrCenter(advancedNode)) {
            finish("تعذّر فتح خيارات متقدمة", true, null, onStatus)
            return
        }

        mainHandler.postDelayed({
            stepPickResolution(targetLow, preferredHigh, onStatus)
        }, 520L)
    }

    private fun stepPickResolution(
        targetLow: Boolean,
        preferredHigh: Int,
        onStatus: (String, Boolean, Boolean?) -> Unit
    ) {
        val root = activeYouTubeRoot()
        if (root == null) {
            finish("خرجت من يوتيوب", true, null, onStatus)
            return
        }

        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        collectQualityNodes(root, candidates)

        if (candidates.isEmpty()) {
            finish("ما لقيتش أرقام الدقة في القائمة", true, null, onStatus)
            return
        }

        val chosen: Pair<Int, AccessibilityNodeInfo> = if (targetLow) {
            candidates.firstOrNull { it.first == 144 }
                ?: candidates.minByOrNull { it.first }!!
        } else {
            val priority = if (preferredHigh == 480) listOf(480, 720, 360) else listOf(720, 480, 360)
            priority.firstNotNullOfOrNull { q -> candidates.firstOrNull { it.first == q } }
                ?: candidates.maxByOrNull { it.first }!!
        }

        val ok = clickNodeOrCenter(chosen.second)
        if (!ok) {
            finish("تعذّر اختيار جودة ${chosen.first}", true, null, onStatus)
            return
        }

        val arabLabel = if (chosen.first == 144) "١٤٤" else if (chosen.first == 480) "٤٨٠" else if (chosen.first == 720) "٧٢٠" else chosen.first.toString()
        Log.d(TAG, "YouTube quality switched to ${chosen.first}p (low=$targetLow)")
        finish("جودة $arabLabel", false, targetLow, onStatus)
    }

    private fun collectQualityNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<Pair<Int, AccessibilityNodeInfo>>
    ) {
        if (node == null) return
        val label = nodeLabel(node)
        val q = YouTubeQualityMatcher.extractQualityNumber(label)
        if (q != null && (label.contains("p", ignoreCase = true) || label.contains("بكسل") || label.trim().length <= 6)) {
            out.add(q to node)
        }
        for (i in 0 until node.childCount) {
            collectQualityNodes(node.getChild(i), out)
        }
    }

    private fun findFirstNode(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val match = findFirstNode(node.getChild(i), predicate)
            if (match != null) return match
        }
        return null
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        return when {
            text.isNotBlank() && desc.isNotBlank() -> "$text $desc"
            text.isNotBlank() -> text
            else -> desc
        }
    }

    private fun clickNodeOrCenter(node: AccessibilityNodeInfo): Boolean {
        // Walk up slightly to find a clickable parent if the text/icon child itself isn't clickable
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 4) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            depth++
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        return dispatchTap(bounds.exactCenterX(), bounds.exactCenterY())
    }

    private fun dispatchTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        return service.dispatchGesture(gesture, null, mainHandler)
    }
}
