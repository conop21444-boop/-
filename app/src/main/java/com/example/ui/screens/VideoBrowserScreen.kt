package com.example.ui.screens

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.service.OverlayRuntimeState

private fun Context.findHostActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

private const val DESKTOP_LIKE_MOBILE_CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"

private class VideoNavBridge(
    private val onVideoUrlChanged: (String) -> Unit
) {
    @JavascriptInterface
    fun onUrlChange(url: String) {
        onVideoUrlChanged(url)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VideoBrowserScreen(
    initialUrl: String,
    overlayState: OverlayRuntimeState,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onVideoSwitched: () -> Unit,
    onOpenExternalBrowser: (String) -> Unit,
    onClose: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val hostActivity = remember(context) { context.findHostActivity() }
    var addressInput by remember(initialUrl) { mutableStateOf(initialUrl) }
    var currentUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var loadProgress by remember { mutableFloatStateOf(0f) }
    var isLoading by remember { mutableStateOf(false) }
    var lastTrackedVideoKey by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    var isCinemaMode by remember { mutableStateOf(false) }

    fun setImmersiveFullscreen(enabled: Boolean) {
        val activity = hostActivity ?: return
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun exitFullscreen() {
        fullscreenCallback?.onCustomViewHidden()
        fullscreenView = null
        fullscreenCallback = null
        isCinemaMode = false
        setImmersiveFullscreen(false)
    }

    fun triggerVideoFullscreen() {
        if (fullscreenView != null || isCinemaMode) {
            exitFullscreen()
            return
        }
        isCinemaMode = true
        setImmersiveFullscreen(true)
        webViewRef?.evaluateJavascript(
            """
            (function() {
              var fsBtn = document.querySelector('.fullscreen-icon, button[aria-label*="fullscreen" i], button[aria-label*="ملء الشاشة"]');
              if (fsBtn) { fsBtn.click(); return; }
              var v = document.querySelector('video');
              if (v && v.requestFullscreen) { v.requestFullscreen().catch(function(){}); }
            })();
            """.trimIndent(),
            null
        )
    }

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "https://m.youtube.com"
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else if (trimmed.contains('.') && !trimmed.contains(' ')) {
            "https://$trimmed"
        } else {
            "https://m.youtube.com/results?search_query=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
        }
    }

    fun handleUrlTransition(newUrl: String) {
        // Ignore empty or non-video navigation chrome
        val clean = newUrl.substringBefore('#')
        val isVideoCandidate =
            clean.contains("youtube.com/watch") ||
                clean.contains("youtube.com/shorts/") ||
                clean.contains("tiktok.com/") ||
                clean.contains("instagram.com/reel") ||
                clean.contains("instagram.com/p/") ||
                clean.contains("facebook.com/watch") ||
                clean.contains("facebook.com/reel") ||
                clean.contains("x.com/") && clean.contains("/status/")

        if (isVideoCandidate && lastTrackedVideoKey.isNotEmpty() && clean != lastTrackedVideoKey) {
            onVideoSwitched()
        }
        if (isVideoCandidate) {
            lastTrackedVideoKey = clean
        }
    }

    BackHandler {
        when {
            fullscreenView != null || isCinemaMode -> exitFullscreen()
            webViewRef?.canGoBack() == true -> {
                webViewRef?.goBack()
            }
            else -> onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            setImmersiveFullscreen(false)
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("EtKalemBridge")
                destroy()
            }
            webViewRef = null
        }
    }

    val isExpandedVideo = fullscreenView != null || isCinemaMode

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (isExpandedVideo) Color.Black else MaterialTheme.colorScheme.background)
            .then(
                if (isExpandedVideo) Modifier
                else Modifier
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
            )
            .testTag("video_browser_screen")
    ) {
        // Compact Arabic Browser Toolbar (hidden during fullscreen / cinema mode so video fills the screen)
        if (!isExpandedVideo) Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = {
                            if (webViewRef?.canGoBack() == true) webViewRef?.goBack() else onClose()
                        },
                        modifier = Modifier.testTag("browser_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "رجوع"
                        )
                    }

                    OutlinedTextField(
                        value = addressInput,
                        onValueChange = { addressInput = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                        placeholder = { Text("اكتب رابط أو ابحث...") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val target = normalizeUrl(addressInput)
                                currentUrl = target
                                webViewRef?.loadUrl(target)
                                focusManager.clearFocus()
                            }
                        ),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedBorderColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("browser_url_input")
                    )

                    IconButton(
                        onClick = { webViewRef?.reload() },
                        modifier = Modifier.testTag("browser_reload_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "إعادة تحميل"
                        )
                    }

                    IconButton(
                        onClick = { triggerVideoFullscreen() },
                        modifier = Modifier.testTag("browser_fullscreen_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fullscreen,
                            contentDescription = "تكبير الفيديو"
                        )
                    }

                    IconButton(
                        onClick = { onOpenExternalBrowser(currentUrl) },
                        modifier = Modifier.testTag("browser_open_external_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInBrowser,
                            contentDescription = "فتح في متصفح خارجي"
                        )
                    }

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("browser_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "إغلاق المتصفح"
                        )
                    }
                }

                // Live Capture Status + One-Tap Start/Stop Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        overlayState.lastError != null -> MaterialTheme.colorScheme.error
                                        overlayState.isTranslating -> MaterialTheme.colorScheme.secondary
                                        overlayState.isRunning && overlayState.speechDetected -> MaterialTheme.colorScheme.primary
                                        overlayState.isRunning -> MaterialTheme.colorScheme.tertiary
                                        else -> MaterialTheme.colorScheme.outlineVariant
                                    }
                                )
                        )
                        val barText = when {
                            overlayState.lastError != null -> overlayState.lastError
                            overlayState.isRunning && overlayState.isTranslating -> "بيترجم ويشرح..."
                            overlayState.isRunning && overlayState.lastReplySummary.isNotBlank() -> overlayState.lastReplySummary
                            overlayState.isRunning ->
                                "بيسمع... (صوت: ${overlayState.lastRmsValue})" +
                                    if (overlayState.captureFormatLabel.isNotBlank()) " • ${overlayState.captureFormatLabel}" else ""
                            else -> "المتصفح الداخلي — بيسمع الصوت مضمون 100%"
                        }
                        Text(
                            text = barText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (overlayState.lastError != null)
                                MaterialTheme.colorScheme.error
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Surface(
                        onClick = {
                            if (overlayState.isRunning) onStopListening() else onStartListening()
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = if (overlayState.isRunning)
                            MaterialTheme.colorScheme.errorContainer
                        else
                            MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("browser_toggle_listening_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (overlayState.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = if (overlayState.isRunning)
                                    MaterialTheme.colorScheme.onErrorContainer
                                else
                                    MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (overlayState.isRunning) "إيقاف" else "اسمع الفيديو",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (overlayState.isRunning)
                                    MaterialTheme.colorScheme.onErrorContainer
                                else
                                    MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = isLoading && loadProgress < 1f) {
                    LinearProgressIndicator(
                        progress = { loadProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }
        }

        // Main WebView + optional Fullscreen video container
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            mediaPlaybackRequiresUserGesture = false
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            setSupportZoom(true)
                            builtInZoomControls = true
                            displayZoomControls = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            userAgentString = DESKTOP_LIKE_MOBILE_CHROME_UA
                        }

                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                        addJavascriptInterface(
                            VideoNavBridge { url ->
                                post {
                                    currentUrl = url
                                    addressInput = url
                                    handleUrlTransition(url)
                                }
                            },
                            "EtKalemBridge"
                        )

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                val scheme = uri.scheme?.lowercase().orEmpty()
                                // Keep http/https strictly inside WebView; block native app hijacks (youtube://, intent://, etc.)
                                return scheme != "http" && scheme != "https"
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                isLoading = true
                                if (!url.isNullOrBlank()) {
                                    currentUrl = url
                                    addressInput = url
                                    handleUrlTransition(url)
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                loadProgress = 1f
                                if (!url.isNullOrBlank()) {
                                    currentUrl = url
                                    addressInput = url
                                    handleUrlTransition(url)
                                }
                                // Inject lightweight SPA URL watcher (YouTube Shorts, TikTok scroll, Instagram Reels)
                                view?.evaluateJavascript(
                                    """
                                    (function() {
                                      if (window.__etkalemHooked) return;
                                      window.__etkalemHooked = true;
                                      var lastHref = location.href;
                                      setInterval(function() {
                                        if (location.href !== lastHref) {
                                          lastHref = location.href;
                                          if (window.EtKalemBridge) {
                                            window.EtKalemBridge.onUrlChange(lastHref);
                                          }
                                        }
                                      }, 800);
                                    })();
                                    """.trimIndent(),
                                    null
                                )
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    view?.destroy()
                                    webViewRef = null
                                    onClose()
                                    return true
                                }
                                return false
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress / 100f
                                isLoading = newProgress < 100
                            }

                            override fun onPermissionRequest(request: PermissionRequest?) {
                                // Only allow protected media playback (DRM), deny camera/mic inside browser
                                val req = request ?: return
                                val mediaResources = req.resources.filter {
                                    it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                                }.toTypedArray()
                                if (mediaResources.isNotEmpty()) {
                                    req.grant(mediaResources)
                                } else {
                                    req.deny()
                                }
                            }

                            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                                fullscreenView = view
                                fullscreenCallback = callback
                                setImmersiveFullscreen(true)
                            }

                            override fun onHideCustomView() {
                                fullscreenView = null
                                fullscreenCallback = null
                                isCinemaMode = false
                                setImmersiveFullscreen(false)
                            }
                        }

                        loadUrl(initialUrl)
                        webViewRef = this
                    }
                }
            )

            fullscreenView?.let { customView ->
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            setBackgroundColor(android.graphics.Color.BLACK)
                            (customView.parent as? ViewGroup)?.removeView(customView)
                            addView(
                                customView,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            )
                        }
                    }
                )
            }

            if (isExpandedVideo) {
                Surface(
                    onClick = { exitFullscreen() },
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .testTag("browser_exit_fullscreen_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FullscreenExit,
                        contentDescription = "تصغير الفيديو",
                        tint = Color.White,
                        modifier = Modifier.padding(10.dp).size(24.dp)
                    )
                }
            }
        }
    }
}
