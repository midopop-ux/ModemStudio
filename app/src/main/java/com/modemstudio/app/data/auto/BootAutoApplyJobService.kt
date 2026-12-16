package com.modemstudio.app.data.auto

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs [AutoApplyCoordinator] asynchronously after boot without blocking the
 * broadcast receiver or violating Android 15/16 background service restrictions.
 */
class BootAutoApplyJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                runCatching {
                    AutoApplyCoordinator.runIfNeeded(
                        context = applicationContext,
                        trigger = AutoApplyCoordinator.Trigger.BOOT
                    )
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeJob?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
