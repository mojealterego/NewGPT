package com.mojealterego.newgpt.domain.util

/**
 * Counts UTF-8 bytes without allocating a second byte array for untrusted strings.
 * Returns null as soon as the supplied budget is exceeded.
 */
object Utf8ByteLength {
    fun countUpTo(value: String, maximumBytes: Long): Long? {
        require(maximumBytes >= 0L) { "maximumBytes must be non-negative." }
        var total = 0L
        var index = 0
        while (index < value.length) {
            val current = value[index]
            val bytes = when {
                current.code <= 0x7F -> 1
                current.code <= 0x7FF -> 2
                Character.isHighSurrogate(current) &&
                    index + 1 < value.length &&
                    Character.isLowSurrogate(value[index + 1]) -> {
                    index++
                    4
                }
                Character.isSurrogate(current) -> return null // reject malformed UTF-16 rather than miscount it
                else -> 3
            }
            total += bytes
            if (total > maximumBytes) return null
            index++
        }
        return total
    }

    /** Truncates by UTF-8 bytes and never emits a half-surrogate pair. */
    fun truncateToBytes(value: String, maximumBytes: Long): String {
        require(maximumBytes >= 0L) { "maximumBytes must be non-negative." }
        var index = 0
        var total = 0L
        while (index < value.length) {
            val current = value[index]
            val bytes = when {
                current.code <= 0x7f -> 1
                current.code <= 0x7ff -> 2
                Character.isHighSurrogate(current) &&
                    index + 1 < value.length &&
                    Character.isLowSurrogate(value[index + 1]) -> 4
                Character.isSurrogate(current) -> break
                else -> 3
            }
            if (total + bytes > maximumBytes) break
            total += bytes
            index += if (bytes == 4) 2 else 1
        }
        return value.substring(0, index)
    }

    /** Truncates by Unicode code point and never emits a half-surrogate pair. */
    fun truncateToCodePoints(value: String, maximumCodePoints: Int): String {
        require(maximumCodePoints >= 0) { "maximumCodePoints must be non-negative." }
        var index = 0
        var count = 0
        while (index < value.length && count < maximumCodePoints) {
            val current = value[index]
            when {
                Character.isHighSurrogate(current) &&
                    index + 1 < value.length &&
                    Character.isLowSurrogate(value[index + 1]) -> index += 2
                Character.isSurrogate(current) -> break
                else -> index++
            }
            count++
        }
        return value.substring(0, index)
    }

    fun fits(value: String, maximumBytes: Long): Boolean =
        countUpTo(value, maximumBytes) != null
}
