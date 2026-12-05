package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelRegistryTest {
    private val registry = LocalModelRegistry()

    @Test
    fun bestModelIsSelectedByContextAndReplacementIsIdempotent() {
        registry.register(model("fast", 4_096))
        registry.register(model("deep", 32_768))
        assertEquals("deep", registry.bestFor("chat")?.id)
        registry.register(model("deep", 16_384))
        assertEquals(2, registry.list().size)
        assertEquals("deep", registry.bestFor("chat")?.id)
    }

    @Test
    fun invalidNumericAndMalformedMetadataAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            registry.register(model("nan", 4_096).copy(parameterBillions = Float.NaN))
        }
        assertThrows(IllegalArgumentException::class.java) {
            registry.register(model("bad", 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            registry.register(model("badpath", 4_096).copy(path = "bad\uD800"))
        }
        assertNull(registry.bestFor("invalid capability"))
    }

    @Test
    fun rejectsOverlongIdsAndCapabilitiesBeforeLookup() {
        assertThrows(IllegalArgumentException::class.java) {
            registry.register(model("x".repeat(LocalModelRegistry.MAX_ID_CHARS + 1), 2_048))
        }
        assertThrows(IllegalArgumentException::class.java) {
            registry.register(model("valid", 2_048).copy(
                capabilities = setOf("x".repeat(LocalModelRegistry.MAX_CAPABILITY_CHARS + 1))
            ))
        }
        assertNull(registry.bestFor("x".repeat(LocalModelRegistry.MAX_CAPABILITY_CHARS + 1)))
        registry.remove("x".repeat(LocalModelRegistry.MAX_ID_CHARS + 1))
        assertEquals(0, registry.list().size)
    }

    @Test
    fun registryCapacityIsBoundedButExistingIdsCanBeUpdated() {
        repeat(LocalModelRegistry.MAX_MODELS) { index ->
            registry.register(model("model-$index", 2_048))
        }
        registry.register(model("model-0", 8_192))
        assertEquals(LocalModelRegistry.MAX_MODELS, registry.list().size)
        assertThrows(IllegalArgumentException::class.java) {
            registry.register(model("overflow", 2_048))
        }
        assertTrue(registry.list().any { it.id == "model-0" && it.contextTokens == 8_192 })
    }

    private fun model(id: String, context: Int) = LocalModelDescriptor(
        id = id,
        displayName = "Model $id",
        path = "/models/$id.gguf",
        contextTokens = context,
        parameterBillions = 7f,
        quantization = "Q4_K_M",
        gpuLayers = 32,
        capabilities = setOf("chat")
    )
}
