package com.mojealterego.newgpt.data.local

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecureSettingsWorkspaceMcpTest {
    @Test
    fun workspaceMcpBearerTokenPersistsAcrossInstances() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = SecureSettings(context)
        first.updateWorkspaceMcpAccessToken("header.payload.signature")
        val second = SecureSettings(context)
        assertEquals("header.payload.signature", second.workspaceMcpAccessToken.value)
        second.updateWorkspaceMcpAccessToken("")
        assertEquals("", SecureSettings(context).workspaceMcpAccessToken.value)
    }

    @Test
    fun workspaceMcpBearerTokenRejectsHeaderInjectionAndOversizedValues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SecureSettings(context)
        assertThrows(IllegalArgumentException::class.java) {
            settings.updateWorkspaceMcpAccessToken("token\r\nAuthorization: Bearer forged")
        }
        assertThrows(IllegalArgumentException::class.java) {
            settings.updateWorkspaceMcpAccessToken("x".repeat(SecureSettings.MAX_MCP_TOKEN_CHARS + 1))
        }
    }
}
