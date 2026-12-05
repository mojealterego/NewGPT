package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mojealterego.newgpt.domain.agent.AgentDefinition
import com.mojealterego.newgpt.domain.agent.AgentGraphValidator
import com.mojealterego.newgpt.domain.agent.AgentRepository
import com.mojealterego.newgpt.domain.agent.defaultAgents
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.agentDataStore by preferencesDataStore(name = "newgpt_agents")

class AgentStorePersistenceException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

@Singleton
class AgentStore @Inject constructor(@ApplicationContext private val context: Context) : AgentRepository {
    private val definitionsKey = stringPreferencesKey("definitions")
    private val initializedKey = booleanPreferencesKey("initialized")
    private val json = Json { ignoreUnknownKeys = true }

    override val agents: Flow<List<AgentDefinition>> = context.agentDataStore.data.map { prefs ->
        if (prefs[initializedKey] != true) defaultAgents()
        else decode(prefs[definitionsKey])
    }

    override suspend fun get(id: String): AgentDefinition? =
        agents.first().firstOrNull { it.id == id }

    override suspend fun upsert(agent: AgentDefinition) {
        context.agentDataStore.edit { prefs ->
            val current = if (prefs[initializedKey] == true) decode(prefs[definitionsKey]) else defaultAgents()
            val candidate = current.filterNot { it.id == agent.id } + agent
            validateForPersistence(candidate)
            prefs[definitionsKey] = encode(candidate)
            prefs[initializedKey] = true
        }
    }

    override suspend fun delete(id: String) {
        context.agentDataStore.edit { prefs ->
            val current = if (prefs[initializedKey] == true) decode(prefs[definitionsKey]) else defaultAgents()
            val candidate = current.filterNot { it.id == id }.map { agent ->
                if (id in agent.handoffs) agent.copy(handoffs = agent.handoffs.filterNot { it == id })
                else agent
            }
            validateForPersistence(candidate)
            prefs[definitionsKey] = encode(candidate)
            prefs[initializedKey] = true
        }
    }

    override suspend fun resetToDefaults() {
        context.agentDataStore.edit { prefs ->
            val defaults = defaultAgents()
            validateForPersistence(defaults)
            prefs[definitionsKey] = encode(defaults)
            prefs[initializedKey] = true
        }
    }

    private fun validateForPersistence(value: List<AgentDefinition>) {
        require(value.size <= MAX_STORED_AGENTS) {
            "Agent registry exceeds the persistence limit of $MAX_STORED_AGENTS."
        }
        val result = AgentGraphValidator.validateGraph(value)
        require(result.valid) { "Agent registry failed validation: " + result.errors.take(8).joinToString(" ") }
    }

    private fun encode(value: List<AgentDefinition>): String {
        val encoded = json.encodeToString(ListSerializer(AgentDefinition.serializer()), value)
        require(Utf8ByteLength.countUpTo(encoded, MAX_SERIALIZED_BYTES.toLong()) != null) {
            "Agent registry exceeds its serialized size limit."
        }
        return encoded
    }

    private fun decode(value: String?): List<AgentDefinition> {
        require(value != null) { "Initialized agent registry has no persisted definitions." }
        require(Utf8ByteLength.countUpTo(value, MAX_SERIALIZED_BYTES.toLong()) != null) {
            "Persisted agent registry exceeds its size limit."
        }
        val decoded = try {
            json.decodeFromString(ListSerializer(AgentDefinition.serializer()), value)
        } catch (failure: Exception) {
            throw AgentStorePersistenceException("Persisted agent registry is unreadable; data was preserved.", failure)
        }
        val validation = AgentGraphValidator.validateGraph(decoded)
        if (!validation.valid) {
            throw AgentStorePersistenceException(
                "Persisted agent registry violates its domain contract; data was preserved."
            )
        }
        return decoded
    }

    companion object {
        const val MAX_STORED_AGENTS = 256
        const val MAX_SERIALIZED_BYTES = 2 * 1024 * 1024
    }
}
