package com.nightshade.term

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class TermuxStyleService : Service() {

    companion object {
        const val CHANNEL_ID = "nightshade_term_session_channel"
        const val NOTIFICATION_ID = 1337

        const val ACTION_START_OR_UPDATE = "com.nightshade.term.ACTION_START_OR_UPDATE"
        const val ACTION_EXIT = "com.nightshade.term.ACTION_EXIT"
        const val ACTION_TOGGLE_WAKELOCK = "com.nightshade.term.ACTION_TOGGLE_WAKELOCK"
        const val ACTION_SET_WAKELOCK = "com.nightshade.term.ACTION_SET_WAKELOCK"
        const val EXTRA_SESSION_COUNT = "session_count"
        const val EXTRA_WAKELOCK_STATE = "wakelock_state"

        @Volatile
        var sessionCount: Int = 1

        @Volatile
        var isWakeLockHeld: Boolean = false
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_EXIT -> {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                android.os.Process.killProcess(android.os.Process.myPid())
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_WAKELOCK -> {
                if (isWakeLockHeld) releaseWakeLock() else acquireWakeLock()
                updateNotification()
            }
            ACTION_SET_WAKELOCK -> {
                val enable = intent.getBooleanExtra(EXTRA_WAKELOCK_STATE, false)
                if (enable) acquireWakeLock() else releaseWakeLock()
                updateNotification()
            }
            else -> {
                if (intent != null && intent.hasExtra(EXTRA_SESSION_COUNT)) {
                    sessionCount = intent.getIntExtra(EXTRA_SESSION_COUNT, sessionCount).coerceAtLeast(1)
                }
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        }
        return START_STICKY
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) {
            isWakeLockHeld = true
            return
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NightShadeTerm::WakeLock").apply {
            setReferenceCounted(false)
            acquire()
        }
        isWakeLockHeld = true
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
        isWakeLockHeld = false
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val exitIntent = Intent(this, TermuxStyleService::class.java).apply {
            action = ACTION_EXIT
        }
        val exitPending = PendingIntent.getService(
            this, 1, exitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val wakeIntent = Intent(this, TermuxStyleService::class.java).apply {
            action = ACTION_TOGGLE_WAKELOCK
        }
        val wakePending = PendingIntent.getService(
            this, 2, wakeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sessionWord = if (sessionCount == 1) "1 session" else "$sessionCount sessions"
        val statusText = if (isWakeLockHeld) "$sessionWord (wake lock held)" else sessionWord
        val wakeBtnTitle = if (isWakeLockHeld) "RELEASE WAKELOCK" else "ACQUIRE WAKELOCK"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("${getString(R.string.app_name)} by vyacheslav20k")
            .setContentText(statusText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "EXIT", exitPending)
            .addAction(0, wakeBtnTitle, wakePending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "NightShade Term Sessions",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active terminal sessions and WakeLock controls"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
