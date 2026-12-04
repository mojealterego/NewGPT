# OMEGA-X Application Workload Contract

## Scope and trust boundary

The contract is the domain boundary for HyperRAG indexing, IDE analysis and OCAF tasks.
The domain pipeline is connected to the Java P/E scheduler by WorkloadDispatcherBridge.
This bridge is not yet registered in Hilt/application entry points; production integration
remains gated on contract tests and adapter/provider simulation acceptance.

WorkloadRequest carries an opaque UTF-8 payload. Admission and deadline ranking must
use metadata only and must not inspect prompts, documents, source code, outputs, credentials
or user memory.

## Request invariants

- Workload ID, idempotency key and scope ID are bounded ASCII identifiers.
- A request is scoped by scopeId + epoch; a stale epoch must not mutate current state.
- Payload size is bounded by UTF-8 bytes (256 KiB), not Kotlin character count.
- Output is bounded to 1 MiB.
- Budget is a soft execution budget from 1 ms through 120 seconds. The Java dispatcher
  accepts the same 120-second ceiling so a valid request is not rejected at the bridge.
  It is not a realtime preemption guarantee; adapters must cooperate with cancellation.
- Retry attempts are bounded to 1..5 and are supplied explicitly.
- `WorkloadRetryExecutor` owns the attempt loop: the first delegate call counts as attempt 1,
  only `retryable=true` failures are retried, and exponential backoff is capped and
  cancellation-aware.
- `WorkloadExecutionPipeline` composes adapter → retry → `WorkloadDeadlineExecutor`.
  The outer deadline bounds retries and waits as a whole; the adapter's `budgetMs` remains
  the per-attempt limit. The whole-operation deadline is supplied by trusted application
  policy, not derived from payload text. Caller coroutine cancellation remains cancellation.
- WorkloadDispatcherBridge maps dispatch receipts to typed results and propagates caller
  cancellation through a cooperative token. It confines runBlocking to a dedicated scheduler
  worker, never the Android main thread. Concrete provider ports and Hilt/application
  registration remain separate acceptance gates.
- STATELESS work may not persist scoped mutable state. STATEFUL_SCOPED work must
  isolate writes and checkpoints by scope and epoch.

## Result and retry policy

Results are typed as success or a classified failure. Cancellation, invalid input and
permission denial are terminal and cannot be marked retryable. Offline, timeout, transient
and conflict failures may be retryable only when the adapter guarantees that repeating
the request is safe.

Implementations must deduplicate idempotencyKey within scopeId + epoch. A repeated
key with the same canonical request returns the prior committed result; a repeated key
with different request data returns CONFLICT. A cancelled or failed attempt must not
publish a partial success. These storage semantics are verified by the adapter simulation
suite before scheduler integration.

## Cancellation and observability

The dispatcher bridge cancels the submitted future when its caller coroutine is cancelled.
Running work receives a cooperative signal; code that ignores it can continue occupying its
worker, but cancelled and over-budget values are not published. Every adapter checks the
cancellation port before work, between bounded units, and before committing a result. Cancellation is propagated as cancellation, not converted into a
retryable exception.

Telemetry may include workload kind, bounded IDs, attempt, outcome, duration and queue
metrics. It must not include payloads, outputs, API keys, file contents or raw exception
messages. The safeMessage field is adapter-authored, capped, and must be redacted.

## Acceptance gate

1. Contract unit tests cover bounds, invalid identity, UTF-8 size, result classification
   and cooperative cancellation.
2. Adapter simulations cover idempotent replay, key conflict, offline/timeout, transient
   failures, cancellation, stale epoch and recovery.
3. Only after all adapter simulations pass may P/E scheduling integration begin.
4. Full APK/NDK build and device acceptance remain in roadmap items 9 and 10.
