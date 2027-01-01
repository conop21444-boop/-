package com.example.voice

import android.Manifest
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val TAG = "VoiceAgentService"

class VoiceAgentService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.example.voice.ACTION_START"
        const val ACTION_LISTEN = "com.example.voice.ACTION_LISTEN"
        const val ACTION_STOP = "com.example.voice.ACTION_STOP"

        fun createStartIntent(context: Context): Intent =
            Intent(context, VoiceAgentService::class.java).apply { action = ACTION_START }

        fun createListenIntent(context: Context): Intent =
            Intent(context, VoiceAgentService::class.java).apply { action = ACTION_LISTEN }

        fun createStopIntent(context: Context): Intent =
            Intent(context, VoiceAgentService::class.java).apply { action = ACTION_STOP }
    }

    private lateinit var floatingOrb: FloatingVoiceOrb
    private var receiverRegistered = false
    private var lastNotificationText = ""

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                VoiceAgentRuntime.cancelActiveTask(applicationContext, "اتوقف عشان الشاشة قفلت.")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        floatingOrb = FloatingVoiceOrb(
            context = applicationContext,
            onTap = { VoiceAgentRuntime.toggleListening(applicationContext) },
            onLongPress = ::handleOrbLongPress
        )

        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }

        lifecycleScope.launch {
            VoiceAgentRuntime.settingsRepository(applicationContext).settings.collectLatest { s ->
                floatingOrb.applyStyle(s.orbSizeDp, s.orbOpacity)
            }
        }

        lifecycleScope.launch {
            VoiceAgentStateBus.state.collectLatest { snap ->
                floatingOrb.renderState(snap)
                updateNotification(snap.statusText.ifBlank { getString(R.string.notif_voice_idle) })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_LISTEN -> {
                if (!promoteToForeground()) return START_NOT_STICKY
                showOrbIfAllowed()
                VoiceAgentRuntime.startListening(applicationContext)
            }
            else -> {
                if (!promoteToForeground()) return START_NOT_STICKY
                showOrbIfAllowed()
                VoiceAgentStateBus.setServiceRunning(true)
            }
        }
        // START_NOT_STICKY prevents Android 14/15 background restart SecurityException crash loops
        return START_NOT_STICKY
    }

    private fun promoteToForeground(): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            VoiceAgentStateBus.setServiceRunning(false, "لازم تسمح بصلاحية الميكروفون الأول.")
            stopSelf()
            return false
        }

        val notification = VoiceNotificationHelper.buildOngoingNotification(
            this,
            getString(R.string.notif_voice_idle)
        )
        return try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, VoiceNotificationHelper.NOTIFICATION_ID, notification, type)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to start microphone foreground service", t)
            VoiceAgentStateBus.setServiceRunning(false, "تعذّر تشغيل خدمة الصوت. افتح التطبيق وجرّب تشغيلها تاني.")
            stopSelf()
            false
        }
    }

    private fun showOrbIfAllowed() {
        if (Settings.canDrawOverlays(this)) {
            floatingOrb.show()
        }
    }

    private fun handleOrbLongPress() {
        floatingOrb.toggleMenu(
            onOpenApp = {
                val i = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { startActivity(i) }
            },
            onStopService = { stopSelf() }
        )
    }

    private fun updateNotification(text: String) {
        if (text == lastNotificationText) return
        lastNotificationText = text
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.notify(
                VoiceNotificationHelper.NOTIFICATION_ID,
                VoiceNotificationHelper.buildOngoingNotification(this, text)
            )
        }
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            receiverRegistered = false
        }
        VoiceAgentRuntime.cancelActiveTask(applicationContext)
        floatingOrb.hide()
        VoiceAgentStateBus.setServiceRunning(false)
        super.onDestroy()
    }
}
