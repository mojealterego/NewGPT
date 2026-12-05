package com.mojealterego.newgpt.data.remote

import com.mojealterego.newgpt.domain.neuromorphic.WorkloadCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class LocalIdeAnalysisPortTest {
    private val port = LocalIdeAnalysisPort()
    private val cancellation = WorkloadCancellation { false }

    @Test
    fun emitsDeterministicBoundedFindingsWithoutReturningSecretValues() = runBlocking {
        val source = """
            // TODO: remove temporary code
            val password = "secret-value-never-echo"
            ProcessBuilder("sh", "-c", "dangerous")
            val url = "http://insecure.example"
        """.trimIndent()
        val first = port.analyze("workspace", "src/Main.kt", source, 2, cancellation)
        val second = port.analyze("workspace", "src/Main.kt", source, 2, cancellation)
        assertEquals(first, second)
        assertFalse(first.contains("secret-value-never-echo"))
        assertTrue(first.contains("todo_marker"))
        assertTrue(first.contains("possible_hardcoded_secret"))
        assertTrue(first.contains("process_execution"))
        assertTrue(first.contains("plaintext_http"))
        val parsed = Json.decodeFromString<JsonObject>(first)
        assertEquals("kotlin", parsed.getValue("language").jsonPrimitive.content)
        assertEquals("true", parsed.getValue("readOnly").jsonPrimitive.content)
    }

    @Test
    fun boundsFindingsAndRejectsTraversalOversizeOrMalformedSource() = runBlocking {
        val manyFindings = (0 until 250).joinToString("\n") { "// TODO $it" }
        val bounded = Json.decodeFromString<JsonObject>(
            port.analyze("workspace", "src/File.kt", manyFindings, 1, cancellation)
        )
        assertEquals(200, bounded.getValue("findings").jsonArray.size)
        assertEquals("true", bounded.getValue("findingsTruncated").jsonPrimitive.content)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { port.analyze("workspace", "../secret.kt", "safe", 1, cancellation) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { port.analyze("workspace", "C:/private.kt", "safe", 1, cancellation) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { port.analyze("bad\\nworkspace", "src/File.kt", "safe", 1, cancellation) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { port.analyze("workspace", "src/File.kt", "x".repeat(262_145), 1, cancellation) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { port.analyze("workspace", "src/File.kt", "bad\uD800source", 1, cancellation) }
        }
    }

    @Test
    fun cancellationIsObservedBeforeScanning() = runBlocking {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                port.analyze("workspace", "src/File.kt", "source", 1, WorkloadCancellation { true })
            }
        }
    }
}
