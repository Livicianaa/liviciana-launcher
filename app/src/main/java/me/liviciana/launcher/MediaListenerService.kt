package me.liviciana.launcher

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

class MediaListenerService : NotificationListenerService() {

    companion object {
        fun isNotificationAccessGranted(context: Context): Boolean {
            return try {
                NotificationManagerCompat.getEnabledListenerPackages(context)
                    .contains(context.packageName)
            } catch (_: Exception) {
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
            } catch (_: Exception) {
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
            } catch (_: Exception) {
                "Medya"
            }
        }
    }
}
