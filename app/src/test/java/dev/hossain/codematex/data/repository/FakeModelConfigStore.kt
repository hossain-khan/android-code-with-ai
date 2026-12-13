package dev.hossain.codematex.data.repository

import dev.hossain.codematex.data.model.ModelConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class FakeModelConfigStore(
    initialConfig: ModelConfig = ModelConfig(),
) : ModelConfigStore {
    private val defaultState = MutableStateFlow(initialConfig)
    private val overrides = MutableStateFlow<Map<String, ModelConfig>>(emptyMap())

    override val configFlow: StateFlow<ModelConfig> = defaultState.asStateFlow()
    override val config: ModelConfig get() = defaultState.value

    override fun updateConfig(newConfig: ModelConfig) {
        defaultState.value = newConfig
    }

    override fun getConfigFlow(
        modelId: String,
        defaultConfig: ModelConfig,
    ): Flow<ModelConfig> = overrides.map { it[modelId] ?: defaultConfig }.distinctUntilChanged()

    override suspend fun getConfig(
        modelId: String,
        defaultConfig: ModelConfig,
    ): ModelConfig = overrides.value[modelId] ?: defaultConfig

    override suspend fun setConfig(
        modelId: String,
        config: ModelConfig,
    ) {
        overrides.update { it + (modelId to config) }
    }

    override suspend fun resetConfig(modelId: String) {
        overrides.update { it - modelId }
    }
}
