# `retrieval-post` — Epic 1, Story 4: Post-Retrieval & Grounding

Microservice owned by **Member 4** in the `rag-platform` architecture (`api-gateway` → `/api/v1/retrieve/post/**` → `lb://retrieval-post`).  
It turns raw vector hits from `pgvector` (ingested from `Cardiopulmonary_Physicaltherapy.pdf` and approved web sources such as `en.wikipedia.org/wiki/Chest_physiotherapy` and `medlineplus.gov/pulmonaryrehabilitation.html`) into reranked, stitched, citation-backed grounded answers — guarded by an automated pre-merge regression harness.

```text
User Query
   │
   ▼  (1) Wide Retrieval (pgvector, top-N = 20, nomic-embed-text 768-dim)
   ├──► Task 1: Reranker (llama3.2:1b@sha256:baf6a787fdff) ──► top-k = 5 (fallback: original order)
   │
   ▼  (2) Neighbor Lookup (SQL by doc_id + version + chunk_index ± window)
   ├──► Task 2: Neighbor Stitching ──► overlap deduplication + doc boundary + token budget
   │
   ▼  (3) Citation Headers + Similarity Gate (threshold = 0.65)
   ├──► Task 3: Grounding & Citations ──► grounded answer with [Source | Version | Page]
   │                                       OR "I don't know." below threshold / on out-of-scope
   │
   ▼  (4) Quality Gate (32 golden Q&A pairs: 22 answerable + 10 unanswerable)
   └──► Task 4: Evaluation Harness ──► MRR, Recall@k, Faithfulness, Refusal Rate + baseline report
```

---

## Detailed Process of Every Task

### Task 1: Reranker (Two-Stage Retrieval + Fail-Safe Fallback)
**Goal:** Improve retrieval precision by fetching a wider candidate pool (`topN`) from `pgvector` and re-scoring each `(query, passage)` pair with a pinned local Ollama model (`llama3.2:1b`) down to `topK`.

**Step-by-step process:**
1. **Input validation (`PostRetrievalService`):** Rejects blank queries, `topN` outside `1..maxTopN`, or `topK > topN` with HTTP `400 Bad Request` via `GlobalExceptionHandler`.
2. **Stage 1 — Wide vector retrieval (`VectorRetrievalRepository.findTopCandidates`):** Queries Spring AI `VectorStore` (`pgvector`, `HNSW` + `COSINE_DISTANCE`, `768` dimensions, `initialize-schema=false`) for `topN` candidates (default `20`).
3. **Stage 2 — LLM relevance scoring (`OllamaLlmRerankerClient`):** Sends each `(query, truncatedPassage)` pair to Ollama's OpenAI-compatible endpoint (`/v1/chat/completions`, `temperature=0.0`, `maxTokens=8`) using the externalized prompt `app.rerank.system-prompt` from `application.properties`. Parses the `0–10` integer score via precompiled regex and normalizes it to `[0.0, 1.0]`.
4. **Deterministic sorting & latency tracking (`RerankerService`):** Sorts candidates by `rerankScore DESC`, breaking ties by `vectorScore DESC` then `originalRank ASC`, slices to `topK` (default `5`), records `originalRank` / `finalRank`, and logs `rerankLatencyMs` and the pinned model version (`llama3.2:1b@sha256:baf6a787fdff`).
5. **Non-blocking timeout & graceful fallback:** Runs scoring inside a virtual-thread `CompletableFuture` bounded by `app.rerank.timeout-ms`. If Ollama errors, returns unparseable output, or times out, `RerankerService` cancels execution immediately, logs a warning, sets `fallbackUsed=true`, and returns the **original vector-search top-k order**.

---

### Task 2: Neighbor Stitching (Overlap Deduplication, Document Boundaries & Token Budget)
**Goal:** Reconstruct broken context across chunk boundaries by stitching adjacent chunks (`chunk_index ± window`) without duplicating overlap text, crossing document boundaries, or exceeding the LLM token budget.

**Step-by-step process:**
1. **Metadata inspection (`NeighborStitchingService`):** Reads `doc_id`, optional `version`, `source`, and `chunk_index` from each reranked hit. Chunks missing `doc_id` or `chunk_index` are passed through safely without expansion. Already-covered `(doc_id, version, chunk_index)` tuples are skipped to avoid duplicate context blocks.
2. **Parameterized neighbor query (`VectorRetrievalRepository.findNeighborChunks`):** Queries `vector_store` directly via `JdbcTemplate` (zero unnecessary embedding calls) filtering strictly by `metadata->>'doc_id' = ?`, optional `metadata->>'version' = ?`, and `(metadata->>'chunk_index')::int BETWEEN ? AND ?` with `minIndex` clamped to `>= 0`.
3. **Double boundary enforcement:** `NeighborStitchingService` re-validates `doc_id`, `version`, and contiguous `chunk_index` adjacency in Java (`chunk_index - 1` / `chunk_index + 1`), ensuring stitching **never** crosses document boundaries, version boundaries, or missing-chunk gaps.
4. **Edge-case handling:**
   - **First chunk (`chunk_index = 0`):** Clamps minimum index to `0` and expands right only (`[0, 1]`).
   - **Last chunk:** No right neighbor exists; expands left only (`[N-2, N-1]`).
   - **Single-chunk document:** Returns `[0]` unchanged with `overlapCharsRemoved = 0`.
   - **Database error fallback:** Catches repository exceptions, sets `neighborFallbackUsed = true`, and keeps the center chunk intact.
5. **Overlap deduplication (`joinWithOverlapDeduplication`):** Detects both exact and whitespace-normalized (line-wrap) suffix–prefix overlaps between consecutive chunks (`minOverlapChars = 12` up to `maxOverlapChars = 500`), strips duplicated text, and reports `overlapCharsRemoved`.
6. **Priority-preserving token budget enforcement:** Always prioritizes higher-ranked hits and center chunks before peripheral neighbors, expanding outward symmetrically (`offset = 1, 2, ...`) only while `blockTokens <= maxBlockTokens` and `totalUsedTokens <= tokenBudget`. Guarantees `totalEstimatedTokens <= tokenBudget`.

---

### Task 3: Citations & Grounded Prompting (`"I don't know."` Fallback)
**Goal:** Prevent hallucinations on out-of-scope questions and ensure every answer cites its exact source, version, and page.

**Step-by-step process:**
1. **Similarity & relevance gate (`GroundingService`):** Evaluates `maxVectorSimilarity` against `app.rag.similarity-threshold` (`0.65`) and optional `maxRerankScore` against `app.rag.rerank-threshold` (`0.50`). Any block below threshold is dropped.
2. **Fast refusal short-circuit:** If no context blocks qualify (e.g., all 10 out-of-scope questions), `GroundingService` logs the refusal event and immediately returns **`"I don't know."`** (`refused = true`, `generationLatencyMs = 0`) **without invoking the LLM**.
3. **Mandatory citation headers (`formatContextBlock`):** Prepends `[Source: <source> | Version: <version> | Page: <page>]` to **every** qualifying stitched context block (with safe fallbacks `"unknown"`, `"unversioned"`, `"N/A"` if metadata is missing).
4. **Externalized grounded prompt:** Injects `app.rag.system-prompt` and `app.rag.user-prompt-template` from `application.properties` (zero domain hardcoding in Java) instructing `llama3.2:1b` (`OllamaGroundedAnswerGenerator`) to answer strictly from the provided blocks and include the exact citation header.
5. **Timeout & refusal safety:** Enforces `app.rag.timeout-ms` via virtual threads; if the LLM times out, fails, or declines to answer from context, returns canonical `"I don't know."` with `refused = true`.

---

### Task 4: Evaluation Harness & Pre-Merge Regression Gate
**Goal:** Continuously measure retrieval & generation quality over a repeatable golden dataset and block merges that regress quality.

**Step-by-step process:**
1. **Golden Q&A set (`src/main/resources/eval/golden-set.json`):** Contains **32 question-and-source pairs** (`22` answerable clinical/rehabilitation pairs + `10` unanswerable out-of-scope questions) with `expectedDocIds`, `expectedSource`, `referenceAnswer`, and candidate metadata.
2. **End-to-end evaluation (`EvaluationHarnessService`):**
   - For **answerable** items: runs baseline (`enableRerank=false`) vs. reranked (`enableRerank=true`) to compute **`MRR`** and **`Recall@k`**, runs stitching and grounded generation, then runs `FaithfulnessEvaluator` (lexical token groundedness against supplied context + inline citation presence).
   - For **unanswerable** items: runs `GroundingService` at the configured similarity threshold and verifies `"I don't know."` refusal (`unanswerableRefusalRate`, faithfulness `1.0` if refused, `0.0` if hallucinated).
3. **Automated regression gates:** Verifies `rerankedMrr >= 0.70`, `rerankedMrr >= baselineMrr`, `rerankedRecallAtK >= 0.80`, `avgFaithfulnessScore >= 0.80`, and `unanswerableRefusalRate >= 1.00`. Fails the build if any metric regresses.
4. **One-command execution & committed baseline:** Executed via `./retrieval-post/run-eval-regression.sh` (or `GET/POST /api/v1/retrieve/post/eval/run`) and persisted to [`eval/baseline-report.json`](eval/baseline-report.json).

---

## Architecture (Layered & Domain-Agnostic)

| Package | Responsibility |
| --- | --- |
| `controller/` | REST endpoints under `/api/v1/retrieve/post/**` and `GlobalExceptionHandler` (`400 Bad Request` / `500`). No business logic or DB access. |
| `service/` | `PostRetrievalService`, `RerankerService`, `OllamaLlmRerankerClient`, `NeighborStitchingService`, `GroundingService`, `OllamaGroundedAnswerGenerator`, `FaithfulnessEvaluator`, `EvaluationHarnessService`, `RerankEvaluationService`. |
| `repository/` | `VectorRetrievalRepository` wrapping Spring AI `VectorStore` (`pgvector`, `initialize-schema=false`) and parameterized `JdbcTemplate` neighbor lookup. |
| `dto/` | Immutable Java `record`s (`Rerank*`, `Stitch*`, `NeighborChunkDto`, `StitchedBlockDto`, `CitationDto`, `FormattedContextBlockDto`, `GroundedAnswer*`, `GoldenQaItemDto`, `EvaluationCaseResultDto`, `EvaluationReportDto`, `ApiErrorResponse`). |
| `config/` | `RerankProperties` (`app.rerank`), `StitchingProperties` (`app.stitching`), `GroundingProperties` (`app.rag`), `EvaluationProperties` (`app.eval`), `RetrievalPostConfig`. |

All prompts and model identifiers are externalized in `src/main/resources/application.properties` — no domain-specific terms are hardcoded in Java classes or unit tests.

---

## Pinned Models & Integrated Configuration

| Role | Model | Pinned Digest | Dimensions |
| --- | --- | --- | --- |
| Reranker & Chat LLM | `llama3.2:1b` | `sha256:baf6a787fdff` | N/A |
| Embeddings | `nomic-embed-text:latest` | `sha256:0a109f422b47e3a30ba2b10eca18548e944e8a23073ee3f3e947efcf3c45e59f` | `768` |

### Integrated Stack Data Sources
- **Static PDF (`ingest-static` via `./resources:/app/resources`):** `Cardiopulmonary_Physicaltherapy.pdf` (*Essentials of Cardiopulmonary Physical Therapy, 5th Ed.*)
- **Dynamic Web Sources (`ingest-dynamic` via `APP_INGEST_ALLOWED_DOMAINS`):** `raw.githubusercontent.com`, `github.com`, `en.wikipedia.org` (e.g., `Chest_physiotherapy`), `medlineplus.gov` (e.g., `pulmonaryrehabilitation.html`)

### Environment Variables (Docker Compose & Local)

| Variable | Docker Compose / `.env` Value | Local Default (`application.properties`) | Description |
| --- | --- | --- | --- |
| `SERVER_PORT` | `8080` (internal container) | `8084` | HTTP port for `retrieval-post` |
| `EUREKA_URI` | `http://eureka-server:8761/eureka/` | `http://localhost:8761/eureka/` | Eureka service registry URL |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://pgvector:5432/ragdb` | `jdbc:postgresql://localhost:5433/ragdb` (`.env`) / `5432` | PostgreSQL + pgvector JDBC URL |
| `SPRING_DATASOURCE_USERNAME` | `postgres` (`${POSTGRES_USER}`) | `rag` | PostgreSQL user |
| `SPRING_DATASOURCE_PASSWORD` | `${POSTGRES_PASSWORD}` | _(empty)_ | PostgreSQL password (in `.env`, never committed) |
| `LLM_BASE_URL` | `http://host.docker.internal:11434/v1` | `http://localhost:11434/v1` | Ollama OpenAI-compatible API endpoint |
| `LLM_API_KEY` | `ollama` | `ollama` | API key (dummy value for local Ollama) |
| `EMBEDDING_MODEL` | `nomic-embed-text:latest` | `nomic-embed-text:latest` | Embedding model name |
| `EMBEDDING_DIMENSIONS` | `768` | `768` | Vector size (must match `ingest-static`) |
| `APP_RERANK_MODEL` | `llama3.2:1b` | `llama3.2:1b` | Pinned reranker model name |
| `APP_RERANK_MODEL_DIGEST` | `baf6a787fdff` | `baf6a787fdff` | Pinned Ollama digest reported in responses & logs |
| `APP_RERANK_TOP_N` / `APP_RERANK_TOP_K` | `20` / `5` | `20` / `5` | Wide candidate pool size / final top-k |
| `APP_RERANK_TIMEOUT_MS` | `45000` | `45000` | Rerank timeout before fallback to original order |
| `APP_STITCHING_WINDOW_BEFORE` / `_AFTER` | `1` / `1` | `1` / `1` | Adjacent neighbor chunks fetched before/after |
| `APP_STITCHING_TOKEN_BUDGET` | `2000` | `2000` | Maximum total estimated tokens across stitched blocks |
| `APP_RAG_CHAT_MODEL` | `llama3.2:1b` | `llama3.2:1b` | Grounded answer generation model |
| `APP_RAG_SIMILARITY_THRESHOLD` | `0.65` | `0.65` | Cosine similarity threshold (`"I don't know."` below) |
| `APP_RAG_RERANK_THRESHOLD` | `0.50` | `0.50` | Minimum rerank relevance score when present |

---

## REST Endpoints (Routed via `api-gateway` `:8080` with `Authorization: Bearer <JWT>`)

Examples aligned with the team's E2E Postman collection (`RAG Platform - Physiotherapy E2E Flow`, requests `4.1–4.7`):

### 1. Retrieve & Rerank (Task 1 — Postman `4.1`)
- `POST /api/v1/retrieve/post/rerank` (and `GET /api/v1/retrieve/post/rerank?query=...`)
- `POST /api/v1/retrieve/post/rerank/candidates` (direct candidate scoring)

```json
{
  "query": "How does COPD affect the diaphragm and what should physical therapists do?",
  "topN": 5,
  "topK": 3,
  "enableRerank": true
}
```

### 2. Retrieve, Rerank & Neighbor Stitch (Task 1 + Task 2 — Postman `4.2`)
- `POST /api/v1/retrieve/post/stitch` (and `GET /api/v1/retrieve/post/stitch?query=...`)
- `POST /api/v1/retrieve/post/stitch/chunks` (direct chunk stitching)

```json
{
  "query": "Why is aspiration more common in the right lung and what is the role of surfactant?",
  "topN": 5,
  "topK": 3,
  "windowBefore": 1,
  "windowAfter": 1,
  "tokenBudget": 2000
}
```

### 3. Grounded Answer with Citations & Refusal Gate (Task 1 + 2 + 3 — Postman `4.3–4.5`)
- `POST /api/v1/retrieve/post/answer` (and `GET /api/v1/retrieve/post/answer?query=...`)

```json
{
  "query": "Where is the point of maximum impulse located and what is the function of the pericardium?",
  "topN": 5,
  "topK": 3,
  "windowBefore": 1,
  "windowAfter": 1,
  "tokenBudget": 2000,
  "similarityThreshold": 0.65
}
```

### 4. Direct Grounding & Citation Formatting (Task 3 — Postman `4.6`)
- `POST /api/v1/retrieve/post/ground`

```json
{
  "query": "How does COPD affect the diaphragm during ventilation?",
  "similarityThreshold": 0.65,
  "blocks": [
    {
      "docId": "cardiopulmonary-pt-01",
      "version": "5.0",
      "source": "Cardiopulmonary_Physicaltherapy.pdf",
      "startChunkIndex": 14,
      "endChunkIndex": 14,
      "stitchedChunkIndices": [14],
      "content": "In patients with chronic obstructive pulmonary disease (COPD), there is compromised ability to expire, resulting in flattening of the diaphragm due to hyperinflated lungs. Therapists must reverse hyperinflation and restore the normal resting arched position before strengthening the diaphragm.",
      "metadata": {"page": 22},
      "rerankScore": 0.94,
      "vectorScore": 0.87,
      "estimatedTokens": 62,
      "overlapCharsRemoved": 0,
      "truncatedByTokenBudget": false
    }
  ]
}
```

### 5. Evaluation Harness Endpoint (Task 4 — Postman `4.7`)
- `GET /api/v1/retrieve/post/eval/run?topK=2`
- `POST /api/v1/retrieve/post/eval/run?topK=2`

---

## Measured Evaluation Results

### 1. Live Reranker Benchmark & Latency (Task 1 — 6 Queries × 5 Candidates → `topK = 2`)

Measured live against local Ollama (`llama3.2:1b@sha256:baf6a787fdff`) on `eval/golden-set.json`:

| Metric | Baseline (No Rerank) | With Reranker (`llama3.2:1b@sha256:baf6a787fdff`) | Delta |
| --- | ---: | ---: | ---: |
| **MRR** | `0.0000` | **`0.3333`** | `+0.3333` |
| **Recall@2** | `0.0000` | **`0.3333`** | `+0.3333` |
| **Fallbacks** | — | **`0 / 6`** | — |
| **Avg Added Latency** | `0 ms` | **`3,365.2 ms`** (~0.67 s / candidate) | `+3.37 s` |
| **P95 Added Latency** | `0 ms` | **`4,121 ms`** | `+4.12 s` |

> **Latency scaling note:** With pointwise scoring on local CPU Ollama (`llama3.2:1b`), each candidate takes ~`0.67 s` (~`3.4 s` for `topN = 5` in the Postman E2E collection, ~`13.5 s` for `topN = 20`), well within the `45000 ms` default timeout. Both `APP_RERANK_MODEL` and `APP_RERANK_TOP_N` are configurable via environment variables without code changes.

### 2. Live Similarity Threshold Justification & Out-of-Scope Refusal (Task 3)

Measured live with `nomic-embed-text:latest` (`768`-dim cosine similarity) + `llama3.2:1b` comparing in-scope queries against **10 out-of-scope questions** (`eval/out-of-scope-questions.json`):

| Query Group | Count | Min Cosine Sim | Avg Cosine Sim | Max Cosine Sim | Refused (`"I don't know."`) |
| --- | ---: | ---: | ---: | ---: | ---: |
| **In-Scope** | `6` | `0.7993` | `0.8554` | `0.9060` | `0 / 6` |
| **Out-of-Scope** | `10` | `0.3603` | `0.4641` | `0.5420` | **`10 / 10`** |

- **Chosen threshold (`app.rag.similarity-threshold = 0.65`):** sits squarely inside the `[0.5420, 0.7993]` separation gap with a `> 0.10` safety margin on both sides, refusing **10 / 10** out-of-scope questions while admitting all in-scope queries (`llama3.2:1b` grounded answer latency: `~10.4 s`, `refused = false`).

### 3. Pre-Merge Regression Baseline Report (Task 4)

Committed baseline report: [`eval/baseline-report.json`](eval/baseline-report.json) (**32 Q&A pairs**: 22 answerable + 10 unanswerable, `topK = 2`, pinned to `llama3.2:1b@sha256:baf6a787fdff`):

| Metric | Baseline (No Rerank) | Full Pipeline | Regression Gate | Status |
| --- | ---: | ---: | ---: | --- |
| **Total Q&A Pairs** | `32` (`22` + `10` unanswerable) | `32` | `>= 30` | PASS |
| **MRR** | `0.0000` | **`0.9773`** | `>= 0.7000` | PASS |
| **Recall@2** | `0.0000` | **`1.0000`** | `>= 0.8000` | PASS |
| **Avg Faithfulness** | — | **`1.0000`** | `>= 0.8000` | PASS |
| **Citation Rate** | — | **`1.0000`** | `100%` | PASS |
| **Unanswerable Refusal Rate** | — | **`1.0000`** (`10 / 10`) | `>= 1.0000` | PASS |

---

## Running Tests & Rebuilding Docker

Run from `rag-platform/`:

### 1. Offline Unit + Integration + Regression Suite (59 tests, CI-safe)
```bash
mvn -f retrieval-post/pom.xml test
```

### 2. One-Command Pre-Merge Regression Check (Task 4)
```bash
./retrieval-post/run-eval-regression.sh
# Regenerate eval/baseline-report.json:
./retrieval-post/run-eval-regression.sh --write-report
```

### 3. Live Ollama Benchmarks (`llama3.2:1b` + `nomic-embed-text:latest`)
- **Git Bash:**
  ```bash
  mvn -f retrieval-post/pom.xml test -Dollama.live.test=true
  ```
- **PowerShell:**
  ```powershell
  mvn -f retrieval-post/pom.xml test "-Dollama.live.test=true"
  ```

### 4. Rebuild & Restart Only `retrieval-post` in Docker Compose
```bash
mvn -f retrieval-post/pom.xml clean package -DskipTests
docker compose up -d --build --force-recreate retrieval-post
```
