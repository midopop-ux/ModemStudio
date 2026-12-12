package com.modemstudio.app.data.mcfg

import com.modemstudio.app.domain.model.MaxAudioCodec
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McfgParserTest {

    @Test
    fun parsesAmrWbCappedProfile() {
        val mbn = buildSyntheticMbn(
            version = 0x0A0104B0L,
            nvItems = listOf(10 to byteArrayOf(0x07, 0x00, 0x1F, 0x00)),
            efsItems = listOf(
                "/nv/item_files/ims/ims_operation_mode" to byteArrayOf(0x07, 0x02),
                "/nv/item_files/ims/qp_ims_codec_config" to
                    "AudioProfile1 = \"AMR_1_104;AMR_0_102\"".toByteArray(StandardCharsets.US_ASCII)
            )
        )

        val analysis = McfgParser.parse(mbn, relativePath = "EU/Vodafone/VoLTE/SAfrica")
        assertNotNull(analysis)
        analysis!!

        assertEquals(0x0A0104B0L, analysis.mcfgVersion)
        assertEquals(MaxAudioCodec.AMR_WB, analysis.maxCodec)
        assertFalse(analysis.maxCodec.isHighBandwidth)
        assertEquals("AMR_1_104;AMR_0_102", analysis.audioProfileRaw)
        assertFalse(analysis.hasEvsSection)
        assertTrue(analysis.volteEnabled)
        assertTrue(analysis.hasDynamicDomains)
    }

    @Test
    fun parsesEvsSwbAndEvsWbBandwidthLimits() {
        val swbMbn = buildSyntheticMbn(
            version = 0x0A010BE0L,
            nvItems = emptyList(),
            efsItems = listOf(
                "/nv/item_files/ims/codec" to
                    """
                    *AudioProfile1 = "EVS_0_126;AMR_1_107;AMR_3_105"
                    [QIPCALL:EVS_0]
                    *Bandwidth = 5
                    *BitRate = 127
                    """.trimIndent().toByteArray(StandardCharsets.US_ASCII)
            )
        )
        val swb = McfgParser.parse(swbMbn)!!
        assertEquals(MaxAudioCodec.EVS_SWB, swb.maxCodec)
        assertTrue(swb.maxCodec.isHighBandwidth)
        assertEquals(5, swb.evsBandwidthCode)
        assertEquals(127, swb.evsBitrate)

        val wbMbn = buildSyntheticMbn(
            version = 0x0A01E961L,
            nvItems = emptyList(),
            efsItems = listOf(
                "/nv/item_files/ims/codec" to
                    """
                    *AudioProfile1 = "EVS_0_126;AMR_1_104"
                    [QIPCALL:EVS_0]
                    *Bandwidth = 4
                    *BitRate = 127
                    """.trimIndent().toByteArray(StandardCharsets.US_ASCII)
            )
        )
        val wb = McfgParser.parse(wbMbn)!!
        assertEquals(MaxAudioCodec.EVS_WB, wb.maxCodec)
        assertFalse(wb.maxCodec.isHighBandwidth)
    }

    @Test
    fun classifiesUnspecifiedAudioProfileAsModemDefault() {
        val mbn = buildSyntheticMbn(
            version = 0x0A0104E1L,
            nvItems = emptyList(),
            efsItems = listOf(
                "/nv/item_files/ims/ims_operation_mode" to byteArrayOf(0x07, 0x02),
                "/nv/item_files/ims/qp_ims_xcap" to
                    "epdg.epc.mnc002.mcc602.pub.3gppnetwork.org bsf.ims.mnc002.mcc602.pub.3gppnetwork.org"
                        .toByteArray(StandardCharsets.US_ASCII)
            )
        )

        val analysis = McfgParser.parse(mbn)!!
        assertEquals(MaxAudioCodec.MODEM_DEFAULT, analysis.maxCodec)
        assertTrue(analysis.maxCodec.isHighBandwidth)
        assertFalse(analysis.hasDynamicDomains)
        assertEquals(
            listOf(
                "bsf.ims.mnc002.mcc602.pub.3gppnetwork.org",
                "epdg.epc.mnc002.mcc602.pub.3gppnetwork.org"
            ),
            analysis.hardcodedDomains
        )
    }

    @Test
    fun parsesPolicyXmlDssNrFlagsAndIgnoresPreMcfgCerts() {
        val certPrefix = ("Generated Xiaomi Attestation CA globalsign.com " +
            "epdg.epc.mnc999.mcc999.pub.3gppnetwork.org").toByteArray(StandardCharsets.US_ASCII)
        val policyXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <policy name="Test">
              <initial>
                <boolean_define name="carrier:dss_is_enabled" initial="true" />
                <rat_capability base="none"><include> C H G W L 5G </include></rat_capability>
              </initial>
            </policy>
        """.trimIndent()
        val policyBytes = byteArrayOf(0x07) + policyXml.toByteArray(StandardCharsets.UTF_8) + byteArrayOf(0x00)

        val mbn = buildSyntheticMbn(
            version = 0x0A0104B0L,
            nvItems = emptyList(),
            efsItems = listOf(
                "/policyman/carrier_policy.xml" to policyBytes,
                "/nv/item_files/modem/nas/is_x_to_nr_enabled" to byteArrayOf(0x07, 0x01, 0x00, 0x01),
                "/nv/item_files/modem/mmode/nr5g_full_voice_support" to byteArrayOf(0x07, 0x01),
                "/nv/item_files/modem/lte/rrc/efs/supl" to "supl.vodafone.com".toByteArray(StandardCharsets.US_ASCII),
                "/sd/rat_acq_order" to byteArrayOf(
                    0x07, 0x00, 0x00, 0x00, 0x06,
                    0x0C, 0x09, 0x03, 0x05, 0x02, 0x0B
                )
            ),
            prefixPadding = certPrefix + ByteArray(64)
        )

        val analysis = McfgParser.parse(mbn)!!
        assertTrue(analysis.hasDynamicDomains)
        assertTrue(analysis.has5gPolicy)
        assertTrue(analysis.dssEnabled)
        assertTrue(analysis.hasXToNr)
        assertTrue(analysis.hasVonrSupport)
        assertEquals(
            listOf("NR5G", "LTE", "GSM", "WCDMA", "CDMA", "TDSCDMA"),
            analysis.ratAcqOrder
        )
    }

    @Test
    fun parsesIwlanS2bDynamicVsStaticEpdg() {
        val dynamicMbn = buildSyntheticMbn(
            version = 0x0A0104B0L,
            nvItems = emptyList(),
            efsItems = listOf(
                "/data/iwlan_s2b_config.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <IWLAN_S2B_CONFIG>
                      <static_fqdn_enabled>FALSE</static_fqdn_enabled>
                      <fqdn>epdg.epc.mnc002.mcc602.pub.3gppnetwork.org</fqdn>
                    </IWLAN_S2B_CONFIG>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
        )
        val dyn = McfgParser.parse(dynamicMbn)!!
        assertTrue(dyn.vowifiConfigPresent)
        assertTrue(dyn.hasDynamicEpdg)
        assertNull(dyn.staticEpdgFqdn)

        val staticMbn = buildSyntheticMbn(
            version = 0x0A0104B1L,
            nvItems = emptyList(),
            efsItems = listOf(
                "/data/iwlan_s2b_config.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <IWLAN_S2B_CONFIG>
                      <static_fqdn_enabled>TRUE</static_fqdn_enabled>
                      <fqdn>epdg.epc.mnc015.mcc234.pub.3gppnetwork.org</fqdn>
                    </IWLAN_S2B_CONFIG>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
        )
        val sta = McfgParser.parse(staticMbn)!!
        assertTrue(sta.vowifiConfigPresent)
        assertFalse(sta.hasDynamicEpdg)
        assertEquals("epdg.epc.mnc015.mcc234.pub.3gppnetwork.org", sta.staticEpdgFqdn)
    }

    private fun buildSyntheticMbn(
        version: Long,
        nvItems: List<Pair<Int, ByteArray>>,
        efsItems: List<Pair<String, ByteArray>>,
        prefixPadding: ByteArray = ByteArray(128)
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(prefixPadding)

        val itemsStream = ByteArrayOutputStream()
        var totalItems = 0

        for ((nvId, payload) in nvItems) {
            val itemBody = ByteArrayOutputStream()
            writeLe16(itemBody, nvId)
            writeLe16(itemBody, payload.size)
            itemBody.write(payload)
            val bodyBytes = itemBody.toByteArray()
            writeLe32(itemsStream, 8L + bodyBytes.size)
            itemsStream.write(1) // ITEM_NV
            itemsStream.write(0)
            writeLe16(itemsStream, 0)
            itemsStream.write(bodyBytes)
            totalItems++
        }

        for ((path, payload) in efsItems) {
            val pathBytes = path.toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0x00)
            val itemBody = ByteArrayOutputStream()
            writeLe16(itemBody, 1) // filename sub-tag
            writeLe16(itemBody, pathBytes.size)
            itemBody.write(pathBytes)
            writeLe16(itemBody, 2) // payload sub-tag
            writeLe16(itemBody, payload.size)
            itemBody.write(payload)
            val bodyBytes = itemBody.toByteArray()
            writeLe32(itemsStream, 8L + bodyBytes.size)
            itemsStream.write(2) // ITEM_EFS
            itemsStream.write(0)
            writeLe16(itemsStream, 0)
            itemsStream.write(bodyBytes)
            totalItems++
        }

        // 16-byte MCFG header
        out.write("MCFG".toByteArray(StandardCharsets.US_ASCII))
        writeLe16(out, 4) // format
        writeLe16(out, 1) // SW config
        writeLe32(out, totalItems.toLong())
        writeLe16(out, 0) // carrier idx
        writeLe16(out, 0) // reserved

        // 8-byte version TLV (0x1383, len 4)
        writeLe16(out, 0x1383)
        writeLe16(out, 4)
        writeLe32(out, version)

        out.write(itemsStream.toByteArray())
        return out.toByteArray()
    }

    private fun writeLe16(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    private fun writeLe32(out: ByteArrayOutputStream, v: Long) {
        out.write((v and 0xFFL).toInt())
        out.write(((v ushr 8) and 0xFFL).toInt())
        out.write(((v ushr 16) and 0xFFL).toInt())
        out.write(((v ushr 24) and 0xFFL).toInt())
    }
}
