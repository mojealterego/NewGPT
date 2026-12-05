package com.mojealterego.newgpt.di

import com.mojealterego.newgpt.data.local.LocalHyperRagIndexPort
import com.mojealterego.newgpt.data.remote.LocalIdeAnalysisPort
import com.mojealterego.newgpt.domain.neuromorphic.IdeAnalysisPort
import com.mojealterego.newgpt.domain.neuromorphic.HyperRagIndexPort
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object WorkloadPortModule {
    @Provides
    @Singleton
    fun provideHyperRagIndexPort(implementation: LocalHyperRagIndexPort): HyperRagIndexPort =
        implementation

    @Provides
    @Singleton
    fun provideIdeAnalysisPort(implementation: LocalIdeAnalysisPort): IdeAnalysisPort =
        implementation
}
