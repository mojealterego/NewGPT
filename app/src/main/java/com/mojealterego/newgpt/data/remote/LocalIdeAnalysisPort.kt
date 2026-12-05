package com.mojealterego.newgpt.data.remote

import com.mojealterego.newgpt.domain.neuromorphic.IdeAnalysisPort
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadCancellation
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class LocalIdeFinding(
    val ruleId: String,
    val severity: String,
    val line: Int,
    val message: String
)

@Serializable
private data class LocalIdeAnalysisResult(
    val workspaceId: String,
    val relativePath: String,
    val language: String,
    val sourceSha256: String,
    val byteCount: Int,
    val lineCount: Int,
    val readOnly: Boolean,
    val findings: List<LocalIdeFinding>,
    val findingsTruncated: Boolean
)

/** Bounded offline source inspection. It never executes, compiles or writes source code. */
@Singleton
class LocalIdeAnalysisPort @Inject constructor() : IdeAnalysisPort {
    private val json = Json { encodeDefaults = true }

    override suspend fun analyze(
        workspaceId: String,
        relativePath: String,
        sourceUtf8: String,
        epoch: Long,
        cancellation: WorkloadCancellation
    ): String {
        cancellation.throwIfCancelled()
        require(workspaceId.matches(WORKSPACE_ID_PATTERN) &&
            Utf8ByteLength.countUpTo(workspaceId, MAX_WORKSPACE_BYTES.toLong()) != null) {
            "Workspace ID is invalid."
        }
        require(relativePath.isNotBlank() && relativePath.length <= MAX_PATH_CHARS &&
            Utf8ByteLength.countUpTo(relativePath, MAX_PATH_BYTES.toLong()) != null &&
            !relativePath.startsWith('/') && !relativePath.contains('\\') &&
            relativePath.none { it.isISOControl() || it == ':' } &&
            relativePath.split('/').none { it == ".." || it == "." || it.isBlank() }) {
            "Source path must be a normalized relative path."
        }
        require(epoch >= 0L) { "Analysis epoch is invalid." }
        val byteCount = Utf8ByteLength.countUpTo(sourceUtf8, MAX_SOURCE_BYTES.toLong())
            ?.toInt() ?: throw IllegalArgumentException("Source is malformed or exceeds its byte budget.")
        require(byteCount <= MAX_SOURCE_BYTES) { "Source exceeds the offline analysis byte budget." }
        val lineCount = 1 + sourceUtf8.count { it == '\n' }
        require(lineCount <= MAX_LINES) { "Source exceeds the offline analysis line budget." }
        val lines = sourceUtf8.split('\n')

        val findings = ArrayList<LocalIdeFinding>(minOf(MAX_FINDINGS, 32))
        var truncated = false
        lines.forEachIndexed { index, line ->
            if ((index and 0xff) == 0) cancellation.throwIfCancelled()
            RULES.forEach { rule ->
                if (rule.pattern.containsMatchIn(line)) {
                    if (findings.size < MAX_FINDINGS) {
                        findings += LocalIdeFinding(rule.id, rule.severity, index + 1, rule.message)
                    } else {
                        truncated = true
                    }
                }
            }
        }
        cancellation.throwIfCancelled()
        val result = LocalIdeAnalysisResult(
            workspaceId = workspaceId,
            relativePath = relativePath,
            language = languageFor(relativePath),
            sourceSha256 = sha256(sourceUtf8),
            byteCount = byteCount,
            lineCount = lines.size,
            readOnly = true,
            findings = findings,
            findingsTruncated = truncated
        )
        return json.encodeToString(result)
    }

    private fun languageFor(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "kt", "kts" -> "kotlin"
        "java" -> "java"
        "py" -> "python"
        "js", "mjs", "cjs" -> "javascript"
        "ts", "tsx" -> "typescript"
        "json" -> "json"
        "xml" -> "xml"
        "yaml", "yml" -> "yaml"
        "md" -> "markdown"
        "sh" -> "shell"
        else -> "text"
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private data class Rule(
        val id: String,
        val severity: String,
        val message: String,
        val pattern: Regex
    )

    companion object {
        const val MAX_SOURCE_BYTES = 262_144
        const val MAX_LINES = 20_000
        const val MAX_FINDINGS = 200
        private const val MAX_WORKSPACE_CHARS = 128
        private const val MAX_WORKSPACE_BYTES = 256
        private const val MAX_PATH_CHARS = 512
        private const val MAX_PATH_BYTES = 1_024
        private val WORKSPACE_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val RULES = listOf(
            Rule("todo_marker", "info", "Unresolved TODO marker.", Regex("""\bTODO\b""")),
            Rule("fixme_marker", "info", "Unresolved FIXME marker.", Regex("""\bFIXME\b""")),
            Rule("possible_hardcoded_secret", "warning", "Possible hard-coded credential; value is not included.", Regex("""(?i)\b(api[_-]?key|client[_-]?secret|password|access[_-]?token)\b\s*[:=]\s*['"]\S+""")),
            Rule("process_execution", "warning", "Process execution API requires a security review.", Regex("""\b(ProcessBuilder|Runtime\s*\.\s*getRuntime\s*\(\)\s*\.\s*exec)\b""")),
            Rule("dynamic_eval", "warning", "Dynamic evaluation API requires a security review.", Regex("""\beval\s*\(""")),
            Rule("plaintext_http", "warning", "Plaintext HTTP URL detected.", Regex("""http://[^\s"'<>]+"""))
        )
    }
}
