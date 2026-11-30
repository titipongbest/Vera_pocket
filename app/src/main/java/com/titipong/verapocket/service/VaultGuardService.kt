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
 * Keeps the process alive while a VeraCrypt container is mounted, shows an immediate
 * persistent notification with a 1-tap "ล็อกทันที" action button, and locks automatically
 * on USB OTG detach or Screen Off.
 */
class VaultGuardService : Service() {

    companion object {
        private const val CHANNEL_ID = "verapocket_vault_guard_v2"
        const val NOTIFICATION_ID = 4101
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
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
        }
    }

    private var receiverRegistered = false

    private val hardwareGuardReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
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
        runCatching {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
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
            "VeraPocket สถานะโวลุ่ม & ปุ่มล็อกด่วน",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "แสดงสถานะโวลุ่มที่เปิดอยู่พร้อมปุ่มกดล็อกทันทีจากแถบแจ้งเตือน"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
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

        // Use explicit BroadcastReceiver PendingIntent so 1-tap Lock works reliably in background on Android 12-15
        val lockBroadcastIntent = Intent(this, VaultLockActionReceiver::class.java).apply {
            action = ACTION_LOCK_NOW
        }
        val lockPendingIntent = PendingIntent.getBroadcast(
            this,
            2,
            lockBroadcastIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val modeText = if (isReadOnly) {
            "โหมด Read-Only Shield • แตะปุ่มด้านล่างเพื่อล็อกทันที"
        } else {
            "โหมด Safe Write (Journal) • แตะปุ่มด้านล่างเพื่อล็อกทันที"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vault_shield)
            .setContentTitle("กำลังเปิด: $vaultName")
            .setContentText(modeText)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setSilent(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(
                R.drawable.ic_vault_shield,
                "ล็อกทันที (Lock)",
                lockPendingIntent
            )
            .build()
    }
}
