package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.cognitive.PolicyEngine
import com.mojealterego.newgpt.domain.cognitive.ToolCallGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallGuardUrlTest {
    private val guard = ToolCallGuard(PolicyEngine())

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
            "http://192.0.0.8/",
            "http://192.0.2.1/",
            "http://192.0.0.170/",
            "http://192.0.0.171/"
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
            "http://[2001:10::1]/",
            "http://[::ffff:10.0.0.1]/"
        ).forEach { url ->
            assertFalse("Expected blocked: $url", guard.validateHttpUrl(url).isSuccess)
        }
    }

    @Test
    fun acceptsSyntacticallyValidDnsNamesForSocketTimePolicy() {
        assertTrue(guard.validateHttpUrl("https://dns-fixture.invalid/").isSuccess)
    }
    @Test
    fun acceptsPublicIpLiteralsWithoutPerformingDnsLookup() {
        assertTrue(guard.validateHttpUrl("https://8.8.8.8/dns-query").isSuccess)
        assertTrue(guard.validateHttpUrl("https://[2001:4860:4860::8888]/").isSuccess)
    }

    @Test
    fun acceptsIanaGloballyReachableProtocolAnycastExceptions() {
        assertTrue(guard.validateHttpUrl("https://192.0.0.9/").isSuccess)
        assertTrue(guard.validateHttpUrl("https://192.0.0.10/").isSuccess)
        assertTrue(guard.validateHttpUrl("https://192.0.1.1/").isSuccess)
    }

    @Test
    fun acceptsGloballyReachableIanaIpv6ExceptionsAndAllocatedPrefixes() {
        listOf(
            "https://[2001:1::1]/",
            "https://[2001:1::2]/",
            "https://[2001:1::3]/",
            "https://[2001:3::1]/",
            "https://[2001:4:112::1]/",
            "https://[2001:20::1]/",
            "https://[2001:30::1]/",
            "https://[2001:200::1]/",
            "https://[2001:300::1]/",
            "https://[2001:1000::1]/"
        ).forEach { url ->
            assertTrue("Expected globally reachable: $url", guard.validateHttpUrl(url).isSuccess)
        }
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
