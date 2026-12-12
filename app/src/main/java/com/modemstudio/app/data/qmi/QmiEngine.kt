package com.modemstudio.app.data.qmi

import android.content.Context
import com.modemstudio.app.data.root.RootShell
import com.modemstudio.app.domain.model.CaCarrier
import com.modemstudio.app.domain.model.CaInfo
import com.modemstudio.app.domain.model.HardwareBandCapabilities
import com.modemstudio.app.domain.model.LteSignalInfo
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.NasSubStatus
import com.modemstudio.app.domain.model.Nr5gSignalInfo
import com.modemstudio.app.domain.model.ProbeResult
import com.modemstudio.app.domain.model.ProfileStorageType
import com.modemstudio.app.domain.model.RadioSignalInfo
import com.modemstudio.app.domain.model.RfBandEntry
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.TelemetrySnapshot
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Executes the bundled ARM64 native binary (`libqmi_helper.so`) via [RootShell]
 * and maps its JSON output into strongly typed domain models.
 */
class QmiEngine(private val context: Context) : QmiGateway {

    fun helperBinaryPath(): String = helperPath()

    private fun helperPath(): String {
        val dir = context.applicationInfo.nativeLibraryDir
        return File(dir, "libqmi_helper.so").absolutePath
    }

    private suspend fun runJson(
        vararg args: String,
        timeoutMs: Long = 15_000L,
        isolated: Boolean = false
    ): QmiResult<JSONObject> {
        val bin = helperPath()
        if (!File(bin).exists()) {
            return QmiResult.Failure(
                message = "Native QMI helper binary missing at $bin",
                stage = "binary_lookup"
            )
        }

        val cmd = buildString {
            append(RootShell.shellQuote(bin))
            for (arg in args) {
                append(' ')
                append(RootShell.shellQuote(arg))
            }
        }

        val result = if (isolated) {
            RootShell.execIsolated(cmd, timeoutMs)
        } else {
            RootShell.exec(cmd, timeoutMs)
        }
        if (result.timedOut) {
            return QmiResult.Failure("QMI command timed out", stage = "exec", exitCode = result.exitCode)
        }

        val trimmed = result.stdout.trim()
        if (trimmed.isEmpty()) {
            val detail = result.stderr.trim().ifEmpty { "Empty output (exit=${result.exitCode})" }
            return QmiResult.Failure(detail, stage = "exec", exitCode = result.exitCode)
        }

        return try {
            val json = JSONObject(trimmed)
            if (json.optBoolean("ok", false)) {
                QmiResult.Success(json)
            } else {
                QmiResult.Failure(
                    message = json.optString("error", "Unknown QMI error"),
                    stage = json.optString("stage", "").ifEmpty { null },
                    qmiError = if (json.has("qmi_error")) json.optInt("qmi_error") else null,
                    qmiErrorName = json.optString("qmi_error_name", "").ifEmpty { null },
                    exitCode = result.exitCode
                )
            }
        } catch (t: Throwable) {
            QmiResult.Failure(
                message = "Invalid JSON from QMI helper: ${t.message}",
                stage = "json_parse",
                exitCode = result.exitCode
            )
        }
    }

    override suspend fun probe(): QmiResult<ProbeResult> =
        when (val res = runJson("probe", timeoutMs = 8_000L)) {
            is QmiResult.Failure -> res
            is QmiResult.Success -> {
                val pdc = res.data.optJSONObject("pdc") ?: JSONObject()
                val nas = res.data.optJSONObject("nas") ?: JSONObject()
                val dms = res.data.optJSONObject("dms") ?: JSONObject()
                QmiResult.Success(
                    ProbeResult(
                        pdcAvailable = pdc.optBoolean("available", false),
                        pdcNode = pdc.optIntOrNull("node"),
                        pdcPort = pdc.optIntOrNull("port"),
                        nasAvailable = nas.optBoolean("available", false),
                        nasNode = nas.optIntOrNull("node"),
                        nasPort = nas.optIntOrNull("port"),
                        dmsAvailable = dms.optBoolean("available", false),
                        dmsNode = dms.optIntOrNull("node"),
                        dmsPort = dms.optIntOrNull("port")
                    )
                )
            }
        }

    override suspend fun getActiveConfigs(): QmiResult<List<SimActiveConfig>> =
        when (val res = runJson("active", timeoutMs = 12_000L)) {
            is QmiResult.Failure -> res
            is QmiResult.Success -> QmiResult.Success(parseActiveArray(res.data.optJSONArray("subs")))
        }

    override suspend fun listProfiles(): QmiResult<List<ModemProfileSummary>> =
        when (val res = runJson("list", timeoutMs = 20_000L, isolated = true)) {
            is QmiResult.Failure -> res
            is QmiResult.Success -> {
                val arr = res.data.optJSONArray("profiles") ?: JSONArray()
                val list = ArrayList<ModemProfileSummary>(arr.length())
                for (i in 0 until arr.length()) {
                    list.add(parseProfileSummary(arr.getJSONObject(i)))
                }
                QmiResult.Success(list)
            }
        }

    override suspend fun getNasStatus(): QmiResult<List<NasSubStatus>> =
        when (val res = runJson("nas", timeoutMs = 12_000L)) {
            is QmiResult.Failure -> res
            is QmiResult.Success -> QmiResult.Success(parseNasArray(res.data.optJSONArray("subs")))
        }

    override suspend fun getHardwareBands(): QmiResult<HardwareBandCapabilities> =
        when (val res = runJson("dms", timeoutMs = 8_000L, isolated = true)) {
            is QmiResult.Failure -> res
            is QmiResult.Success -> QmiResult.Success(parseDmsObject(res.data))
        }

    override suspend fun getTelemetry(): QmiResult<TelemetrySnapshot> =
        when (val res = runJson("telemetry", timeoutMs = 12_000L)) {
            is QmiResult.Failure -> res
            is QmiResult.Success -> QmiResult.Success(parseTelemetryObject(res.data))
        }

    override suspend fun switchProfile(
        subId: Int,
        configIdHex: String
    ): QmiResult<ModemProfileSummary> {
        if (subId !in 0..1) {
            return QmiResult.Failure("Subscription index must be 0 or 1", stage = "validate")
        }
        val normalized = configIdHex.trim().lowercase()
        if (normalized.length < 2 || normalized.length > 248 || normalized.length % 2 != 0 ||
            !normalized.all { it in '0'..'9' || it in 'a'..'f' }
        ) {
            return QmiResult.Failure("Invalid profile config ID hex", stage = "validate")
        }

        return when (val res = runJson("switch", subId.toString(), normalized, timeoutMs = 25_000L, isolated = true)) {
            is QmiResult.Failure -> res
            is QmiResult.Success -> {
                val activated = res.data.optJSONObject("activated")
                    ?: return QmiResult.Failure("Missing activated profile payload", stage = "json_parse")
                QmiResult.Success(parseProfileSummary(activated))
            }
        }
    }

    internal companion object {
        internal fun parseDmsObject(json: JSONObject): HardwareBandCapabilities =
            HardwareBandCapabilities(
                lteBands = json.optJSONArray("hw_lte_bands").toIntList(),
                nr5gBands = json.optJSONArray("hw_nr5g_bands").toIntList()
            )

        internal fun parseTelemetryObject(json: JSONObject): TelemetrySnapshot =
            TelemetrySnapshot(
                activeConfigs = parseActiveArray(json.optJSONArray("active")),
                nasList = parseNasArray(json.optJSONArray("nas"))
            )

        internal fun parseActiveArray(arr: JSONArray?): List<SimActiveConfig> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        SimActiveConfig(
                            sub = o.optInt("sub", i),
                            slot = o.optInt("slot", i),
                            error = o.optInt("error", 0),
                            active = o.optJSONObject("active")?.let(::parseProfileSummary),
                            pending = o.optJSONObject("pending")?.let(::parseProfileSummary)
                        )
                    )
                }
            }
        }

        internal fun parseNasArray(arr: JSONArray?): List<NasSubStatus> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        NasSubStatus(
                            sub = o.optInt("sub", i),
                            bound = o.optBoolean("bound", false),
                            sspOk = o.optBoolean("ssp_ok", false),
                            modePref = o.optInt("mode_pref", 0),
                            modePrefHex = o.optString("mode_pref_hex", "0x0000"),
                            rats = o.optJSONArray("rats").toStringList(),
                            disabledModes = o.optInt("disabled_modes", 0),
                            disabledModesHex = o.optString("disabled_modes_hex", "0x0000"),
                            disabledRats = o.optJSONArray("disabled_rats").toStringList(),
                            nr5gDisableMode = o.optIntOrNull("nr5g_disable_mode"),
                            endcEnabled = o.optBooleanOrNull("endc_enabled"),
                            immediateScgRelease = o.optBooleanOrNull("immediate_scg_release"),
                            nr5gSaBands = o.optJSONArray("nr5g_sa_bands").toIntList(),
                            nr5gNsaBands = o.optJSONArray("nr5g_nsa_bands").toIntList(),
                            lteBands = o.optJSONArray("lte_bands").toIntList(),
                            rfBands = parseRfBands(o.optJSONArray("rf_bands")),
                            caInfo = o.optJSONObject("ca")?.let(::parseCaInfo),
                            signal = o.optJSONObject("signal")?.let(::parseSignalInfo)
                        )
                    )
                }
            }
        }

        private fun parseRfBands(arr: JSONArray?): List<RfBandEntry> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        RfBandEntry(
                            rat = o.optString("rat", "UNKNOWN"),
                            bandCode = o.optInt("band_code", 0),
                            band = o.optString("band", ""),
                            channel = o.optLong("channel", 0L),
                            bwKhz = o.optInt("bw_khz", 0)
                        )
                    )
                }
            }
        }

        private fun parseCaInfo(o: JSONObject): CaInfo {
            val pcell = o.optJSONObject("pcell")?.let { parseCaCarrier(it, isPrimary = true) }
            val scArr = o.optJSONArray("scells")
            val scells = buildList(scArr?.length() ?: 0) {
                if (scArr != null) {
                    for (i in 0 until scArr.length()) {
                        scArr.optJSONObject(i)?.let { add(parseCaCarrier(it, isPrimary = false)) }
                    }
                }
            }
            return CaInfo(pcell = pcell, scells = scells)
        }

        private fun parseCaCarrier(o: JSONObject, isPrimary: Boolean): CaCarrier =
            CaCarrier(
                isPrimary = isPrimary,
                idx = o.optInt("idx", if (isPrimary) 0 else 1),
                pci = o.optInt("pci", 0),
                earfcn = o.optLong("earfcn", 0L),
                bwKhz = o.optInt("bw_khz", 0),
                bandCode = o.optInt("band_code", 0),
                band = o.optString("band", ""),
                state = o.optInt("state", if (isPrimary) 2 else 0),
                stateName = o.optString("state_name", if (isPrimary) "ACTIVATED" else "STANDBY"),
                ulConfigured = o.optBoolean("ul_configured", false)
            )

        private fun parseSignalInfo(o: JSONObject): RadioSignalInfo? {
            val lteObj = o.optJSONObject("lte")
            val nrObj = o.optJSONObject("nr5g")
            if (lteObj == null && nrObj == null) return null

            val lte = lteObj?.let {
                LteSignalInfo(
                    rssi = it.optIntOrNull("rssi"),
                    rsrq = it.optIntOrNull("rsrq"),
                    rsrp = it.optIntOrNull("rsrp"),
                    snrTenth = it.optIntOrNull("snr_tenth")
                )
            }
            val nr5g = nrObj?.let {
                Nr5gSignalInfo(
                    rsrp = it.optIntOrNull("rsrp"),
                    rsrq = it.optIntOrNull("rsrq"),
                    snrTenth = it.optIntOrNull("snr_tenth")
                )
            }
            return RadioSignalInfo(lte = lte, nr5g = nr5g)
        }

        private fun parseProfileSummary(o: JSONObject): ModemProfileSummary {
            val typeInt = o.optInt("type", ProfileStorageType.SW.qmiCode)
            val storage = if (typeInt == ProfileStorageType.HW.qmiCode) {
                ProfileStorageType.HW
            } else {
                ProfileStorageType.SW
            }
            val ver = o.optLong("version", 0L)
            return ModemProfileSummary(
                storageType = storage,
                id = o.optString("id", ""),
                description = o.optString("description", "").ifEmpty { "(Unnamed profile)" },
                version = ver,
                versionHex = o.optString("version_hex", String.format("0x%08x", ver)),
                size = o.optLong("size", 0L)
            )
        }

        private fun JSONObject.optIntOrNull(key: String): Int? =
            if (has(key) && !isNull(key)) optInt(key) else null

        private fun JSONObject.optBooleanOrNull(key: String): Boolean? =
            if (has(key) && !isNull(key)) optBoolean(key) else null

        private fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            return List(length()) { idx -> optString(idx) }
        }

        private fun JSONArray?.toIntList(): List<Int> {
            if (this == null) return emptyList()
            return List(length()) { idx -> optInt(idx) }
        }
    }
}
