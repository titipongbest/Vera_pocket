package com.titipong.verapocket.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.titipong.verapocket.MainActivity
import com.titipong.verapocket.R

/**
 * Keeps the process alive while a VeraCrypt container is mounted, shows an immediate
 * high-visibility persistent notification with a 1-tap "ล็อกทันที (Lock)" action button,
 * and locks automatically on USB OTG detach or Screen Off.
 */
class VaultGuardService : Service() {

    companion object {
        private const val LEGACY_CHANNEL_ID = "verapocket_vault_guard_v2"
        const val CHANNEL_ID = "verapocket_vault_lock_v3"
        const val NOTIFICATION_ID = 4101
        const val ACTION_LOCK_NOW = "com.titipong.verapocket.ACTION_LOCK_NOW"
        private const val EXTRA_VAULT_NAME = "extra_vault_name"
        private const val EXTRA_READ_ONLY = "extra_read_only"

        fun isNotificationFullyEnabled(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return false
            }
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                return false
            }
            val manager = context.getSystemService(NotificationManager::class.java) ?: return true
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing != null && existing.importance == NotificationManager.IMPORTANCE_NONE) {
                return false
            }
            return true
        }

        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
            // IMPORTANCE_HIGH with no sound/vibration keeps the lock button prominent at the top
            // of the notification shade & status bar (never buried in "Silent notifications" on One UI/HyperOS).
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VeraPocket ปุ่มล็อกโวลุ่มด่วน",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "แสดงสถานะโวลุ่มที่เปิดอยู่พร้อมปุ่มกดล็อกทันทีจากแถบแจ้งเตือน"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }

        fun buildNotification(context: Context, vaultName: String, isReadOnly: Boolean): Notification {
            val openIntent = PendingIntent.getActivity(
                context,
                1,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            // Explicit BroadcastReceiver PendingIntent so 1-tap Lock works reliably in background on Android 12-15
            val lockBroadcastIntent = Intent(context, VaultLockActionReceiver::class.java).apply {
                action = ACTION_LOCK_NOW
            }
            val lockPendingIntent = PendingIntent.getBroadcast(
                context,
                2,
                lockBroadcastIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val modeText = if (isReadOnly) {
                "โหมด Read-Only Shield • แตะ \"ล็อกทันที\" เพื่อปิดโวลุ่มและล้างกุญแจ"
            } else {
                "โหมด Safe Write (Journal) • แตะ \"ล็อกทันที\" เพื่อปิดโวลุ่มและล้างกุญแจ"
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_vault_shield)
                .setContentTitle("กำลังเปิดโวลุ่ม: $vaultName")
                .setContentText(modeText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(modeText))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setShowWhen(true)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setContentIntent(openIntent)
                .addAction(
                    R.drawable.ic_vault_shield,
                    "ล็อกทันที (Lock)",
                    lockPendingIntent
                )
                .build()
        }

        fun start(context: Context, vaultName: String, isReadOnly: Boolean) {
            val appCtx = context.applicationContext
            ensureChannel(appCtx)
            val intent = Intent(appCtx, VaultGuardService::class.java).apply {
                putExtra(EXTRA_VAULT_NAME, vaultName)
                putExtra(EXTRA_READ_ONLY, isReadOnly)
            }
            val startedFgs = runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
                true
            }.getOrDefault(false)

            // Also post directly via NotificationManager when permitted so the lock notification
            // appears immediately even if FGS start is delayed or throttled by the OEM.
            if (isNotificationFullyEnabled(appCtx)) {
                runCatching {
                    val notif = buildNotification(appCtx, vaultName, isReadOnly)
                    appCtx.getSystemService(NotificationManager::class.java)
                        ?.notify(NOTIFICATION_ID, notif)
                }
            }
            if (!startedFgs) {
                runCatching { appCtx.startService(intent) }
            }
        }

        fun ensureNotificationVisible(context: Context) {
            val session = VaultSessionManager.activeSession.value ?: return
            start(context, session.displayName, session.volume.isReadOnlyShieldActive)
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, VaultGuardService::class.java))
            }
            runCatching {
                appCtx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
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
        ensureChannel(this)
        registerHardwareGuardReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_LOCK_NOW) {
            VaultSessionManager.lockCurrentSession(applicationContext)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel(this)
        val vaultName = intent?.getStringExtra(EXTRA_VAULT_NAME) ?: "VeraCrypt Vault"
        val isReadOnly = intent?.getBooleanExtra(EXTRA_READ_ONLY, true) ?: true
        val notification = buildNotification(this, vaultName, isReadOnly)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (isNotificationFullyEnabled(this)) {
            runCatching {
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
            }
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
}
