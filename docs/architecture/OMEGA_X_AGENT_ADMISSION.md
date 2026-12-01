# OMEGA-X Virtual Deadline — NewGPT Agent DAG

## Integration

`AgentDagScheduler` now computes a *deterministic* virtual deadline for each agent node using only DAG topology. The weights follow the OMEGA-X policy: cache warmth 0.45, normalized speedup 0.35, latency criticality 0.20. Ready nodes on the longer downstream critical path are admitted before independent background leaves, within the existing `maxParallel` limit. Equal scores retain user-specified plan order.

The policy is implemented in `domain/neuromorphic/OmegaXAgentDeadlinePolicy.java` and called from the existing coroutine DAG scheduler. The workflow's original dependency checks, retry accounting, supervisor verification and cancellation semantics remain unchanged. It adds no thread pools and cannot invoke agent tools or obtain extra permissions.

## Trust and privacy boundaries

The admission policy receives only dependency counts and critical-path depths; no prompts, API keys, responses, user documents or OTCM memories. This is *software scheduling*, not extra CPU cores, hardware acceleration or a guarantee of improved latency. Deadline values are ranking scores in microsecond units, **not clock-based enforceable SLAs**.

## Verification

- `AgentDagSchedulerTest` checks the critical-path ordering and stable ties, in addition to existing dependency/cycle tests.
- `OmegaXAgentDeadlinePolicy` rejects non-finite telemetry, invalid topology and negative runtime, and saturates on overflow.
- Full Android, instrumentation, battery and device benchmarks remain for the final acceptance phase.

## Next scope

Use this bounded task ordering as the P/E application scheduling interface for verified HyperRAG indexing and OCAF agent work once an explicit, cancellable workload contract is available. Never execute untrusted work on the UI thread; do not treat a Java queue's soft deadline as realtime preemption.

## Hardened DAG execution (2026-12-01)

- Event-driven readiness: completed tasks immediately release worker slots, without waiting for unrelated work in the same initial batch.
- Failure and cancellation propagate to all transitive dependents as BLOCKED, while independent branches can still finish.
- Adapter result identity is verified; unknown or nonterminal results fail closed. Reported FAILED results are retried up to a bounded 0..5 retry configuration.
- Input bounds: 1..1024 nodes, at most 64 distinct prerequisites per node, maximum 16 parallel tasks. Cycles are checked via iterative topological sorting rather than recursive DFS.
- JVM contract tests reproduce the earlier `DAG stalled` regression, check independent progress, verify stable ordering and reject forged results.

This policy ranks tasks but does not preempt native execution or guarantee wall-clock deadlines. Android device acceptance and hardware benchmarks remain separate.
