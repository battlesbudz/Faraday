package com.battlesbudz.jarvis.v2.pendant

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol

/** Phone-side notification, media and find-phone actions for the pendant. */
object PendantPhoneBridge {
    @Volatile var listener: PendantNotificationService? = null

    data class MediaNow(
        val playing: Boolean,
        val volume: Int,
        val positionS: Int,
        val durationS: Int,
        val title: String,
        val artist: String,
    )

    fun currentMedia(context: Context): MediaNow? {
        val controller = activeController(context) ?: return null
        val meta = controller.metadata
        val state = controller.playbackState
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
        return MediaNow(
            playing = state?.state == PlaybackState.STATE_PLAYING,
            volume = volume,
            positionS = ((state?.position ?: 0L) / 1000L).toInt(),
            durationS = ((meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) / 1000L).toInt(),
            title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown title",
            artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "Unknown artist",
        )
    }

    fun mediaCommand(context: Context, code: Int) {
        val controller = activeController(context)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (code) {
            OrbitalProtocol.MEDIA_PLAY_PAUSE -> {
                val playing = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
                if (playing) controller?.transportControls?.pause() else controller?.transportControls?.play()
            }
            OrbitalProtocol.MEDIA_NEXT -> controller?.transportControls?.skipToNext()
            OrbitalProtocol.MEDIA_PREVIOUS -> controller?.transportControls?.skipToPrevious()
            OrbitalProtocol.MEDIA_VOLUME_UP -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            OrbitalProtocol.MEDIA_VOLUME_DOWN -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
        }
        PendantRuntime.owner?.publishMedia()
    }

    fun findPhone(context: Context) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator.vibrate(VibrationEffect.createOneShot(600, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    fun dismiss(id: Int) {
        listener?.cancel(id)
    }

    private fun activeController(context: Context): MediaController? {
        val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
        val component = ComponentName(context, PendantNotificationService::class.java)
        return runCatching { manager.getActiveSessions(component).firstOrNull() }.getOrNull()
    }
}

class PendantNotificationService : NotificationListenerService() {
    override fun onListenerConnected() {
        PendantPhoneBridge.listener = this
    }

    override fun onListenerDisconnected() {
        if (PendantPhoneBridge.listener === this) PendantPhoneBridge.listener = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = extras.getCharSequence("android.text")?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        PendantRuntime.owner?.forwardNotification(sbn.id and 0xFFFF, title.ifBlank { "Notification" }, text)
        PendantRuntime.owner?.publishMedia()
    }

    fun cancel(id: Int) {
        activeNotifications?.firstOrNull { (it.id and 0xFFFF) == id }?.let { cancelNotification(it.key) }
    }
}
