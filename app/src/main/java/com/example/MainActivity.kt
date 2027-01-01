package com.example

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.data.SaydCloudRepository
import com.example.eye.SaydAccessibilityService
import com.example.ui.VoiceViewModel
import com.example.ui.auth.signOutGoogle
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.UpgradeScreen
import com.example.ui.theme.SaydTheme
import com.example.voice.VoiceAgentService
import com.example.voice.VoiceAgentStateBus
import com.example.voice.VoiceNotificationHelper
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

private enum class SaydTab {
    AGENT,
    HISTORY,
    SETTINGS,
    UPGRADE
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureAppCheck(this, intent)
        VoiceNotificationHelper.ensureChannel(this)

        setContent {
            var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
            DisposableEffect(Unit) {
                val listener = FirebaseAuth.AuthStateListener { auth ->
                    currentUser = auth.currentUser
                }
                Firebase.auth.addAuthStateListener(listener)
                onDispose { Firebase.auth.removeAuthStateListener(listener) }
            }

            if (currentUser == null) {
                SaydTheme(themeMode = "system") {
                    AuthScreen(
                        onAuthSuccess = { currentUser = Firebase.auth.currentUser }
                    )
                }
            } else {
                val uid = currentUser!!.uid
                key(uid) {
                    val viewModel: VoiceViewModel = viewModel(key = uid)
                    val settings by viewModel.settings.collectAsStateWithLifecycle()

                    SaydTheme(themeMode = settings.themeMode) {
                        SaydVoiceAppRoot(
                            viewModel = viewModel,
                            userEmail = currentUser?.email.orEmpty(),
                            onOpenUrl = ::openExternalUrl,
                            onCopyText = ::copyTextToClipboard
                        )
                    }
                }
            }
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

    private fun copyTextToClipboard(text: String) {
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("SAYD Summary", text))
        }
    }
}

@Composable
private fun SaydVoiceAppRoot(
    viewModel: VoiceViewModel,
    userEmail: String,
    onOpenUrl: (String) -> Unit,
    onCopyText: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val cloudProfile by viewModel.cloudProfile.collectAsStateWithLifecycle()
    val verifiedReferrals by viewModel.verifiedReferrals.collectAsStateWithLifecycle()
    val redeemMessage by viewModel.redeemMessage.collectAsStateWithLifecycle()
    val redeemSuccess by viewModel.redeemSuccess.collectAsStateWithLifecycle()
    val isRedeeming by viewModel.isRedeeming.collectAsStateWithLifecycle()
    val isPro = cloudProfile?.planStatus == "pro_paid" ||
        verifiedReferrals >= SaydCloudRepository.REQUIRED_REFERRALS_FOR_FREE_PRO

    var currentTab by rememberSaveable { mutableStateOf(SaydTab.AGENT) }

    var hasMicPermission by remember { mutableStateOf(checkMicPermission(context)) }
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasNotificationPermission by remember { mutableStateOf(checkNotificationPermission(context)) }
    var isAccessibilityEnabled by remember { mutableStateOf(checkAccessibilityEnabled(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = checkMicPermission(context)
                hasOverlayPermission = Settings.canDrawOverlays(context)
                hasNotificationPermission = checkNotificationPermission(context)
                val acc = checkAccessibilityEnabled(context)
                isAccessibilityEnabled = acc
                VoiceAgentStateBus.setAccessibilityEnabled(acc)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var pendingActionAfterMic by remember { mutableStateOf<String?>(null) }
    var pendingStartAfterNotification by remember { mutableStateOf(false) }

    val startVoiceServiceNow: () -> Unit = {
        try {
            ContextCompat.startForegroundService(context, VoiceAgentService.createStartIntent(context))
            scope.launch {
                snackbarHostState.showSnackbar("الدايرة العائمة جاهزة على حافة الشاشة")
            }
        } catch (e: Exception) {
            val msg = "تعذّر تشغيل الخدمة: ${e.localizedMessage ?: "خطأ غير متوقع"}"
            VoiceAgentStateBus.setServiceRunning(false, msg)
            scope.launch { snackbarHostState.showSnackbar(msg) }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        if (pendingStartAfterNotification) {
            pendingStartAfterNotification = false
            startVoiceServiceNow()
            if (!hasNotificationPermission) {
                scope.launch {
                    snackbarHostState.showSnackbar("تم التشغيل. يفضّل تفعيل الإشعارات لظهور أزرار التحكم السريع.")
                }
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        val pending = pendingActionAfterMic
        pendingActionAfterMic = null
        if (!granted) {
            scope.launch {
                snackbarHostState.showSnackbar("لازم تسمح بصلاحية الميكروفون عشان أسمعك")
            }
            return@rememberLauncherForActivityResult
        }
        when (pending) {
            "listen" -> viewModel.toggleInAppListening()
            "service" -> {
                if (!Settings.canDrawOverlays(context)) {
                    openOverlaySettings(context)
                } else if (!checkNotificationPermission(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pendingStartAfterNotification = true
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    startVoiceServiceNow()
                }
            }
        }
    }

    val startOrbServiceFlow: () -> Unit = {
        when {
            !checkMicPermission(context) -> {
                pendingActionAfterMic = "service"
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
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
            else -> startVoiceServiceNow()
        }
    }

    val stopOrbServiceFlow: () -> Unit = {
        runCatching { context.startService(VoiceAgentService.createStopIntent(context)) }
            .onFailure { VoiceAgentStateBus.setServiceRunning(false) }
    }

    val onInAppMicTap: () -> Unit = {
        if (!checkMicPermission(context)) {
            pendingActionAfterMic = "listen"
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            viewModel.toggleInAppListening()
        }
    }

    val copyWithFeedback: (String) -> Unit = { text ->
        onCopyText(text)
        scope.launch { snackbarHostState.showSnackbar("اتنسخ الملخص") }
    }

    BackHandler(enabled = currentTab != SaydTab.AGENT) {
        currentTab = SaydTab.AGENT
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                SaydTab.AGENT -> HomeScreen(
                    agentState = agentState,
                    hasMicPermission = hasMicPermission,
                    hasOverlayPermission = hasOverlayPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    isAccessibilityEnabled = isAccessibilityEnabled,
                    onRequestMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onRequestOverlayPermission = { openOverlaySettings(context) },
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenAccessibilitySettings = { openAccessibilitySettings(context) },
                    onMicTap = onInAppMicTap,
                    onSubmitTextCommand = { cmd -> viewModel.runCommand(cmd) },
                    onStartOrbService = startOrbServiceFlow,
                    onStopOrbService = stopOrbServiceFlow,
                    onCopyText = copyWithFeedback,
                    onSpeakText = viewModel::speak,
                    onDismissFullAnswer = {
                        viewModel.stopSpeaking()
                        viewModel.clearFullAnswer()
                    },
                    onOpenHistory = { currentTab = SaydTab.HISTORY },
                    onOpenSettings = { currentTab = SaydTab.SETTINGS },
                    onOpenUpgrade = { currentTab = SaydTab.UPGRADE },
                    isPro = isPro
                )

                SaydTab.HISTORY -> HistoryScreen(
                    records = history,
                    onBack = { currentTab = SaydTab.AGENT },
                    onRerun = { cmd ->
                        currentTab = SaydTab.AGENT
                        viewModel.runCommand(cmd)
                    },
                    onCopy = copyWithFeedback,
                    onSpeak = viewModel::speak,
                    onDelete = viewModel::deleteHistoryItem,
                    onClearAll = {
                        viewModel.clearHistory()
                        scope.launch { snackbarHostState.showSnackbar("تم مسح السجل بالكامل") }
                    }
                )

                SaydTab.SETTINGS -> SettingsScreen(
                    settings = settings,
                    onBack = { currentTab = SaydTab.AGENT },
                    onOpenUpgrade = { currentTab = SaydTab.UPGRADE },
                    onSignOut = {
                        signOutGoogle(credentialManager, scope) {}
                    },
                    verifiedReferrals = verifiedReferrals,
                    isPro = isPro,
                    userEmail = userEmail,
                    onSetSpeakReplies = viewModel::setSpeakReplies,
                    onSetContinuousConversation = viewModel::setContinuousConversation,
                    onSetAssistantStyle = viewModel::setAssistantStyle,
                    onSetVoiceTone = viewModel::setVoiceTone,
                    onPreviewVoice = viewModel::previewVoice,
                    onSetMaxAgentSteps = viewModel::setMaxAgentSteps,
                    onSetOrbSizeDp = viewModel::setOrbSizeDp,
                    onSetOrbOpacity = viewModel::setOrbOpacity,
                    onSetThemeMode = viewModel::setThemeMode
                )

                SaydTab.UPGRADE -> UpgradeScreen(
                    profile = cloudProfile,
                    verifiedReferrals = verifiedReferrals,
                    redeemMessage = redeemMessage,
                    redeemSuccess = redeemSuccess,
                    isRedeeming = isRedeeming,
                    onBack = { currentTab = SaydTab.AGENT },
                    onCopyText = { text ->
                        onCopyText(text)
                        scope.launch { snackbarHostState.showSnackbar("تم النسخ") }
                    },
                    onRedeemCode = viewModel::redeemFriendCode,
                    onOpenUrl = onOpenUrl
                )
            }
        }
    }
}

private fun checkMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun checkNotificationPermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true

private fun openOverlaySettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    runCatching { context.startActivity(intent) }
}

private fun checkAccessibilityEnabled(context: Context): Boolean {
    if (SaydAccessibilityService.isConnected()) return true
    return runCatching {
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val expected = "${context.packageName}/${SaydAccessibilityService::class.java.name}"
        enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }.getOrDefault(false)
}

private fun openAccessibilitySettings(context: Context) {
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
