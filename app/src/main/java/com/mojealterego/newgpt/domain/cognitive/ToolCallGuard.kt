package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.agent.AgentTool
import java.net.InetAddress
import java.net.URI
import java.net.IDN
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolCallGuard @Inject constructor(
    private val policy: PolicyEngine,
    private val addressResolver: PublicAddressResolver
) {
    fun check(
        tool: AgentTool,
        approval: Boolean = false,
        trustedContext: Boolean = false
    ): PolicyDecision = policy.evaluate(tool, approval, trustedContext)

    fun validateHttpUrl(raw: String): Result<String> = runCatching {
        require(raw.length in 1..MAX_URL_CHARS) { "URL length is invalid" }
        val uri = URI(raw.trim())
        val scheme = uri.scheme?.lowercase() ?: error("Missing scheme")
        require(scheme == "https" || scheme == "http") { "Unsupported scheme" }
        require(uri.rawUserInfo == null) { "URL credentials are forbidden" }
        require(uri.port == -1 || uri.port == if (scheme == "https") 443 else 80) {
            "Non-standard ports are blocked"
        }
        val rawHost = uri.host?.lowercase() ?: error("Missing host")
        val host = rawHost.removePrefix("[").removeSuffix("]")
        require(host.isNotBlank() && host.length <= 253) { "Invalid host" }
        require(!host.endsWith(".") || host.length > 1) { "Invalid host" }
        require(host != "localhost" && !host.endsWith(".localhost") &&
            !host.endsWith(".local") && !host.endsWith(".internal") &&
            !host.endsWith(".lan") && !host.endsWith(".home.arpa")) {
            "Local host blocked"
        }

        val addressLiteral = host.contains(':') || host.all { it.isDigit() || it == '.' }
        if (addressLiteral) {
            val address = InetAddress.getByName(host)
            require(isPublicAddress(address)) { "Non-public IP address blocked" }
        } else {
            val asciiHost = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).lowercase()
            require(asciiHost.split('.').all { label ->
                label.isNotEmpty() && label.length <= 63 &&
                    label.firstOrNull()?.isLetterOrDigit() == true &&
                    label.lastOrNull()?.isLetterOrDigit() == true &&
                    label.all { it.isLetterOrDigit() || it == '-' }
            }) { "Invalid DNS hostname" }
            val addresses = addressResolver.resolve(asciiHost)
            require(addresses.isNotEmpty() && addresses.all(::isPublicAddress)) {
                "DNS resolves to a non-public address"
            }
        }
        uri.toASCIIString()
    }

    private fun isPublicAddress(address: InetAddress): Boolean {
        val bytes = address.address.map { it.toInt() and 0xff }
        if (bytes.size == 4) {
            val a = bytes[0]
            val b = bytes[1]
            val c = bytes[2]
            return when {
                a == 0 || a == 10 || a == 127 -> false
                a == 169 && b == 254 -> false
                a == 172 && b in 16..31 -> false
                a == 192 && (b == 168 || (b == 0 && c <= 2) || (b == 88 && c == 99)) -> false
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
                return isPublicAddress(InetAddress.getByAddress(bytes.takeLast(4).map { it.toByte() }.toByteArray()))
            }
            // Only globally routable unicast space (2000::/3) is accepted.
            val in2001SpecialPurpose = bytes[0] == 0x20 && bytes[1] == 0x01 &&
                (bytes[2] and 0xfe) == 0
            val isDocumentation = bytes[0] == 0x20 && bytes[1] == 0x01 &&
                bytes[2] == 0x0d && bytes[3] == 0xb8
            val isSixToFour = bytes[0] == 0x20 && bytes[1] == 0x02
            return (bytes[0] and 0xe0) == 0x20 &&
                !in2001SpecialPurpose && !isDocumentation && !isSixToFour
        }
        return false
    }

    companion object {
        private const val MAX_URL_CHARS = 2_048
    }

}
