package com.example.voice

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

data class ScreenNodeEntry(
    val id: Int,
    val role: String,
    val label: String,
    val viewId: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean,
    val selected: Boolean,
    val multiline: Boolean,
    val bounds: Rect,
    val isSensitivePassword: Boolean
)

data class ScreenSnapshot(
    val packageName: String,
    val isBlockedSensitiveApp: Boolean,
    val nodes: List<ScreenNodeEntry>,
    val compactText: String,
    val signature: Int,
    val readableDigest: String
)

/**
 * Converts active Accessibility window trees (main + overlays/dialogs/sheets) into a rich,
 * token-efficient snapshot for reading WhatsApp messages, emails, Claude/ChatGPT replies, and
 * interacting accurately. Strictly masks password fields and blocks sensitive banking/wallet apps.
 */
object ScreenSnapshotReader {

    private const val MAX_NODES = 75
    private const val MAX_LONG_TEXT_LEN = 380
    private const val MAX_SHORT_LABEL_LEN = 90

    private val BLOCKED_PACKAGE_EXACT = setOf(
        "com.egyptianbanks.instapay",
        "com.fawry.myfawry",
        "com.emeint.android.mybank",
        "com.cibeg.android.cib",
        "com.nbe.alahly",
        "com.banquemisr.bm",
        "com.qnb.alahli",
        "com.paypal.android.p2pmobile",
        "com.binance.dev",
        "com.coinbase.android",
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.x8bit.bitwarden",
        "com.agilebits.onepassword",
        "com.lastpass.lpandroid",
        "keepass2android.keepass2android"
    )

    private val BLOCKED_APP_TOKENS = listOf(
        "banking", "mobilebank", "mybank", "instapay", "vodafone.cash", "orangecash",
        "etisalatcash", "authenticator", "bitwarden", "1password", "lastpass", "keepass",
        "banquemisr", "alexbank", "binance", "coinbase", "cryptowallet", "paymob"
    )

    fun isSensitivePackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val lower = pkg.lowercase()
        if (lower in BLOCKED_PACKAGE_EXACT) return true
        if (BLOCKED_APP_TOKENS.any { lower.contains(it) }) return true
        val segments = lower.split('.', '_', '-')
        return segments.any { it == "bank" || it == "wallet" || it == "paypal" || it == "fawry" }
    }

    fun captureFromRoots(
        roots: List<AccessibilityNodeInfo>,
        ownPackage: String
    ): Pair<ScreenSnapshot, Map<Int, AccessibilityNodeInfo>> {
        val validRoots = roots.filter {
            val p = runCatching { it.packageName?.toString().orEmpty() }.getOrDefault("")
            p.isNotBlank() && p != ownPackage && p != "com.android.systemui"
        }

        if (validRoots.isEmpty()) {
            // Check if only systemui or nothing is available
            val fallbackRoot = roots.firstOrNull {
                runCatching { it.packageName?.toString().orEmpty() }.getOrDefault("") != ownPackage
            }
            if (fallbackRoot == null) {
                return ScreenSnapshot(
                    packageName = "",
                    isBlockedSensitiveApp = false,
                    nodes = emptyList(),
                    compactText = "[الشاشة غير متاحة أو محمية]",
                    signature = 0,
                    readableDigest = ""
                ) to emptyMap()
            }
            return captureSingle(listOf(fallbackRoot), ownPackage)
        }

        return captureSingle(validRoots, ownPackage)
    }

    fun capture(
        root: AccessibilityNodeInfo?,
        ownPackage: String
    ): Pair<ScreenSnapshot, Map<Int, AccessibilityNodeInfo>> {
        return if (root == null) {
            captureFromRoots(emptyList(), ownPackage)
        } else {
            captureFromRoots(listOf(root), ownPackage)
        }
    }

    private fun captureSingle(
        roots: List<AccessibilityNodeInfo>,
        ownPackage: String
    ): Pair<ScreenSnapshot, Map<Int, AccessibilityNodeInfo>> {
        val primaryPkg = runCatching { roots.last().packageName?.toString().orEmpty() }.getOrDefault("")
        if (roots.any { isSensitivePackage(runCatching { it.packageName?.toString() }.getOrNull()) }) {
            return ScreenSnapshot(
                packageName = primaryPkg,
                isBlockedSensitiveApp = true,
                nodes = emptyList(),
                compactText = "[تطبيق بنكي أو محفظة محمية - لا يُسمح بالقراءة]",
                signature = -1,
                readableDigest = ""
            ) to emptyMap()
        }

        val entries = mutableListOf<ScreenNodeEntry>()
        val nodeMap = LinkedHashMap<Int, AccessibilityNodeInfo>()
        val seenTextHashes = HashSet<String>()
        var nextId = 1

        fun traverse(node: AccessibilityNodeInfo, depth: Int) {
            if (entries.size >= MAX_NODES || depth > 30) return
            val nodePkg = runCatching { node.packageName?.toString().orEmpty() }.getOrDefault("")
            if (nodePkg == ownPackage) return
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (!visible) return

            val bounds = Rect()
            runCatching { node.getBoundsInScreen(bounds) }
            val hasArea = bounds.width() > 4 && bounds.height() > 4

            val isPassword = runCatching { node.isPassword }.getOrDefault(false)
            val editable = runCatching { node.isEditable }.getOrDefault(false) && !isPassword
            val clickable = runCatching { node.isClickable || node.isLongClickable }.getOrDefault(false)
            val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
            val checked = runCatching { node.isChecked }.getOrDefault(false)
            val selected = runCatching { node.isSelected }.getOrDefault(false)
            val multiline = runCatching { node.isMultiLine }.getOrDefault(false)

            val rawText = if (isPassword) "[حقل سري]" else runCatching { node.text?.toString()?.trim().orEmpty() }.getOrDefault("")
            val rawDesc = if (isPassword) "" else runCatching { node.contentDescription?.toString()?.trim().orEmpty() }.getOrDefault("")
            val rawHint = if (isPassword) "" else runCatching { node.hintText?.toString()?.trim().orEmpty() }.getOrDefault("")

            // Combine distinct text + description for richer context (e.g., WhatsApp sender + unread count)
            val rawBest = when {
                rawText.isNotBlank() && rawDesc.isNotBlank() && !rawDesc.contains(rawText, ignoreCase = true) && rawText.length < 40 ->
                    "$rawText ($rawDesc)"
                rawText.isNotBlank() -> rawText
                rawDesc.isNotBlank() -> rawDesc
                rawHint.isNotBlank() -> rawHint
                else -> ""
            }

            val maxLen = if (!clickable && rawBest.length > 90) MAX_LONG_TEXT_LEN else MAX_SHORT_LABEL_LEN
            val combinedLabel = rawBest
                .replace("\n", " / ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(maxLen)

            val viewId = runCatching {
                node.viewIdResourceName?.substringAfterLast("/")?.take(34).orEmpty()
            }.getOrDefault("")

            val shouldKeep = hasArea && (
                editable ||
                    scrollable ||
                    (clickable && (combinedLabel.isNotBlank() || viewId.isNotBlank())) ||
                    combinedLabel.isNotBlank()
                )

            if (shouldKeep) {
                val dedupeKey = "${bounds.top / 16}_${bounds.left / 16}_$combinedLabel"
                val isDuplicateStaticText = !clickable && !editable && !scrollable && combinedLabel.isNotBlank() && !seenTextHashes.add(dedupeKey)
                if (!isDuplicateStaticText) {
                    val id = nextId++
                    val role = simplifyClassName(runCatching { node.className?.toString().orEmpty() }.getOrDefault(""))
                    entries += ScreenNodeEntry(
                        id = id,
                        role = role,
                        label = combinedLabel,
                        viewId = viewId,
                        clickable = clickable,
                        editable = editable,
                        scrollable = scrollable,
                        checked = checked,
                        selected = selected,
                        multiline = multiline,
                        bounds = bounds,
                        isSensitivePassword = isPassword
                    )
                    if (!isPassword) {
                        nodeMap[id] = node
                    }
                }
            }

            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until childCount) {
                if (entries.size >= MAX_NODES) break
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                traverse(child, depth + 1)
            }
        }

        roots.forEach { root ->
            runCatching { traverse(root, 0) }
        }

        var maxRight = 1080
        var maxBottom = 2200
        entries.forEach { n ->
            if (n.bounds.right > maxRight) maxRight = n.bounds.right
            if (n.bounds.bottom > maxBottom) maxBottom = n.bounds.bottom
        }

        val text = buildString {
            appendLine("APP: $primaryPkg")
            if (entries.isEmpty()) {
                appendLine("(empty screen - loading or protected)")
            } else {
                entries.forEach { n ->
                    val flags = buildList {
                        if (n.clickable) add("tap")
                        if (n.editable) add("input")
                        if (n.scrollable) add("scroll")
                        if (n.checked) add("checked")
                        if (n.selected) add("selected")
                        if (n.multiline) add("multi")
                    }.joinToString(",")
                    val px = ((n.bounds.centerX().toFloat() / maxRight) * 100f).toInt().coerceIn(1, 99)
                    val py = ((n.bounds.centerY().toFloat() / maxBottom) * 100f).toInt().coerceIn(1, 99)
                    val labelPart = if (n.label.isNotBlank()) "\"${n.label}\"" else ""
                    val idPart = if (n.viewId.isNotBlank()) " id=${n.viewId}" else ""
                    val flagPart = if (flags.isNotBlank()) " [$flags]" else ""
                    appendLine("#${n.id} ${n.role} $labelPart$idPart$flagPart @$px,$py".trim())
                }
            }
        }.trim()

        val digest = entries
            .asSequence()
            .filter { it.label.isNotBlank() && !it.isSensitivePassword }
            .map { it.label }
            .distinct()
            .joinToString("\n")

        val sig = (primaryPkg + "|" + entries.joinToString(";") { "${it.role}:${it.label.take(30)}:${it.bounds.top / 12}" }).hashCode()

        return ScreenSnapshot(
            packageName = primaryPkg,
            isBlockedSensitiveApp = false,
            nodes = entries,
            compactText = text,
            signature = sig,
            readableDigest = digest
        ) to nodeMap
    }

    private fun simplifyClassName(className: String): String {
        val simple = className.substringAfterLast(".")
        return when {
            simple.contains("EditText", ignoreCase = true) -> "Input"
            simple.contains("Button", ignoreCase = true) -> "Btn"
            simple.contains("Image", ignoreCase = true) -> "Img"
            simple.contains("TextView", ignoreCase = true) -> "Txt"
            simple.contains("RecyclerView", ignoreCase = true) ||
                simple.contains("ListView", ignoreCase = true) ||
                simple.contains("ScrollView", ignoreCase = true) -> "List"
            simple.contains("WebView", ignoreCase = true) -> "Web"
            simple.contains("Switch", ignoreCase = true) || simple.contains("CheckBox", ignoreCase = true) -> "Toggle"
            simple.isBlank() -> "View"
            else -> simple.take(10)
        }
    }
}
