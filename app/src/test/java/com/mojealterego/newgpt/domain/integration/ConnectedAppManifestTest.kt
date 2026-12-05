package com.mojealterego.newgpt.domain.integration

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectedAppManifestTest {
    @Test
    fun acceptsReadOnlyManifest() {
        val manifest = ConnectedAppManifest(
            id = "example-reader",
            name = "Example Reader",
            version = "1.0.0",
            category = "Authors",
            protocols = listOf(FabricProtocol.REST.name),
            actions = listOf(
                ConnectorActionManifest(
                    id = "search",
                    description = "Search content",
                    risk = "READ_ONLY"
                )
            )
        )
        assertTrue(ConnectedAppManifestValidator.validate(manifest).valid)
    }

    @Test
    fun rejectsWriteActionWithoutConfirmation() {
        val manifest = ConnectedAppManifest(
            id = "unsafe-writer",
            name = "Unsafe Writer",
            version = "1.0.0",
            category = "Authors",
            protocols = listOf(FabricProtocol.REST.name),
            actions = listOf(
                ConnectorActionManifest(
                    id = "publish",
                    description = "Publish content",
                    risk = "WRITE",
                    requiresConfirmation = false
                )
            )
        )
        assertFalse(ConnectedAppManifestValidator.validate(manifest).valid)
    }

    @Test
    fun codecRoundTripsBoundedManifestAndRejectsOversizedInput() {
        val manifest = ConnectedAppManifest(
            id = "safe-reader",
            name = "Safe Reader",
            version = "1.0",
            category = "documents",
            protocols = listOf(FabricProtocol.REST.name)
        )
        assertTrue(ConnectedAppManifestCodec.decode(ConnectedAppManifestCodec.encode(manifest)) == manifest)
        assertFalse(
            runCatching { ConnectedAppManifestCodec.decode("x".repeat(ConnectedAppManifestCodec.MAX_MANIFEST_BYTES + 1)) }
                .isSuccess
        )
    }

    @Test
    fun rejectsOversizedActionSchemaAndUntrustedPolicyUrl() {
        val oversizedSchema = ConnectedAppManifest(
            id = "schema-reader",
            name = "Schema Reader",
            version = "1.0",
            category = "documents",
            protocols = listOf(FabricProtocol.REST.name),
            actions = listOf(
                ConnectorActionManifest(
                    id = "read",
                    description = "Read data",
                    inputSchema = (0..ConnectedAppManifestValidator.MAX_SCHEMA_FIELDS)
                        .associate { "field-$it" to "string" }
                )
            )
        )
        assertFalse(ConnectedAppManifestValidator.validate(oversizedSchema).valid)
        val invalidUrl = oversizedSchema.copy(
            actions = emptyList(),
            privacyPolicyUrl = "https://user:pass@example.com/privacy"
        )
        assertFalse(ConnectedAppManifestValidator.validate(invalidUrl).valid)
    }

    @Test
    fun registryCapacityAndSearchInputAreBounded() {
        val registry = ConnectedAppManifestRegistry(maxEntries = 1)
        val first = ConnectedAppManifest(
            id = "first-reader",
            name = "First Reader",
            version = "1",
            category = "documents",
            protocols = listOf(FabricProtocol.REST.name)
        )
        registry.register(first)
        registry.register(first.copy(name = "Updated Reader"))
        assertTrue(registry.size() == 1)
        val second = first.copy(id = "second-reader")
        assertFalse(runCatching { registry.register(second) }.isSuccess)
        assertFalse(runCatching {
            registry.search("q".repeat(ConnectedAppManifestRegistry.MAX_SEARCH_QUERY_CHARS + 1))
        }.isSuccess)
    }

    @Test
    fun legacyConnectedAppSearchIsBoundedAndCatalogOnly() {
        assertTrue(
            ConnectedAppRegistry.search("q".repeat(ConnectedAppRegistry.MAX_QUERY_CHARS + 1)).isEmpty()
        )
        assertTrue(ConnectedAppRegistry.search("github").isNotEmpty())
        assertFalse(ConnectedAppRegistry.hasDeclaredActionContract("not-installed"))
    }

    @Test
    fun rejectsUnsupportedProtocol() {
        val manifest = ConnectedAppManifest(
            id = "bad-protocol",
            name = "Bad Protocol",
            version = "1.0.0",
            category = "Test",
            protocols = listOf("MAGIC")
        )
        assertFalse(ConnectedAppManifestValidator.validate(manifest).valid)
    }
}
