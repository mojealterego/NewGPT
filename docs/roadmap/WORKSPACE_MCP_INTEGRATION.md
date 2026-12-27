# Workspace MCP integration roadmap

Target repository: `mojealterego/NewGPT`  
Target branch: `main`  
Upstream: `taylorwilsdon/google_workspace_mcp`  
MCP registry identity: `io.github.taylorwilsdon/workspace-mcp`

This roadmap is sequential. A stage is not complete because files were committed; it closes only after its acceptance evidence is recorded. Do not mark unexecuted tests as PASS.

## Stage MCP-01 — Upstream source audit

**Status: PASS (source inspection only)**

- [x] Confirm the upstream repository and MIT license.
- [x] Confirm the upstream exposes Google Workspace services through MCP.
- [x] Confirm Streamable HTTP is the remote transport used by the NewGPT/ChatGPT integration.
- [x] Record OAuth, deployment, least-privilege and prompt-injection requirements.

Evidence: upstream repository README, `pyproject.toml`, `server.json`, official Workspace MCP documentation.

## Stage MCP-02 — Android Streamable HTTP transport

**Status: IMPLEMENTED IN SOURCE; BUILD NOT VERIFIED**

- [x] Add an injectable client factory.
- [x] Implement JSON-RPC initialize and initialized notification.
- [x] Capture MCP session ID and negotiate protocol version.
- [x] Implement tools/list and tools/call.
- [x] Decode JSON responses and consume SSE events until the matching JSON-RPC response ID is received.
- [x] Enforce a bounded per-request timeout and cancel rejected/oversized response bodies.
- [x] Validate HTTPS endpoint shape and bound tool/argument/response/token sizes.
- [x] Reject HTTP auth failures, expired sessions, malformed envelopes and mismatched response IDs.
- [ ] Execute Android/Kotlin compilation and the full Gradle unit-test suite.

Files: `WorkspaceMcpClient.kt`, `WorkspaceMcpClientFactory.kt`.

## Stage MCP-03 — Credential boundary

**Status: IMPLEMENTED IN SOURCE; TEST NOT EXECUTED**

- [x] Store the MCP bearer token in the existing encrypted preferences store.
- [x] Reject control characters and oversized token values.
- [x] Keep OAuth client secrets out of the Android app and source repository.
- [x] Add a persistence/header-injection regression test.
- [ ] Execute the Robolectric test and verify the resulting Android encrypted storage behavior.

File: `SecureSettings.kt`.

## Stage MCP-04 — Gateway and tool approval

**Status: PARTIAL**

- [x] Add Idle/Loading/Success/Empty/Error connection states.
- [x] Discover and bound tool metadata per live MCP session.
- [x] Reject duplicate or malformed tool names.
- [x] Reject tool calls outside the discovered tool set.
- [x] Require explicit approval for each tool invocation at the gateway boundary.
- [ ] Bind approvals to user, tool, canonical arguments, expiry and one-time nonce.
- [ ] Persist an auditable execution receipt without storing secrets or raw sensitive content.
- [ ] Add independent read/write/sensitive risk policy; never trust server annotations as authorization.

File: `WorkspaceMcpGateway.kt`.

## Stage MCP-05 — OAuth 2.1 client lifecycle

**Status: NOT IMPLEMENTED**

- [ ] Discover protected-resource and authorization-server metadata.
- [ ] Implement authorization code + PKCE with cryptographically random state and verifier.
- [ ] Validate redirect URI, state, issuer and token audience.
- [ ] Handle token expiry, refresh, revocation and logout.
- [ ] Persist tokens only in encrypted storage.
- [ ] Add deterministic tests for success, denial, replay, state mismatch, invalid issuer, expired refresh token and cancellation.

A manually supplied bearer token is a temporary test hook, not the production authentication flow.

## Stage MCP-06 — MCP Studio UI

**Status: PARTIAL — initial MCP Studio screen committed**

- [x] Add endpoint entry with strict validation in the transport boundary.
- [x] Add Idle/Loading/Success/Empty/Error connection-state display.
- [x] Add discovered tool catalog display; discovery does not grant execution permission.
- [x] Add manual bearer-token entry stored through encrypted settings and a clear-token action (temporary test path only).
- [x] Add disconnect action.
- [ ] Add OAuth 2.1 browser/PKCE connect and account identity display.
- [ ] Persist endpoint configuration and per-tool enable/disable policy.
- [ ] Add per-tool risk and permission settings.
- [x] Add an explicit confirmation dialog for manual MCP Studio tool calls.
- [ ] Bind approvals to user, tool, canonical arguments, expiry and one-time nonce; add per-risk-class write/sensitive policy.

## Stage MCP-07 — Agent Runtime integration

**Status: PARTIAL — audited adapter registration committed**

- [x] Add an approval-required `workspace-mcp` capability to the agent tool catalog.
- [x] Register a strict MCP adapter at application startup through `ToolExecutionGateway`.
- [x] Route MCP Studio manual test calls through the audited capability gateway.
- [x] Enforce discovered-tool membership and explicit approval before MCP invocation.
- [ ] Wire model/Agent Runtime tool-call requests into `ToolExecutionGateway` (the current Agent Runtime does not yet execute this adapter automatically).
- [ ] Expose only per-user enabled tools to agents after policy review.
- [ ] Prevent prompt-injected Workspace content from changing policy or tool permissions.
- [ ] Enforce per-call deadlines, cancellation, argument limits and output redaction end-to-end.
- [ ] Add idempotency keys for retry-safe workflows where the upstream operation supports them.
- [ ] Add end-to-end tests for read, write approval, denied call, timeout, cancellation and server outage.

## Stage MCP-08 — ChatGPT connection

**Status: BLOCKED — deployment credentials and an eligible ChatGPT workspace are required**

- [ ] Deploy Workspace MCP at a trusted HTTPS endpoint with OAuth 2.1.
- [ ] Connect it through ChatGPT web's custom MCP server flow or a supported secure tunnel.
- [ ] Review discovered tools and disable unneeded write-capable tools.
- [ ] Complete an authenticated read-only smoke test.
- [ ] Test write operations only with explicit confirmation and non-production data.

OpenAI currently lists custom MCP connections for ChatGPT Business and Enterprise/Edu on web only. The current ChatGPT Go plan is not eligible; this gate remains blocked unless the account is moved to an eligible workspace. ChatGPT mobile does not support creating custom MCP connections.

## Stage MCP-09 — Verification

**Status: TESTS ADDED; EXECUTION BLOCKED IN THIS SESSION**

- [x] Add pure contract tests for endpoint validation, JSON/SSE decoding, size bounds and approval policy.
- [x] Add MockEngine integration tests for initialize → tools/list → tools/call and unauthorized responses.
- [x] Add a Robolectric test for encrypted token persistence and injection rejection.
- [ ] Run `gradle :app:testDebugUnitTest` in a complete Android checkout.
- [ ] Run `gradle :app:assembleDebug` with the repository's pinned JDK/SDK/NDK/CMake toolchain.
- [ ] Run a deterministic local MCP fixture with malformed JSON, SSE, oversized body, HTTP 401/403/404/429/5xx, timeout, cancellation and duplicate tools.
- [ ] Run a live read-only smoke test against the deployed Workspace MCP server and a dedicated test Google account.
- [ ] Record p50/p95/p99 latency, peak memory, request/response sizes and redaction evidence.

## Stage MCP-10 — Production acceptance

**Status: BLOCKED BY MCP-05, MCP-06, MCP-07, MCP-08 AND MCP-09**

Production acceptance requires all prior stages to close. No stage may be marked PASS based solely on a source commit, static inspection, mocked response or configured CI job.
