package com.github.shekohex.whisperpp.notes

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.github.shekohex.whisperpp.R

/** Tiché oznámení, jak poznámka dopadla. Na zamčené obrazovce se text neukazuje. */
internal object NoteNotifier {
    private const val TAG = "WhisperNote"
    private const val CHANNEL_ID = "voice_notes"
    private const val NOTIFICATION_ID = 4713
    private const val SAVED_TIMEOUT_MS = 60_000L

    fun saved(context: Context, text: String) {
        if (text.isBlank()) {
            show(context, context.getString(R.string.note_nothing_heard), "", SAVED_TIMEOUT_MS)
        } else {
            show(context, context.getString(R.string.note_saved), text, SAVED_TIMEOUT_MS)
        }
    }

    /** Zůstane, dokud se poznámka neodešle (další oznámení ho přepíše). */
    fun failed(context: Context, reason: String?) =
        show(context, context.getString(R.string.note_waiting), reason.orEmpty(), timeoutMs = null)

    fun problem(context: Context, message: String) =
        show(context, context.getString(R.string.note_failed), message, SAVED_TIMEOUT_MS)

    private fun show(context: Context, title: String, text: String, timeoutMs: Long?) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.note_channel),
                        NotificationManager.IMPORTANCE_LOW,
                    )
                )
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setSilent(true)
            timeoutMs?.let(builder::setTimeoutAfter)
            manager.notify(NOTIFICATION_ID, builder.build())
        }.onFailure { Log.w(TAG, "Oznámení nešlo zobrazit", it) }
    }
}
