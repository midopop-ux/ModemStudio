package com.modemstudio.app.data.backup

import android.content.Context
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.OriginalBackup
import com.modemstudio.app.domain.model.ProfileStorageType
import org.json.JSONObject

/**
 * Persists the first-observed original profile per SIM slot in private
 * SharedPreferences so users always have a one-tap Restore Original safety net.
 */
class BackupStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveIfAbsent(sub: Int, profile: ModemProfileSummary): OriginalBackup {
        getOriginal(sub)?.let { return it }
        return saveExplicit(sub, profile)
    }

    fun saveExplicit(sub: Int, profile: ModemProfileSummary): OriginalBackup {
        val now = System.currentTimeMillis()
        val json = JSONObject().apply {
            put("sub", sub)
            put("storage", profile.storageType.name)
            put("id", profile.id)
            put("description", profile.description)
            put("version", profile.version)
            put("version_hex", profile.versionHex)
            put("size", profile.size)
            put("saved_at", now)
        }
        prefs.edit().putString(keyFor(sub), json.toString()).apply()
        return OriginalBackup(sub = sub, profile = profile, savedAtEpochMs = now)
    }

    fun getOriginal(sub: Int): OriginalBackup? {
        val raw = prefs.getString(keyFor(sub), null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val storage = runCatching {
                ProfileStorageType.valueOf(o.optString("storage", "SW"))
            }.getOrDefault(ProfileStorageType.SW)
            val profile = ModemProfileSummary(
                storageType = storage,
                id = o.getString("id"),
                description = o.getString("description"),
                version = o.getLong("version"),
                versionHex = o.getString("version_hex"),
                size = o.getLong("size")
            )
            OriginalBackup(
                sub = o.optInt("sub", sub),
                profile = profile,
                savedAtEpochMs = o.optLong("saved_at", 0L)
            )
        }.getOrNull()
    }

    fun clear(sub: Int) {
        prefs.edit().remove(keyFor(sub)).apply()
    }

    private fun keyFor(sub: Int): String = "orig_sub_$sub"

    private companion object {
        const val PREFS_NAME = "modem_studio_backups"
    }
}
