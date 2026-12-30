// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/game/GameService.kt), GPL-3.0.
package io.github.cozmicat123.factorio.core.game

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.runtime.FactorioNative

/** Keeps a paused Factorio session alive in the background with a Quit action. */
class GameService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_QUIT -> {
                triggerQuit()
                return START_NOT_STICKY
            }
        }
        val paused = intent?.getBooleanExtra(EXTRA_PAUSED, false) == true
        val fgType = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, ID, notification(paused), fgType)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        triggerQuit()
    }

    private fun triggerQuit() {
        val handled = onQuitRequested?.let { cb -> runCatching { cb.invoke() }.isSuccess } ?: false
        if (!handled) sendBroadcast(Intent(BROADCAST_QUIT).setPackage(packageName))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        val delayMs = if (handled) 5000L else 1000L
        mainHandler.postDelayed({ FactorioNative.nativeExit(0) }, delayMs)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(paused: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val quit = PendingIntent.getService(
            this,
            1,
            Intent(this, GameService::class.java).setAction(ACTION_QUIT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(if (paused) R.string.game_paused else R.string.game_playing))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.quit), quit).build())
            .build()
    }

    companion object {
        const val BROADCAST_QUIT = "io.github.cozmicat123.factorio.ACTION_QUIT_GAME"
        @Volatile var onQuitRequested: (() -> Unit)? = null
        private const val CHANNEL = "game"
        private const val ID = 1
        private const val ACTION_QUIT = "io.github.cozmicat123.factorio.SERVICE_QUIT"
        private const val ACTION_STOP = "io.github.cozmicat123.factorio.SERVICE_STOP"
        private const val EXTRA_PAUSED = "paused"

        fun start(context: Context, paused: Boolean = false) {
            val intent = Intent(context, GameService::class.java).putExtra(EXTRA_PAUSED, paused)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, GameService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
