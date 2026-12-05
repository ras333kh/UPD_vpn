package com.ras333kh.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnConfigSanitizerTest {
    private val validConfig = """
        client
        dev tun
        proto tcp-client
        remote 192.0.2.15 443 tcp
        resolv-retry infinite
        nobind
        persist-key
        persist-tun
        auth-user-pass
        remote-cert-tls server
        <ca>
        -----BEGIN CERTIFICATE-----
        TESTCERTIFICATE
        -----END CERTIFICATE-----
        </ca>
    """.trimIndent()

    @Test
    fun `valid vpn gate config is accepted and auth credentials are inlined`() {
        val result = VpnConfigSanitizer.sanitize(validConfig)
        assertTrue(result.contains("<ca>"))
        assertTrue(result.contains("<auth-user-pass>\nvpn\nvpn\n</auth-user-pass>"))
        assertFalse(result.contains("\nauth-user-pass\n"))
    }

    @Test
    fun `local executable directives are rejected`() {
        val result = runCatching { VpnConfigSanitizer.sanitize(validConfig + "\nup /data/local/tmp/run.sh\n") }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("غیرمجاز"))
    }

    @Test
    fun `file based auth user pass is replaced with inline credentials`() {
        val source = validConfig.replace("auth-user-pass", "auth-user-pass /tmp/credentials.txt")
        val result = VpnConfigSanitizer.sanitize(source)
        assertTrue(result.contains("<auth-user-pass>\nvpn\nvpn\n</auth-user-pass>"))
        assertFalse(result.contains("/tmp/credentials.txt"))
    }

    @Test
    fun `external certificate paths are rejected`() {
        val config = validConfig.replace("<ca>\n-----BEGIN CERTIFICATE-----\nTESTCERTIFICATE\n-----END CERTIFICATE-----\n</ca>", "ca /sdcard/ca.pem")
        assertTrue(runCatching { VpnConfigSanitizer.sanitize(config) }.isFailure)
    }

    @Test
    fun `malformed inline block is rejected`() {
        val config = validConfig.replace("</ca>", "")
        assertTrue(runCatching { VpnConfigSanitizer.sanitize(config) }.isFailure)
    }

    @Test
    fun `remote endpoint identity contains host port and protocol`() {
        assertEquals("192.0.2.15:443:tcp", VpnConfigSanitizer.firstRemoteEndpoint(validConfig))
    }
}
