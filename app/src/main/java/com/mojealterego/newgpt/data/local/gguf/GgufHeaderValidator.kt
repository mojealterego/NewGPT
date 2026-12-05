package com.mojealterego.newgpt.data.local.gguf

/** Minimal structural GGUF header gate before native mmap/model parsing. */
internal object GgufHeaderValidator {
    const val HEADER_BYTES = 24
    private val MAGIC = byteArrayOf(0x47, 0x47, 0x55, 0x46)

    fun isValid(header: ByteArray): Boolean {
        if (header.size < HEADER_BYTES || !header.copyOfRange(0, 4).contentEquals(MAGIC)) return false
        val version = readUInt32(header, 4)
        if (version !in MIN_VERSION..MAX_VERSION) return false
        val tensorCount = readUInt64AsBoundedLong(header, 8, MAX_TENSOR_COUNT) ?: return false
        val metadataCount = readUInt64AsBoundedLong(header, 16, MAX_METADATA_COUNT) ?: return false
        return tensorCount > 0L && metadataCount <= MAX_METADATA_COUNT
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xffL) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xffL) shl 24)

    private fun readUInt64AsBoundedLong(bytes: ByteArray, offset: Int, maximum: Long): Long? {
        var value = 0L
        for (index in 0 until 8) {
            val part = bytes[offset + index].toLong() and 0xffL
            if (index == 7 && part > 0x7fL) return null
            value = value or (part shl (index * 8))
        }
        return value.takeIf { it in 0L..maximum }
    }

    private const val MIN_VERSION = 1L
    private const val MAX_VERSION = 3L
    private const val MAX_TENSOR_COUNT = 1_000_000L
    private const val MAX_METADATA_COUNT = 100_000L
}
