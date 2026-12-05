package com.mojealterego.newgpt.domain.integration

import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectedAppFabricTest {
    @Test
    fun searchBoundsInputAndReturnsCatalogOnlyMetadata() {
        assertTrue(
            ConnectedAppFabricPolicy.search("x".repeat(ConnectedAppFabricPolicy.MAX_QUERY_CHARS + 1)).isEmpty()
        )
        val matches = ConnectedAppFabricPolicy.search("github")
        assertTrue(matches.isNotEmpty())
        assertTrue(matches.all { it.availability == FabricAvailability.CATALOG })
    }

    @Test
    fun controlCharactersDoNotReachCatalogMatching() {
        assertTrue(ConnectedAppFabricPolicy.search("github\u0000").isEmpty())
    }
}
