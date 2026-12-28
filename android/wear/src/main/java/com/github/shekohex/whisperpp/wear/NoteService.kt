package com.github.shekohex.whisperpp.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log

/** Drží appku naživu, když se nahrává nebo odesílá se zhasnutým displejem. */
class NoteService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Nahrávání běží dál, dokud svítí obrazovka appky.
            Log.w(TAG, "Služba nešla spustit na popředí", e)
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.service_channel), NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "WatchNote"
        private const val CHANNEL_ID = "nahravani"
        private const val NOTIFICATION_ID = 1
        private var instance: NoteService? = null

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, NoteService::class.java)) }
                .onFailure { Log.w(TAG, "Služba nešla spustit", it) }
        }

        /** Volat z hlavního vlákna. Když služba teprve nabíhá, zkontroluje se sama po startu. */
        fun stopIfIdle() {
            if (NoteRecorder.state == NoteRecorder.State.IDLE && !NoteUploader.isUploading) instance?.stopSelf()
        }
    }
}
