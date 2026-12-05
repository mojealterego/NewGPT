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

    fun fits(value: String, maximumBytes: Long): Boolean =
        countUpTo(value, maximumBytes) != null
}
