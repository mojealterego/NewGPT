package com.mojealterego.newgpt.domain.integration

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

@Serializable
data class ConnectorActionManifest(
    val id: String,
    val description: String,
    val risk: String = "READ_ONLY",
    val requiresConfirmation: Boolean = risk != "READ_ONLY",
    val inputSchema: Map<String, String> = emptyMap(),
    val outputSchema: Map<String, String> = emptyMap()
)

@Serializable
data class ConnectedAppManifest(
    val id: String,
    val name: String,
    val version: String,
    val category: String,
    val protocols: List<String>,
    val auth: List<String> = emptyList(),
    val oauthScopes: List<String> = emptyList(),
    val dataClassifications: List<String> = listOf("PUBLIC"),
    val actions: List<ConnectorActionManifest> = emptyList(),
    val webhookEvents: List<String> = emptyList(),
    val privacyPolicyUrl: String? = null,
    val providerHomepage: String? = null,
    val signature: String? = null
)

data class ManifestValidation(
    val valid: Boolean,
    val errors: List<String>
)

object ConnectedAppManifestValidator {
    private val allowedRisks = setOf("READ_ONLY", "WRITE", "SENSITIVE")
    private val allowedProtocols = FabricProtocol.entries.map { it.name }.toSet()
    private val identifierPattern = Regex("[a-z0-9][a-z0-9._-]{0,127}")
    private val schemaKeyPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val schemaValuePattern = Regex("[A-Za-z0-9][A-Za-z0-9._:/ -]{0,511}")

    fun validate(manifest: ConnectedAppManifest): ManifestValidation {
        val errors = mutableListOf<String>()
        fun error(message: String) {
            if (errors.size < MAX_VALIDATION_ERRORS) errors += message
        }

        if (!manifest.id.matches(identifierPattern)) error("Invalid connector ID.")
        if (!bounded(manifest.name, MAX_NAME_CHARS, MAX_NAME_BYTES) || manifest.name.isBlank()) {
            error("Connector name is invalid.")
        }
        if (!bounded(manifest.version, MAX_VERSION_CHARS, MAX_VERSION_BYTES) || manifest.version.isBlank()) {
            error("Connector version is invalid.")
        }
        if (!bounded(manifest.category, MAX_CATEGORY_CHARS, MAX_CATEGORY_BYTES) || manifest.category.isBlank()) {
            error("Connector category is invalid.")
        }
        if (manifest.protocols.isEmpty() || manifest.protocols.size > MAX_PROTOCOLS) {
            error("Protocol list size is invalid.")
        } else if (manifest.protocols.any { it !in allowedProtocols }) {
            error("Unsupported protocol declared.")
        }
        if (!boundedList(manifest.auth, MAX_AUTH_METHODS, MAX_ENUM_CHARS) ||
            !boundedList(manifest.dataClassifications, MAX_CLASSIFICATIONS, MAX_ENUM_CHARS)) {
            error("Authentication or data classification list is invalid.")
        }
        if (!boundedList(manifest.oauthScopes, MAX_OAUTH_SCOPES, MAX_SCOPE_CHARS)) {
            error("OAuth scope list is invalid.")
        }
        if (!boundedList(manifest.webhookEvents, MAX_WEBHOOK_EVENTS, MAX_ENUM_CHARS)) {
            error("Webhook event list is invalid.")
        }
        if (manifest.actions.size > ConnectedAppFabricPolicy.MAX_ACTIONS_PER_APP) {
            error("Connector exceeds the action limit.")
        } else {
            if (manifest.actions.map { it.id }.distinct().size != manifest.actions.size) {
                error("Connector action IDs must be unique.")
            }
            manifest.actions.forEach { action ->
                if (!action.id.matches(identifierPattern)) error("Invalid action ID.")
                if (!bounded(action.description, MAX_ACTION_DESCRIPTION_CHARS, MAX_ACTION_DESCRIPTION_BYTES) ||
                    action.description.isBlank()) error("Action description is invalid.")
                if (action.risk !in allowedRisks) error("Unsupported action risk.")
                if (action.risk != "READ_ONLY" && !action.requiresConfirmation) {
                    error("Write or sensitive action must require confirmation.")
                }
                if (!validSchema(action.inputSchema) || !validSchema(action.outputSchema)) {
                    error("Action schema exceeds its safe bounds.")
                }
            }
        }
        if (manifest.privacyPolicyUrl != null && !isTrustedHttpsUrl(manifest.privacyPolicyUrl)) {
            error("Privacy policy URL must be a valid HTTPS URL.")
        }
        if (manifest.providerHomepage != null && !isTrustedHttpsUrl(manifest.providerHomepage)) {
            error("Provider homepage must be a valid HTTPS URL.")
        }
        if (manifest.signature != null &&
            !bounded(manifest.signature, MAX_SIGNATURE_CHARS, MAX_SIGNATURE_BYTES)) {
            error("Manifest signature field exceeds its limit.")
        }
        return ManifestValidation(errors.isEmpty(), errors)
    }

    private fun validSchema(schema: Map<String, String>): Boolean {
        if (schema.size > MAX_SCHEMA_FIELDS) return false
        var totalBytes = 0L
        for ((key, value) in schema) {
            if (!key.matches(schemaKeyPattern) || !value.matches(schemaValuePattern)) return false
            val keyBytes = Utf8ByteLength.countUpTo(key, MAX_SCHEMA_BYTES.toLong()) ?: return false
            val valueBytes = Utf8ByteLength.countUpTo(value, MAX_SCHEMA_BYTES.toLong()) ?: return false
            totalBytes += keyBytes + valueBytes
            if (totalBytes > MAX_SCHEMA_BYTES) return false
        }
        return true
    }

    private fun boundedList(values: List<String>, maximumCount: Int, maximumChars: Int): Boolean =
        values.size <= maximumCount && values.distinct().size == values.size &&
            values.all { bounded(it, maximumChars, maximumChars) && it.isNotBlank() &&
                it.none(Char::isISOControl) }

    private fun bounded(value: String, maximumChars: Int, maximumBytes: Int): Boolean =
        value.length <= maximumChars && value.none(Char::isISOControl) &&
            Utf8ByteLength.countUpTo(value, maximumBytes.toLong()) != null

    private fun isTrustedHttpsUrl(raw: String): Boolean = runCatching {
        val uri = URI(raw)
        val host = uri.host?.lowercase() ?: return false
        val validDnsName = host.contains('.') && !host.endsWith('.') &&
            host.split('.').all { label ->
                label.length in 1..63 && label.first().isLetterOrDigit() &&
                    label.last().isLetterOrDigit() &&
                    label.all { it.isLetterOrDigit() || it == '-' }
            }
        uri.scheme.equals("https", true) && uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port == 443) && validDnsName
    }.getOrDefault(false)

    const val MAX_VALIDATION_ERRORS = 32
    const val MAX_NAME_CHARS = 256
    const val MAX_NAME_BYTES = 512
    const val MAX_VERSION_CHARS = 64
    const val MAX_VERSION_BYTES = 128
    const val MAX_CATEGORY_CHARS = 64
    const val MAX_CATEGORY_BYTES = 128
    const val MAX_PROTOCOLS = 8
    const val MAX_AUTH_METHODS = 16
    const val MAX_CLASSIFICATIONS = 32
    const val MAX_ENUM_CHARS = 64
    const val MAX_OAUTH_SCOPES = 64
    const val MAX_SCOPE_CHARS = 256
    const val MAX_WEBHOOK_EVENTS = 64
    const val MAX_ACTION_DESCRIPTION_CHARS = 2_048
    const val MAX_ACTION_DESCRIPTION_BYTES = 4_096
    const val MAX_SCHEMA_FIELDS = 64
    const val MAX_SCHEMA_BYTES = 16 * 1024
    const val MAX_SIGNATURE_CHARS = 4_096
    const val MAX_SIGNATURE_BYTES = 8 * 1024
}

object ConnectedAppManifestCodec {
    private val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
    }

    fun encode(manifest: ConnectedAppManifest): String {
        val validation = ConnectedAppManifestValidator.validate(manifest)
        require(validation.valid) { validation.errors.joinToString("; ") }
        val encoded = json.encodeToString(manifest)
        require(Utf8ByteLength.countUpTo(encoded, MAX_MANIFEST_BYTES.toLong()) != null) {
            "Manifest exceeds the serialized byte limit."
        }
        return encoded
    }

    fun decode(raw: String): ConnectedAppManifest {
        require(Utf8ByteLength.countUpTo(raw, MAX_MANIFEST_BYTES.toLong()) != null) {
            "Manifest input exceeds the byte limit or is malformed."
        }
        val manifest = json.decodeFromString<ConnectedAppManifest>(raw)
        val validation = ConnectedAppManifestValidator.validate(manifest)
        require(validation.valid) { validation.errors.joinToString("; ") }
        return manifest
    }

    const val MAX_MANIFEST_BYTES = 256 * 1024
}

class ConnectedAppManifestRegistry(
    private val maxEntries: Int = ConnectedAppFabricPolicy.TARGET_CATALOG_CAPACITY
) {
    private val manifests = LinkedHashMap<String, ConnectedAppManifest>()

    init {
        require(maxEntries in 1..ConnectedAppFabricPolicy.TARGET_CATALOG_CAPACITY) {
            "Connected app registry capacity is invalid."
        }
    }

    @Synchronized
    fun register(manifest: ConnectedAppManifest) {
        val validation = ConnectedAppManifestValidator.validate(manifest)
        require(validation.valid) { validation.errors.joinToString("; ") }
        require(manifests.containsKey(manifest.id) || manifests.size < maxEntries) {
            "Connected App Fabric capacity reached"
        }
        manifests[manifest.id] = manifest
    }

    @Synchronized
    fun remove(id: String): Boolean = manifests.remove(id) != null

    @Synchronized
    fun find(id: String): ConnectedAppManifest? = manifests[id]

    @Synchronized
    fun search(query: String): List<ConnectedAppManifest> {
        require(query.length <= MAX_SEARCH_QUERY_CHARS &&
            Utf8ByteLength.countUpTo(query, MAX_SEARCH_QUERY_CHARS.toLong()) != null) {
            "Connected app search query exceeds its limit."
        }
        if (query.isBlank()) return manifests.values.take(ConnectedAppFabricPolicy.MAX_SEARCH_RESULTS)
        return manifests.values
            .filter {
                it.id.contains(query, true) ||
                    it.name.contains(query, true) ||
                    it.category.contains(query, true) ||
                    it.actions.any { action -> action.id.contains(query, true) || action.description.contains(query, true) }
            }
            .take(ConnectedAppFabricPolicy.MAX_SEARCH_RESULTS)
    }

    @Synchronized
    fun size(): Int = manifests.size

    companion object {
        const val MAX_SEARCH_QUERY_CHARS = 256
    }
}
