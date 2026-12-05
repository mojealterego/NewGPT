package com.mojealterego.newgpt.data.remote

import com.mojealterego.newgpt.domain.cognitive.PublicAddressResolver
import com.mojealterego.newgpt.domain.cognitive.PublicIpAddressPolicy
import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Re-checks DNS answers at socket connection time, closing the validate-then-resolve
 * SSRF rebinding gap. A mixed public/private answer set is rejected in full.
 */
@Singleton
class PublicOnlyOkHttpDns @Inject constructor(
    private val addressResolver: PublicAddressResolver
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = try {
            addressResolver.resolve(hostname)
        } catch (failure: Exception) {
            throw UnknownHostException("DNS resolution failed for outbound request.").also {
                it.initCause(failure)
            }
        }
        if (addresses.isEmpty() || addresses.any { !PublicIpAddressPolicy.isPublicAddress(it) }) {
            throw UnknownHostException("Outbound hostname resolved to a non-public address.")
        }
        return addresses
    }
}
