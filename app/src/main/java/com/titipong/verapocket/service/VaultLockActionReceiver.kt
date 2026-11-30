package com.titipong.verapocket.service

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Handles 1-tap "ล็อกทันที (Lock)" directly from the notification shade, even when
 * VeraPocket is in the background or the user is inside another app on Android 12-15.
 */
class VaultLockActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != VaultGuardService.ACTION_LOCK_NOW) return
        val appCtx = context.applicationContext
        VaultSessionManager.lockCurrentSession(appCtx)
        runCatching {
            appCtx.getSystemService(NotificationManager::class.java)
                ?.cancel(VaultGuardService.NOTIFICATION_ID)
        }
        Toast.makeText(
            appCtx,
            "ล็อกโวลุ่ม VeraPocket และล้างกุญแจในหน่วยความจำแล้ว",
            Toast.LENGTH_SHORT
        ).show()
    }
}
