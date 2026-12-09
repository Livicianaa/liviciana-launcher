package me.liviciana.launcher

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

class MediaListenerService : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        notifyChanged()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) {
            instance = null
        }
        notifyChanged()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        notifyChanged()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        notifyChanged()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: MediaListenerService? = null

        private val mainHandler = Handler(Looper.getMainLooper())

        var onChanged: (() -> Unit)? = null

        fun activeNotifications(): List<StatusBarNotification> {
            val service = instance ?: return emptyList()
            return try {
                service.getActiveNotifications()
                    ?.sortedByDescending { it.postTime }
                    ?: emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
        }

        fun dismiss(key: String) {
            val service = instance ?: return
            try {
                service.cancelNotification(key)
            } catch (_: Throwable) {
            }
        }

        fun dismissAll() {
            val service = instance ?: return
            try {
                service.cancelAllNotifications()
            } catch (_: Throwable) {
            }
        }

        fun isNotificationAccessGranted(context: Context): Boolean {
            return try {
                NotificationManagerCompat.getEnabledListenerPackages(context)
                    .contains(context.packageName)
            } catch (_: Throwable) {
                false
            }
        }

        fun getActiveController(context: Context): MediaController? {
            if (!isNotificationAccessGranted(context)) return null
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return null
            val component = ComponentName(context, MediaListenerService::class.java)
            val sessions = try {
                manager.getActiveSessions(component)
            } catch (_: SecurityException) {
                return null
            } catch (_: Throwable) {
                return null
            }
            if (sessions.isEmpty()) return null
            return sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: sessions.firstOrNull {
                    val state = it.playbackState?.state
                    state == PlaybackState.STATE_BUFFERING || state == PlaybackState.STATE_CONNECTING
                }
                ?: sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED }
                ?: sessions.firstOrNull { it.metadata != null }
                ?: sessions.firstOrNull()
        }

        fun getAppLabel(context: Context, packageName: String?): String {
            if (packageName.isNullOrBlank()) return "Medya"
            return try {
                val pm = context.packageManager
                val info = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(info).toString().ifBlank { "Medya" }
            } catch (_: Throwable) {
                "Medya"
            }
        }

        private fun notifyChanged() {
            mainHandler.post {
                try {
                    onChanged?.invoke()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
