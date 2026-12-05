package com.mojealterego.newgpt.presentation.chat

/**
 * Synchronous mutual-exclusion gate for send/clear admission. State callbacks execute
 * under the same monitor so a finishing operation cannot clear a newer LOADING state.
 */
class ChatOperationGate {
    private val lock = Any()
    private var active = false

    fun tryBegin(onBegin: () -> Unit): Boolean = synchronized(lock) {
        if (active) return@synchronized false
        active = true
        try {
            onBegin()
        } catch (failure: Throwable) {
            active = false
            throw failure
        }
        true
    }

    fun finish(onFinish: () -> Unit) = synchronized(lock) {
        if (!active) return@synchronized
        active = false
        onFinish()
    }

    fun isActive(): Boolean = synchronized(lock) { active }
}
