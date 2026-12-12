package com.modemstudio.app.data.qmi

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QmiTelemetryParseTest {

    @Test
    fun parsesDmsHardwareBandsAccurately() {
        val raw = """
            {"ok":true,"hw_lte_bands":[1,3,4,5,8,19,28,34,38,39,40,41,42,48,66],"hw_nr5g_bands":[1,3,5,8,28,38,40,41,48,66,77,78]}
        """.trimIndent()
        val parsed = QmiEngine.parseDmsObject(JSONObject(raw))
        assertEquals(listOf(1, 3, 4, 5, 8, 19, 28, 34, 38, 39, 40, 41, 42, 48, 66), parsed.lteBands)
        assertEquals(listOf(1, 3, 5, 8, 28, 38, 40, 41, 48, 66, 77, 78), parsed.nr5gBands)
    }

    @Test
    fun parsesTelemetryWithCaCarriersRfBandsAndNullSignalSentinels() {
        val raw = """
            {
              "ok": true,
              "pdc_ok": true,
              "nas_ok": true,
              "active": [
                {
                  "sub": 0,
                  "slot": 0,
                  "error": 0,
                  "active": {
                    "id": "42891524451deadf",
                    "description": "SAfrica-VoLTE-Vodafone",
                    "version": 167838896,
                    "version_hex": "0x0a0104b0",
                    "size": 53192
                  },
                  "pending": null
                }
              ],
              "nas": [
                {
                  "sub": 0,
                  "bound": true,
                  "ssp_ok": true,
                  "mode_pref": 92,
                  "mode_pref_hex": "0x005c",
                  "rats": ["GSM", "UMTS", "LTE", "NR5G"],
                  "disabled_modes": 0,
                  "disabled_modes_hex": "0x0000",
                  "disabled_rats": [],
                  "nr5g_disable_mode": 0,
                  "endc_enabled": true,
                  "immediate_scg_release": false,
                  "nr5g_sa_bands": [1, 78],
                  "nr5g_nsa_bands": [1, 3, 78],
                  "lte_bands": [1, 3, 8],
                  "rf_bands": [
                    {"rat": "LTE", "band_code": 120, "band": "B1", "channel": 500, "bw_khz": 20000}
                  ],
                  "ca": {
                    "pcell": {"idx": 0, "pci": 344, "earfcn": 500, "bw_khz": 20000, "band_code": 120, "band": "B1", "state": 2, "state_name": "ACTIVATED"},
                    "scells": [
                      {"idx": 1, "pci": 344, "earfcn": 1850, "bw_khz": 20000, "band_code": 122, "band": "B3", "state": 2, "state_name": "ACTIVATED", "ul_configured": false},
                      {"idx": 2, "pci": 344, "earfcn": 3725, "bw_khz": 10000, "band_code": 127, "band": "B8", "state": 1, "state_name": "STANDBY", "ul_configured": false}
                    ]
                  },
                  "signal": {
                    "lte": {"rssi": -82, "rsrq": -11, "rsrp": -110, "snr_tenth": 86},
                    "nr5g": {"rsrp": null, "rsrq": null, "snr_tenth": null}
                  }
                }
              ]
            }
        """.trimIndent()

        val snap = QmiEngine.parseTelemetryObject(JSONObject(raw))
        assertEquals(1, snap.activeConfigs.size)
        assertEquals("SAfrica-VoLTE-Vodafone", snap.activeConfigs.first().active?.description)

        val nas = snap.nasList.first()
        assertEquals(1, nas.rfBands.size)
        assertEquals("B1", nas.rfBands.first().band)
        assertEquals(20000, nas.rfBands.first().bwKhz)

        val ca = nas.caInfo
        assertNotNull(ca)
        assertEquals(3, ca!!.carrierCount)
        assertEquals(50000, ca.totalBwKhz)
        assertEquals(40000, ca.activeBwKhz)
        assertTrue(ca.pcell!!.isPrimary)
        assertFalse(ca.scells[0].isPrimary)
        assertEquals("B3", ca.scells[0].band)
        assertEquals("ACTIVATED", ca.scells[0].stateName)
        assertEquals("STANDBY", ca.scells[1].stateName)

        val lteSig = nas.signal?.lte
        assertNotNull(lteSig)
        assertEquals(-110, lteSig!!.rsrp)
        assertEquals(-11, lteSig.rsrq)
        assertEquals(-82, lteSig.rssi)
        assertEquals(8.6, lteSig.snrDb!!, 0.01)

        val nrSig = nas.signal?.nr5g
        assertNotNull(nrSig)
        assertNull(nrSig!!.rsrp)
        assertNull(nrSig.snrDb)
    }
}
