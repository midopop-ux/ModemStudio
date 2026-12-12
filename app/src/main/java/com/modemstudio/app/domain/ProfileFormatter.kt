package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.EnrichedProfile
import java.util.Locale

data class FormattedProfileName(
    val title: String,
    val subtitle: String,
    val country: String?,
    val carrier: String?
)

/**
 * Pure-Kotlin helper translating raw Qualcomm MBN paths and metadata into
 * clean, human-readable carrier & country titles.
 */
object ProfileFormatter {

    private val REGION_PREFIXES = setOf(
        "af", "eu", "na", "sa", "apac", "latam", "mea", "sea", "oce", "apac_eu"
    )

    private val BOILERPLATE_SEGMENTS = setOf(
        "commercial", "volte", "non_volte", "nonvolte", "generic",
        "openmkt", "common", "subsidized", "default", "mcfg_sw"
    )

    private val IGNORED_CARRIER_TOKENS = setOf(
        "mobile", "telecom", "net", "eg", "4g", "5g", "lte", "sim", "card", "wireless"
    )

    private val COUNTRY_NAMES = mapOf(
        "eg" to "Egypt",
        "sa" to "Saudi Arabia",
        "ae" to "UAE",
        "safrica" to "South Africa",
        "za" to "South Africa",
        "gb" to "UK",
        "uk" to "UK",
        "us" to "USA",
        "usa" to "USA",
        "de" to "Germany",
        "fr" to "France",
        "it" to "Italy",
        "es" to "Spain",
        "nl" to "Netherlands",
        "be" to "Belgium",
        "gr" to "Greece",
        "tr" to "Turkey",
        "in" to "India",
        "india" to "India",
        "cn" to "China",
        "jp" to "Japan",
        "kr" to "South Korea",
        "au" to "Australia",
        "ca" to "Canada",
        "br" to "Brazil",
        "pl" to "Poland",
        "pt" to "Portugal",
        "ro" to "Romania",
        "cz" to "Czechia",
        "ie" to "Ireland",
        "at" to "Austria",
        "ch" to "Switzerland",
        "se" to "Sweden",
        "no" to "Norway",
        "dk" to "Denmark",
        "fi" to "Finland",
        "qa" to "Qatar",
        "kw" to "Kuwait",
        "om" to "Oman",
        "bh" to "Bahrain",
        "jo" to "Jordan",
        "ma" to "Morocco",
        "ke" to "Kenya",
        "ng" to "Nigeria",
        "row" to "Global",
        "global" to "Global",
        "eu" to "Europe"
    )

    fun format(profile: EnrichedProfile): FormattedProfileName {
        val rawDesc = profile.summary.description
        val relPath = profile.analysis?.relativePath

        if (relPath.isNullOrBlank()) {
            val cleanTitle = rawDesc.replace('_', ' ')
                .replace(Regex("""\s+"""), " ")
                .trim()
                .ifEmpty { profile.summary.versionHex }
            return FormattedProfileName(
                title = cleanTitle,
                subtitle = profile.summary.versionHex,
                country = null,
                carrier = null
            )
        }

        val segments = relPath.split('/').filter { it.isNotBlank() }
        val withoutRegion = if (segments.size > 1 && segments.first().lowercase() in REGION_PREFIXES) {
            segments.drop(1)
        } else {
            segments
        }

        val meaningful = withoutRegion.filter { it.lowercase() !in BOILERPLATE_SEGMENTS }
        val effective = meaningful.ifEmpty { withoutRegion }.ifEmpty { listOf(rawDesc) }

        var country: String? = null
        val rest = mutableListOf<String>()
        for (seg in effective) {
            val mappedCountry = COUNTRY_NAMES[seg.lowercase()]
            if (mappedCountry != null && country == null && rest.isNotEmpty()) {
                country = mappedCountry
            } else {
                rest.add(prettifySegment(seg))
            }
        }

        if (country == null && effective.size == 1) {
            country = COUNTRY_NAMES[effective.first().lowercase()]
        }

        val carrier = rest.firstOrNull()?.takeIf { it != country }
        val parts = if (country != null && rest.isNotEmpty() && rest.none { it.equals(country, ignoreCase = true) }) {
            rest + country
        } else {
            rest.ifEmpty { listOfNotNull(country) }
        }

        val title = parts.distinct().joinToString(" · ").ifEmpty { rawDesc }
        return FormattedProfileName(
            title = title,
            subtitle = rawDesc,
            country = country,
            carrier = carrier
        )
    }

    fun countryName(iso: String?): String? {
        val clean = iso?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return null
        return COUNTRY_NAMES[clean] ?: clean.uppercase(Locale.US)
    }

    fun shortCarrierName(operatorName: String?): String? {
        val clean = operatorName?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val token = clean.split(Regex("""[^A-Za-z0-9]+"""))
            .firstOrNull { it.length >= 2 && it.lowercase() !in IGNORED_CARRIER_TOKENS }
            ?: return clean
        return if (token.all { it.isLowerCase() }) {
            token.replaceFirstChar { it.titlecase(Locale.US) }
        } else {
            token
        }
    }

    private fun prettifySegment(seg: String): String {
        val mapped = COUNTRY_NAMES[seg.lowercase()]
        if (mapped != null) return mapped
        return seg.replace('_', ' ').trim()
    }
}
