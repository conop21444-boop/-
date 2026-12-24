package com.example

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.service.HuntForegroundService
import com.example.service.SaydNotificationManager
import com.example.ui.GalleryScanState
import com.example.ui.SaydViewModel
import com.example.ui.screens.DeveloperScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.HuntDetailScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.SaydTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private enum class SaydTab(
    val route: String,
    val labelRes: Int,
    val activeIcon: ImageVector,
    val inactiveIcon: ImageVector
) {
    HUNT("hunt", R.string.nav_hunt, Icons.Rounded.GpsFixed, Icons.Outlined.GpsFixed),
    LIBRARY("library", R.string.nav_library, Icons.Rounded.Bookmarks, Icons.Outlined.Bookmarks),
    SETTINGS("settings", R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings),
    DEVELOPER("developer", R.string.nav_developer, Icons.Rounded.Person, Icons.Outlined.Person)
}

class MainActivity : ComponentActivity() {

    private val pendingOpenHuntId = MutableStateFlow<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureAppCheck(this, intent)
        SaydNotificationManager.ensureChannels(this)
        handleIncomingIntent(intent)

        setContent {
            val viewModel: SaydViewModel = viewModel()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val pendingId by pendingOpenHuntId.collectAsStateWithLifecycle()

            SaydTheme(themeMode = settings.themeMode) {
                SaydAppRoot(
                    viewModel = viewModel,
                    pendingOpenHuntId = pendingId,
                    onConsumePendingHuntId = { pendingOpenHuntId.value = null },
                    onOpenUrl = ::openExternalUrl,
                    onCopyUrl = ::copyUrlToClipboard
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val huntId = intent?.getLongExtra(SaydNotificationManager.EXTRA_HUNT_ID, -1L) ?: -1L
        if (huntId > 0L) {
            pendingOpenHuntId.value = huntId
        }
    }

    private fun openExternalUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "https" && uri.scheme != "http") return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "لا يوجد متصفح لفتح الرابط", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "تعذّر فتح الرابط", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyUrlToClipboard(url: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("SAYD Link", url))
    }
}

@Composable
private fun SaydAppRoot(
    viewModel: SaydViewModel,
    pendingOpenHuntId: Long?,
    onConsumePendingHuntId: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val allHunts by viewModel.allHunts.collectAsStateWithLifecycle()
    val filteredHunts by viewModel.filteredHunts.collectAsStateWithLifecycle()
    val serviceState by viewModel.serviceState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val galleryScanState by viewModel.galleryScanState.collectAsStateWithLifecycle()
    val isReSearching by viewModel.isReSearching.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(SaydTab.HUNT) }
    var activeDetailHuntId by rememberSaveable { mutableStateOf<Long?>(null) }

    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasNotificationPermission by remember {
        mutableStateOf(checkNotificationPermission(context))
    }

    // Refresh permissions whenever returning from Android system Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = Settings.canDrawOverlays(context)
                hasNotificationPermission = checkNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var pendingStartAfterNotification by remember { mutableStateOf(false) }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            try {
                val serviceIntent = HuntForegroundService.createStartIntent(context, result.resultCode, data)
                ContextCompat.startForegroundService(context, serviceIntent)
                scope.launch {
                    snackbarHostState.showSnackbar("الزرار العائم جاهز على حافة الشاشة")
                }
            } catch (e: Exception) {
                val msg = "تعذّر تشغيل الخدمة: ${e.localizedMessage ?: "خطأ غير متوقع"}"
                com.example.service.ServiceStateBus.setRunning(false, errorMessage = msg)
                scope.launch { snackbarHostState.showSnackbar(msg) }
            }
        } else {
            scope.launch {
                snackbarHostState.showSnackbar("لم تتم الموافقة على التقاط الشاشة")
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        if (pendingStartAfterNotification) {
            pendingStartAfterNotification = false
            if (hasNotificationPermission) {
                val projectionManager = context.getSystemService(MediaProjectionManager::class.java)
                if (projectionManager != null) {
                    mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
                }
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar("فعّل الإشعارات عشان توصلك نتائج الروابط في الخلفية")
                }
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.huntFromGalleryUri(uri)
        }
    }

    // Navigate directly to Hunt Detail when opened from notification
    LaunchedEffect(pendingOpenHuntId) {
        if (pendingOpenHuntId != null && pendingOpenHuntId > 0L) {
            activeDetailHuntId = pendingOpenHuntId
            onConsumePendingHuntId()
        }
    }

    // Navigate to newly scanned gallery item once complete
    LaunchedEffect(galleryScanState) {
        val state = galleryScanState
        if (state is GalleryScanState.Completed) {
            activeDetailHuntId = state.huntId
            viewModel.consumeGalleryScanState()
        }
    }

    // Back handler for secondary tabs when not inside detail screen
    BackHandler(enabled = activeDetailHuntId == null && currentTab != SaydTab.HUNT) {
        currentTab = SaydTab.HUNT
    }

    val copyWithFeedback: (String) -> Unit = { url ->
        onCopyUrl(url)
        scope.launch {
            snackbarHostState.showSnackbar(context.getString(R.string.library_copied))
        }
    }

    val startHuntingFlow: () -> Unit = {
        when {
            !Settings.canDrawOverlays(context) -> {
                openOverlaySettings(context)
                scope.launch {
                    snackbarHostState.showSnackbar("فعّل صلاحية الظهور فوق التطبيقات الأول وبعدها اضغط تشغيل")
                }
            }
            !checkNotificationPermission(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                pendingStartAfterNotification = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> {
                val projectionManager = context.getSystemService(MediaProjectionManager::class.java)
                if (projectionManager != null) {
                    mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
                }
            }
        }
    }

    val stopHuntingFlow: () -> Unit = {
        val stopIntent = Intent(context, HuntForegroundService::class.java).apply {
            action = HuntForegroundService.ACTION_STOP
        }
        runCatching { context.startService(stopIntent) }
            .onFailure {
                com.example.service.ServiceStateBus.setRunning(false, statusText = "", errorMessage = "")
            }
    }

    val activeDetailHunt by remember(activeDetailHuntId) {
        viewModel.observeHunt(activeDetailHuntId ?: -1L)
    }.collectAsStateWithLifecycle(initialValue = null)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 840.dp
        val showChrome = activeDetailHuntId == null

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (showChrome && !useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 4.dp
                    ) {
                        SaydTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.activeIcon else tab.inactiveIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(text = stringResource(tab.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                ),
                                modifier = Modifier.testTag("nav_tab_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showChrome && useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        SaydTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.activeIcon else tab.inactiveIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(text = stringResource(tab.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                ),
                                modifier = Modifier.testTag("nav_rail_${tab.route}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    if (activeDetailHuntId != null) {
                        HuntDetailScreen(
                            hunt = activeDetailHunt,
                            isReSearching = isReSearching,
                            onBack = { activeDetailHuntId = null },
                            onOpenUrl = onOpenUrl,
                            onCopyUrl = copyWithFeedback,
                            onChooseCandidate = { candidate ->
                                activeDetailHuntId?.let { id ->
                                    viewModel.chooseCandidate(id, candidate)
                                    scope.launch {
                                        snackbarHostState.showSnackbar("تم اعتماد الرابط وحفظه")
                                    }
                                }
                            },
                            onRenameHunt = { newTitle ->
                                activeDetailHuntId?.let { id ->
                                    viewModel.renameHunt(id, newTitle)
                                    scope.launch {
                                        snackbarHostState.showSnackbar("تم حفظ الاسم في المكتبة")
                                    }
                                }
                            },
                            onReSearch = {
                                activeDetailHunt?.let { viewModel.reSearchHunt(it) }
                            },
                            onDelete = {
                                activeDetailHuntId?.let { id ->
                                    viewModel.deleteHunt(id)
                                    activeDetailHuntId = null
                                    scope.launch {
                                        snackbarHostState.showSnackbar("تم حذف الصيدة")
                                    }
                                }
                            }
                        )
                    } else {
                        when (currentTab) {
                            SaydTab.HUNT -> HomeScreen(
                                serviceState = serviceState,
                                recentHunts = allHunts,
                                galleryScanState = galleryScanState,
                                hasOverlayPermission = hasOverlayPermission,
                                hasNotificationPermission = hasNotificationPermission,
                                onRequestOverlayPermission = { openOverlaySettings(context) },
                                onRequestNotificationPermission = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                onStartHunting = startHuntingFlow,
                                onStopHunting = stopHuntingFlow,
                                onPickGalleryImage = {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onOpenLibrary = { currentTab = SaydTab.LIBRARY },
                                onOpenHuntDetails = { id -> activeDetailHuntId = id },
                                onOpenUrl = onOpenUrl,
                                onCopyUrl = copyWithFeedback
                            )

                            SaydTab.LIBRARY -> LibraryScreen(
                                hunts = filteredHunts,
                                searchQuery = searchQuery,
                                selectedFilter = selectedFilter,
                                onSearchQueryChange = viewModel::setSearchQuery,
                                onSelectFilter = viewModel::setLibraryFilter,
                                onOpenHuntDetails = { id -> activeDetailHuntId = id },
                                onOpenUrl = onOpenUrl,
                                onCopyUrl = copyWithFeedback
                            )

                            SaydTab.SETTINGS -> SettingsScreen(
                                settings = settings,
                                onSetBurstCount = viewModel::setBurstCount,
                                onSetSaveThumbnails = viewModel::setSaveThumbnails,
                                onSetButtonSizeDp = viewModel::setButtonSizeDp,
                                onSetButtonOpacity = viewModel::setButtonOpacity,
                                onSetHeadsUpForHigh = viewModel::setHeadsUpForHigh,
                                onSetThemeMode = viewModel::setThemeMode,
                                onClearLibrary = {
                                    viewModel.clearLibrary()
                                    scope.launch {
                                        snackbarHostState.showSnackbar("تم مسح المكتبة بالكامل")
                                    }
                                }
                            )

                            SaydTab.DEVELOPER -> DeveloperScreen(onOpenUrl = onOpenUrl)
                        }
                    }
                }
            }
        }
    }
}

private fun checkNotificationPermission(context: android.content.Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}

private fun openOverlaySettings(context: android.content.Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
