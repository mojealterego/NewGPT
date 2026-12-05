package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.cognitive.PolicyEngine
import com.mojealterego.newgpt.domain.cognitive.ToolCallGuard
import com.mojealterego.newgpt.domain.cognitive.PublicAddressResolver
import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallGuardUrlTest {
    private val publicResolver = PublicAddressResolver {
        listOf(InetAddress.getByName("8.8.8.8"))
    }
    private val guard = ToolCallGuard(PolicyEngine(), publicResolver)

    @Test
    fun rejectsLoopbackPrivateLinkLocalAndReservedIpv4Targets() {
        listOf(
            "http://127.0.0.1/",
            "http://10.2.3.4/",
            "http://172.20.1.1/",
            "http://192.168.1.1/",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/",
            "http://198.18.0.1/",
            "http://203.0.113.1/",
            "http://192.0.0.9/"
        ).forEach { url ->
            assertFalse("Expected blocked: $url", guard.validateHttpUrl(url).isSuccess)
        }
    }

    @Test
    fun rejectsIpv6LoopbackUniqueLocalAndDocumentationAddresses() {
        listOf(
            "http://[::1]/",
            "http://[fc00::1]/",
            "http://[fe80::1]/",
            "http://[2001:0::1]/",
            "http://[2002:7f00:1::1]/",
            "http://[2001:db8::1]/",
            "http://[3fff::1]/",
            "http://[2001:2::1]/",
            "http://[2001:3::1]/",
            "http://[::ffff:10.0.0.1]/"
        ).forEach { url ->
            assertFalse("Expected blocked: $url", guard.validateHttpUrl(url).isSuccess)
        }
    }

    @Test
    fun rejectsDnsNamesThatResolveToPrivateOrMixedAddresses() {
        val privateResolver = PublicAddressResolver {
            listOf(InetAddress.getByName("127.0.0.1"))
        }
        val mixedResolver = PublicAddressResolver {
            listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("10.0.0.2"))
        }
        assertFalse(ToolCallGuard(PolicyEngine(), privateResolver)
            .validateHttpUrl("https://dns-fixture.invalid/").isSuccess)
        assertFalse(ToolCallGuard(PolicyEngine(), mixedResolver)
            .validateHttpUrl("https://dns-fixture.invalid/").isSuccess)
        assertTrue(guard.validateHttpUrl("https://dns-fixture.invalid/").isSuccess)
    }

    @Test
    fun acceptsPublicIpLiteralsWithoutPerformingDnsLookup() {
        assertTrue(guard.validateHttpUrl("https://8.8.8.8/dns-query").isSuccess)
        assertTrue(guard.validateHttpUrl("https://[2001:4860:4860::8888]/").isSuccess)
    }

    @Test
    fun rejectsCredentialsUnsupportedSchemesAndNonstandardPorts() {
        listOf(
            "https://user:pass@example.com/",
            "file:///etc/passwd",
            "http://example.com:8080/",
            "http://localhost./"
        ).forEach { url ->
            assertFalse("Expected blocked: $url", guard.validateHttpUrl(url).isSuccess)
        }
    }

    @Test
    fun rejectsMalformedAndOversizedUrlsWithoutNetworkAccess() {
        assertFalse(guard.validateHttpUrl("not a url").isSuccess)
        assertFalse(guard.validateHttpUrl("https://").isSuccess)
        assertFalse(guard.validateHttpUrl("https://example.com/" + "x".repeat(2_100)).isSuccess)
        assertTrue(guard.validateHttpUrl("http://127.0.0.1/").isFailure)
    }
}
