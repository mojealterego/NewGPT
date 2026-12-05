package com.mojealterego.newgpt.data.remote

import java.net.URI
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HuggingFaceModelServiceTest {
    @Test
    fun modelRedirectAllowsOnlyHttpsHuggingFaceAndSignedCdnHosts() {
        listOf(
            "https://huggingface.co/model/file",
            "https://cdn-lfs.huggingface.co/object?signature=abc",
            "https://cas-bridge.xethub.hf.co/xet/object",
            "https://cdn-lfs-us-1.hf.co/object"
        ).forEach { url ->
            assertTrue(url, HuggingFaceModelService.isTrustedRedirect(URI(url)))
        }
    }

    @Test
    fun modelRedirectRejectsUntrustedHostsAndTransportVariants() {
        listOf(
            "http://huggingface.co/model",
            "https://huggingface.co.evil.example/model",
            "https://evil-huggingface.co/model",
            "https://huggingface.co:8443/model",
            "https://user:pass@huggingface.co/model",
            "https://127.0.0.1/model",
            "https://localhost/model",
            "ftp://huggingface.co/model"
        ).forEach { url ->
            assertFalse(url, HuggingFaceModelService.isTrustedRedirect(URI(url)))
        }
    }
}
