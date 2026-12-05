package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppPreferencesStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun migratesLegacyCreativeCredentialsAndRemovesPlaintextKeys() {
        val legacy = context.getSharedPreferences("newgpt_ui_preferences", Context.MODE_PRIVATE)
        legacy.edit()
            .putString("eleven_key", "legacy-eleven-token")
            .putString("xai_key", "legacy-xai-token")
            .commit()

        val secure = SecureSettings(context)
        val store = AppPreferencesStore(context, secure)

        assertEquals("legacy-eleven-token", secure.creativeCredentials.value.elevenLabsKey)
        assertEquals("legacy-xai-token", secure.creativeCredentials.value.xaiKey)
        assertFalse(legacy.contains("eleven_key"))
        assertFalse(legacy.contains("xai_key"))
        assertEquals("legacy-eleven-token", store.preferences.value.elevenLabsKey)
    }

    @Test
    fun partialLegacyMigrationPreservesOtherEncryptedCredential() {
        val secure = SecureSettings(context)
        secure.updateCreativeCredentials("existing-eleven", "existing-xai")
        context.getSharedPreferences("newgpt_ui_preferences", Context.MODE_PRIVATE)
            .edit().putString("eleven_key", "legacy-eleven").remove("xai_key").commit()

        AppPreferencesStore(context, secure)

        assertEquals("legacy-eleven", secure.creativeCredentials.value.elevenLabsKey)
        assertEquals("existing-xai", secure.creativeCredentials.value.xaiKey)
    }

    @Test
    fun updatePublishesNormalizedBoundsAndNeverPersistsSecretsInPlainPreferences() {
        val secure = SecureSettings(context)
        val store = AppPreferencesStore(context, secure)
        store.update(
            AppPreferences(
                language = "de",
                ragTopK = Int.MAX_VALUE,
                memoryTopK = -100,
                temperature = Float.NaN,
                topP = Float.POSITIVE_INFINITY,
                maxTokens = Int.MAX_VALUE,
                elevenLabsKey = "encrypted-eleven",
                xaiKey = "encrypted-xai"
            )
        )

        val normalized = store.preferences.value
        assertEquals("de", normalized.language)
        assertEquals(12, normalized.ragTopK)
        assertEquals(1, normalized.memoryTopK)
        assertEquals(0.7f, normalized.temperature, 0.0001f)
        assertEquals(0.9f, normalized.topP, 0.0001f)
        assertEquals(8192, normalized.maxTokens)
        val plain = context.getSharedPreferences("newgpt_ui_preferences", Context.MODE_PRIVATE)
        assertFalse(plain.contains("eleven_key"))
        assertFalse(plain.contains("xai_key"))
        assertTrue(secure.creativeCredentials.value.elevenLabsKey == "encrypted-eleven")
        assertTrue(secure.creativeCredentials.value.xaiKey == "encrypted-xai")
    }
}
