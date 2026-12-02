package org.atrixx.node.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import org.atrixx.node.AtrixxApp
import org.atrixx.node.MainActivity
import org.atrixx.node.R

/**
 * Keeps the app process (and therefore the server JVMs) alive while any server is running:
 * foreground notification + partial wake lock + high-performance Wi-Fi lock.
 */
class ServerService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIF_ID, buildNotification())
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AtrixxNode:server").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AtrixxNode:wifi").apply { setReferenceCounted(false); acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = (application as AtrixxApp).graph.servers
        when (intent?.action) {
            ACTION_STOP_ALL -> manager.stopAll()
        }
        if (manager.runningIds.value.isEmpty() && intent?.action == ACTION_REFRESH) {
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        return START_STICKY
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Running servers", NotificationManager.IMPORTANCE_LOW))
    }

    private fun buildNotification(): Notification {
        val count = runCatching { (application as AtrixxApp).graph.servers.runningIds.value.size }.getOrDefault(0)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle("AtrixxNode")
            .setContentText(if (count == 1) "1 server running" else "$count servers running")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop all", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "servers"
        private const val NOTIF_ID = 1
        const val ACTION_STOP_ALL = "org.atrixx.node.STOP_ALL"
        const val ACTION_REFRESH = "org.atrixx.node.REFRESH"

        fun ensureRunning(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, ServerService::class.java))

        fun refresh(context: Context) {
            runCatching { context.startService(Intent(context, ServerService::class.java).setAction(ACTION_REFRESH)) }
        }
    }
}
