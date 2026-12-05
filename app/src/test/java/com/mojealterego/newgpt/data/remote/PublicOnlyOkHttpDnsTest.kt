package com.mojealterego.newgpt.data.remote

import com.mojealterego.newgpt.domain.cognitive.PublicAddressResolver
import java.net.InetAddress
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicOnlyOkHttpDnsTest {
    @Test
    fun returnsPublicAnswersForSocketResolution() {
        val dns = PublicOnlyOkHttpDns(
            PublicAddressResolver { listOf(InetAddress.getByName("8.8.8.8")) }
        )
        assertEquals("8.8.8.8", dns.lookup("example.test").single().hostAddress)
    }

    @Test
    fun rejectsPrivateAndMixedAnswersAtConnectionBoundary() {
        val privateDns = PublicOnlyOkHttpDns(
            PublicAddressResolver { listOf(InetAddress.getByName("127.0.0.1")) }
        )
        val mixedDns = PublicOnlyOkHttpDns(
            PublicAddressResolver {
                listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("10.0.0.4"))
            }
        )
        assertThrows(UnknownHostException::class.java) { privateDns.lookup("rebind.test") }
        assertThrows(UnknownHostException::class.java) { mixedDns.lookup("mixed.test") }
    }

    @Test
    fun socketResolverAppliesIanaPolicyToPublicExceptionsAndReservedRanges() {
        val globallyReachable = PublicOnlyOkHttpDns(
            PublicAddressResolver {
                listOf(
                    InetAddress.getByName("192.0.0.9"),
                    InetAddress.getByName("192.0.1.1"),
                    InetAddress.getByName("2001:200::1")
                )
            }
        )
        val reserved = PublicOnlyOkHttpDns(
            PublicAddressResolver {
                listOf(
                    InetAddress.getByName("192.0.0.8"),
                    InetAddress.getByName("2001:10::1")
                )
            }
        )
        assertEquals(2, globallyReachable.lookup("public-exceptions.test").size)
        assertThrows(UnknownHostException::class.java) {
            reserved.lookup("reserved-addresses.test")
        }
    }

    @Test
    fun rejectsEmptyAndResolverFailureClosed() {
        val emptyDns = PublicOnlyOkHttpDns(PublicAddressResolver { emptyList() })
        val failingDns = PublicOnlyOkHttpDns(PublicAddressResolver { throw IllegalStateException("fixture") })
        assertThrows(UnknownHostException::class.java) { emptyDns.lookup("empty.test") }
        assertThrows(UnknownHostException::class.java) { failingDns.lookup("failure.test") }
    }
}
