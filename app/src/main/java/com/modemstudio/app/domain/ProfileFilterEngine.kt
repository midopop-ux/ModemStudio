package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.ProfileFilter
import com.modemstudio.app.domain.model.SimLiveNetworkInfo

/**
 * Pure-Kotlin filtering and deterministic sorting for Qualcomm MBN profiles.
 */
object ProfileFilterEngine {

    private val TOKEN_SPLIT_REGEX = Regex("""[^a-z0-9]+""")

    private val IGNORED_CARRIER_TOKENS = setOf(
        "mobile", "telecom", "net", "eg", "4g", "5g", "lte", "sim", "card", "wireless"
    )

    private val COUNTRY_ALIASES: Map<String, List<String>> = mapOf(
        "eg" to listOf("eg", "egypt"),
        "sa" to listOf("sa", "saudi"),
        "ae" to listOf("ae", "uae"),
        "gb" to listOf("gb", "uk"),
        "us" to listOf("us", "usa"),
        "za" to listOf("za", "safrica", "south africa"),
        "de" to listOf("de", "germany"),
        "fr" to listOf("fr", "france"),
        "in" to listOf("in", "india")
    )

    fun filterAndSort(
        profiles: List<EnrichedProfile>,
        query: String,
        filter: ProfileFilter,
        targetLive: SimLiveNetworkInfo?,
        activeProfileIds: Set<String>,
        pinnedProfileIds: Set<String> = emptySet()
    ): List<EnrichedProfile> {
        return filterAndSort(
            profiles = profiles,
            query = query,
            filter = filter,
            countryIso = targetLive?.countryIso,
            operatorName = targetLive?.operatorName,
            activeProfileIds = activeProfileIds,
            pinnedProfileIds = pinnedProfileIds
        )
    }

    fun filterAndSort(
        profiles: List<EnrichedProfile>,
        query: String,
        filter: ProfileFilter,
        countryIso: String?,
        operatorName: String?,
        activeProfileIds: Set<String>,
        pinnedProfileIds: Set<String> = emptySet()
    ): List<EnrichedProfile> {
        val normalizedQuery = query.trim().lowercase()
        val countryAliases = resolveCountryAliases(countryIso)
        val carrierTokens = resolveCarrierTokens(operatorName)

        val filtered = profiles.filter { profile ->
            matchesFilter(profile, filter, countryAliases, carrierTokens) &&
                matchesQuery(profile, normalizedQuery)
        }

        return filtered.sortedWith(
            compareBy<EnrichedProfile> { if (it.summary.id in activeProfileIds) 0 else 1 }
                .thenBy { if (it.summary.id in pinnedProfileIds) 0 else 1 }
                .thenBy { if (it.analysis != null) 0 else 1 }
                .thenByDescending { relevanceBoost(it, filter, countryAliases, carrierTokens) }
                .thenBy { it.titleLower }
        )
    }

    private fun relevanceBoost(
        profile: EnrichedProfile,
        filter: ProfileFilter,
        countryAliases: List<String>,
        carrierTokens: List<String>
    ): Int {
        if (filter != ProfileFilter.ALL) return 0
        var boost = 0
        if (carrierTokens.isNotEmpty() && matchesWordTokens(profile, carrierTokens)) boost += 2
        if (countryAliases.isNotEmpty() && matchesWordTokens(profile, countryAliases)) boost += 1
        return boost
    }

    private fun matchesFilter(
        profile: EnrichedProfile,
        filter: ProfileFilter,
        countryAliases: List<String>,
        carrierTokens: List<String>
    ): Boolean {
        val a = profile.analysis
        return when (filter) {
            ProfileFilter.ALL -> true
            ProfileFilter.MY_COUNTRY -> {
                if (countryAliases.isEmpty()) return false
                matchesWordTokens(profile, countryAliases)
            }
            ProfileFilter.SAME_CARRIER -> {
                if (carrierTokens.isEmpty()) return false
                matchesWordTokens(profile, carrierTokens)
            }
            ProfileFilter.FIVE_G -> {
                a != null && (a.has5gPolicy || a.dssEnabled || a.hasXToNr || a.hasNrcaCombos || a.hasVonrSupport)
            }
            ProfileFilter.VOWIFI -> {
                a != null && a.hasDynamicEpdg && a.vowifiConfigPresent
            }
            ProfileFilter.VOLTE -> {
                a != null && a.volteEnabled
            }
            ProfileFilter.CAP_16KHZ -> {
                a != null && !a.maxCodec.isHighBandwidth && a.maxCodec != MaxAudioCodec.UNKNOWN
            }
            ProfileFilter.EVS_HIGH -> {
                a != null && (a.maxCodec == MaxAudioCodec.EVS_SWB || a.maxCodec == MaxAudioCodec.EVS_FB)
            }
        }
    }

    private fun matchesQuery(profile: EnrichedProfile, normalizedQuery: String): Boolean {
        if (normalizedQuery.isEmpty()) return true
        return profile.searchBlob.contains(normalizedQuery)
    }

    private fun resolveCountryAliases(countryIso: String?): List<String> {
        val clean = countryIso?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return emptyList()
        return COUNTRY_ALIASES[clean] ?: listOf(clean)
    }

    private fun resolveCarrierTokens(operatorName: String?): List<String> {
        val clean = operatorName?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return emptyList()
        return clean.split(TOKEN_SPLIT_REGEX)
            .filter { it.length >= 2 && it !in IGNORED_CARRIER_TOKENS }
            .distinct()
    }

    private fun matchesWordTokens(profile: EnrichedProfile, targets: List<String>): Boolean {
        val normalizedText = profile.normalizedTokenText
        val words = profile.wordTokens
        return targets.any { target ->
            if (' ' in target) {
                (" $normalizedText ").contains(" $target ")
            } else {
                target in words
            }
        }
    }
}
