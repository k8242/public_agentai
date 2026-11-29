// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves the phone's local Wi-Fi / LAN IPv4 addresses for displaying the Companion Server URL.
 */
@Singleton
class LanNetworkResolver @Inject constructor() {

    private data class Candidate(
        val ip: String,
        val interfaceName: String,
        val priority: Int,
    )

    fun resolvePrimaryLanIpv4(): String =
        resolveAllLanIpv4Addresses().firstOrNull() ?: LOOPBACK_IPV4

    fun resolveAllLanIpv4Addresses(): List<String> {
        val candidates = mutableListOf<Candidate>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
            ?: return emptyList()

        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            val usable = runCatching {
                iface.isUp && !iface.isLoopback && !iface.isPointToPoint && !iface.isVirtual
            }.getOrDefault(false)
            if (!usable) continue

            val ifaceName = (iface.name ?: "").lowercase(Locale.ROOT)
            val priority = interfacePriority(ifaceName)
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val addr = addresses.nextElement()
                if (addr is Inet4Address && isSiteLocalPrivateIpv4(addr)) {
                    val hostAddress = addr.hostAddress ?: continue
                    candidates += Candidate(
                        ip = hostAddress,
                        interfaceName = ifaceName,
                        priority = priority,
                    )
                }
            }
        }

        return candidates
            .sortedWith(
                compareBy<Candidate> { it.priority }
                    .thenBy { it.interfaceName }
                    .thenBy { it.ip },
            )
            .map { it.ip }
            .distinct()
    }

    private fun interfacePriority(ifaceName: String): Int = when {
        ifaceName.startsWith("wlan") || ifaceName.startsWith("wifi") -> 0
        ifaceName.startsWith("eth") || ifaceName.startsWith("en") -> 1
        ifaceName.startsWith("ap") || ifaceName.startsWith("swlan") -> 2
        else -> 3
    }

    private fun isSiteLocalPrivateIpv4(address: Inet4Address): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isMulticastAddress) {
            return false
        }
        val bytes = address.address
        if (bytes.size != 4) return false
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        return when {
            first == 10 -> true
            first == 172 && second in 16..31 -> true
            first == 192 && second == 168 -> true
            else -> false
        }
    }

    companion object {
        const val LOOPBACK_IPV4: String = "127.0.0.1"
    }
}
