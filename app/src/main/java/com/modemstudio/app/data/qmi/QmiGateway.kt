package com.modemstudio.app.data.qmi

import com.modemstudio.app.domain.model.HardwareBandCapabilities
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.NasSubStatus
import com.modemstudio.app.domain.model.ProbeResult
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.TelemetrySnapshot

sealed class QmiResult<out T> {
    data class Success<T>(val data: T) : QmiResult<T>()
    data class Failure(
        val message: String,
        val stage: String? = null,
        val qmiError: Int? = null,
        val qmiErrorName: String? = null,
        val exitCode: Int = -1
    ) : QmiResult<Nothing>()
}

/**
 * Clean abstraction over Qualcomm QMI_PDC, QMI_NAS, and QMI_DMS operations.
 *
 * v1 exposes read-only inspection plus safe activation of preloaded, signed SW MBNs.
 */
interface QmiGateway {
    suspend fun probe(): QmiResult<ProbeResult>
    suspend fun getActiveConfigs(): QmiResult<List<SimActiveConfig>>
    suspend fun listProfiles(): QmiResult<List<ModemProfileSummary>>
    suspend fun getNasStatus(): QmiResult<List<NasSubStatus>>
    suspend fun getHardwareBands(): QmiResult<HardwareBandCapabilities>
    suspend fun getTelemetry(): QmiResult<TelemetrySnapshot>
    suspend fun switchProfile(subId: Int, configIdHex: String): QmiResult<ModemProfileSummary>
}
