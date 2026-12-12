package com.modemstudio.app.data.mcfg

import com.modemstudio.app.data.root.RootShell
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ModemProfileSummary
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Discovers signed `mcfg_sw.mbn` files across standard Qualcomm firmware roots,
 * deduplicates identical relative paths natively (or via shell fallback), parses them
 * into [MbnAnalysis], and matches them to live `QMI_PDC list` summaries.
 */
object MbnLocator {

    private val QUALCOMM_ROOTS = listOf(
        "/vendor/modem_firmware",
        "/vendor/firmware_mnt",
        "/firmware",
        "/odm/modem_firmware",
        "/data/vendor/mbnconfig"
    )

    private const val RECORD_MARKER = "===MBN==="
    private const val MAX_SINGLE_MBN_BYTES = 8 * 1024 * 1024

    private data class RawMbnRecord(
        val bytes: ByteArray,
        val relPath: String?,
        val fullPath: String
    )

    suspend fun loadAllAnalyses(helperBinPath: String? = null): List<MbnAnalysis> {
        if (!helperBinPath.isNullOrBlank() && File(helperBinPath).isFile) {
            val nativeCmd = "${RootShell.shellQuote(helperBinPath)} scan-mbns"
            val (nativeAnalyses, nativeRes) = RootShell.execBinaryStream(nativeCmd, timeoutMs = 20_000L) { input ->
                parseStreamedRecordsParallel(input)
            }
            if (nativeRes.isSuccess && nativeAnalyses.isNotEmpty()) {
                return nativeAnalyses
            }
        }

        val rootsArg = QUALCOMM_ROOTS.joinToString(" ") { RootShell.shellQuote(it) }
        val awkProg = """
            {
                key = ${'$'}0;
                if ((idx = index(key, "/mcfg_sw/generic/")) > 0) key = substr(key, idx + 17);
                else if ((idx = index(key, "/mcfg_sw/")) > 0) key = substr(key, idx + 9);
                if (!(key in seen)) { seen[key] = 1; print ${'$'}0; }
            }
        """.trimIndent().replace('\n', ' ')

        val script = buildString {
            append("SEEN_REAL='|'; ")
            append("for d in ").append(rootsArg).append("; do ")
            append("[ -e \"${'$'}d\" ] || continue; ")
            append("rp=$(readlink -f \"${'$'}d\" 2>/dev/null) || continue; ")
            append("case \"${'$'}SEEN_REAL\" in *\"|${'$'}rp|\"*) continue;; esac; ")
            append("SEEN_REAL=\"${'$'}SEEN_REAL${'$'}rp|\"; ")
            append("find -L \"${'$'}rp\" -type f -name 'mcfg_sw.mbn' 2>/dev/null | sort -u; ")
            append("done | ")
            append("if command -v awk >/dev/null 2>&1; then awk ").append(RootShell.shellQuote(awkProg)).append("; else cat; fi | ")
            append("while IFS= read -r f; do ")
            append("sz=$(stat -c '%s' \"${'$'}f\" 2>/dev/null) || continue; ")
            append("printf '%s\\n%s\\n%s\\n' '$RECORD_MARKER' \"${'$'}f\" \"${'$'}sz\"; ")
            append("cat \"${'$'}f\"; ")
            append("done")
        }

        val (analyses, _) = RootShell.execBinaryStream(script, timeoutMs = 45_000L) { input ->
            parseStreamedRecordsParallel(input)
        }
        return analyses
    }

    internal suspend fun parseStreamedRecordsParallel(input: InputStream): List<MbnAnalysis> = coroutineScope {
        val results = Collections.synchronizedList(ArrayList<MbnAnalysis>(450))
        val seenRelPaths = HashSet<String>()
        val channel = Channel<RawMbnRecord>(capacity = 32)
        val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)

        val workers = List(workerCount) {
            launch(Dispatchers.Default) {
                for (rec in channel) {
                    McfgParser.parse(rec.bytes, relativePath = rec.relPath, fullPath = rec.fullPath)?.let {
                        results.add(it)
                    }
                }
            }
        }

        try {
            while (true) {
                val marker = readLineAscii(input) ?: break
                if (marker.isEmpty()) continue
                if (marker != RECORD_MARKER) continue

                val fullPath = readLineAscii(input) ?: break
                val sizeLine = readLineAscii(input) ?: break
                val size = sizeLine.trim().toIntOrNull() ?: continue
                if (size <= 0 || size > MAX_SINGLE_MBN_BYTES) continue

                val bytes = try {
                    readExactBytes(input, size)
                } catch (_: EOFException) {
                    null
                } ?: break
                val relPath = extractRelativePath(fullPath)
                if (relPath != null && !seenRelPaths.add(relPath)) continue

                channel.send(RawMbnRecord(bytes = bytes, relPath = relPath, fullPath = fullPath))
            }
        } finally {
            channel.close()
        }

        workers.forEach { it.join() }
        results.toList()
    }

    internal fun parseStreamedRecords(input: InputStream): List<MbnAnalysis> {
        val results = ArrayList<MbnAnalysis>(420)
        val seenRelPaths = HashSet<String>()

        while (true) {
            val marker = readLineAscii(input) ?: break
            if (marker.isEmpty()) continue
            if (marker != RECORD_MARKER) continue

            val fullPath = readLineAscii(input) ?: break
            val sizeLine = readLineAscii(input) ?: break
            val size = sizeLine.trim().toIntOrNull() ?: continue
            if (size <= 0 || size > MAX_SINGLE_MBN_BYTES) continue

            val bytes = try {
                readExactBytes(input, size)
            } catch (_: EOFException) {
                null
            } ?: break
            val relPath = extractRelativePath(fullPath)
            if (relPath != null && !seenRelPaths.add(relPath)) continue

            McfgParser.parse(bytes, relativePath = relPath, fullPath = fullPath)?.let {
                results.add(it)
            }
        }
        return results
    }

    fun matchProfiles(
        profiles: List<ModemProfileSummary>,
        analyses: List<MbnAnalysis>
    ): List<EnrichedProfile> {
        if (analyses.isEmpty()) {
            return profiles.map { EnrichedProfile(it, null) }
        }

        val byVersionAndSize = analyses.groupBy { (it.mcfgVersion ?: -1L) to it.fileSize }
        val byVersion = analyses.groupBy { it.mcfgVersion ?: -1L }
        val bySize = analyses.groupBy { it.fileSize }

        return profiles.map { summary ->
            val verKey = summary.version
            val exactCandidates = byVersionAndSize[verKey to summary.size]
            val match = when {
                !exactCandidates.isNullOrEmpty() ->
                    bestTokenMatch(summary.description, exactCandidates) ?: exactCandidates.first()

                !byVersion[verKey].isNullOrEmpty() ->
                    bestTokenMatch(summary.description, byVersion.getValue(verKey))

                !bySize[summary.size].isNullOrEmpty() ->
                    bestTokenMatch(summary.description, bySize.getValue(summary.size))

                else -> null
            }
            EnrichedProfile(summary = summary, analysis = match)
        }
    }

    private fun bestTokenMatch(
        description: String,
        candidates: List<MbnAnalysis>
    ): MbnAnalysis? {
        if (candidates.size == 1) return candidates.first()
        val descTokens = tokenize(description)
        if (descTokens.isEmpty()) return candidates.firstOrNull()

        var best: MbnAnalysis? = null
        var bestScore = 0
        for (cand in candidates) {
            val pathTokens = tokenize(cand.relativePath ?: cand.fullPath ?: "")
            val score = descTokens.count { tok -> tok in pathTokens }
            if (score > bestScore) {
                bestScore = score
                best = cand
            }
        }
        return if (bestScore > 0) best else null
    }

    private fun tokenize(text: String): Set<String> {
        val ignored = setOf("mcfg", "sw", "mbn", "generic", "commercial", "volte", "common")
        val raw = text.lowercase()
            .replace("safrica", "south africa safrica")
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in ignored }
        return raw.toHashSet()
    }

    internal fun extractRelativePath(fullPath: String): String? {
        val markers = listOf("/mcfg_sw/generic/", "/mcfg_sw/")
        for (m in markers) {
            val idx = fullPath.indexOf(m)
            if (idx >= 0) {
                return fullPath.substring(idx + m.length).removeSuffix("/mcfg_sw.mbn")
            }
        }
        return fullPath.substringAfterLast('/', fullPath)
    }

    private fun readLineAscii(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (buf.size() == 0) null else String(buf.toByteArray(), StandardCharsets.UTF_8)
            }
            if (b == '\n'.code) {
                val arr = buf.toByteArray()
                val len = if (arr.isNotEmpty() && arr[arr.size - 1] == '\r'.code.toByte()) arr.size - 1 else arr.size
                return String(arr, 0, len, StandardCharsets.UTF_8)
            }
            buf.write(b)
        }
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray? {
        val out = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = input.read(out, off, count - off)
            if (n < 0) return if (off == 0) null else throw EOFException("Truncated MBN stream")
            off += n
        }
        return out
    }
}
