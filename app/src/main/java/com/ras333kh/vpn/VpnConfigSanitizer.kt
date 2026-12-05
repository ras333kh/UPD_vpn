package com.ras333kh.vpn

import java.util.Locale

/**
 * Validates and normalizes VPN Gate inline OpenVPN configurations before they cross
 * the external OpenVPN AIDL boundary.
 *
 * The source is public and may be reached through an HTTP mirror, so directives that
 * load files, execute local programs, or expose the management interface are rejected.
 * Inline certificates remain inline, as required by OpenVPN's remote API.
 */
object VpnConfigSanitizer {
    private const val MAX_CONFIG_CHARS = 256 * 1024

    private val dangerousDirectives = setOf(
        "up", "down", "route-up", "route-pre-down", "ipchange", "tls-verify",
        "auth-user-pass-verify", "client-connect", "client-disconnect", "learn-address",
        "plugin", "config", "management", "daemon", "cd", "log", "log-append",
        "status", "writepid", "script-security", "askpass", "dhcp-release", "iproute"
    )

    private val externalFileDirectives = setOf(
        "ca", "cert", "key", "pkcs12", "tls-auth", "tls-crypt", "tls-crypt-v2",
        "crl-verify", "dh", "secret", "extra-certs"
    )

    private val allowedInlineBlocks = setOf(
        "ca", "cert", "key", "pkcs12", "tls-auth", "tls-crypt", "tls-crypt-v2",
        "crl-verify", "dh", "secret", "extra-certs", "auth-user-pass"
    )

    private val remotePattern = Regex(
        "(?im)^[\\t ]*remote[\\t ]+([^\\s#;]+)[\\t ]+(\\d{1,5})(?:[\\t ]+([^\\s#;]+))?(?:[\\t ]*[#;].*)?$"
    )

    /** Returns a safe inline config, or throws IllegalArgumentException with a Persian explanation. */
    fun sanitize(configText: String): String {
        require(configText.isNotBlank()) { "متن کانفیگ خالی است." }
        require(configText.length <= MAX_CONFIG_CHARS) { "حجم کانفیگ غیرعادی است و برای امنیت پذیرفته نشد." }
        require('\u0000' !in configText) { "کانفیگ شامل نویسهٔ نامعتبر است." }

        val normalized = configText.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        require(Regex("(?im)^[\\t ]*client[\\t ]*(?:[#;].*)?$").containsMatchIn(normalized)) {
            "دستور client پیدا نشد."
        }

        val remotes = remotePattern.findAll(normalized).toList()
        require(remotes.isNotEmpty()) { "آدرس و پورت سرور پیدا نشد." }
        require(remotes.all { it.groupValues[2].toIntOrNull() in 1..65535 }) {
            "پورت یکی از سرورها معتبر نیست."
        }

        validateInlineBlocksAndDirectives(normalized)
        val caBlock = Regex("(?is)<ca>\\s*(.*?)\\s*</ca>").find(normalized)?.groupValues?.get(1).orEmpty()
        require(
            caBlock.contains("-----BEGIN CERTIFICATE-----") &&
                caBlock.contains("-----END CERTIFICATE-----")
        ) { "گواهی CA معتبر و داخلی در کانفیگ وجود ندارد." }

        val safeLines = normalized.lineSequence()
            .filterNot { line ->
                val trimmed = line.trimStart()
                trimmed.startsWith("#") || trimmed.startsWith(";")
            }
            .toList()
        var safe = safeLines.joinToString("\n").trim() + "\n"

        // VPN Gate normally uses `auth-user-pass` without credentials. The OpenVPN
        // remote API requires all referenced files/credentials to be embedded.
        val plainAuth = Regex(
            "(?im)^[\\t ]*auth-user-pass(?:[\\t ]+[^\\r\\n\\t ;#]+)?[\\t ]*(?:[;#].*)?$"
        )
        val hasInlineAuth = Regex("(?is)<auth-user-pass>.*?</auth-user-pass>").containsMatchIn(safe)
        if (hasInlineAuth) {
            // Drop any duplicate file-based directive; the inline credential block wins.
            safe = plainAuth.replace(safe, "")
        } else if (plainAuth.containsMatchIn(safe)) {
            safe = plainAuth.replaceFirst(safe, "<auth-user-pass>\nvpn\nvpn\n</auth-user-pass>")
        }

        return safe
    }

    private fun validateInlineBlocksAndDirectives(config: String) {
        var currentBlock: String? = null
        val openTag = Regex("(?i)^[\\t ]*<([a-z0-9-]+)>[\\t ]*$")
        val closeTag = Regex("(?i)^[\\t ]*</([a-z0-9-]+)>[\\t ]*$")

        config.lineSequence().forEachIndexed { lineNumber, line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) return@forEachIndexed

            val open = openTag.matchEntire(trimmed)
            val close = closeTag.matchEntire(trimmed)
            if (open != null) {
                require(currentBlock == null) { "بلوک‌های داخلی کانفیگ تو در تو هستند (خط ${lineNumber + 1})." }
                val block = open.groupValues[1].lowercase(Locale.ROOT)
                require(block in allowedInlineBlocks) { "بلوک داخلی ناشناخته در کانفیگ وجود دارد (خط ${lineNumber + 1})." }
                currentBlock = block
                return@forEachIndexed
            }
            if (close != null) {
                val closing = close.groupValues[1].lowercase(Locale.ROOT)
                require(currentBlock == closing) { "پایان بلوک داخلی با آغاز آن سازگار نیست (خط ${lineNumber + 1})." }
                currentBlock = null
                return@forEachIndexed
            }
            if (currentBlock != null) return@forEachIndexed

            val directive = trimmed.substringBefore(Regex("\\s|[;#]").find(trimmed)?.value ?: "\u0000")
                .lowercase(Locale.ROOT)
            require(directive !in dangerousDirectives) {
                "کانفیگ شامل دستور محلی/اجرایی غیرمجاز «$directive» است."
            }
            if (directive in externalFileDirectives) {
                throw IllegalArgumentException("فایل خارجی «$directive» مجاز نیست؛ داده‌ها باید داخل خود کانفیگ باشند.")
            }
        }
        require(currentBlock == null) { "یکی از بلوک‌های داخلی کانفیگ بسته نشده است." }
    }

    fun firstRemoteEndpoint(config: String): String? {
        val match = remotePattern.find(config) ?: return null
        val host = match.groupValues[1].lowercase(Locale.ROOT)
        val port = match.groupValues[2]
        val protocol = match.groupValues.getOrNull(3).orEmpty().lowercase(Locale.ROOT)
        return "$host:$port:$protocol"
    }
}
