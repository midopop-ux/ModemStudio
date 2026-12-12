package com.modemstudio.app.data.mcfg

import android.content.Context
import android.os.Build
import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ModemProfileSummary
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lossless compressed disk cache for parsed [MbnAnalysis] entries, keyed by
 * firmware build fingerprint and modem QMI_PDC inventory hash.
 */
class MbnCacheStore(context: Context) {

    private val cacheFile = File(context.filesDir, CACHE_FILE_NAME)

    suspend fun load(fingerprint: String): List<MbnAnalysis>? = withContext(Dispatchers.IO) {
        if (!cacheFile.isFile) return@withContext null
        runCatching {
            FileInputStream(cacheFile).use { fis ->
                GZIPInputStream(BufferedInputStream(fis, 32_768)).use { gzis ->
                    deserialize(fingerprint, gzis)
                }
            }
        }.getOrNull()
    }

    suspend fun save(fingerprint: String, analyses: List<MbnAnalysis>): Boolean = withContext(Dispatchers.IO) {
        if (analyses.isEmpty()) return@withContext false
        val tmp = File(cacheFile.parentFile, "$CACHE_FILE_NAME.tmp")
        val ok = runCatching {
            FileOutputStream(tmp).use { fos ->
                GZIPOutputStream(BufferedOutputStream(fos, 32_768)).use { gzos ->
                    serialize(fingerprint, analyses, gzos)
                }
            }
            if (cacheFile.exists()) cacheFile.delete()
            tmp.renameTo(cacheFile)
        }.getOrDefault(false)
        if (!ok && tmp.exists()) {
            tmp.delete()
        }
        ok
    }

    companion object {
        private const val CACHE_FILE_NAME = "mbn_analysis_cache_v1.bin.gz"
        private const val CACHE_MAGIC = 0x4D424E43 // "MBNC"
        private const val CACHE_VERSION = 1
        private const val MAX_COUNT = 20_000
        private const val MAX_STRING_BYTES = 2 * 1024 * 1024

        fun buildFingerprint(profiles: List<ModemProfileSummary>): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update((Build.FINGERPRINT ?: "").toByteArray(StandardCharsets.UTF_8))
            md.update(0)
            md.update((Build.getRadioVersion() ?: "").toByteArray(StandardCharsets.UTF_8))
            md.update(0)
            for (p in profiles.sortedBy { it.id }) {
                md.update(p.id.toByteArray(StandardCharsets.UTF_8))
                md.update(':'.code.toByte())
                md.update(p.versionHex.toByteArray(StandardCharsets.UTF_8))
                md.update(':'.code.toByte())
                md.update(p.size.toString().toByteArray(StandardCharsets.UTF_8))
                md.update('\n'.code.toByte())
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            return "${profiles.size}:$hex"
        }

        internal fun serialize(
            fingerprint: String,
            analyses: List<MbnAnalysis>,
            out: OutputStream
        ) {
            val dos = DataOutputStream(out)
            dos.writeInt(CACHE_MAGIC)
            dos.writeInt(CACHE_VERSION)
            dos.writeLengthString(fingerprint)
            dos.writeInt(analyses.size)

            for (a in analyses) {
                dos.writeNullableString(a.relativePath)
                dos.writeNullableString(a.fullPath)
                dos.writeLong(a.fileSize)
                dos.writeNullableLong(a.mcfgVersion)
                dos.writeInt(a.nvCount)
                dos.writeInt(a.efsCount)
                dos.writeNullableString(a.audioProfileRaw)
                dos.writeBoolean(a.hasEvsSection)
                dos.writeNullableInt(a.evsBandwidthCode)
                dos.writeNullableInt(a.evsBitrate)
                dos.writeLengthString(a.maxCodec.name)
                dos.writeBoolean(a.volteEnabled)
                dos.writeBoolean(a.vowifiConfigPresent)
                dos.writeStringList(a.hardcodedDomains)
                dos.writeBoolean(a.hasDynamicDomains)
                dos.writeBoolean(a.hasDynamicEpdg)
                dos.writeNullableString(a.staticEpdgFqdn)
                dos.writeBoolean(a.has5gPolicy)
                dos.writeBoolean(a.dssEnabled)
                dos.writeBoolean(a.hasXToNr)
                dos.writeBoolean(a.hasNrcaCombos)
                dos.writeBoolean(a.hasVonrSupport)
                dos.writeStringList(a.ratAcqOrder)
                dos.writeNullableString(a.carrierPolicyXml)

                dos.writeInt(a.nvItemsHex.size)
                for ((k, v) in a.nvItemsHex) {
                    dos.writeInt(k)
                    dos.writeLengthString(v)
                }

                dos.writeInt(a.efsSizes.size)
                for ((k, v) in a.efsSizes) {
                    dos.writeLengthString(k)
                    dos.writeInt(v)
                }

                dos.writeStringList(a.warnings)
            }
            dos.flush()
        }

        internal fun deserialize(
            expectedFingerprint: String,
            input: InputStream
        ): List<MbnAnalysis>? {
            val dis = DataInputStream(input)
            if (dis.readInt() != CACHE_MAGIC) return null
            if (dis.readInt() != CACHE_VERSION) return null
            val storedFingerprint = dis.readLengthString()
            if (storedFingerprint != expectedFingerprint) return null

            val count = dis.readInt()
            if (count < 0 || count > MAX_COUNT) return null

            val list = ArrayList<MbnAnalysis>(count)
            for (i in 0 until count) {
                val relPath = dis.readNullableString()
                val fullPath = dis.readNullableString()
                val fileSize = dis.readLong()
                val mcfgVersion = dis.readNullableLong()
                val nvCount = dis.readInt()
                val efsCount = dis.readInt()
                val audioRaw = dis.readNullableString()
                val hasEvs = dis.readBoolean()
                val evsBw = dis.readNullableInt()
                val evsBr = dis.readNullableInt()
                val codecName = dis.readLengthString()
                val maxCodec = MaxAudioCodec.entries.firstOrNull { it.name == codecName } ?: MaxAudioCodec.UNKNOWN
                val volte = dis.readBoolean()
                val vowifi = dis.readBoolean()
                val domains = dis.readStringList()
                val dynDomains = dis.readBoolean()
                val dynEpdg = dis.readBoolean()
                val staticEpdg = dis.readNullableString()
                val has5g = dis.readBoolean()
                val dss = dis.readBoolean()
                val x2nr = dis.readBoolean()
                val nrca = dis.readBoolean()
                val vonr = dis.readBoolean()
                val ratOrder = dis.readStringList()
                val policyXml = dis.readNullableString()

                val nvLen = dis.readInt()
                if (nvLen < 0 || nvLen > MAX_COUNT) return null
                val nvMap = LinkedHashMap<Int, String>(nvLen)
                for (n in 0 until nvLen) {
                    val k = dis.readInt()
                    val v = dis.readLengthString()
                    nvMap[k] = v
                }

                val efsLen = dis.readInt()
                if (efsLen < 0 || efsLen > MAX_COUNT) return null
                val efsMap = LinkedHashMap<String, Int>(efsLen)
                for (e in 0 until efsLen) {
                    val k = dis.readLengthString()
                    val v = dis.readInt()
                    efsMap[k] = v
                }

                val warnings = dis.readStringList()

                list.add(
                    MbnAnalysis(
                        relativePath = relPath,
                        fullPath = fullPath,
                        fileSize = fileSize,
                        mcfgVersion = mcfgVersion,
                        nvCount = nvCount,
                        efsCount = efsCount,
                        audioProfileRaw = audioRaw,
                        hasEvsSection = hasEvs,
                        evsBandwidthCode = evsBw,
                        evsBitrate = evsBr,
                        maxCodec = maxCodec,
                        volteEnabled = volte,
                        vowifiConfigPresent = vowifi,
                        hardcodedDomains = domains,
                        hasDynamicDomains = dynDomains,
                        hasDynamicEpdg = dynEpdg,
                        staticEpdgFqdn = staticEpdg,
                        has5gPolicy = has5g,
                        dssEnabled = dss,
                        hasXToNr = x2nr,
                        hasNrcaCombos = nrca,
                        hasVonrSupport = vonr,
                        ratAcqOrder = ratOrder,
                        carrierPolicyXml = policyXml,
                        nvItemsHex = nvMap,
                        efsSizes = efsMap,
                        warnings = warnings
                    )
                )
            }
            return list
        }

        private fun DataOutputStream.writeLengthString(s: String) {
            val bytes = s.toByteArray(StandardCharsets.UTF_8)
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataInputStream.readLengthString(): String {
            val len = readInt()
            if (len < 0 || len > MAX_STRING_BYTES) {
                throw IllegalStateException("Invalid cached string length: $len")
            }
            if (len == 0) return ""
            val buf = ByteArray(len)
            readFully(buf)
            return String(buf, StandardCharsets.UTF_8)
        }

        private fun DataOutputStream.writeNullableString(s: String?) {
            if (s == null) {
                writeBoolean(false)
            } else {
                writeBoolean(true)
                writeLengthString(s)
            }
        }

        private fun DataInputStream.readNullableString(): String? =
            if (readBoolean()) readLengthString() else null

        private fun DataOutputStream.writeNullableInt(v: Int?) {
            if (v == null) {
                writeBoolean(false)
            } else {
                writeBoolean(true)
                writeInt(v)
            }
        }

        private fun DataInputStream.readNullableInt(): Int? =
            if (readBoolean()) readInt() else null

        private fun DataOutputStream.writeNullableLong(v: Long?) {
            if (v == null) {
                writeBoolean(false)
            } else {
                writeBoolean(true)
                writeLong(v)
            }
        }

        private fun DataInputStream.readNullableLong(): Long? =
            if (readBoolean()) readLong() else null

        private fun DataOutputStream.writeStringList(list: List<String>) {
            writeInt(list.size)
            for (item in list) {
                writeLengthString(item)
            }
        }

        private fun DataInputStream.readStringList(): List<String> {
            val size = readInt()
            if (size < 0 || size > MAX_COUNT) {
                throw IllegalStateException("Invalid cached list size: $size")
            }
            return List(size) { readLengthString() }
        }
    }
}
