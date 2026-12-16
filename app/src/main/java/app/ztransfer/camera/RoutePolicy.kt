package app.ztransfer.camera

import java.net.Inet4Address
import java.net.InetAddress

/**
 * Rules that keep camera traffic off mobile data (pure Kotlin, unit-tested on the JVM).
 *
 * The camera is only ever reached in one of two ways:
 *  - through a socket bound to the Wi-Fi network (Network.socketFactory), or
 *  - through a local interface whose own subnet contains the camera's address, e.g. the phone's
 *    hotspot. Routes like this never leave over the mobile network.
 * When neither works, the app does not connect at all (instead of letting Android pick a route).
 */
object RoutePolicy {
    /** One IPv4 address of a local network interface. */
    class Candidate(
        val name: String,
        val address: Inet4Address,
        val prefixLength: Int,
        val up: Boolean = true,
        val loopback: Boolean = false,
    )

    private val MOBILE_PREFIXES = arrayOf(
        "rmnet", "rev_rmnet", "v4-rmnet", "ccmni", "v4-ccmni", "pdp", "seth_lte", "seth_w", "ppp",
        "wwan", "radio", "clat", "v4-", "tun", "ipsec", "ifb", "dummy", "lo",
    )

    /** Interface names used for mobile data, VPNs or internal plumbing on common Android devices. */
    fun isExcludedName(ifname: String): Boolean {
        val n = ifname.lowercase()
        for (p in MOBILE_PREFIXES) if (n.startsWith(p)) return true
        return false
    }

    /**
     * Parses a dotted IPv4 literal such as "192.168.1.1" without any DNS lookup
     * (a lookup could itself go out over mobile data). Returns null for anything else.
     */
    fun parseIpv4(s: String): Inet4Address? {
        val parts = s.trim().split('.')
        if (parts.size != 4) return null
        val b = ByteArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
            val v = p.toInt()
            if (v > 255) return null
            b[i] = v.toByte()
        }
        return InetAddress.getByAddress(b) as Inet4Address
    }

    fun toInt(a: Inet4Address): Int {
        val b = a.address
        return ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
    }

    fun inSubnet(target: Inet4Address, own: Inet4Address, prefixLength: Int): Boolean {
        if (prefixLength < 1 || prefixLength > 32) return false
        val mask = if (prefixLength == 32) -1 else (-1 shl (32 - prefixLength))
        return (toInt(target) and mask) == (toInt(own) and mask)
    }

    /**
     * Picks the local interface through which [target] is directly reachable, or null.
     * Interfaces in [excluded] (mobile/VPN interfaces reported by Android) never qualify.
     */
    fun pickLocal(candidates: List<Candidate>, target: Inet4Address, excluded: Set<String>): Candidate? {
        val t = toInt(target)
        for (c in candidates) {
            if (!c.up || c.loopback) continue
            if (c.name in excluded || isExcludedName(c.name)) continue
            // /31 and /32 are point-to-point style links, /0../7 would be nonsense here
            if (c.prefixLength < 8 || c.prefixLength > 30) continue
            if (toInt(c.address) == t) continue
            if (inSubnet(target, c.address, c.prefixLength)) return c
        }
        return null
    }
}

/** No route to the camera that is guaranteed to avoid mobile data, so the app does not connect. */
class NoCameraRouteException(val reason: Int) : java.io.IOException(
    when (reason) {
        VPN -> "A VPN would redirect the connection to the camera"
        BAD_HOST -> "Invalid camera IP address"
        else -> "No Wi-Fi connection to the camera"
    }
) {
    companion object {
        const val NO_WIFI = 1
        const val VPN = 2
        const val BAD_HOST = 3
    }
}

/** An I/O problem whose message is already written for the user (in their language). */
class LocalizedIOException(message: String) : java.io.IOException(message)
