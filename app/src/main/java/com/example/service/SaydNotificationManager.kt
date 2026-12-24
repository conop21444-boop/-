package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.HuntEntity
import com.example.data.HuntStatus

object SaydNotificationManager {

    const val CHANNEL_SERVICE = "sayd_service_silent"
    const val CHANNEL_RESULTS_SILENT = "sayd_results_silent"
    const val CHANNEL_RESULTS_HIGH = "sayd_results_high"

    const val SERVICE_NOTIF_ID = 4101
    const val EXTRA_HUNT_ID = "extra_hunt_id"
    const val EXTRA_COPY_URL = "extra_copy_url"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE,
            context.getString(R.string.notif_channel_service_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notif_channel_service_desc)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }

        val silentResultsChannel = NotificationChannel(
            CHANNEL_RESULTS_SILENT,
            context.getString(R.string.notif_channel_silent_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notif_channel_silent_desc)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(true)
        }

        // Silent Heads-Up channel: peeks at top ONLY for high-confidence hits without cutting reel audio
        val highResultsChannel = NotificationChannel(
            CHANNEL_RESULTS_HIGH,
            context.getString(R.string.notif_channel_high_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.notif_channel_high_desc)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(true)
        }

        manager.createNotificationChannels(
            listOf(serviceChannel, silentResultsChannel, highResultsChannel)
        )
    }

    fun buildServiceNotification(
        context: Context,
        title: String = context.getString(R.string.notif_service_title),
        text: String = context.getString(R.string.notif_service_text)
    ): Notification {
        ensureChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(context, HuntForegroundService::class.java).apply {
            action = HuntForegroundService.ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            context,
            101,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notif_crosshair)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, context.getString(R.string.notif_action_stop), stopPending)
            .build()
    }

    fun updateServiceNotification(context: Context, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(SERVICE_NOTIF_ID, buildServiceNotification(context, title, text))
    }

    fun showHuntResultNotification(
        context: Context,
        hunt: HuntEntity,
        allowHeadsUpForHigh: Boolean
    ) {
        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val notifId = (5000 + (hunt.id % 1000)).toInt()

        val detailsIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_HUNT_ID, hunt.id)
        }
        val detailsPending = PendingIntent.getActivity(
            context,
            notifId * 10 + 1,
            detailsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val status = hunt.statusEnum
        val useHeadsUp = status == HuntStatus.HIGH_CONFIDENCE && allowHeadsUpForHigh && hunt.url.isNotBlank()
        val channelId = if (useHeadsUp) CHANNEL_RESULTS_HIGH else CHANNEL_RESULTS_SILENT

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notif_crosshair)
            .setAutoCancel(true)
            .setSilent(true)
            .setPriority(if (useHeadsUp) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)

        when (status) {
            HuntStatus.HIGH_CONFIDENCE -> {
                val urlIntent = Intent(Intent.ACTION_VIEW, Uri.parse(hunt.url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val openLinkPending = PendingIntent.getActivity(
                    context,
                    notifId * 10 + 2,
                    urlIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val copyIntent = Intent(context, HuntForegroundService::class.java).apply {
                    action = HuntForegroundService.ACTION_COPY_URL
                    putExtra(EXTRA_COPY_URL, hunt.url)
                }
                val copyPending = PendingIntent.getService(
                    context,
                    notifId * 10 + 3,
                    copyIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder
                    .setContentTitle(hunt.title)
                    .setContentText(hunt.domain.ifBlank { hunt.url })
                    .setStyle(
                        NotificationCompat.BigTextStyle()
                            .bigText("${hunt.url}\nمحفوظ تلقائياً في المكتبة • اضغط لفتح الرابط")
                    )
                    .setContentIntent(openLinkPending)
                    .addAction(0, context.getString(R.string.notif_action_copy), copyPending)
                    .addAction(0, context.getString(R.string.notif_action_details), detailsPending)
            }

            HuntStatus.AMBIGUOUS -> {
                val count = hunt.candidates.size.coerceAtLeast(1)
                val message = if (count == 1) {
                    "وجدت نتيجة محتملة غير مؤكدة — محفوظة للمراجعة"
                } else {
                    "وجدت $count نتائج محتملة — محفوظة في المكتبة"
                }
                builder
                    .setContentTitle(hunt.title.ifBlank { "نتائج محتملة" })
                    .setContentText(message)
                    .setContentIntent(detailsPending)
            }

            HuntStatus.NOT_FOUND -> {
                builder
                    .setContentTitle("لم أجد رابطاً واضحاً")
                    .setContentText(hunt.summary.ifBlank { "تم حفظ المحاولة في المكتبة للمراجعة لاحقاً." })
                    .setContentIntent(detailsPending)
            }

            HuntStatus.ERROR -> {
                builder
                    .setContentTitle("تعذّر إكمال الصيدة")
                    .setContentText(hunt.summary.ifBlank { "اضغط لعرض سبب الخطأ أو إعادة المحاولة." })
                    .setContentIntent(detailsPending)
            }

            HuntStatus.PROCESSING -> return
        }

        runCatching {
            manager.notify(notifId, builder.build())
        }
    }

    fun showBatchResultNotification(
        context: Context,
        hunts: List<HuntEntity>,
        allowHeadsUpForHigh: Boolean
    ) {
        if (hunts.isEmpty()) return
        if (hunts.size == 1) {
            showHuntResultNotification(context, hunts.first(), allowHeadsUpForHigh)
            return
        }
        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val highCount = hunts.count { it.statusEnum == HuntStatus.HIGH_CONFIDENCE }
        val useHeadsUp = highCount > 0 && allowHeadsUpForHigh
        val channelId = if (useHeadsUp) CHANNEL_RESULTS_HIGH else CHANNEL_RESULTS_SILENT

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            6100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val inboxStyle = NotificationCompat.InboxStyle()
            .setBigContentTitle("SAYD: تم صيد ${hunts.size} روابط من الفيديو")
        hunts.take(6).forEach { item ->
            val mark = when (item.statusEnum) {
                HuntStatus.HIGH_CONFIDENCE -> "✓"
                HuntStatus.AMBIGUOUS -> "?"
                else -> "•"
            }
            val line = if (item.domain.isNotBlank()) "$mark ${item.title} (${item.domain})" else "$mark ${item.title}"
            inboxStyle.addLine(line)
        }

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notif_crosshair)
            .setContentTitle("تم تحليل الفيديو: ${hunts.size} روابط")
            .setContentText(
                if (highCount > 0) "$highCount مؤكد • كلها محفوظة في المكتبة"
                else "محفوظة في المكتبة للمراجعة والاختيار"
            )
            .setStyle(inboxStyle)
            .setAutoCancel(true)
            .setSilent(true)
            .setPriority(if (useHeadsUp) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .build()

        runCatching {
            manager.notify(6100, notification)
        }
    }
}
