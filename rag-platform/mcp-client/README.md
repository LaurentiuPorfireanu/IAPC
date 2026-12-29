# `mcp-client` — Epic 2, Story 2 (MCP Client, Tool Discovery, Routing & Resilience)

A Spring Boot 4 / Java 21 microservice acting as the central MCP (Model Context Protocol) dispatcher for the RAG platform. It manages connections and capability handshakes with configured MCP servers, maintains a periodically refreshed tool registry with collision resolution, routes incoming queries (`RAG_ONLY`, `EXTERNAL_TOOL`, or `BOTH`), and enforces resilience policies with automatic fallback to `RAG_ONLY`.

This service is **100% domain-agnostic**: all MCP server endpoints, routing signals, thresholds, resilience limits, and the 20-query routing benchmark are externalized via `application.properties`, environment variables, and JSON resources.

---

## Layered Architecture

```text
com.example.rag.mcp_client
├── config/       # @ConfigurationProperties (McpClientProperties, ToolRegistryProperties,
│                 # RoutingProperties, ResilienceProperties, RagFallbackProperties)
├── controller/   # McpClientController (/api/v1/mcp/client/**) + GlobalExceptionHandler
├── dto/          # Immutable Java records for handshake, registry, routing, and execution
├── repository/   # McpTransportClient (JSON-RPC 2.0 over HTTP), InMemoryToolRegistryRepository,
│                 # RagFallbackClient (REST client for retrieval-post)
└── service/      # McpClientManager, ToolRegistryService, QueryRoutingService,
                  # RoutingEvaluationService, ResilientToolExecutor
```

---

## Implemented Features (Mapped to Story 2)

### Task 1 — Connection & Capability Handshake
* On startup (`ApplicationReadyEvent`, `@Order(1)`), `McpClientManager` performs the MCP JSON-RPC 2.0 handshake (`initialize` followed by `notifications/initialized`) against every enabled server and records `protocolVersion`, `serverInfo`, and negotiated `capabilities`.
* Unavailable servers are handled gracefully without failing startup: they are marked `DISCONNECTED` with failure counters and the last error message.
* A scheduled background job (`@Scheduled`, `app.mcp.client.reconnect-interval-ms`) automatically attempts to reconnect disconnected servers.

### Task 2 — Tool Registry with Periodic Refresh
* On startup (`@Order(2)`) and at a fixed interval (`app.mcp.registry.refresh-interval-ms`), `ToolRegistryService` invokes `tools/list` on all connected servers and atomically swaps the snapshot in `InMemoryToolRegistryRepository`.
* Tracks newly added tools (`addedTools`) and removed tools (`removedTools`) across refreshes.
* **Name collision resolution:** if two or more servers expose a tool with the same name (e.g., `search`), the registry qualifies them as `<serverId>__<toolName>` (configurable via `app.mcp.registry.collision-separator`) while preserving `originalName` for `tools/call`.
* Logs the full registry contents and refresh summary on every refresh cycle.

### Task 3 — Routing Logic (`RAG_ONLY` vs. `EXTERNAL_TOOL` vs. `BOTH`)
`QueryRoutingService` evaluates each incoming query against two externally configured signal groups:
1. **Internal Knowledge Base signals (RAG):** terms indicating internal documentation, protocols, guidelines, policies, handbooks, or archived versions (`app.mcp.routing.rag-signals`).
2. **External Tool signals (MCP):** terms indicating real-time web search (`web-signals`), database aggregations/counts (`database-signals`), or calendar/scheduling lookups (`calendar-signals`).

Each group is mapped to a normalized score:
* `0` matches -> `0.00`
* `1` match -> `0.70`
* `2` matches -> `0.85`
* `3+` matches -> `0.95`

**Routing decision rule** (default `confidenceThreshold = 0.60`):

| Condition | Selected Route | Behavior |
| :--- | :--- | :--- |
| `ragScore >= 0.60` **and** `externalScore >= 0.60` | `BOTH` | Invokes recommended external MCP tools and combines with `retrieval-post`. |
| `ragScore >= 0.60` **and** `externalScore < 0.60` | `RAG_ONLY` | Routes the query directly to the internal RAG pipeline. |
| `externalScore >= 0.60` **and** `ragScore < 0.60` | `EXTERNAL_TOOL` | Selects and invokes matching external MCP tools from the registry. |
| `ragScore < 0.60` **and** `externalScore < 0.60` | **Ambiguous -> Fallback (`RAG_ONLY`)** | Marks `ambiguous = true` and applies `app.mcp.routing.ambiguous-fallback`. |

* **Automated routing evaluation:** the 20-query test set in `src/main/resources/eval/routing-test-set.json` is verified in `QueryRoutingServiceTest` (target `>= 85%`, current result `20/20 = 100%`) and exposed via `GET /api/v1/mcp/client/eval/routing`.

### Task 4 — Resilience & RAG-Only Fallback
* **Timeouts & retry limit:** every `tools/call` enforces `app.mcp.resilience.request-timeout-ms`, `max-retries`, and `retry-backoff-ms`.
* **Result-size cap:** tool outputs exceeding `app.mcp.resilience.max-result-bytes` are safely truncated on UTF-8 character boundaries with the `...[TRUNCATED]` suffix and flagged with `truncated = true`.
* **Automatic fallback to `RAG_ONLY`:** if an MCP server crashes mid-request or fails all retry attempts, the server is marked `DISCONNECTED` (for automatic reconnection) and `ResilientToolExecutor` falls back to `retrieval-post` (`POST /api/v1/retrieve/post/answer`), returning a valid response with `effectiveRoute = "RAG_ONLY"` and `fallbackTriggered = true`.

---

## REST API Endpoints (`/api/v1/mcp/client`)

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/v1/mcp/client/servers` | Lists configured MCP servers, connection states, and negotiated capabilities. |
| `POST` | `/api/v1/mcp/client/servers/{serverId}/reconnect` | Forces an immediate reconnect and capability handshake for a specific server. |
| `GET` | `/api/v1/mcp/client/tools` | Lists all active tools in the Tool Registry (including collision-resolved names). |
| `POST` | `/api/v1/mcp/client/tools/refresh` | Triggers a manual registry refresh and returns the diff (`addedTools`, `removedTools`, `collidedToolNames`, `failedServers`). |
| `POST` | `/api/v1/mcp/client/route` | Evaluates the routing rule for `{"query": "..."}` and returns the decision and recommended tools. |
| `GET` | `/api/v1/mcp/client/eval/routing` | Runs the 20-query routing benchmark and returns the accuracy report. |
| `POST` | `/api/v1/mcp/client/execute` | Executes `{"query": "...", "toolName": null, "arguments": {}}` with routing, timeouts, retries, size capping, and `RAG_ONLY` fallback. |

---

## Configuration (No Secrets in Repo)

| Environment Variable | Default Value | Description |
| :--- | :--- | :--- |
| `SERVER_PORT` | `8085` | Local HTTP port (`8080` inside Docker). |
| `EUREKA_URI` | `http://localhost:8761/eureka/` | Eureka service discovery URL. |
| `MCP_KB_SERVER_URL` | `http://mcp-kb-server:8080/mcp` | JSON-RPC endpoint for the KB MCP server (Story 1). |
| `MCP_KB_SERVER_ENABLED` | `true` | Enables or disables connection to `kb-server`. |
| `MCP_TOOLS_SERVER_URL` | `http://mcp-tools:8080/mcp` | JSON-RPC endpoint for external tool servers (Story 3). |
| `MCP_TOOLS_SERVER_ENABLED` | `true` | Enables or disables connection to `external-tools`. |
| `APP_MCP_CONNECT_TIMEOUT_MS` | `3000` | TCP connect timeout (ms). |
| `APP_MCP_REQUEST_TIMEOUT_MS` | `5000` | Default request timeout for handshake and `tools/list` (ms). |
| `APP_MCP_RECONNECT_INTERVAL_MS` | `15000` | Scheduled reconnection interval for `DISCONNECTED` servers (ms). |
| `APP_MCP_REFRESH_INTERVAL_MS` | `30000` | Periodic Tool Registry refresh interval (ms). |
| `APP_MCP_COLLISION_SEPARATOR` | `__` | Separator used to qualify colliding tool names. |
| `APP_MCP_AMBIGUOUS_FALLBACK` | `RAG_ONLY` | Fallback route applied to ambiguous queries. |
| `APP_MCP_ROUTING_THRESHOLD` | `0.60` | Minimum score required to activate a route. |
| `APP_MCP_ROUTING_TARGET_ACCURACY` | `0.85` | Target accuracy threshold for the 20-query evaluation benchmark. |
| `APP_MCP_RESILIENCE_TIMEOUT_MS` | `5000` | Per-attempt timeout for `tools/call` (ms). |
| `APP_MCP_MAX_RETRIES` | `2` | Maximum retry attempts after an initial failure. |
| `APP_MCP_RETRY_BACKOFF_MS` | `300` | Delay between retry attempts (ms). |
| `APP_MCP_MAX_RESULT_BYTES` | `32768` | Maximum UTF-8 byte size retained from a tool response. |
| `RAG_FALLBACK_URL` | `http://retrieval-post:8080/api/v1/retrieve/post/answer` | Endpoint of `retrieval-post` used for `RAG_ONLY` fallback. |
| `RAG_FALLBACK_TIMEOUT_MS` | `15000` | Timeout for the RAG fallback HTTP call (ms). |

---

## Running & Testing (Isolated Mode)

All **29 automated tests** (unit, controller, transport, 20-query routing benchmark, and mid-request server kill fallback) run completely offline using local embedded mock HTTP servers (no Docker, Eureka, or Ollama required):

```powershell
# From the rag-platform/ directory
mvn -f mcp-client/pom.xml test
```

To start the service locally:

```powershell
mvn -f mcp-client/pom.xml spring-boot:run
```

---
