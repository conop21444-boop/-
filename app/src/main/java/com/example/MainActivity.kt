package com.example

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ai.configureAppCheck
import com.example.data.DisplayDialect
import com.example.media.TtsSpeaker
import com.example.service.CaptureOverlayService
import com.example.ui.MainViewModel
import com.example.ui.components.PermissionsHelper
import com.example.ui.screens.DeveloperScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VideoBrowserScreen
import com.example.ui.theme.EtKalemArabiTheme

private const val ROUTE_HOME = "home"
private const val ROUTE_BROWSER = "browser"
private const val ROUTE_HISTORY = "history"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_DEVELOPER = "developer"

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before UI or Firebase operations
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            EtKalemArabiTheme(themeMode = settings.themeMode) {
                EtKalemArabiApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun EtKalemArabiApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val overlayState by viewModel.overlayState.collectAsStateWithLifecycle()
    val filteredWords by viewModel.filteredWords.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val showOnboarding by viewModel.showOnboarding.collectAsStateWithLifecycle()

    var permissionSnapshot by remember { mutableStateOf(PermissionsHelper.snapshot(context)) }
    var browserInitialUrl by remember { mutableStateOf("https://m.youtube.com") }
    val ttsSpeaker = remember(context) { TtsSpeaker(context) }

    DisposableEffect(Unit) {
        onDispose { ttsSpeaker.shutdown() }
    }

    // Refresh permission badges whenever user returns from Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionSnapshot = PermissionsHelper.snapshot(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var pendingStartAfterNotif by remember { mutableStateOf(false) }

    val overlayLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        permissionSnapshot = PermissionsHelper.snapshot(context)
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val startIntent = CaptureOverlayService.createStartIntent(
                context = context,
                projectionCode = result.resultCode,
                projectionData = data
            )
            ContextCompat.startForegroundService(context, startIntent)
        } else {
            Toast.makeText(context, "تم إلغاء التقاط صوت الفيديو.", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchProjectionPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(
                context,
                "التقاط صوت الفيديو الداخلي يحتاج أندرويد 10 أو أحدث.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        permissionSnapshot = PermissionsHelper.snapshot(context)
        if (pendingStartAfterNotif) {
            pendingStartAfterNotif = false
            launchProjectionPrompt()
        }
    }

    fun requestOverlay() {
        overlayLauncher.launch(PermissionsHelper.createOverlaySettingsIntent(context))
    }

    fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun startListeningFlow() {
        permissionSnapshot = PermissionsHelper.snapshot(context)
        if (!permissionSnapshot.hasOverlay) {
            Toast.makeText(context, "فعّل صلاحية الظهور فوق التطبيقات الأول.", Toast.LENGTH_SHORT).show()
            requestOverlay()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !permissionSnapshot.hasNotifications) {
            pendingStartAfterNotif = true
            requestNotifications()
            return
        }
        launchProjectionPrompt()
    }

    fun stopListeningFlow() {
        context.startService(CaptureOverlayService.createStopIntent(context))
    }

    fun openInAppBrowser(url: String) {
        browserInitialUrl = url
        navController.navigate(ROUTE_BROWSER) {
            launchSingleTop = true
        }
    }

    fun openExternalBrowserForced(url: String) {
        val uri = Uri.parse(url)
        val probeIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val preferredBrowsers = listOf(
            "com.android.chrome",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox",
            "com.brave.browser",
            "com.microsoft.emmx",
            "com.opera.browser"
        )
        val blockedApps = setOf(
            "com.google.android.youtube",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.instagram.android",
            "com.facebook.katana"
        )
        val resolved = context.packageManager.queryIntentActivities(probeIntent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .filterNot { it in blockedApps || it == context.packageName }

        val targetPackage = preferredBrowsers.firstOrNull { it in resolved }
            ?: resolved.firstOrNull()

        val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (targetPackage != null) {
                setPackage(targetPackage)
            }
        }
        try {
            context.startActivity(browserIntent)
        } catch (_: Exception) {
            Toast.makeText(context, "تعذر فتح المتصفح الخارجي.", Toast.LENGTH_SHORT).show()
        }
    }

    fun openExternalLink(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "تعذر فتح الرابط.", Toast.LENGTH_SHORT).show()
        }
    }

    fun copyTextToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("word", text))
        Toast.makeText(context, context.getString(R.string.history_copied), Toast.LENGTH_SHORT).show()
    }

    if (showOnboarding) {
        OnboardingScreen(
            permissions = permissionSnapshot,
            onRequestOverlay = ::requestOverlay,
            onRequestNotifications = ::requestNotifications,
            onFinish = { viewModel.completeOnboarding() }
        )
        return
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: ROUTE_HOME

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (currentRoute != ROUTE_BROWSER) {
                NavigationBar(
                    modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                ) {
                    NavigationBarItem(
                        selected = currentRoute == ROUTE_HOME,
                        onClick = {
                            navController.navigate(ROUTE_HOME) {
                                popUpTo(ROUTE_HOME) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = if (currentRoute == ROUTE_HOME) Icons.Rounded.Home else Icons.Outlined.Home,
                                contentDescription = stringResource(R.string.nav_home)
                            )
                        },
                        label = { Text(stringResource(R.string.nav_home)) },
                        modifier = Modifier.testTag("nav_home")
                    )
                    NavigationBarItem(
                        selected = currentRoute == ROUTE_HISTORY,
                        onClick = {
                            navController.navigate(ROUTE_HISTORY) {
                                popUpTo(ROUTE_HOME) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = if (currentRoute == ROUTE_HISTORY) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = stringResource(R.string.nav_history)
                            )
                        },
                        label = { Text(stringResource(R.string.nav_history)) },
                        modifier = Modifier.testTag("nav_history")
                    )
                    NavigationBarItem(
                        selected = currentRoute == ROUTE_SETTINGS,
                        onClick = {
                            navController.navigate(ROUTE_SETTINGS) {
                                popUpTo(ROUTE_HOME) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = if (currentRoute == ROUTE_SETTINGS) Icons.Rounded.Settings else Icons.Outlined.Settings,
                                contentDescription = stringResource(R.string.nav_settings)
                            )
                        },
                        label = { Text(stringResource(R.string.nav_settings)) },
                        modifier = Modifier.testTag("nav_settings")
                    )
                    NavigationBarItem(
                        selected = currentRoute == ROUTE_DEVELOPER,
                        onClick = {
                            navController.navigate(ROUTE_DEVELOPER) {
                                popUpTo(ROUTE_HOME) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = if (currentRoute == ROUTE_DEVELOPER) Icons.Rounded.Person else Icons.Outlined.PersonOutline,
                                contentDescription = stringResource(R.string.nav_developer)
                            )
                        },
                        label = { Text(stringResource(R.string.nav_developer), maxLines = 1) },
                        modifier = Modifier.testTag("nav_developer")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.statusBars)
        ) {
            NavHost(
                navController = navController,
                startDestination = ROUTE_HOME
            ) {
                composable(ROUTE_HOME) {
                    HomeScreen(
                        settings = settings,
                        overlayState = overlayState,
                        permissions = permissionSnapshot,
                        onStartListening = ::startListeningFlow,
                        onStopListening = ::stopListeningFlow,
                        onOpenBrowserUrl = ::openInAppBrowser,
                        onRequestOverlay = ::requestOverlay,
                        onRequestNotifications = ::requestNotifications,
                        onToggleDialect = { viewModel.toggleDialectQuick() },
                        onStartNewVideoSession = { viewModel.startNewVideoSession() },
                        onSpeakWord = { ttsSpeaker.speakEnglish(it) },
                        onCopyWord = { word ->
                            val meaning = if (settings.defaultDialect == DisplayDialect.BALADI) {
                                word.baladiMeaning
                            } else {
                                word.fushaMeaning
                            }
                            val copyBody = if (word.simpleExplanation.isNotBlank()) {
                                "${word.englishWord} — $meaning\nالمقصد: ${word.simpleExplanation}"
                            } else {
                                "${word.englishWord} — $meaning"
                            }
                            copyTextToClipboard(copyBody)
                        }
                    )
                }

                composable(ROUTE_BROWSER) {
                    VideoBrowserScreen(
                        initialUrl = browserInitialUrl,
                        overlayState = overlayState,
                        onStartListening = ::startListeningFlow,
                        onStopListening = ::stopListeningFlow,
                        onVideoSwitched = { viewModel.startNewVideoSession() },
                        onOpenExternalBrowser = ::openExternalBrowserForced,
                        onClose = { navController.popBackStack() }
                    )
                }

                composable(ROUTE_HISTORY) {
                    HistoryScreen(
                        words = filteredWords,
                        searchQuery = searchQuery,
                        preferredDialect = settings.defaultDialect,
                        onSearchChange = { viewModel.setSearchQuery(it) },
                        onToggleDialect = { viewModel.toggleDialectQuick() },
                        onSpeakWord = { ttsSpeaker.speakEnglish(it) },
                        onCopyWord = { word ->
                            val meaning = word.meaningFor(settings.defaultDialect)
                            val copyBody = if (word.simpleExplanation.isNotBlank()) {
                                "${word.englishWord} — $meaning\nالمقصد: ${word.simpleExplanation}"
                            } else {
                                "${word.englishWord} — $meaning"
                            }
                            copyTextToClipboard(copyBody)
                        },
                        onDeleteWord = { viewModel.deleteWord(it) },
                        onClearAll = { viewModel.clearAllWords() }
                    )
                }

                composable(ROUTE_SETTINGS) {
                    SettingsScreen(
                        settings = settings,
                        permissions = permissionSnapshot,
                        onSetDialect = { viewModel.setDefaultDialect(it) },
                        onSetVadSensitivity = { viewModel.setVadSensitivity(it) },
                        onSetThemeMode = { viewModel.setThemeMode(it) },
                        onRequestOverlay = ::requestOverlay,
                        onRequestNotifications = ::requestNotifications,
                        onOpenOnboarding = { viewModel.openOnboarding() }
                    )
                }

                composable(ROUTE_DEVELOPER) {
                    DeveloperScreen(
                        onOpenUrl = ::openExternalLink
                    )
                }
            }
        }
    }
}
