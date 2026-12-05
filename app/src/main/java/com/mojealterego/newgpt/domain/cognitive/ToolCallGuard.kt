package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.agent.AgentTool
import java.net.InetAddress
import com.mojealterego.newgpt.domain.cognitive.PublicIpAddressPolicy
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

    private fun isPublicAddress(address: InetAddress): Boolean =
        PublicIpAddressPolicy.isPublicAddress(address)

    companion object {
        private const val MAX_URL_CHARS = 2_048
    }

}
