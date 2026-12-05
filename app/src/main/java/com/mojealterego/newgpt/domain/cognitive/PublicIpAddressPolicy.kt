package com.mojealterego.newgpt.domain.cognitive

import java.net.InetAddress

/** Fail-closed address classification shared by URL admission and socket-time DNS. */
object PublicIpAddressPolicy {
    fun isPublicAddress(address: InetAddress): Boolean {
        val bytes = address.address.map { it.toInt() and 0xff }
        if (bytes.size == 4) {
            val a = bytes[0]
            val b = bytes[1]
            val c = bytes[2]
            return when {
                a == 0 || a == 10 || a == 127 -> false
                a == 169 && b == 254 -> false
                a == 172 && b in 16..31 -> false
                a == 192 && (b == 168 || (b == 0 && c <= 2 && !(c == 0 && (bytes[3] == 9 || bytes[3] == 10))) || (b == 88 && c == 99)) -> false
                a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)) -> false
                a == 203 && b == 0 && c == 113 -> false
                a == 100 && b in 64..127 -> false
                a >= 224 -> false
                else -> true
            }
        }
        if (bytes.size == 16) {
            if (address.isAnyLocalAddress || address.isLoopbackAddress ||
                address.isLinkLocalAddress || address.isSiteLocalAddress ||
                address.isMulticastAddress) return false
            val mappedV4 = bytes.take(10).all { it == 0 } && bytes[10] == 255 && bytes[11] == 255
            if (mappedV4) {
                return isPublicAddress(
                    InetAddress.getByAddress(bytes.takeLast(4).map { it.toByte() }.toByteArray())
                )
            }
            val secondHextet = (bytes[2] shl 8) or bytes[3]
            val in2001SpecialPurpose = bytes[0] == 0x20 && bytes[1] == 0x01 &&
                (bytes[2] and 0xfe) == 0
            // IANA lists globally reachable more-specific assignments inside
            // 2001::/23; keep the exception check prefix-accurate.
            val globallyReachable2001Exception = when (secondHextet) {
                0x0001 -> bytes.slice(4..14).all { it == 0 } && bytes[15] in 1..3
                0x0003 -> true // AMT: 2001:3::/32
                0x0004 -> bytes[4] == 0x01 && bytes[5] == 0x12 // AS112-v6: /48
                in 0x0020..0x002f -> true // ORCHIDv2: 2001:20::/28
                in 0x0030..0x003f -> true // Drone Remote ID: 2001:30::/28
                else -> false
            }
            val isDocumentation = bytes[0] == 0x20 && bytes[1] == 0x01 &&
                bytes[2] == 0x0d && bytes[3] == 0xb8
            // Deprecated ORCHID prefix (RFC 4843); not globally routable.
            val isOrchid = bytes[0] == 0x20 && bytes[1] == 0x01 &&
                bytes[2] == 0x00 && (bytes[3] and 0xf0) == 0x10
            val isSixToFour = bytes[0] == 0x20 && bytes[1] == 0x02
            val isFutureDocumentation = bytes[0] == 0x3f && bytes[1] == 0xff &&
                (bytes[2] and 0xf0) == 0
            return (bytes[0] and 0xe0) == 0x20 &&
                (!in2001SpecialPurpose || globallyReachable2001Exception) &&
                !isOrchid && !isDocumentation && !isSixToFour &&
                !isFutureDocumentation
        }
        return false
    }
}
