package com.mojealterego.newgpt.di

import com.mojealterego.newgpt.data.local.LocalHyperRagIndexPort
import com.mojealterego.newgpt.data.remote.LocalIdeAnalysisPort
import com.mojealterego.newgpt.data.local.RoomWorkloadIdempotencyLedger
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutbox
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadDispatcherBridge
import com.mojealterego.newgpt.domain.neuromorphic.VirtualDeadlineDispatcher
import com.mojealterego.newgpt.domain.neuromorphic.HyperRagWorkloadAdapter
import com.mojealterego.newgpt.domain.neuromorphic.IdeAnalysisWorkloadAdapter
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadExecutionPipeline
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadExecutor
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadExecutorRouter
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

    @Provides
    @Singleton
    fun provideVirtualDeadlineDispatcher(): VirtualDeadlineDispatcher =
        VirtualDeadlineDispatcher(128)

    @Provides
    @Singleton
    fun provideWorkloadDispatcherBridge(
        dispatcher: VirtualDeadlineDispatcher,
        executor: WorkloadExecutor,
        outbox: WorkloadOutbox
    ): WorkloadDispatcherBridge = WorkloadDispatcherBridge(
        dispatcher = dispatcher,
        executor = executor,
        laneFor = { request ->
            when (request.kind) {
                com.mojealterego.newgpt.domain.neuromorphic.WorkloadKind.OCAF_TASK ->
                    VirtualDeadlineDispatcher.Lane.P_CRITICAL
                else -> VirtualDeadlineDispatcher.Lane.E_BACKGROUND
            }
        },
        virtualDeadlineUs = { request ->
            val now = System.nanoTime() / 1_000L
            val totalMs = (request.budgetMs * request.maxAttempts.toLong() + 10_000L)
                .coerceAtMost(
                    com.mojealterego.newgpt.domain.neuromorphic.WorkloadDeadlineExecutor.MAX_OPERATION_BUDGET_MS
                )
            val budget = totalMs * 1_000L
            if (now > Long.MAX_VALUE - budget) Long.MAX_VALUE else now + budget
        },
        dispatchBudgetMs = { request ->
            (request.budgetMs * request.maxAttempts.toLong() + 10_000L)
                .coerceAtMost(
                    com.mojealterego.newgpt.domain.neuromorphic.WorkloadDeadlineExecutor.MAX_OPERATION_BUDGET_MS
                ).toDouble()
        },
        outbox = outbox
    )

    @Provides
    @Singleton
    fun provideWorkloadOutboxReplayer(
        outbox: WorkloadOutbox,
        executor: WorkloadExecutor
    ): com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutboxReplayer =
        com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutboxReplayer(outbox, executor)

    @Provides
    @Singleton
    fun provideWorkloadExecutor(
        hyperRagPort: HyperRagIndexPort,
        idePort: IdeAnalysisPort,
        ledger: RoomWorkloadIdempotencyLedger
    ): WorkloadExecutor {
        val routes = WorkloadExecutorRouter(
            mapOf(
                com.mojealterego.newgpt.domain.neuromorphic.WorkloadKind.HYPERRAG_INDEX to
                    HyperRagWorkloadAdapter(hyperRagPort, ledger),
                com.mojealterego.newgpt.domain.neuromorphic.WorkloadKind.IDE_ANALYSIS to
                    IdeAnalysisWorkloadAdapter(idePort, ledger)
            )
        )
        return WorkloadExecutionPipeline.create(
            adapter = routes,
            totalBudgetMs = { request ->
                val perAttempt = request.budgetMs * request.maxAttempts.toLong()
                val retryAllowance = 10_000L
                (perAttempt + retryAllowance).coerceAtMost(
                    com.mojealterego.newgpt.domain.neuromorphic.WorkloadDeadlineExecutor.MAX_OPERATION_BUDGET_MS
                ).coerceAtLeast(request.budgetMs)
            }
        )
    }
}
