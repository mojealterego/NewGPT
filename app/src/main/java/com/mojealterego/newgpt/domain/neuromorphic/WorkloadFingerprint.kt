package com.mojealterego.newgpt.domain.neuromorphic

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Collision-safe canonical digest: each UTF-8 field is prefixed by its byte length. */
internal object WorkloadFingerprint {
    fun sha256(vararg fields: String): String {
        require(fields.size in 1..8) { "Fingerprint field count is invalid." }
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            fields.forEach { field ->
                val byteLength = Utf8ByteLength.countUpTo(
                    field, WorkloadRequest.MAX_INPUT_BYTES.toLong()
                ) ?: throw IllegalArgumentException("Fingerprint field is malformed or oversized.")
                val bytes = field.toByteArray(Charsets.UTF_8)
                require(bytes.size.toLong() == byteLength) {
                    "Fingerprint field UTF-8 length is inconsistent."
                }
                output.writeInt(bytes.size)
                output.write(bytes)
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(buffer.toByteArray())
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}
