package com.priberry.tvos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

/**
 * Keeps the phone page (and so the phone remote) answering while another app is on screen. Without
 * it, this 1 GB TV drops the home's process within seconds of Netflix opening, which is exactly when
 * the volume buttons on the phone are wanted. A foreground service asks Android to keep the process;
 * its notice sits in a silent, hidden channel, so nothing appears on the TV.
 */
class ServerService : Service() {

    override fun onCreate() {
        super.onCreate()
        // Leftover remote-service pairing key from a test on 14 Dec 2026 (that route is blocked on the TV).
        for (f in listOf("remote.key", "remote.crt")) java.io.File(noBackupFilesDir, f).delete()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Phone page", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Keeps the phone page and remote working while you watch."
            setShowBadge(false)
        })
        // When the screen comes on, the home greets the room (see HomeActivity): note the moment here,
        // in the one part of the app that is always running.
        registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action == Intent.ACTION_SCREEN_ON) wokeAt = android.os.SystemClock.elapsedRealtime()
            }
        }, android.content.IntentFilter(Intent.ACTION_SCREEN_ON))
        startForeground(ID, Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Phone page is on")
            .setOngoing(true)
            .build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        PhoneServer.start(applicationContext)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "phone-page"
        private const val ID = 8899

        /** When the screen last came on (elapsedRealtime), or 0. */
        @Volatile var wokeAt = 0L

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, ServerService::class.java))
            } catch (e: Exception) {
                // Not allowed right now (e.g. started from the background): the server still runs in-process.
                PhoneServer.start(ctx.applicationContext)
            }
        }
    }
}
