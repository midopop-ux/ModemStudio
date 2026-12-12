package com.modemstudio.app.data.mcfg

import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.MbnAnalysis
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MbnCacheStoreTest {

    @Test
    fun roundTripsFullMbnAnalysisLosslesslyAndRejectsMismatchedFingerprint() {
        val sample = listOf(
            MbnAnalysis(
                relativePath = "AF/Vodafone/Commercial/EG",
                fullPath = "/vendor/modem_firmware/mcfg_sw/generic/AF/Vodafone/Commercial/EG/mcfg_sw.mbn",
                fileSize = 58788L,
                mcfgVersion = 0x0A0104E1L,
                nvCount = 2,
                efsCount = 2,
                audioProfileRaw = "VOLTE_EVS_2",
                hasEvsSection = true,
                evsBandwidthCode = 2,
                evsBitrate = 24400,
                maxCodec = MaxAudioCodec.EVS_SWB,
                volteEnabled = true,
                vowifiConfigPresent = true,
                hardcodedDomains = listOf("ims.mnc002.mcc602.3gppnetwork.org"),
                hasDynamicDomains = false,
                hasDynamicEpdg = true,
                staticEpdgFqdn = null,
                has5gPolicy = true,
                dssEnabled = true,
                hasXToNr = true,
                hasNrcaCombos = true,
                hasVonrSupport = false,
                ratAcqOrder = listOf("NR5G", "LTE", "WCDMA"),
                carrierPolicyXml = "<policy><include>5G</include></policy>",
                nvItemsHex = mapOf(6828 to "01000000", 71527 to "aabbccdd"),
                efsSizes = mapOf("/policyman/carrier_policy.xml" to 1234, "/nv/item_files/ims/qp_ims_dpl_config" to 64),
                warnings = listOf("Sample warning")
            )
        )

        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            MbnCacheStore.serialize("fp-v1", sample, gz)
        }
        val bytes = baos.toByteArray()

        val loaded = GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
            MbnCacheStore.deserialize("fp-v1", gz)
        }
        assertNotNull(loaded)
        assertEquals(sample, loaded)

        val mismatched = GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
            MbnCacheStore.deserialize("fp-v2", gz)
        }
        assertNull(mismatched)
    }
}
