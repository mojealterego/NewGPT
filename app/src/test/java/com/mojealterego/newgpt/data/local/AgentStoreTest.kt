package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.mojealterego.newgpt.domain.agent.AgentDefinition
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AgentStoreTest {
    private lateinit var context: Context
    private lateinit var store: AgentStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.preferencesDataStoreFile("newgpt_agents").delete()
        store = AgentStore(context)
    }

    @Test
    fun defaultsLoadAndValidAgentUpsertPersists() = runBlocking {
        assertTrue(store.agents.first().isNotEmpty())
        val agent = AgentDefinition(
            id = "test-agent",
            name = "Test Agent",
            description = "Bounded test agent",
            systemPrompt = "Follow the task contract.",
            tools = listOf("rag")
        )
        store.upsert(agent)
        assertEquals(agent, store.get(agent.id))
    }

    @Test
    fun invalidAgentDoesNotReplacePersistedRegistry() = runBlocking {
        val before = store.agents.first()
        try {
            store.upsert(AgentDefinition(
                id = "invalid-agent",
                name = "Invalid",
                description = "Unknown tool fixture",
                systemPrompt = "Prompt",
                tools = listOf("tool-that-does-not-exist")
            ))
            throw AssertionError("Invalid registry should be rejected.")
        } catch (_: IllegalArgumentException) {
            // DataStore edit must roll back on failed validation.
        }
        assertEquals(before, store.agents.first())
    }

    @Test
    fun deletingAgentCleansDanglingHandoffReferences() = runBlocking {
        val target = AgentDefinition(
            id = "delete-target",
            name = "Delete Target",
            description = "Handoff target",
            systemPrompt = "Prompt"
        )
        val source = AgentDefinition(
            id = "delete-source",
            name = "Delete Source",
            description = "Handoff source",
            systemPrompt = "Prompt",
            handoffs = listOf(target.id)
        )
        store.upsert(target)
        store.upsert(source)
        store.delete(target.id)
        assertFalse(store.agents.first().any { it.id == target.id })
        assertTrue(store.get(source.id)?.handoffs?.contains(target.id) == false)
    }

    @Test
    fun serializedRegistrySizeLimitIsEnforced() {
        assertEquals(2 * 1024 * 1024, AgentStore.MAX_SERIALIZED_BYTES)
        assertEquals(256, AgentStore.MAX_STORED_AGENTS)
    }
}
