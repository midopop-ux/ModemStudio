package com.modemstudio.app.data.prefs

import android.content.Context
import android.provider.Settings
import com.modemstudio.app.domain.model.AutoApplyOutcome
import com.modemstudio.app.domain.model.AutoApplyRecord
import com.modemstudio.app.domain.model.AutoApplyTarget
import org.json.JSONObject

/**
 * Persists user-pinned profiles, per-SIM boot auto-apply targets, and
 * once-per-boot execution state in private SharedPreferences.
 */
class ProfilePrefsStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getPinnedIds(): Set<String> {
        val stored = prefs.getStringSet(KEY_PINNED_IDS, null) ?: return emptySet()
        return HashSet(stored)
    }

    fun isPinned(profileId: String): Boolean = profileId in getPinnedIds()

    fun togglePin(profileId: String): Boolean {
        val updated = HashSet(getPinnedIds())
        val nowPinned = if (updated.contains(profileId)) {
            updated.remove(profileId)
            false
        } else {
            updated.add(profileId)
            true
        }
        prefs.edit().putStringSet(KEY_PINNED_IDS, updated).apply()
        return nowPinned
    }

    fun getAutoTarget(sub: Int): AutoApplyTarget? {
        if (sub !in 0..1) return null
        val raw = prefs.getString(autoKey(sub), null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val id = o.getString("id")
            if (id.isBlank()) return null
            AutoApplyTarget(
                sub = o.optInt("sub", sub),
                id = id,
                description = o.optString("description", ""),
                displayTitle = o.optString("display_title", "").ifBlank { o.optString("description", id) },
                versionHex = o.optString("version_hex", "")
            )
        }.getOrNull()
    }

    fun getAllAutoTargets(): Map<Int, AutoApplyTarget> {
        val result = LinkedHashMap<Int, AutoApplyTarget>(2)
        for (sub in 0..1) {
            getAutoTarget(sub)?.let { result[sub] = it }
        }
        return result
    }

    fun setAutoTarget(target: AutoApplyTarget, currentBootCount: Int?) {
        if (target.sub !in 0..1) return
        val json = JSONObject().apply {
            put("sub", target.sub)
            put("id", target.id)
            put("description", target.description)
            put("display_title", target.displayTitle)
            put("version_hex", target.versionHex)
        }
        val editor = prefs.edit()
            .putString(autoKey(target.sub), json.toString())
            .remove(recordKey(target.sub))
        if (currentBootCount != null && currentBootCount > 0) {
            // Mark the active boot session handled so setting a rule only triggers after the next reboot.
            editor.putInt(handledBootKey(target.sub), currentBootCount)
        } else {
            editor.remove(handledBootKey(target.sub))
        }
        editor.apply()
    }

    fun clearAutoTarget(sub: Int) {
        if (sub !in 0..1) return
        prefs.edit()
            .remove(autoKey(sub))
            .remove(handledBootKey(sub))
            .remove(recordKey(sub))
            .apply()
    }

    fun getLastHandledBootCount(sub: Int): Int {
        if (sub !in 0..1) return -1
        return prefs.getInt(handledBootKey(sub), -1)
    }

    fun getAllHandledBootCounts(): Map<Int, Int> {
        val map = HashMap<Int, Int>(2)
        for (sub in 0..1) {
            val v = getLastHandledBootCount(sub)
            if (v > 0) map[sub] = v
        }
        return map
    }

    fun setLastHandledBootCount(sub: Int, bootCount: Int) {
        if (sub !in 0..1) return
        prefs.edit().putInt(handledBootKey(sub), bootCount).apply()
    }

    fun getLastAutoRecord(sub: Int): AutoApplyRecord? {
        if (sub !in 0..1) return null
        val raw = prefs.getString(recordKey(sub), null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val outcome = runCatching {
                AutoApplyOutcome.valueOf(o.optString("outcome", AutoApplyOutcome.FAILED.name))
            }.getOrDefault(AutoApplyOutcome.FAILED)
            AutoApplyRecord(
                sub = o.optInt("sub", sub),
                targetId = o.optString("target_id", ""),
                targetTitle = o.optString("target_title", ""),
                bootCount = o.optInt("boot_count", -1),
                outcome = outcome,
                message = o.optString("message", ""),
                timestampMs = o.optLong("timestamp_ms", 0L)
            )
        }.getOrNull()
    }

    fun getAllLastAutoRecords(): Map<Int, AutoApplyRecord> {
        val map = LinkedHashMap<Int, AutoApplyRecord>(2)
        for (sub in 0..1) {
            getLastAutoRecord(sub)?.let { map[sub] = it }
        }
        return map
    }

    fun saveLastAutoRecord(record: AutoApplyRecord) {
        if (record.sub !in 0..1) return
        prefs.edit().putString(recordKey(record.sub), serializeRecord(record)).apply()
    }

    /**
     * Atomically commits the outcome record and (optionally) marks the current boot
     * count handled, flushing synchronously to disk before background boot jobs exit.
     */
    fun recordAutoApplyResult(record: AutoApplyRecord, markBootHandled: Boolean): Boolean {
        if (record.sub !in 0..1) return false
        val editor = prefs.edit().putString(recordKey(record.sub), serializeRecord(record))
        if (markBootHandled && record.bootCount > 0) {
            editor.putInt(handledBootKey(record.sub), record.bootCount)
        }
        return editor.commit()
    }

    private fun serializeRecord(record: AutoApplyRecord): String =
        JSONObject().apply {
            put("sub", record.sub)
            put("target_id", record.targetId)
            put("target_title", record.targetTitle)
            put("boot_count", record.bootCount)
            put("outcome", record.outcome.name)
            put("message", record.message)
            put("timestamp_ms", record.timestampMs)
        }.toString()

    fun readBootCount(): Int = readBootCount(appContext)

    private fun autoKey(sub: Int): String = "auto_sim_$sub"
    private fun handledBootKey(sub: Int): String = "last_boot_handled_$sub"
    private fun recordKey(sub: Int): String = "last_auto_status_$sub"

    companion object {
        private const val PREFS_NAME = "modem_studio_profile_prefs"
        private const val KEY_PINNED_IDS = "pinned_profile_ids"

        fun readBootCount(context: Context): Int =
            runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
    }
}
