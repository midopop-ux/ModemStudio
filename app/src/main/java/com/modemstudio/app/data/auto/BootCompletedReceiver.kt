package com.modemstudio.app.data.auto

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.modemstudio.app.data.prefs.ProfilePrefsStore

/**
 * Receives `BOOT_COMPLETED` when Autostart is permitted and schedules
 * [BootAutoApplyJobService] via [JobScheduler] (compatible with Android 15/16 limits).
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = ProfilePrefsStore(context)
        if (prefs.getAllAutoTargets().isEmpty()) return

        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val jobInfo = JobInfo.Builder(
            JOB_ID,
            ComponentName(context, BootAutoApplyJobService::class.java)
        )
            .setMinimumLatency(3_000L)
            .setOverrideDeadline(15_000L)
            .setPersisted(false)
            .build()
        scheduler.schedule(jobInfo)
    }

    private companion object {
        const val JOB_ID = 0x51A0
    }
}
