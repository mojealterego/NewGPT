package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import javax.inject.Inject
import javax.inject.Singleton

data class LocalModelDescriptor(
    val id: String,
    val displayName: String,
    val path: String,
    val contextTokens: Int,
    val parameterBillions: Float?,
    val quantization: String?,
    val gpuLayers: Int,
    val capabilities: Set<String>
)

@Singleton
class LocalModelRegistry @Inject constructor() {
    private val models = LinkedHashMap<String, LocalModelDescriptor>()

    @Synchronized
    fun register(model: LocalModelDescriptor) {
        require(model.id.length <= MAX_ID_CHARS && model.id.matches(ID_PATTERN)) { "Local model ID is invalid." }
        require(model.displayName.isNotBlank() && model.displayName.length <= MAX_NAME_CHARS &&
            model.displayName.none { it.isISOControl() } &&
            Utf8ByteLength.countUpTo(model.displayName, MAX_NAME_CHARS.toLong()) != null) { "Local model name is invalid." }
        require(model.path.isNotBlank() && model.path.length <= MAX_PATH_CHARS &&
            model.path.none { it.isISOControl() } &&
            Utf8ByteLength.countUpTo(model.path, MAX_PATH_CHARS.toLong()) != null) { "Local model path is invalid." }
        require(model.contextTokens in 1..MAX_CONTEXT_TOKENS) { "Local model context size is invalid." }
        require(model.parameterBillions == null ||
            (model.parameterBillions.isFinite() && model.parameterBillions in 0.1f..MAX_PARAMETER_BILLIONS)) {
            "Local model parameter count is invalid."
        }
        require(model.quantization == null ||
            (model.quantization.length <= MAX_QUANTIZATION_CHARS &&
                model.quantization.matches(QUANTIZATION_PATTERN))) { "Local model quantization is invalid." }
        require(model.gpuLayers in 0..MAX_GPU_LAYERS) { "Local model GPU layer count is invalid." }
        require(model.capabilities.size <= MAX_CAPABILITIES &&
            model.capabilities.all { it.length <= MAX_CAPABILITY_CHARS && it.matches(CAPABILITY_PATTERN) }) {
            "Local model capability set is invalid."
        }
        require(models.containsKey(model.id) || models.size < MAX_MODELS) {
            "Local model registry is full."
        }
        models[model.id] = model
    }

    @Synchronized
    fun remove(id: String) {
        if (id.length <= MAX_ID_CHARS) models.remove(id)
    }

    @Synchronized
    fun list(): List<LocalModelDescriptor> = models.values.toList()

    @Synchronized
    fun bestFor(capability: String): LocalModelDescriptor? {
        if (capability.length > MAX_CAPABILITY_CHARS || !capability.matches(CAPABILITY_PATTERN)) return null
        return models.values
            .filter { capability in it.capabilities }
            .maxByOrNull { it.contextTokens }
    }

    companion object {
        const val MAX_MODELS = 128
        const val MAX_ID_CHARS = 128
        const val MAX_CAPABILITY_CHARS = 64
        const val MAX_CONTEXT_TOKENS = 1_000_000
        const val MAX_PARAMETER_BILLIONS = 1_000f
        const val MAX_GPU_LAYERS = 1_024
        const val MAX_CAPABILITIES = 32
        const val MAX_NAME_CHARS = 256
        const val MAX_PATH_CHARS = 4_096
        const val MAX_QUANTIZATION_CHARS = 64
        private val ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val CAPABILITY_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")
        private val QUANTIZATION_PATTERN = Regex("[A-Za-z0-9_+-]{1,64}")
    }
}
