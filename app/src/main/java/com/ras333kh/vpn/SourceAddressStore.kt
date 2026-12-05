package com.ras333kh.vpn

import android.content.SharedPreferences
import java.util.LinkedHashSet

/** Stores user-approved VPN Gate mirror addresses. */
object SourceAddressStore {
    const val SOURCE_URLS_KEY = "approved_source_site_urls"
    const val MAX_SOURCES = 10

    fun getPrimarySource(preferences: SharedPreferences): String =
        preferences.getString(AppSettings.SOURCE_URL_KEY, AppSettings.DEFAULT_SOURCE_URL)
            ?: AppSettings.DEFAULT_SOURCE_URL

    fun getApprovedSources(
        preferences: SharedPreferences,
        repository: VpnGateRepository
    ): List<String> {
        val result = LinkedHashSet<String>()
        fun add(raw: String?) {
            if (raw.isNullOrBlank()) return
            runCatching { repository.normalizeSiteAddress(raw) }.getOrNull()?.let(result::add)
        }
        add(getPrimarySource(preferences))
        preferences.getStringSet(SOURCE_URLS_KEY, emptySet())?.forEach(::add)
        if (result.isEmpty()) add(AppSettings.DEFAULT_SOURCE_URL)
        return result.toList()
    }

    fun addAndSelectSource(
        preferences: SharedPreferences,
        repository: VpnGateRepository,
        address: String
    ): Pair<String, List<String>> {
        val normalized = repository.normalizeSiteAddress(address)
        val current = getApprovedSources(preferences, repository)
        val exists = current.any { it.equals(normalized, ignoreCase = true) }
        require(exists || current.size < MAX_SOURCES) {
            "حداکثر $MAX_SOURCES منبع قابل ذخیره است. ابتدا یکی از منابع قبلی را حذف کن."
        }
        val updated = buildList {
            add(normalized)
            current.filterNot { it.equals(normalized, ignoreCase = true) }.forEach(::add)
        }
        preferences.edit()
            .putString(AppSettings.SOURCE_URL_KEY, normalized)
            .putStringSet(SOURCE_URLS_KEY, LinkedHashSet(updated))
            .apply()
        return normalized to updated
    }

    fun selectSource(
        preferences: SharedPreferences,
        repository: VpnGateRepository,
        address: String
    ) {
        val normalized = repository.normalizeSiteAddress(address)
        val current = getApprovedSources(preferences, repository)
        require(current.any { it.equals(normalized, ignoreCase = true) }) {
            "این نشانی هنوز در فهرست منابع تأییدشده نیست."
        }
        preferences.edit()
            .putString(AppSettings.SOURCE_URL_KEY, normalized)
            .putStringSet(SOURCE_URLS_KEY, LinkedHashSet(current))
            .apply()
    }

    fun removeSource(
        preferences: SharedPreferences,
        repository: VpnGateRepository,
        address: String
    ): List<String> {
        val normalized = repository.normalizeSiteAddress(address)
        val current = getApprovedSources(preferences, repository)
        require(current.size > 1) { "حداقل یک منبع باید در فهرست باقی بماند." }
        val updated = current.filterNot { it.equals(normalized, ignoreCase = true) }
        require(updated.size < current.size) { "منبع موردنظر پیدا نشد." }
        val primary = repository.normalizeSiteAddress(getPrimarySource(preferences))
        val newPrimary = if (primary.equals(normalized, ignoreCase = true)) updated.first() else primary
        preferences.edit()
            .putString(AppSettings.SOURCE_URL_KEY, newPrimary)
            .putStringSet(SOURCE_URLS_KEY, LinkedHashSet(updated))
            .apply()
        return updated
    }
}
