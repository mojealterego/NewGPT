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
        router: WorkloadExecutorRouter
    ): com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutboxReplayer {
        val singleAttemptExecutor = com.mojealterego.newgpt.domain.neuromorphic.WorkloadDeadlineExecutor(
            router,
            totalBudgetMs = { request -> request.budgetMs }
        )
        return com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutboxReplayer(
            outbox, singleAttemptExecutor
        )
    }

    @Provides
    @Singleton
    fun provideWorkloadExecutorRouter(
        hyperRagPort: HyperRagIndexPort,
        idePort: IdeAnalysisPort,
        ledger: RoomWorkloadIdempotencyLedger
    ): WorkloadExecutorRouter = WorkloadExecutorRouter(
        mapOf(
            com.mojealterego.newgpt.domain.neuromorphic.WorkloadKind.HYPERRAG_INDEX to
                HyperRagWorkloadAdapter(hyperRagPort, ledger),
            com.mojealterego.newgpt.domain.neuromorphic.WorkloadKind.IDE_ANALYSIS to
                IdeAnalysisWorkloadAdapter(idePort, ledger)
        )
    )

    @Provides
    @Singleton
    fun provideWorkloadExecutor(router: WorkloadExecutorRouter): WorkloadExecutor =
        WorkloadExecutionPipeline.create(
            adapter = router,
            totalBudgetMs = { request ->
                val perAttempt = request.budgetMs * request.maxAttempts.toLong()
                (perAttempt + 10_000L).coerceAtMost(
                    com.mojealterego.newgpt.domain.neuromorphic.WorkloadDeadlineExecutor.MAX_OPERATION_BUDGET_MS
                ).coerceAtLeast(request.budgetMs)
            }
        )
}
