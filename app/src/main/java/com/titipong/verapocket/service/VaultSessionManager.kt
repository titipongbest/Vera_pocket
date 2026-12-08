package com.titipong.verapocket.service

import android.content.Context
import android.net.Uri
import com.titipong.verapocket.fs.VaultFileSystem
import com.titipong.verapocket.guard.GuardedVeraCryptVolume
import com.titipong.verapocket.guard.PendingJournalInfo
import com.titipong.verapocket.guard.WriteAheadJournal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ActiveVaultSession(
    val uri: Uri,
    val displayName: String,
    val volume: GuardedVeraCryptVolume,
    val fileSystem: VaultFileSystem,
    val unlockedAtEpochMs: Long = System.currentTimeMillis()
)

data class RecentContainerItem(
    val uriString: String,
    val displayName: String,
    val pendingJournal: PendingJournalInfo? = null
)

object VaultSessionManager {
    private const val PREFS_NAME = "verapocket_prefs"
    private const val KEY_RECENTS = "recent_containers_json"
    private const val KEY_FLAG_SECURE = "flag_secure_enabled"
    private const val KEY_AUTO_LOCK_SCREEN_OFF = "auto_lock_screen_off"

    private val _activeSession = MutableStateFlow<ActiveVaultSession?>(null)
    val activeSession: StateFlow<ActiveVaultSession?> = _activeSession.asStateFlow()

    fun journalDirectory(context: Context): File =
        File(context.noBackupFilesDir, "vp_journals").apply { mkdirs() }

    @Synchronized
    fun setUnlockedSession(context: Context, session: ActiveVaultSession) {
        _activeSession.value?.let { previous ->
            runCatching { previous.volume.close() }
        }
        _activeSession.value = session
        VaultGuardService.start(context, session.displayName, session.volume.isReadOnlyShieldActive)
    }

    @Synchronized
    fun notifyShieldModeChanged(context: Context) {
        val current = _activeSession.value ?: return
        VaultGuardService.start(context, current.displayName, current.volume.isReadOnlyShieldActive)
    }

    @Synchronized
    fun lockCurrentSession(context: Context) {
        val current = _activeSession.value
        _activeSession.value = null
        com.titipong.verapocket.provider.VaultExternalFileProvider.revokeAllTokens()
        com.titipong.verapocket.ui.VaultThumbnailLoader.clearAll()
        if (current != null) {
            runCatching { current.volume.close() }
        }
        runCatching {
            com.titipong.verapocket.guard.AndroidContentBlockSource.purgeStagedContainers(context)
        }
        VaultGuardService.stop(context)
        runCatching {
            context.contentResolver.notifyChange(
                android.provider.DocumentsContract.buildRootsUri(
                    com.titipong.verapocket.provider.VeraPocketDocumentsProvider.AUTHORITY
                ),
                null
            )
        }
    }

    fun isFlagSecureEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FLAG_SECURE, true)

    fun setFlagSecureEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FLAG_SECURE, enabled)
            .apply()
    }

    fun isAutoLockOnScreenOff(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_LOCK_SCREEN_OFF, true)

    fun setAutoLockOnScreenOff(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_LOCK_SCREEN_OFF, enabled)
            .apply()
    }

    fun loadRecentContainers(context: Context): List<RecentContainerItem> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_RECENTS, "[]") ?: "[]"
        val journalDir = journalDirectory(context)
        return runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<RecentContainerItem>(arr.length())
            var hadLegacyTimestamp = false
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val uriStr = obj.optString("uri")
                if (uriStr.isBlank()) continue
                if (obj.has("lastOpened")) {
                    hadLegacyTimestamp = true
                }
                val name = obj.optString("name", "vault.hc")
                val pending = WriteAheadJournal.inspectPendingJournal(journalDir, uriStr)
                list.add(RecentContainerItem(uriStr, name, pending))
            }
            if (hadLegacyTimestamp) {
                saveRecentList(context, list)
            }
            list
        }.getOrDefault(emptyList())
    }

    fun addOrUpdateRecentContainer(context: Context, uriString: String, displayName: String) {
        val existing = loadRecentContainers(context).filterNot { it.uriString == uriString }
        val updated = listOf(
            RecentContainerItem(uriString, displayName)
        ) + existing.take(14)
        saveRecentList(context, updated)
    }

    fun removeRecentContainer(context: Context, uriString: String) {
        val updated = loadRecentContainers(context).filterNot { it.uriString == uriString }
        saveRecentList(context, updated)
    }

    private fun saveRecentList(context: Context, items: List<RecentContainerItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("uri", item.uriString)
                    put("name", item.displayName)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECENTS, arr.toString())
            .apply()
    }
}
