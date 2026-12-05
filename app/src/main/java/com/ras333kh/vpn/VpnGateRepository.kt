package com.ras333kh.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale

data class SourceFetchSuccess(val sourceAddress: String, val serverCount: Int)
data class SourceFetchFailure(val sourceAddress: String, val reason: String)
data class SourceFetchReport(
    val servers: List<VpnServer>,
    val successfulSources: List<SourceFetchSuccess>,
    val failedSources: List<SourceFetchFailure>
)

class VpnGateRepository {
    companion object {
        private const val USER_AGENT = "vpn-ras333kh/0.6"
        private const val CONNECT_TIMEOUT_MS = 9_000
        private const val READ_TIMEOUT_MS = 15_000
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
    }

    fun normalizeSiteAddress(input: String): String {
        var candidate = input.trim()
        require(candidate.isNotEmpty()) { "نشانی سایت خالی است." }
        if (!candidate.contains("://")) candidate = "https://$candidate"

        val uri = try { URI(candidate).normalize() } catch (_: Exception) {
            throw IllegalArgumentException("ساختار نشانی واردشده معتبر نیست.")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        require(scheme == "http" || scheme == "https") {
            "فقط نشانی‌های HTTP و HTTPS قابل قبول هستند."
        }
        require(uri.rawUserInfo.isNullOrBlank()) { "نام کاربری و رمز عبور نباید داخل نشانی قرار بگیرد." }
        require(!uri.host.isNullOrBlank()) { "نام میزبان یا IP در نشانی پیدا نشد." }
        require(uri.port == -1 || uri.port in 1..65535) { "شماره پورت نشانی معتبر نیست." }
        require(uri.rawQuery == null && uri.rawFragment == null) {
            "نشانی سایت نباید Query یا Fragment داشته باشد."
        }

        val path = uri.path.orEmpty().ifBlank { "/" }
        require(!path.endsWith("/mail.aspx", ignoreCase = true)) {
            "این صفحه فقط برای عضویت ایمیلی آدرس آینه‌هاست؛ لینک آینهٔ داخل ایمیل را وارد کن."
        }
        require(!path.endsWith("/sites.aspx", ignoreCase = true)) {
            "این صفحه فهرست آینه‌هاست، نه API سرورها؛ آدرس یکی از آینه‌ها را وارد کن."
        }
        val canonicalPath = if (path.matches(Regex("(?i)^/(en|ja|cn|zh|jp)$"))) "$path/" else path
        return URI(scheme, null, uri.host, uri.port, canonicalPath, null, null).toASCIIString()
    }

    fun buildCsvApiUrl(sourceAddress: String): String {
        val uri = URI(normalizeSiteAddress(sourceAddress))
        val path = uri.path.orEmpty().trimEnd('/')
        val languagePage = path.matches(Regex("^/(en|ja|cn|zh|jp)$", RegexOption.IGNORE_CASE))
        val feedPath = when {
            path.isBlank() || path == "/" || languagePage -> "/api/iphone/"
            path.endsWith("/api/iphone", ignoreCase = true) -> "$path/"
            path.endsWith("/api/iphone/", ignoreCase = true) -> path
            else -> path
        }
        return URI(uri.scheme, null, uri.host, uri.port, feedPath, null, null).toASCIIString()
    }

    /** Reads all approved sources, with a strict concurrency ceiling and independent failures. */
    suspend fun fetchServersFromSources(sourceAddresses: List<String>): SourceFetchReport {
        val normalizedSources = LinkedHashMap<String, String>()
        sourceAddresses.forEach { raw ->
            runCatching { normalizeSiteAddress(raw) }.getOrNull()?.let { normalizedSources.putIfAbsent(it.lowercase(Locale.ROOT), it) }
        }

        val successes = mutableListOf<SourceFetchSuccess>()
        val failures = mutableListOf<SourceFetchFailure>()
        val merged = LinkedHashMap<String, VpnServer>()
        val limit = Semaphore(4)
        val attempts = coroutineScope {
            normalizedSources.values.map { address ->
                async {
                    limit.withPermit {
                        try {
                            val result = fetchServers(address)
                            SourceAttempt(result, SourceFetchSuccess(address, result.size), null)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            SourceAttempt(
                                failure = SourceFetchFailure(
                                    address,
                                    error.localizedMessage?.takeIf { it.isNotBlank() }
                                        ?: error.javaClass.simpleName
                                )
                            )
                        }
                    }
                }
            }.awaitAll()
        }

        attempts.forEach { attempt ->
            attempt.servers.forEach { candidate ->
                val current = merged[candidate.stableKey]
                merged[candidate.stableKey] = if (current == null) candidate else betterServer(current, candidate)
            }
            attempt.success?.let(successes::add)
            attempt.failure?.let(failures::add)
        }
        return SourceFetchReport(merged.values.toList(), successes, failures)
    }

    private data class SourceAttempt(
        val servers: List<VpnServer> = emptyList(),
        val success: SourceFetchSuccess? = null,
        val failure: SourceFetchFailure? = null
    )

    private fun betterServer(first: VpnServer, second: VpnServer): VpnServer {
        val ranking = compareByDescending<VpnServer> { it.score }
            .thenBy { it.pingMs }
            .thenByDescending { it.speedBps }
        return if (ranking.compare(first, second) <= 0) first else second
    }

    /** Extracts mirror homepages such as http://HOST:PORT/en/ from copied email text. */
    fun extractMirrorAddresses(text: String): List<String> {
        val urlPattern = Regex("""(?i)https?://[^\s"'<>]+""")
        val mirrorPath = Regex("(?i)^/(?:en|ja|cn|zh|jp)?/?$")
        return urlPattern.findAll(text).mapNotNull { match ->
            val value = match.value.trim().trimEnd('.', ',', ';', ')', ']', '}', '،', '؛')
            runCatching {
                val normalized = normalizeSiteAddress(value)
                val uri = URI(normalized)
                if (uri.port !in 1..65535 || !mirrorPath.matches(uri.path.orEmpty())) null else normalized
            }.getOrNull()
        }.distinctBy { it.lowercase(Locale.ROOT) }.take(SourceAddressStore.MAX_SOURCES).toList()
    }

    /** Retrieves mirror suggestions; user confirmation is required before saving them. */
    suspend fun discoverMirrorAddressesFromOfficialDirectory(): List<String> = withContext(Dispatchers.IO) {
        val html = requestText("https://www.vpngate.net/EN/sites.aspx", "text/html,*/*")
        val found = extractMirrorAddresses(html)
        if (found.isEmpty()) throw IOException("در صفحهٔ رسمی، آدرس آینهٔ معتبر پیدا نشد.")
        found
    }

    suspend fun fetchServers(sourceAddress: String): List<VpnServer> = withContext(Dispatchers.IO) {
        val csvUrl = buildCsvApiUrl(sourceAddress)
        val body = requestText(csvUrl, "text/plain,text/csv,*/*")
        val result = parseCsv(body)
        if (result.isEmpty()) throw IOException("از این نشانی فهرست CSV معتبر دریافت نشد.")
        result
    }

    private fun requestText(address: String, accept: String): String {
        var current = URI(address).normalize()
        var redirects = 0
        while (true) {
            val connection = (current.toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", accept)
                setRequestProperty("Cache-Control", "no-cache")
            }
            var nextAddress: URI? = null
            try {
                val responseCode = connection.responseCode
                if (responseCode in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("سرور مقصد تغییر مسیر را بدون نشانی جدید اعلام کرد.")
                    val next = current.resolve(location).normalize()
                    val nextScheme = next.scheme?.lowercase(Locale.ROOT)
                    if (nextScheme !in setOf("http", "https") || next.host.isNullOrBlank() || !next.rawUserInfo.isNullOrBlank()) {
                        throw IOException("نشانی تغییر مسیرشده معتبر نیست.")
                    }
                    if (current.scheme.equals("https", true) && !nextScheme.equals("https", true)) {
                        throw IOException("تغییر مسیر ناامن از HTTPS به HTTP مسدود شد.")
                    }
                    if (next.port == 0 || next.port > 65535) throw IOException("پورت مقصد تغییر مسیر معتبر نیست.")
                    nextAddress = next
                } else {
                    if (responseCode !in 200..299) {
                        throw IOException("سرور منبع پاسخ HTTP $responseCode برگرداند.")
                    }
                    val bytes = connection.inputStream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_RESPONSE_BYTES) throw IOException("حجم پاسخ منبع از حد مجاز بیشتر است.")
                            output.write(buffer, 0, read)
                        }
                        output.toByteArray()
                    }
                    return String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
                }
            } finally {
                connection.disconnect()
            }

            redirects++
            if (redirects > 5) throw IOException("تعداد تغییر مسیرهای منبع بیش از حد مجاز است.")
            current = nextAddress ?: throw IOException("تغییر مسیر منبع کامل نشد.")
        }
    }

    internal fun parseCsv(csv: String): List<VpnServer> {
        val rows = parseCsvRecords(csv.removePrefix("\uFEFF"))
        val headerIndex = rows.indexOfFirst { row -> row.any { it.trim().trim('"').trimStart('\uFEFF').equals("IP", true) } }
        if (headerIndex < 0) return emptyList()
        val headers = rows[headerIndex].map {
            it.trim().trim('"').trimStart('\uFEFF').removePrefix("#").trim()
        }
        fun col(vararg names: String): Int = headers.indexOfFirst { header -> names.any { header.equals(it, true) } }

        val ipI = col("IP")
        val hostI = col("HostName")
        val scoreI = col("Score")
        val pingI = col("Ping")
        val speedI = col("Speed")
        val countryI = col("CountryLong")
        val codeI = col("CountryShort")
        val sessionsI = col("NumVpnSessions")
        val uptimeI = col("Uptime")
        val configI = col("OpenVPN_ConfigData_Base64")
        if (ipI < 0 || configI < 0) return emptyList()

        return rows.drop(headerIndex + 1).mapNotNull { row ->
            val ip = row.getOrNull(ipI)?.trim().orEmpty()
            val encoded = row.getOrNull(configI)?.filterNot(Char::isWhitespace).orEmpty()
            if (ip.isBlank() || encoded.isBlank()) return@mapNotNull null
            val configText = try {
                val bytes = java.util.Base64.getDecoder().decode(encoded)
                if (bytes.size > 256 * 1024) return@mapNotNull null
                String(bytes, StandardCharsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                return@mapNotNull null
            }
            val safeConfig = runCatching { VpnConfigSanitizer.sanitize(configText) }.getOrNull()
                ?: return@mapNotNull null

            VpnServer(
                hostName = row.getOrNull(hostI).orEmpty().trim(),
                ip = ip,
                score = row.getOrNull(scoreI)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                pingMs = row.getOrNull(pingI)?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: Long.MAX_VALUE,
                speedBps = row.getOrNull(speedI)?.trim()?.toLongOrNull()?.coerceAtLeast(0) ?: 0L,
                country = row.getOrNull(countryI).orEmpty().trim(),
                countryCode = row.getOrNull(codeI).orEmpty().trim(),
                sessions = row.getOrNull(sessionsI)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                uptime = row.getOrNull(uptimeI)?.trim()?.toLongOrNull()?.coerceAtLeast(0) ?: 0L,
                configOvpn = safeConfig
            )
        }.distinctBy { it.stableKey }
    }

    /** RFC-4180 style CSV reader; handles escaped quotes, CRLF and quoted line breaks. */
    private fun parseCsvRecords(csv: String): List<List<String>> {
        val records = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var index = 0

        fun finishField() {
            row.add(field.toString())
            field.setLength(0)
        }
        fun finishRecord() {
            finishField()
            if (row.any { it.isNotBlank() }) records.add(row.toList())
            row.clear()
        }

        while (index < csv.length) {
            val ch = csv[index]
            when {
                ch == '"' && quoted && index + 1 < csv.length && csv[index + 1] == '"' -> {
                    field.append('"')
                    index++
                }
                ch == '"' -> quoted = !quoted
                ch == ',' && !quoted -> finishField()
                (ch == '\n' || ch == '\r') && !quoted -> {
                    finishRecord()
                    if (ch == '\r' && index + 1 < csv.length && csv[index + 1] == '\n') index++
                }
                else -> field.append(ch)
            }
            index++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) finishRecord()
        return records
    }
}
