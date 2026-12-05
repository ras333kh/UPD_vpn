package com.ras333kh.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class VpnGateRepositoryTest {
    private val config = """
        client
        dev tun
        proto tcp-client
        remote 198.51.100.10 443 tcp
        nobind
        persist-key
        persist-tun
        <ca>
        -----BEGIN CERTIFICATE-----
        TESTCERTIFICATE
        -----END CERTIFICATE-----
        </ca>
    """.trimIndent()

    private fun encodedConfig(): String = Base64.getEncoder().encodeToString(config.toByteArray(StandardCharsets.UTF_8))

    @Test
    fun `normalizes a vpn gate language URL and builds API path`() {
        val repository = VpnGateRepository()
        assertEquals("https://www.vpngate.net/en/", repository.normalizeSiteAddress("www.vpngate.net/en"))
        assertEquals("https://www.vpngate.net/api/iphone/", repository.buildCsvApiUrl("https://www.vpngate.net/en/"))
    }

    @Test
    fun `rejects mail subscription page as server source`() {
        val repository = VpnGateRepository()
        assertTrue(runCatching { repository.normalizeSiteAddress("https://www.vpngate.net/en/mail.aspx") }.isFailure)
    }

    @Test
    fun `extracts only mirror homepage links with explicit ports`() {
        val repository = VpnGateRepository()
        val text = "Mirror: http://mirror.example:8080/en/\nSubscription: https://www.vpngate.net/en/mail.aspx"
        assertEquals(listOf("http://mirror.example:8080/en/"), repository.extractMirrorAddresses(text))
    }

    @Test
    fun `parses reordered csv columns and quoted commas`() {
        val repository = VpnGateRepository()
        val csv = """OpenVPN_ConfigData_Base64,IP,CountryLong,Score,Ping,Speed,#HostName,CountryShort,NumVpnSessions,Uptime
"${encodedConfig()}",198.51.100.10,"United States, West",1500,40,8000000,host-a,US,8,10000
"""
        val result = repository.parseCsv(csv)
        assertEquals(1, result.size)
        assertEquals("198.51.100.10", result.single().ip)
        assertEquals("United States, West", result.single().country)
        assertEquals(1500, result.single().score)
        assertTrue(result.single().configOvpn.contains("client"))
    }

    @Test
    fun `invalid base64 and unsafe configs are ignored`() {
        val repository = VpnGateRepository()
        val unsafe = (config + "\nup /tmp/hook.sh\n").toByteArray(StandardCharsets.UTF_8)
        val unsafeEncoded = Base64.getEncoder().encodeToString(unsafe)
        val csv = "IP,OpenVPN_ConfigData_Base64\n198.51.100.10,not-base64\n198.51.100.11,$unsafeEncoded\n"
        assertTrue(repository.parseCsv(csv).isEmpty())
    }

    @Test
    fun `same ip with different remote ports is not collapsed`() {
        val repository = VpnGateRepository()
        val secondConfig = config.replace("198.51.100.10 443", "198.51.100.10 1194")
        val csv = """IP,HostName,OpenVPN_ConfigData_Base64
198.51.100.10,host-a,${encodedConfig()}
198.51.100.10,host-a-udp,${Base64.getEncoder().encodeToString(secondConfig.toByteArray(StandardCharsets.UTF_8))}
"""
        val result = repository.parseCsv(csv)
        assertEquals(2, result.size)
        assertEquals(setOf("198.51.100.10:443:tcp", "198.51.100.10:1194:tcp"), result.mapNotNull {
            VpnConfigSanitizer.firstRemoteEndpoint(it.configOvpn)
        }.toSet())
    }

    @Test
    fun `csv parser supports quoted newlines`() {
        val repository = VpnGateRepository()
        val csv = """IP,HostName,OpenVPN_ConfigData_Base64
198.51.100.10,"node, west
rack 2",${encodedConfig()}
"""
        val result = repository.parseCsv(csv)
        assertEquals(1, result.size)
        assertEquals("node, west\nrack 2", result.single().hostName)
    }
}
