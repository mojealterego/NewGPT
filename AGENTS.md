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
