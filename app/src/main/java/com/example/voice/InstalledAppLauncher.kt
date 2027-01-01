package com.example.voice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val normalizedLabel: String
)

/**
 * Discovers installed launcher apps via PackageManager (<queries> MAIN/LAUNCHER) and matches
 * colloquial Egyptian-Arabic/English names (including AI apps like Claude, ChatGPT, Gemini)
 * with fuzzy typo tolerance and automatic cache refresh.
 */
class InstalledAppLauncher(private val context: Context) {

    @Volatile
    private var cachedApps: List<LaunchableApp> = emptyList()

    private val aliasToPackageKeywords: List<Pair<List<String>, List<String>>> = listOf(
        listOf("كلود", "كلوود", "claude", "كلاود") to listOf("com.anthropic.claude", "claude"),
        listOf("شات جي بي تي", "شاط جي بي تي", "chatgpt", "gpt", "شات") to listOf("com.openai.chatgpt", "chatgpt"),
        listOf("جيميناي", "جيميني", "جيمناي", "gemini") to listOf("com.google.android.apps.bard", "gemini"),
        listOf("يوتيوب", "يوتوب", "youtube", "اليوتيوب") to listOf("com.google.android.youtube", "youtube"),
        listOf("واتساب", "واتس", "واتس اب", "الواتس", "الواتساب", "الوتس", "whatsapp") to listOf("com.whatsapp", "com.whatsapp.w4b", "whatsapp"),
        listOf("تيك توك", "تيكتوك", "التيك توك", "tiktok") to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "tiktok"),
        listOf("انستجرام", "انستا", "الانستا", "انستقرام", "انستغرام", "instagram") to listOf("com.instagram.android", "instagram"),
        listOf("فيسبوك", "فيس", "فيس بوك", "الفيس", "الفيسبوك", "facebook") to listOf("com.facebook.katana", "com.facebook.lite", "facebook"),
        listOf("ماسنجر", "المسنجر", "مسنجر", "messenger") to listOf("com.facebook.orca", "messenger"),
        listOf("تليجرام", "تيلجرام", "تيليجرام", "تلجرام", "تليغرام", "telegram") to listOf("org.telegram.messenger", "telegram"),
        listOf("جيميل", "الايميل", "ايميل", "البريد", "الجي ميل", "gmail") to listOf("com.google.android.gm"),
        listOf("اوتلوك", "outlook") to listOf("com.microsoft.office.outlook", "outlook"),
        listOf("الاعدادات", "الضبط", "إعدادات", "settings") to listOf("com.android.settings", "settings"),
        listOf("الكاميرا", "كاميرا", "camera") to listOf("camera"),
        listOf("الخرائط", "خرائط", "جوجل ماب", "ماب", "maps") to listOf("com.google.android.apps.maps", "maps"),
        listOf("اله حاسبه", "الحاسبه", "حاسبه", "calculator") to listOf("calculator", "calc"),
        listOf("كروم", "جوجل كروم", "المتصفح", "chrome") to listOf("com.android.chrome", "chrome"),
        listOf("جوجل", "google") to listOf("com.google.android.googlequicksearchbox"),
        listOf("المعرض", "الصور", "الاستوديو", "الالبوم", "gallery", "photos") to listOf("gallery", "photos", "album"),
        listOf("الرسائل", "رسايل", "رسائل", "messages", "sms") to listOf("messaging", "mms", "messages"),
        listOf("المتجر", "بلاي ستور", "جوجل بلاي", "play store") to listOf("com.android.vending"),
        listOf("التليفون", "الهاتف", "المكالمات", "الاتصال", "phone", "dialer") to listOf("dialer", "telecom", "incallui"),
        listOf("الساعه", "المنبه", "clock", "alarm") to listOf("clock", "alarm"),
        listOf("التقويم", "النتيجة", "calendar") to listOf("calendar"),
        listOf("سبوتيفاي", "spotify") to listOf("com.spotify.music"),
        listOf("سناب شات", "سناب", "snapchat") to listOf("com.snapchat.android"),
        listOf("تويتر", "اكس", "twitter") to listOf("com.twitter.android"),
        listOf("ملاحظات", "نوتس", "المفكرة", "notes", "keep") to listOf("notes", "memo", "keep"),
        listOf("الملفات", "مدير الملفات", "files") to listOf("files", "documentsui", "myfiles"),
        listOf("درايف", "جوجل درايف", "drive") to listOf("com.google.android.apps.docs"),
        listOf("ديسكورد", "discord") to listOf("com.discord"),
        listOf("نوشن", "notion") to listOf("notion.id"),
        listOf("كانفا", "canva") to listOf("com.canva.editor"),
        listOf("كاب كات", "كابكات", "capcut") to listOf("com.lemon.lvoverseas"),
        listOf("وورد", "word") to listOf("com.microsoft.office.word"),
        listOf("اكسل", "excel") to listOf("com.microsoft.office.excel"),
        listOf("ريديت", "reddit") to listOf("com.reddit.frontpage"),
        listOf("سلاك", "slack") to listOf("com.slack"),
        listOf("اوبر", "uber") to listOf("com.ubercab"),
        listOf("كريم", "careem") to listOf("com.careem.acma"),
        listOf("طلبات", "talabat") to listOf("com.talabat"),
        listOf("ترجمة", "ترجمه", "translate") to listOf("com.google.android.apps.translate")
    )

    fun refreshApps(): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrDefault(emptyList())

        val apps = resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg).trim()
                LaunchableApp(
                    label = label,
                    packageName = pkg,
                    normalizedLabel = FastCommandRouter.normalize(label)
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label }

        cachedApps = apps
        return apps
    }

    fun getInstalledAppNamesSummary(limit: Int = 100): String {
        val apps = cachedApps.ifEmpty { refreshApps() }
        return apps.take(limit).joinToString(", ") { it.label }
    }

    fun launchByQuery(rawQuery: String): Result<String> {
        val query = FastCommandRouter.normalize(rawQuery)
        if (query.isBlank()) return Result.failure(IllegalArgumentException("اسم التطبيق فاضي"))

        var apps = cachedApps.ifEmpty { refreshApps() }
        var match = findBestMatch(query, apps)
        if (match == null) {
            // Re-scan once in case the app was installed recently
            apps = refreshApps()
            match = findBestMatch(query, apps)
        }

        val resolved = match
            ?: return Result.failure(IllegalStateException("ملقتش تطبيق باسم \"$rawQuery\" على الموبايل"))

        val launchIntent = context.packageManager.getLaunchIntentForPackage(resolved.packageName)
            ?: return Result.failure(IllegalStateException("تعذّر فتح تطبيق ${resolved.label}"))

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            context.startActivity(launchIntent)
            resolved.label
        }
    }

    private fun findBestMatch(query: String, apps: List<LaunchableApp>): LaunchableApp? {
        val cleanQuery = query.removePrefix("تطبيق ").removePrefix("برنامج ").trim()
        val compactQuery = cleanQuery.replace(" ", "")

        // 1. Exact label match
        apps.firstOrNull { it.normalizedLabel == cleanQuery || it.normalizedLabel.replace(" ", "") == compactQuery }
            ?.let { return it }

        // 2. Bilingual Egyptian-Arabic alias table
        for ((aliases, pkgKeywords) in aliasToPackageKeywords) {
            val aliasMatched = aliases.any { rawAlias ->
                val normAlias = FastCommandRouter.normalize(rawAlias)
                val compactAlias = normAlias.replace(" ", "")
                normAlias == cleanQuery ||
                    compactAlias == compactQuery ||
                    (normAlias.length >= 3 && cleanQuery.contains(normAlias)) ||
                    (cleanQuery.length >= 3 && normAlias.contains(cleanQuery))
            }
            if (aliasMatched) {
                for (keyword in pkgKeywords) {
                    val found = apps.firstOrNull { it.packageName.equals(keyword, ignoreCase = true) }
                        ?: apps.firstOrNull { it.packageName.contains(keyword, ignoreCase = true) }
                    if (found != null) return found
                }
            }
        }

        // 3. Substring label match
        apps.firstOrNull {
            it.normalizedLabel.contains(cleanQuery) ||
                (cleanQuery.length >= 3 && cleanQuery.contains(it.normalizedLabel) && it.normalizedLabel.length >= 3)
        }?.let { return it }

        // 4. Package segment match
        apps.firstOrNull { app ->
            compactQuery.length >= 3 && app.packageName.lowercase().contains(compactQuery)
        }?.let { return it }

        // 5. Fuzzy match (handles small Arabic STT typos like كلوود/واتس آب)
        if (compactQuery.length >= 3) {
            val scored = apps.mapNotNull { app ->
                val target = app.normalizedLabel.replace(" ", "")
                if (target.isBlank()) return@mapNotNull null
                val dist = levenshtein(compactQuery, target)
                val threshold = if (target.length <= 5) 1 else 2
                if (dist <= threshold) app to dist else null
            }.minByOrNull { it.second }
            if (scored != null) return scored.first
        }

        return null
    }

    companion object {
        internal fun levenshtein(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            val dp = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                var prev = dp[0]
                dp[0] = i
                for (j in 1..b.length) {
                    val temp = dp[j]
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                    prev = temp
                }
            }
            return dp[b.length]
        }
    }
}
