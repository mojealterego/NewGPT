package com.mojealterego.newgpt.data.local.gguf

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.concurrent.withLock
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GgufNativeEngine @Inject constructor() {
    @Volatile
    private var nativeLoaded = false

    @Synchronized
    private fun ensureNativeLoaded() {
        if (nativeLoaded) return
        try {
            System.loadLibrary("newgpt_native")
            nativeLoaded = true
        } catch (error: UnsatisfiedLinkError) {
            throw IllegalStateException(
                "Lokalny silnik GGUF nie może zostać uruchomiony na tym urządzeniu.",
                error
            )
        }
    }

    private external fun loadModelNative(modelPath: String, gpuLayers: Int): Long
    private external fun formatChatNative(contextPtr: Long, roles: Array<String>, contents: Array<String>): String?
    private external fun generateNative(
        contextPtr: Long,
        prompt: String,
        callback: TokenCallback,
        contextSize: Int,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        threads: Int
    )
    private external fun resetGenerationNative(contextPtr: Long)
    private external fun stopGenerationNative(contextPtr: Long)
    private external fun freeModelNative(contextPtr: Long)

    private val nativeOperationLock = ReentrantLock()
    @Volatile private var activeGenerationContext = 0L
    @Volatile private var contextPtr = 0L
    private var loadedPath: String? = null
    private var loadedGpuLayers = Int.MIN_VALUE

    @Synchronized
    fun loadModel(path: String, gpuLayers: Int) {
        require(path.isNotBlank() && path.length <= MAX_MODEL_PATH_CHARS &&
            !path.startsWith("content://", ignoreCase = true)) {
            "Ścieżka lokalnego modelu jest nieprawidłowa."
        }
        val modelFile = File(path)
        require(modelFile.isFile && modelFile.length() in GGUF_HEADER_BYTES.toLong()..MAX_MODEL_BYTES) {
            "Plik lokalnego modelu nie istnieje lub przekracza limit rozmiaru."
        }
        val hasHeader = modelFile.inputStream().use { input ->
            val magic = ByteArray(GGUF_HEADER_BYTES)
            var offset = 0
            while (offset < magic.size) {
                val count = input.read(magic, offset, magic.size - offset)
                if (count < 0) return@use false
                offset += count
            }
            magic.contentEquals(GGUF_MAGIC)
        }
        require(hasHeader) { "Wybrany plik nie ma nagłówka GGUF." }
        ensureNativeLoaded()
        nativeOperationLock.withLock {
            val effectiveGpuLayers = gpuLayers.coerceIn(0, 128)
            if (contextPtr != 0L && loadedPath == path && loadedGpuLayers == effectiveGpuLayers) return
            val previousContext = contextPtr
            if (previousContext != 0L) {
                contextPtr = 0L
                loadedPath = null
                loadedGpuLayers = Int.MIN_VALUE
                stopGenerationNative(previousContext)
                freeModelNative(previousContext)
            }
            val newContext = loadModelNative(path, effectiveGpuLayers)
            check(newContext != 0L) { "Nie można załadować modelu GGUF." }
            contextPtr = newContext
            loadedPath = path
            loadedGpuLayers = effectiveGpuLayers
        }
    }

    @Synchronized
    fun formatChat(messages: List<Pair<String, String>>): String? {
        ensureNativeLoaded()
        if (messages.isEmpty()) return null
        return nativeOperationLock.withLock {
            val context = contextPtr
            check(context != 0L) { "Model GGUF nie został załadowany." }
            formatChatNative(
                context,
                messages.map { it.first }.toTypedArray(),
                messages.map { it.second }.toTypedArray()
            )
        }
    }

    fun generate(
        prompt: String,
        contextSize: Int,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        threads: Int
    ): Flow<String> = callbackFlow {
        ensureNativeLoaded()
        val context = contextPtr
        check(context != 0L) { "Model GGUF nie został załadowany." }
        val callback = object : TokenCallback {
            override fun onToken(token: String) {
                if (!trySend(token).isSuccess) {
                    // Native callbacks cannot suspend. Fail closed rather than
                    // silently dropping tokens or buffering unbounded output.
                    stopGenerationNative(context)
                    close(IllegalStateException("GGUF token stream exceeded its bounded consumer buffer."))
                }
            }
            override fun onComplete() { close() }
        }
        val generation: Job = launch(Dispatchers.IO) {
            nativeOperationLock.withLock {
                check(contextPtr == context) { "GGUF model changed before generation started." }
                resetGenerationNative(context)
                activeGenerationContext = context
                try {
                    currentCoroutineContext().ensureActive()
                    generateNative(
                        context, prompt, callback,
                        contextSize.coerceIn(1024, 32768),
                        maxTokens.coerceIn(64, 8192),
                        temperature.coerceIn(0f, 2f),
                        topP.coerceIn(0.05f, 1f),
                        threads.coerceIn(1, 32)
                    )
                } finally {
                    activeGenerationContext = 0L
                }
            }
        }
        awaitClose {
            if (activeGenerationContext == context) stopGenerationNative(context)
            generation.cancel()
        }
    }

    companion object {
        private const val GGUF_HEADER_BYTES = 4
        private const val MAX_MODEL_PATH_CHARS = 4_096
        private const val MAX_MODEL_BYTES = 20L * 1024L * 1024L * 1024L
        private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())
    }

    private interface TokenCallback {
        fun onToken(token: String)
        fun onComplete()
    }
}
