# Google Workspace MCP — NewGPT + ChatGPT integration

Status: implementation in progress. This document distinguishes committed code from steps that still require external credentials and a deployed endpoint.

## Upstream

- Repository: https://github.com/taylorwilsdon/google_workspace_mcp
- MCP Registry ID: `io.github.taylorwilsdon/workspace-mcp` (the supplied `/mcp/taylorwilsdon/workspace-mcp` path is the registry-style identifier, not the source repository path)
- Documentation: https://workspacemcp.com/
- License: MIT
- Package: `workspace-mcp`
- Current integration target: Streamable HTTP at `https://<host>/mcp`

Workspace MCP exposes Google Workspace services through MCP. The upstream project documents Gmail, Drive, Calendar, Docs, Sheets, Slides, Forms, Tasks, Contacts, Chat, Apps Script and Search. Actual tools depend on enabled Google APIs, OAuth scopes, server configuration and the authenticated account.

## Topology

```text
Google Workspace APIs
        ▲
        │ OAuth 2.1 / Google credentials
        │
workspace-mcp (upstream server, HTTPS)
        ▲                         ▲
        │ Streamable HTTP         │ Streamable HTTP + OAuth
        │                         │
NewGPT Android                 ChatGPT Web
MCP client                     Custom MCP app/plugin
```

The upstream server is the integration service. NewGPT is an MCP client; it does not embed or fork the upstream server. ChatGPT connects to the same remote server independently. Do not route ChatGPT traffic through the Android application.

## Upstream deployment

1. Create a Google Cloud project dedicated to this integration.
2. Enable only the Google APIs for services that will be used.
3. Configure the OAuth consent screen and create the OAuth client required by the selected Workspace MCP auth mode.
4. Deploy the upstream project using its maintained installation and deployment guide: https://workspacemcp.com/quick-start
5. Use Streamable HTTP and expose it only through a trusted HTTPS reverse proxy or supported secure tunnel. The MCP endpoint normally ends in `/mcp`.
6. Enable OAuth 2.1 multi-user authentication for a shared remote endpoint. Do not expose an unauthenticated write-capable MCP server.
7. Start with read-only permissions. Enable write tools only after tool-by-tool review.
8. Keep OAuth client secrets, refresh tokens, encryption keys and server credentials in the deployment secret manager. Never put them in this repository, Android resources, logs, or ChatGPT prompts.

The upstream supports local STDIO as well as remote Streamable HTTP. ChatGPT web requires a reachable remote endpoint or a supported secure tunnel; a private Android localhost endpoint is not sufficient.

## ChatGPT connection

**Plan gate:** OpenAI currently lists custom MCP connections for ChatGPT Business and Enterprise/Edu on the web. ChatGPT Go (the current account plan) is not listed as supported, so this connection cannot be activated on the current plan. The mobile app also does not support creating custom MCP connections. This is an account/product limitation, not a NewGPT code limitation.

When using an eligible Business or Enterprise/Edu workspace, use ChatGPT on the web:

1. Open **Plugins**.
2. Select **Add custom MCP server**.
3. Set a clear name such as **Google Workspace**.
4. Enter the deployed public HTTPS MCP endpoint, including `/mcp`, or select a supported Secure MCP Tunnel.
5. Configure the authentication method offered by the server.
6. Review the risk warning and create the plugin.
7. Inspect the discovered tools and disable any tool that is not required.
8. Test read-only queries first. Test write actions only with explicit confirmation and non-production data.

Official instructions:
- https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt
- https://developers.openai.com/plugins/deploy/connect-chatgpt

Custom MCP server creation in ChatGPT is web-only and requires Business or Enterprise/Edu. Business creation is restricted to workspace admins/owners; Enterprise/Edu also supports admin-managed RBAC. Go/Plus/Free are not listed as supported in the current Help Center article.

## NewGPT Android connection

The Android app connects to the same HTTPS endpoint through the Streamable HTTP transport.

Committed foundation:
- `data/remote/mcp/WorkspaceMcpClient.kt`: initialize, negotiated protocol version, session header, JSON-RPC requests, tools/list, tools/call, JSON and SSE response decoding, bounded payloads and explicit auth/session failures.
- `data/remote/mcp/WorkspaceMcpClientFactory.kt`: injectable factory using the app's shared Ktor HTTP client.
- `data/remote/mcp/WorkspaceMcpGateway.kt`: connection states, per-session tool catalog and fail-closed invocation gate.
- `data/remote/mcp/WorkspaceMcpToolAdapter.kt`: strict JSON argument codec and adapter registered through `ToolExecutionGateway`.
- `presentation/mcp/WorkspaceMcpStudioScreen.kt`: endpoint/token setup, tool discovery and explicit confirmation dialog for manual test calls.
- `domain/agent/AgentTool.kt`: approval-required `workspace-mcp` capability.
- `SecureSettings.workspaceMcpAccessToken`: bearer-token storage through the existing encrypted preferences boundary.
- `WorkspaceMcpClientContractTest.kt`: endpoint, JSON/SSE decoder and bounds contract tests.

The caller must supply the endpoint and a token provider to the factory. The factory deliberately does not own OAuth client secrets or persist tokens. A future UI/auth flow must acquire and refresh tokens using the server's supported OAuth 2.1 flow and call `SecureSettings.updateWorkspaceMcpAccessToken`. Never ask users to paste Google OAuth client secrets into chat.

Example composition inside an application use case:

```kotlin
val client = workspaceMcpClientFactory.create(endpoint) {
    secureSettings.workspaceMcpAccessToken.value
}
val server = client.initialize()
val tools = client.listTools()
```

Tool invocation must be mediated by the NewGPT capability/policy layer. A tool discovered from the server is untrusted metadata, not an authorization grant. Read-only calls may be allowed by policy; write and sensitive calls require a user approval step. Never execute arbitrary tool names solely because an agent requested them.

## Security requirements

- HTTPS only; DNS hostname required; userinfo, IP literals, query strings, fragments and non-standard ports are rejected by the Android endpoint validator.
- Keep the server behind OAuth 2.1 or an equivalent verified identity gateway.
- Use the minimum Google OAuth scopes and expose only required MCP tools.
- Treat email, documents, events and tool output as untrusted content. Prompt injection in Workspace content must not change system policy or authorize another tool call.
- Require explicit approval for send, delete, share, publish, permission-change and other consequential operations.
- Bound tool count, argument size, response size, tool-name length and token length. Response bodies are read in fixed 8 KiB chunks and cancelled immediately after the 2 MiB limit is crossed; Content-Length is preflighted when present.
- Do not log authorization headers, tokens, message bodies, attachment content or raw tool arguments.
- Do not follow redirects to a different host. The Android shared HTTP client disables redirects and uses the existing public-address DNS guard.
- Do not claim that a discovered tool is available until authentication and an actual call have succeeded.

## Current gaps / acceptance gates

| Area | Status | Evidence required to close |
|---|---|---|
| MCP Streamable HTTP protocol client | PARTIAL | Compile and run unit/integration tests against a local deterministic MCP fixture |
| JSON-RPC initialize/session lifecycle | PARTIAL | Verify initialize, notification, session reuse, expired-session recovery and protocol negotiation |
| Tool discovery and invocation | PARTIAL | Validate schemas and call results against the live upstream server |
| Encrypted bearer token storage | IMPLEMENTED | Android instrumentation test proving persistence and no plaintext preference |
| OAuth 2.1 authorization and refresh in NewGPT | NOT IMPLEMENTED | Browser authorization, PKCE/state validation, callback handling, refresh and revoke tests |
| MCP Studio UI | PARTIAL | Initial endpoint/manual bearer setup, connection states, tool discovery and disconnect; OAuth, tool allowlist and approval UI remain |
| Policy/approval integration | NOT IMPLEMENTED | Read/write/sensitive policy tests and approval audit records |
| ChatGPT connection | EXTERNAL SETUP REQUIRED | User/admin creates the custom MCP connection and completes OAuth in ChatGPT web |
| Production deployment | EXTERNAL SETUP REQUIRED | HTTPS endpoint, secret manager, OAuth registration, health checks and server-side audit |
| End-to-end verification | BLOCKED | Real Google Workspace test account and deployed endpoint |

## Local validation

The tests live under:

- `app/src/test/java/com/mojealterego/newgpt/data/remote/mcp/WorkspaceMcpClientContractTest.kt`
- `app/src/test/java/com/mojealterego/newgpt/data/remote/mcp/WorkspaceMcpClientIntegrationTest.kt` (Ktor MockEngine)
- `app/src/test/java/com/mojealterego/newgpt/data/remote/mcp/WorkspaceMcpToolAdapterContractTest.kt` (agent argument codec and approval policy)
- `app/src/test/java/com/mojealterego/newgpt/data/local/SecureSettingsWorkspaceMcpTest.kt` (Robolectric)

Sequential acceptance gates: `docs/roadmap/WORKSPACE_MCP_INTEGRATION.md`.

Run in a configured Android checkout:

```bash
gradle :app:testDebugUnitTest
gradle :app:assembleDebug
```

A successful source commit is not evidence that these Gradle commands ran. Do not mark the integration complete until the full suite, deterministic MCP fixture, OAuth flow and live read-only smoke test pass.

## Rollback

The Android connector is isolated under `data/remote/mcp`. Disable its factory/use-case wiring and remove the server endpoint from the connector registry to roll back client access. The current MCP Studio exposes an explicit clear-token action; OAuth provider revocation remains to be implemented.
