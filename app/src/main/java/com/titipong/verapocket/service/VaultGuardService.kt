package com.titipong.verapocket.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.titipong.verapocket.MainActivity
import com.titipong.verapocket.R

/**
 * Keeps the process alive while a VeraCrypt container is mounted so Android never kills
 * the app mid-write, and immediately locks & wipes keys on USB OTG detach or Screen Off.
 */
class VaultGuardService : Service() {

    companion object {
        private const val CHANNEL_ID = "verapocket_vault_guard"
        private const val NOTIFICATION_ID = 4101
        const val ACTION_LOCK_NOW = "com.titipong.verapocket.ACTION_LOCK_NOW"
        private const val EXTRA_VAULT_NAME = "extra_vault_name"
        private const val EXTRA_READ_ONLY = "extra_read_only"

        fun start(context: Context, vaultName: String, isReadOnly: Boolean) {
            runCatching {
                val intent = Intent(context, VaultGuardService::class.java).apply {
                    putExtra(EXTRA_VAULT_NAME, vaultName)
                    putExtra(EXTRA_READ_ONLY, isReadOnly)
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, VaultGuardService::class.java))
            }
        }
    }

    private var receiverRegistered = false

    private val hardwareGuardReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    // Emergency lock & wipe keys immediately when OTG storage is unplugged
                    VaultSessionManager.lockCurrentSession(context.applicationContext)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    if (VaultSessionManager.isAutoLockOnScreenOff(context)) {
                        VaultSessionManager.lockCurrentSession(context.applicationContext)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        registerHardwareGuardReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_LOCK_NOW) {
            VaultSessionManager.lockCurrentSession(applicationContext)
            stopSelf()
            return START_NOT_STICKY
        }

        val vaultName = intent?.getStringExtra(EXTRA_VAULT_NAME) ?: "VeraCrypt Vault"
        val isReadOnly = intent?.getBooleanExtra(EXTRA_READ_ONLY, true) ?: true
        val notification = buildNotification(vaultName, isReadOnly)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(hardwareGuardReceiver) }
            receiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerHardwareGuardReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(
            this,
            hardwareGuardReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "VeraPocket Container Guard",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "ปกป้องคอนเทนเนอร์ไม่ให้ถูกระบบปิดระหว่างเปิดใช้งาน"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(vaultName: String, isReadOnly: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val lockIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, VaultGuardService::class.java).apply {
                action = ACTION_LOCK_NOW
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val modeText = if (isReadOnly) {
            "โหมดป้องกันไฟล์พัง (Read-Only Shield)"
        } else {
            "โหมดเขียนปลอดภัย (Journaled Safe Write)"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vault_shield)
            .setContentTitle("กำลังเปิด: $vaultName")
            .setContentText(modeText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "ล็อกทันที (Lock)", lockIntent)
            .build()
    }
}
