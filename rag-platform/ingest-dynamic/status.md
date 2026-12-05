# Story 2: Dynamic Ingestion Resources (`ingest-dynamic`)

## Overview
The `ingest-dynamic` microservice handles dynamic external data ingestion, non-destructive document versioning, version-aware retrieval, automated ingestion pipelines (directory watcher, HMAC-authenticated webhooks, and asynchronous large-file uploads), and outbound fetch security. It follows a strict Layered Architecture (`controller/`, `service/`, `repository/`, `dto/`, `config/`) and is built to be completely domain-agnostic so it can serve any industry without code changes.

---

## Progress Summary

| Task | Description | Status |
| :--- | :--- | :--- |
| **Task 1: Internet Ingestion** | Multi-source fetching (`WEB_PAGE`, `REMOTE_PDF`, `REPO_DOC`), boilerplate cleanup, metadata enrichment, and batch error isolation | **Done** |
| **Task 2: Versioning** | Non-destructive version archiving (`version`, `is_latest`, `valid_from`), duplicate guards, and latest vs. historical retrieval | **Done** |
| **Task 3: Automation** | Folder watcher (<30s), HMAC webhook receiver, event deduplication, retry queue with exponential backoff, and async large-file (>10 MB) ingestion | **Done** |
| **Task 4: Security** | SSRF protection, domain allowlist, HTTPS enforcement, payload size/content-type limits, redirect validation, and script sanitization | **Done** |

---

## Completed Tasks

### Task 1: Internet Ingestion — **Done**

#### Implementation Details
- **HTTP Entry Point & Validation (`DynamicIngestController`):**
    - Exposes `POST /api/v1/ingest/dynamic/internet` (accessible via the API Gateway at `/ingest-dynamic/api/v1/ingest/dynamic/internet`).
    - Validates that the request payload and `sources` list are non-null and non-empty—returning `400 Bad Request` on invalid input—and delegates batch execution to `InternetIngestionService`.
- **Multi-Source Fetching & Parsing (`InternetIngestionService` + `SafeHttpFetcher` + `ContentSanitizer`):**
    - **`WEB_PAGE`:** Fetches HTML safely via `SafeHttpFetcher`, removes layout boilerplate elements defined in `app.ingest.boilerplate-selectors` (`nav`, `footer`, `header`, `aside`, `script`, `style`, `noscript`, `iframe`, `.cookie-banner`, `#cookie-banner`, `.cookie-consent`, `.advertisement`), sanitizes scripts and active content via `ContentSanitizer`, extracts the document title and clean body text, and rejects blank pages.
    - **`REMOTE_PDF`:** Downloads remote PDF bytes through `SafeHttpFetcher` (verifying HTTP 2xx status codes, allowed MIME types, and bounded byte limits) and parses pages into Spring AI `Document` objects using `PagePdfDocumentReader`.
    - **`REPO_DOC`:** Downloads raw UTF-8 text or Markdown documentation from third-party repositories through `SafeHttpFetcher`, sanitizes embedded active markup while preserving Markdown formatting, and validates that the content is non-empty.
- **Chunking & Metadata Schema:**
    - Splits extracted documents into chunks via Spring AI's `TokenTextSplitter` (`app.ingest.chunk-size`, `app.ingest.min-chunk-size-chars`).
    - Attaches a standardized metadata payload to every chunk before persisting via `VectorStore.add(...)`:
        - `doc_id` — Logical document identifier (defaults to the source `url` if omitted).
        - `source_url` & `source` — Original URL or local file URI of the ingested resource.
        - `fetch_date` — ISO-8601 UTC timestamp recording when the resource was fetched.
        - `source_type` — Source category (`WEB_PAGE`, `REMOTE_PDF`, `REPO_DOC`, or `LOCAL_FILE`).
        - `org_unit` — Organizational unit identifier (defaults to `"default"` if omitted) to support downstream multi-tenant isolation filters.
        - `chunk_index` — Zero-based sequential chunk position within the source document to support downstream neighbor stitching.
- **Batch Failure Isolation & Logging:**
    - Processes each `SourceItem` inside an independent `try/catch` block. When a URL is unreachable, blocked by security policy, returns a non-2xx HTTP status, or yields empty content, the service logs an `ERROR` with details, records `success: false` in `BatchIngestResult.outcomes`, and continues ingesting the remaining sources in the batch.

#### Endpoint & Payloads
- **Endpoint:** `POST /api/v1/ingest/dynamic/internet`

**Example Request (`InternetIngestRequest`):**
```json
{
  "sources": [
    {
      "url": "https://docs.spring.io/spring-ai/reference/index.html",
      "type": "WEB_PAGE",
      "docId": "sample-handbook",
      "orgUnit": "unit-a"
    },
    {
      "url": "https://example.org/guide.pdf",
      "type": "REMOTE_PDF",
      "docId": "sample-pdf-guide",
      "orgUnit": "unit-a"
    },
    {
      "url": "https://raw.githubusercontent.com/spring-projects/spring-ai/main/README.md",
      "type": "REPO_DOC",
      "docId": "sample-repo-readme"
    }
  ]
}
```

**Response Structure (`BatchIngestResult`):**
- Returns `totalRequested`, `succeeded`, `failed`, and `outcomes` (each entry containing `url`, `success`, `chunksStored`, and a status or error `message`).

#### Automated Tests
- **`InternetIngestionServiceTest`:** Uses a local embedded `HttpServer` and mocked `VectorStore` to verify HTML boilerplate removal, remote PDF parsing, third-party repository document ingestion, metadata enrichment, single-source failure isolation within a batch, and strict SSRF rejection.
- **`DynamicIngestControllerTest`:** Verifies HTTP `200 OK` JSON responses for valid batches and HTTP `400 Bad Request` responses when `sources` is empty.

---

### Task 2: Versioning — **Done**

#### Implementation Details
- **Non-Destructive Version Persistence (`VectorVersionRepository` + `InternetIngestionService`):**
    - **Version Resolution & Duplicate Guard:** Accepts an optional `version` string per `SourceItem` (e.g., `"v1"`, `"v2"`) or auto-increments (`"v" + (countDistinctVersions + 1)`) when omitted. Queries the vector table before persisting to reject duplicate `(doc_id, version)` pairs so existing versions cannot be overwritten.
    - **Archiving Previous Versions:** Within a `@Transactional` boundary, `VectorVersionRepository.markPreviousVersionsNotLatest(docId)` executes a SQL `UPDATE` using PostgreSQL `jsonb_set` on the metadata column to set `is_latest = false` for all active chunks belonging to that `doc_id`. Previous chunks and embeddings remain in the store with their original `valid_from` timestamps preserved.
    - **Active Version Metadata:** Every newly inserted chunk is tagged with `version`, `is_latest: true`, and `valid_from` (ISO-8601 UTC timestamp).
- **Version-Aware Search (`VersionedSearchService` & `DynamicIngestController`):**
    - Exposes `GET /api/v1/ingest/dynamic/search` accepting `query` (required), `docId` (optional), `version` (optional), and `topK` (optional, default `5`), returning `400 Bad Request` for blank queries or `topK <= 0`.
    - Constructs metadata filter expressions via Spring AI's `FilterExpressionBuilder`:
        - **Default Search (`version` omitted):** Filters by `is_latest == true` (combined with `doc_id == <docId>` when supplied) so queries return only the current active version.
        - **Explicit Version Search (`version` provided, e.g., `version=v1`):** Filters by `version == <version>` so older versions can be retrieved and audited on demand.

#### Endpoints & Payloads
- **Ingest a Specific Version:** `POST /api/v1/ingest/dynamic/internet` (include an optional `"version": "v1"` field in any source object).
- **Search Latest Version (Default):**
  ```http
  GET /api/v1/ingest/dynamic/search?query=policy+guidelines&docId=sample-handbook&topK=5
  ```
- **Search a Specific Older Version:**
  ```http
  GET /api/v1/ingest/dynamic/search?query=policy+guidelines&docId=sample-handbook&version=v1&topK=5
  ```

**Response Structure (`VersionedSearchResult`):**
- Returns `query`, `requestedVersion` (`"latest"` when omitted, or the explicit version requested), `totalHits`, and `hits` (each containing chunk `id`, `content`, and full `metadata`).

#### Automated Tests
- **`DocumentVersioningTest`:** Simulates an in-memory vector store honoring `Filter.Expression` across two versions (`v1` and `v2`) of the same `doc_id`:
    - Verifies that ingesting `v2` retains `v1` chunks in the store with `is_latest=false` and their original `valid_from` intact.
    - Verifies that default search returns only `v2` (`is_latest=true`).
    - Verifies that explicit search with `version="v1"` returns `v1` (`is_latest=false`).
    - Verifies failure paths: duplicate `(doc_id, version)` ingestion is rejected without corrupting stored chunks, and blank search queries throw `IllegalArgumentException`.

---

### Task 3: Automation — **Done**

#### Implementation Details
- **Scheduled Directory File Watcher (`DirectoryFileWatcherService`):**
    - Polls the configured directory (`app.ingest.automation.watcher.directory`) every 10 seconds (`app.ingest.automation.watcher.poll-interval-ms`, well under the 30-second SLA) using SHA-256 file snapshots across supported extensions (`pdf`, `txt`, `md`, `html`).
    - Automatically detects **added** files (`FILE_ADDED` -> ingests `v1`), **modified** files (`FILE_MODIFIED` -> archives `v1` as `is_latest=false` and activates `v2`), and **deleted** files (`FILE_DELETED` -> marks existing chunks `is_latest=false` via `VectorVersionRepository.markPreviousVersionsNotLatest(docId)`).
- **HMAC-Authenticated Webhook Receiver (`WebhookController` + `HmacSignatureVerifier`):**
    - Exposes `POST /api/v1/ingest/dynamic/webhook` (with alias `POST /api/v1/ingest/webhook`).
    - Verifies the `X-Webhook-Signature` header (`sha256=<hex>`) against the exact raw HTTP request body bytes using `HmacSHA256` and constant-time `MessageDigest.isEqual(...)` with `VENDOR_WEBHOOK_SECRET`.
    - Rejects missing or invalid signatures with `401 Unauthorized`, malformed payloads with `400 Bad Request`, duplicate events with `200 OK` (`DUPLICATE_IGNORED`), and accepted notifications with `202 Accepted` (`QUEUED`).
- **Event Deduplication & Exponential Backoff Retry Queue (`IngestionJobQueueService`):**
    - Tracks processed event keys in a TTL-bounded concurrent map (`app.ingest.automation.dedup-ttl-seconds`) so repeated webhook or file notifications are safely ignored.
    - Executes jobs asynchronously on Java 21 virtual threads. Transient failures retry with exponential backoff (`initialBackoffMs * multiplier^(attempt - 1)` up to `maxAttempts`) with `WARN` logs per retry and `ERROR` logs + dead-letter tracking on permanent failure. Permanent policy or validation errors (`SecurityViolationException`, `IllegalArgumentException`) fail immediately without retrying.
- **Asynchronous Large-File Upload (>10 MB) (`AsyncDocumentUploadService` + `IngestionConfig` + `DynamicIngestController`):**
    - Enables `@EnableAsync` with a Java 21 Virtual Thread executor (`ingestionTaskExecutor`) and multipart upload limits up to `50MB`.
    - `POST /api/v1/ingest/dynamic/upload` validates file type/content, stages the upload to a temporary file on disk, returns `202 Accepted` immediately with a `jobId`, processes chunks asynchronously via `InternetIngestionService.ingestLocalFile(...)`, and deletes the temp file upon completion or failure.
    - `GET /api/v1/ingest/dynamic/jobs/{jobId}` returns real-time job status (`QUEUED`, `PROCESSING`, `COMPLETED`, `FAILED`) or `404 Not Found`.

#### Endpoints & Payloads
- **Vendor Webhook:** `POST /api/v1/ingest/dynamic/webhook` (Header: `X-Webhook-Signature: sha256=<hmac-hex>`)
  ```json
  {
    "eventId": "evt-101",
    "eventType": "DOCUMENT_PUBLISHED",
    "sourceUrl": "https://raw.githubusercontent.com/spring-projects/spring-ai/main/README.md",
    "sourceType": "REPO_DOC",
    "docId": "webhook-doc-1",
    "version": "v1"
  }
  ```
- **Async Multipart Upload:**
  ```http
  POST /api/v1/ingest/dynamic/upload?docId=large-doc-1
  Content-Type: multipart/form-data (part: file)
  ```
- **Poll Async Upload Status:**
  ```http
  GET /api/v1/ingest/dynamic/jobs/{jobId}
  ```

#### Automated Tests
- **`DirectoryFileWatcherServiceTest`:** Verifies detection of added, modified, and deleted files in a temporary directory and asserts the enqueued job types.
- **`IngestionJobQueueServiceTest`:** Verifies duplicate event suppression, exponential backoff calculation (`1000ms` -> `2000ms`), retry scheduling, and dead-letter recording after exhausting attempts.
- **`WebhookControllerTest`:** Verifies `401 Unauthorized` on invalid signatures, `202 Accepted` (`QUEUED`) on valid HMAC signatures, and `200 OK` (`DUPLICATE_IGNORED`) on duplicate deliveries.
- **`AsyncDocumentUploadServiceTest`:** Verifies `QUEUED` -> `COMPLETED` and `FAILED` state transitions, temporary file cleanup, and rejection of empty or unsupported file types.
- **`DynamicIngestIntegrationTest` (`@SpringBootTest`):** Boots the full Spring web context with mocked `VectorStore`/`DataSource` to verify HTTP status codes and JSON payloads across `/internet`, `/webhook`, `/upload`, and `/jobs/{jobId}`.

---

### Task 4: Security — **Done**

#### Implementation Details
- **SSRF & URL Policy Enforcement (`UrlSecurityValidator` + `SecurityProperties`):**
    - Enforces HTTPS-only URLs (`app.ingest.security.https-only=true`) and domain allowlisting (`app.ingest.security.allowed-domains`).
    - Blocks known loopback and cloud metadata hostnames (`localhost`, `*.localhost`, `*.internal`, `metadata.google.internal`, `metadata.goog`, `instance-data`).
    - Resolves DNS and validates every returned IPv4/IPv6 address, blocking loopback (`127.0.0.0/8`, `::1`), RFC 1918 private networks (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), link-local / cloud metadata (`169.254.0.0/16`, `fe80::/10`), CGNAT (`100.64.0.0/10`), IPv6 ULAs (`fc00::/7`), and IPv4-mapped IPv6 private addresses.
- **Hardened HTTP Fetching (`SafeHttpFetcher`):**
    - Enforces configurable connect and read timeouts (`connect-timeout-ms`, `read-timeout-ms`).
    - Disables automatic HTTP redirects (`HttpClient.Redirect.NEVER`) and manually validates every redirect hop (up to `max-redirects`) through `UrlSecurityValidator` to prevent redirect-based SSRF bypasses.
    - Enforces an allowed `Content-Type` list (`text/html`, `text/plain`, `text/markdown`, `application/pdf`, `application/json`).
    - Enforces `max-size-bytes` both via `Content-Length` header check and via bounded stream reading (aborts mid-stream if an unannounced payload exceeds the limit).
- **Content Sanitization (`ContentSanitizer`):**
    - Strips `<script>`, `<noscript>`, `<iframe>`, `<object>`, `<embed>`, `<applet>`, `<style>`, `<svg>`, `<math>`, `<form>`, `<input>`, `<button>`, `<meta>`, and `<link>` elements.
    - Removes inline `on*` event handlers (`onclick`, `onerror`, etc.) and `javascript:`, `vbscript:`, and `data:` URIs before enforcing Jsoup's `Safelist` and removing non-printable control characters.

#### Documented Negative Security Test Matrix
| Security Control | Automated Test Class & Method | Expected Outcome |
| :--- | :--- | :--- |
| Cloud metadata SSRF (`169.254.169.254`, `metadata.google.internal`) | `UrlSecurityValidatorTest`, `InternetIngestionServiceTest`, `DynamicIngestIntegrationTest` | Blocked (`SSRF_BLOCKED` / `HTTPS_ONLY`), `0` chunks stored |
| Loopback & private IPv4/IPv6 ranges (`localhost`, `127.0.0.1`, `10.x`, `172.16.x`, `192.168.x`, `::1`, `fc00::1`, `fe80::1`) | `UrlSecurityValidatorTest#blocksLocalhostAndMetadataHostnames`, `#blocksDnsRebindingToPrivateOrMetadataIps` | Blocked (`SSRF_BLOCKED`) even via DNS rebinding |
| HTTP redirect to internal metadata IP | `SafeHttpFetcherTest#blocksRedirectToInternalMetadataAddress` | Blocked before following redirect hop |
| Non-HTTPS scheme | `UrlSecurityValidatorTest#blocksNonHttpsUrl` | Blocked (`HTTPS_ONLY`) |
| Non-allowlisted domain | `UrlSecurityValidatorTest#blocksNonAllowlistedDomain` | Blocked (`DOMAIN_NOT_ALLOWED`) |
| Disallowed MIME type (`application/x-msdownload`) | `SafeHttpFetcherTest#blocksDisallowedContentType` | Blocked (`CONTENT_TYPE_NOT_ALLOWED`) |
| Oversized response body stream | `SafeHttpFetcherTest#blocksOversizedStreamPayload` | Aborted mid-stream (`SIZE_LIMIT_EXCEEDED`) |
| Embedded scripts, `<iframe>`, `onclick`, `javascript:` URIs | `ContentSanitizerTest#stripsScriptsIframesEventHandlersAndJavascriptUris` | Active content stripped, semantic text preserved |
| Missing or invalid webhook HMAC signature | `WebhookControllerTest#rejectsInvalidHmacWith401`, `DynamicIngestIntegrationTest#webhookEndpoint_InvalidSignature_Returns401` | Rejected with HTTP `401 Unauthorized` |

---

## Configuration Reference (`application.properties`)

All settings are externalized via environment variables with zero hardcoded secrets:

| Property | Env Variable | Default | Purpose |
| :--- | :--- | :--- | :--- |
| `app.ingest.security.block-private-networks` | `APP_INGEST_BLOCK_PRIVATE_NETWORKS` | `true` | Blocks loopback, private, and cloud metadata networks |
| `app.ingest.security.https-only` | `APP_INGEST_HTTPS_ONLY` | `true` | Rejects non-HTTPS URLs |
| `app.ingest.security.allowed-domains` | `APP_INGEST_ALLOWED_DOMAINS` | `raw.githubusercontent.com,github.com,docs.spring.io` | Comma-separated outbound domain allowlist |
| `app.ingest.security.connect-timeout-ms` / `read-timeout-ms` | `APP_INGEST_CONNECT_TIMEOUT_MS` / `READ_TIMEOUT_MS` | `5000` / `15000` | Outbound HTTP connect and read timeouts |
| `app.ingest.security.max-size-bytes` | `APP_INGEST_MAX_SIZE_BYTES` | `10485760` (10 MB) | Max bounded bytes for remote fetches |
| `app.ingest.security.max-redirects` | `APP_INGEST_MAX_REDIRECTS` | `3` | Maximum validated redirect hops |
| `app.ingest.security.allowed-content-types` | `APP_INGEST_ALLOWED_CONTENT_TYPES` | `text/html,text/plain,text/markdown,application/pdf,application/json` | Allowed remote MIME types |
| `app.ingest.automation.watcher.enabled` | `APP_INGEST_WATCHER_ENABLED` | `true` | Enables scheduled directory watcher |
| `app.ingest.automation.watcher.directory` | `APP_INGEST_WATCH_DIR` | `./resources/data` | Watched folder path |
| `app.ingest.automation.watcher.poll-interval-ms` | `APP_INGEST_WATCH_POLL_MS` | `10000` | Poll interval in ms (<30s SLA) |
| `app.ingest.automation.watcher.supported-extensions` | `APP_INGEST_WATCH_EXTENSIONS` | `pdf,txt,md,html` | Monitored local file extensions |
| `app.ingest.automation.webhook.secret` | `VENDOR_WEBHOOK_SECRET` | *(empty — required via env)* | Shared HMAC-SHA256 webhook secret |
| `app.ingest.automation.webhook.signature-header` | `APP_INGEST_WEBHOOK_HEADER` | `X-Webhook-Signature` | Incoming HMAC header name |
| `app.ingest.automation.retry.max-attempts` / `initial-backoff-ms` / `backoff-multiplier` | `APP_INGEST_RETRY_*` | `3` / `2000` / `2.0` | Exponential backoff retry parameters |
| `app.ingest.automation.dedup-ttl-seconds` | `APP_INGEST_DEDUP_TTL_SECONDS` | `300` | Event deduplication TTL window |
| `spring.servlet.multipart.max-file-size` / `max-request-size` | `APP_INGEST_MAX_UPLOAD_SIZE` | `50MB` | Supports >10 MB async multipart uploads |

---
