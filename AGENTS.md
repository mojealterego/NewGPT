# NewGPT — Agent Runtime & Agent Builder

## Cel
NewGPT posiada lokalny rejestr agentów, runtime agentowy, czat per-agent oraz prosty pipeline handoffów. Agent Builder pozwala tworzyć i modyfikować definicje bez zmiany kodu aplikacji.

## Architektura
```
Chat / Agents UI
      │
      ├── Agent Builder
      │      └── AgentRepository → DataStore
      │
      └── AgentsViewModel
             │
             ▼
        AgentRuntime
             │
             ├── pojedynczy agent
             └── handoff pipeline
                    │
                    ▼
             ChatRepository
                    │
          ┌─────────┼──────────┐
          ▼         ▼          ▼
       OpenAI   Anthropic   Gemini
          │         │          │
          ├──── OpenAI-compatible
          └──── Local GGUF / llama.cpp
```

## Wbudowane agenty
- **Coordinator** — planowanie, delegowanie i weryfikacja.
- **Researcher** — evidence, porównania i analiza źródeł.
- **Architect** — architektura, kontrakty i bezpieczeństwo.
- **Coder** — implementacja Kotlin/Android/Python i testy.
- **Writer** — dokumentacja, redakcja i materiały kreatywne.
- **WDA Photo** — fotografia, prompt engineering i continuity.
- **Mobile Operator** — bezpieczne planowanie działań Androida.

## Agent Definition
Każdy agent posiada: `id`, `name`, `description`, `systemPrompt`, `skills[]`, `tools[]`, `handoffs[]`, `enabled`.

`tools` i `skills` są obecnie deklaratywnym kontraktem. Nie nadają same w sobie uprawnień do systemu.

## Agent Builder
Builder zapisuje definicje w lokalnym Android DataStore. Dostępne operacje: utworzenie, edycja, system prompt, skills, tools, handoffs, włączenie/wyłączenie, usunięcie i reset do domyślnych.

## Handoff pipeline
`handoffs` opisuje skierowaną krawędź `source -> target`: źródłowy agent wykonuje się przed agentem docelowym, a scheduler ustawia `target.dependsOn = [source]`. `AgentPipelinePlanner` rozwija graf iteracyjnie, ogranicza liczbę węzłów i odrzuca wyłączone agenty. Każdy executor otrzymuje wyłącznie wyniki swoich jawnych zależności, nie rezultaty niezależnych węzłów. Pipeline zwraca pełny `ExecutionReport` z sukcesami, błędami i blokadami; presentation state pokazuje Loading/Success/Empty/Error/Cancelled.

## Bezpieczeństwo
Agent Definition nie jest mechanizmem autoryzacji. Uprzywilejowane operacje powinny być wykonywane wyłącznie przez jawne adaptery z własnym mechanizmem zgody i walidacji.

## Materiały referencyjne
Wykorzystano koncepcje z dostarczonych materiałów: Planner → Grounding → Executor → Supervisor, bezpieczna granica runtime, workflow/DAG, policy-as-code, agent registry i agent chat.


## Chat inference context
The message table retains full user-visible history. Provider requests query a bounded recent slice (indexed by conversation/timestamp), then apply a UTF-8 byte budget and exclude stale pending/empty assistant rows. Prompt, system prompt and streamed response have explicit limits; inference errors are propagated as safe domain failures, not returned as successful text. Agent pipeline sends use stable conversation-scoped message IDs and a persisted SHA-256 fingerprint of the original logical request; a completed assistant response is reused on retry, while changed base inputs are rejected. Failure/cancellation markers are retried rather than mistaken for success.

## Offline-first memory persistence
Bitemporal memory and the memory graph use serialized read-modify-write operations and Android `AtomicFile`. Persisted JSON is size-bounded; malformed/oversized state fails closed and is preserved instead of silently replacing user memory with an empty store. Memory and graph records have explicit field/retention bounds; graph edges are pruned to retained node IDs. This is local durable storage, not a cross-device sync/merge protocol.

## Offline operation idempotency
Bitemporal memory writes accept optional operation keys; only SHA-256 fingerprints are persisted. Exact retries return the existing record and a key reused with changed normalized input fails closed. Agent pipeline memory side effects use stable plan/node keys. Local RAG imports are serialized and keyed by a SHA-256 of the normalized document URI, so a retry replaces the same source instead of duplicating it. These keys are local retention-scoped; they are not a cross-device sync protocol.

## Runtime deadlines and checkpoint retention
The DAG scheduler bounds concurrency, each executor attempt, and total pipeline duration. Node timeout becomes a retryable safe failure; a pipeline deadline cancels running work and returns a partial ExecutionReport with remaining work marked CANCELLED. CheckpointStore is synchronized, LRU-by-save-order, and caps each payload at 32 KiB and total entries at 256. It is currently in-memory only; it does not yet provide durable process-death resume.

## Outbound web security
WebAccessService performs nonblocking URL syntax admission; scheme/userinfo/host/IP-literal restrictions are fail-closed, and hostname DNS answers are validated only at the OkHttp socket boundary. Redirects and ambient system proxies are disabled at Ktor/OkHttp layers so a proxy cannot resolve an unvetted target. Public-IP classification is shared with the OkHttp socket-time DNS resolver, which rejects private/reserved or mixed answer sets at connection resolution to mitigate DNS rebinding. Resolver is injected and covered by deterministic offline fixtures; the complete Android/Ktor engine compile remains pending in the unavailable Gradle/SDK environment.

## Durable workload outbox
Room schema v6 stores validated workload requests with a composite scope/epoch/idempotency key and SHA-256 request fingerprint. Queue bounds are 5,000 queued items, 10,000 retained records and 64 MiB total UTF-8 payload; rows expire after 30 days. Claims use lease tokens, enforce a lease longer than the request budget, recover expired claims and dead-letter malformed or exhausted requests. WorkloadDispatcherBridge persists retryable results only when a WorkloadOutbox is explicitly supplied. WorkloadOutboxReplayer must be composed with a concrete workload executor and invoked by a platform scheduler; worker cadence and production adapter routing are not yet wired, so background replay is not automatic. After expiry/capacity eviction, a caller must not reuse an old idempotency key.

## Stable pipeline retry IDs
AgentRuntime.runPipeline(..., operationId = null) accepts a caller-owned stable ID for retries; omitted IDs create a new UUID run. The planner validates the ID and derives a fixed 64-character SHA-256 node operation key for checkpoint/chat/memory side effects. A caller must reuse the same operation ID only for the same logical inputs; changed prompt/provider/agent content is rejected by the downstream idempotency fingerprint.

## Remote MCP integration foundation

The first Workspace MCP client slice is implemented under `data/remote/mcp`:
- `WorkspaceMcpClient` implements MCP initialization, protocol negotiation, session headers, JSON-RPC tool discovery/calls and JSON/SSE response decoding.
- `WorkspaceMcpClientFactory` exposes the app's shared Ktor HTTP client through an injectable factory.
- `WorkspaceMcpGateway` publishes Idle/Loading/Success/Empty/Error connection states and rejects tool calls unless the tool was discovered in the active session and explicit approval was supplied.
- `WorkspaceMcpToolAdapter` is registered at application startup through `ToolExecutionGateway`; the static `workspace-mcp` agent capability is approval-required. MCP Studio also routes manual test calls through this audited gateway.
- `SecureSettings` stores the MCP bearer token in the existing encrypted preferences store.

This is a transport/gateway foundation with an initial MCP Studio screen, not a complete production connector. The screen supports endpoint entry, encrypted manual bearer-token storage, connection states and tool discovery. NewGPT still needs an OAuth 2.1 browser/PKCE flow, token refresh/revocation, endpoint persistence, per-tool risk policy, one-time approval binding/audit records, deterministic full regression execution and a live read-only Workspace smoke test. Never treat server-provided tool annotations as authorization. See `docs/integrations/GOOGLE_WORKSPACE_MCP.md` for setup and acceptance gates.

## Tool Catalog
NewGPT contains a declarative AgentToolCatalog with explicit capability classes:
- READ_ONLY
- NETWORK
- FILE_SYSTEM
- ANDROID_UI
- NOTIFICATIONS
- CODE_EXECUTION

Tool declarations are validated by AgentGraphValidator. Built-in tools are not equivalent to runtime permissions; actual integrations require explicit adapters and their own approval boundary.

## Runtime controls
Agent generation can be cancelled from the agent chat. Coroutine cancellation propagates through the repository to the provider/native generation boundary.

## CI artifacts
Every successful main/PR build now assembles the debug APK, builds the debug AAB, runs unit tests, and uploads the resulting Android artifacts to the GitHub Actions run.
