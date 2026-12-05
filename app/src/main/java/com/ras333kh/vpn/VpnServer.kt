package com.ras333kh.vpn

data class VpnServer(
    val hostName: String,
    val ip: String,
    val score: Int,
    val pingMs: Long,
    val speedBps: Long,
    val country: String,
    val countryCode: String,
    val sessions: Int,
    val uptime: Long,
    val configOvpn: String
) {
    /** Stable identity across multiple mirrors; IP alone can hide different OpenVPN ports. */
    val stableKey: String
        get() = "$ip|${VpnConfigSanitizer.firstRemoteEndpoint(configOvpn) ?: "unknown"}"
}
