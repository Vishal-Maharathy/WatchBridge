package com.watchbridge.wear

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** Shows mirrored iPhone notifications on the watch. */
@SuppressLint("MissingPermission")
class WatchNotifier(private val context: Context) {
    private val nm = NotificationManagerCompat.from(context)

    init {
        nm.createNotificationChannelGroup(
            androidx.core.app.NotificationChannelGroupCompat.Builder(GROUP).setName("iPhone apps").build()
        )
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName("iPhone notifications")
                .setVibrationEnabled(true)
                .build()
        )
    }

    private val icons = AppIcons(context)

    /**
     * @param appName display name reported by the iPhone (falls back to a known-apps table
     *                or the last part of the bundle id).
     */
    fun show(uid: Int, flags: Int, category: Int, appId: String, appName: String?, title: String, message: String) {
        if (!nm.areNotificationsEnabled()) return
        val app = appName?.takeIf { it.isNotBlank() }
            ?: if (appId.isBlank()) CATEGORY_APPS[category] ?: "iPhone" else appName(appId)
        val real = icons.cached(appId)
        post(uid, flags, category, appId, app, title, message, real ?: icons.letter(app, appId), alert = true)
        if (real == null) icons.fetch(appId) { bmp ->
            // Swap in the real icon if the notification is still showing (no second buzz).
            if (nm.activeNotifications.any { it.id == uid }) {
                post(uid, flags, category, appId, app, title, message, bmp, alert = false)
            }
        }
    }

    private fun post(
        uid: Int, flags: Int, category: Int, appId: String, app: String,
        title: String, message: String, icon: Bitmap, alert: Boolean,
    ) {
        val isCall = category == CATEGORY_INCOMING_CALL
        val heading = when {
            title.isBlank() || title.equals(app, ignoreCase = true) -> app
            else -> "$app · $title"
        }
        val b = NotificationCompat.Builder(context, channelFor(appId, app))
            // Wear OS shows the small icon in the notification list, so use the app's icon there too.
            .setSmallIcon(IconCompat.createWithBitmap(icon))
            .setLargeIcon(icon)
            .setContentTitle(heading)
            .setContentText(message.ifBlank { title })
            .setSubText(app)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.ifBlank { title }).setBigContentTitle(heading))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (isCall) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(appId.ifBlank { "iphone" })
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setOnlyAlertOnce(true)
            .setSilent(!alert || flags and FLAG_SILENT != 0)

        if (flags and FLAG_POSITIVE != 0) {
            b.addAction(0, if (isCall) "Answer" else "Open on iPhone", action(uid, ACTION_POSITIVE))
        }
        if (flags and FLAG_NEGATIVE != 0) {
            b.addAction(0, if (isCall) "Decline" else "Clear on iPhone", action(uid, ACTION_NEGATIVE))
            // Swiping a (non-call) notification away on the watch also clears it on the iPhone.
            if (!isCall) b.setDeleteIntent(action(uid, ACTION_NEGATIVE))
        }
        nm.notify(uid, b.build())
    }

    /** One channel per iPhone app, so individual apps can be muted in the watch's settings. */
    private fun channelFor(appId: String, app: String): String {
        if (appId.isBlank()) return CHANNEL
        val id = "app.$appId"
        if (nm.getNotificationChannelCompat(id) == null) {
            nm.createNotificationChannel(
                NotificationChannelCompat.Builder(id, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName(app)
                    .setGroup(GROUP)
                    .setVibrationEnabled(true)
                    .build()
            )
        }
        return id
    }

    fun cancel(uid: Int) = nm.cancel(uid)

    private fun action(uid: Int, actionId: Int): PendingIntent = PendingIntent.getService(
        context,
        uid * 2 + actionId,
        Intent(context, BridgeService::class.java)
            .setAction(BridgeService.ACTION_ANCS)
            .putExtra(BridgeService.EXTRA_UID, uid)
            .putExtra(BridgeService.EXTRA_ACTION, actionId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun appName(bundleId: String): String = KNOWN_APPS[bundleId]
        ?: bundleId.substringAfterLast('.').replaceFirstChar { it.uppercase() }.ifBlank { "iPhone" }

    companion object {
        const val CHANNEL = "iphone"
        private const val GROUP = "iphone-apps"
        const val ACTION_POSITIVE = 0
        const val ACTION_NEGATIVE = 1
        private const val CATEGORY_INCOMING_CALL = 1
        private const val FLAG_SILENT = 0x01
        private const val FLAG_POSITIVE = 0x08
        private const val FLAG_NEGATIVE = 0x10

        /** Names for notifications that arrive without an app id (e.g. calls). */
        private val CATEGORY_APPS = mapOf(
            1 to "Phone", 2 to "Phone", 3 to "Voicemail", 5 to "Calendar", 6 to "Mail",
            8 to "Health", 10 to "Maps",
        )

        private val KNOWN_APPS = mapOf(
            "com.apple.MobileSMS" to "Messages",
            "com.apple.mobilephone" to "Phone",
            "com.apple.facetime" to "FaceTime",
            "com.apple.mobilemail" to "Mail",
            "com.apple.mobilecal" to "Calendar",
            "com.apple.reminders" to "Reminders",
            "net.whatsapp.WhatsApp" to "WhatsApp",
            "net.whatsapp.WhatsAppSMB" to "WhatsApp Business",
            "ph.telegra.Telegraph" to "Telegram",
            "com.burbn.instagram" to "Instagram",
            "com.facebook.Messenger" to "Messenger",
            "com.google.Gmail" to "Gmail",
            "com.tinyspeck.chatlyio" to "Slack",
            "com.microsoft.skype.teams" to "Teams",
            "com.atebits.Tweetie2" to "X",
            "com.linkedin.LinkedIn" to "LinkedIn",
            "org.whispersystems.signal" to "Signal",
            "com.google.ios.youtube" to "YouTube",
        )
    }
}
