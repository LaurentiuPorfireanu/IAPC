# `retrieval-post` — Epic 1, Story 4: Post-Retrieval & Grounding

## Task 1: Reranker (`gemma3:1b` via Ollama)

Retrieves a wider `topN` candidate set (default `20`) from `pgvector` and reranks down to `topK` (default `5`) using a pinned local Ollama model (`gemma3:1b`) via Spring AI's OpenAI-compatible endpoint. If the reranker times out or encounters any error, the service logs the failure and falls back to the original vector-search order.

## Task 2: Neighbor Stitching

Expands reranked hits by fetching adjacent chunks (`chunk_index - windowBefore` .. `chunk_index + windowAfter`) strictly within the same document (`doc_id` and `version`), deduplicates overlapping boundary text (exact and whitespace-normalized), prevents duplicate coverage across nearby hits, and strictly enforces a configurable token budget (`totalEstimatedTokens <= tokenBudget`). If a neighbor lookup fails, the service logs a warning and gracefully falls back to the center chunk.

## Task 3: Citations & Grounded Prompting

Formats every context block with a standardized citation header (`[Source: <source> | Version: <version> | Page: <page>]`), enforces an empirically justified similarity threshold (`0.65`) that returns `"I don't know."` without invoking the generator on out-of-scope queries, and injects a configurable grounded prompt (`app.rag.system-prompt`) instructing `gemma3:1b` to answer strictly from the provided context and cite sources.

## Task 4: Evaluation Harness & Pre-Merge Regression Gate

Evaluates the full post-retrieval pipeline over a **32-item golden Q&A set** (`src/main/resources/eval/golden-set.json`: 22 clinic pairs across post-op ACL protocols, TECAR manuals, and Ministry of Health regulations + 10 unanswerable questions), reporting **`Recall@k`**, **`MRR`**, **`Faithfulness`**, **citation rate**, and **unanswerable refusal rate**, enforcing automated pre-merge regression gates, and saving a committed baseline report at `eval/baseline-report.json`.

---

## Architecture (Layered)

| Package | Responsibility |
| --- | --- |
| `controller/` | REST endpoints under `/api/v1/retrieve/post/**` (including `/eval/run`) and `GlobalExceptionHandler` (`400 Bad Request` / `500`). No business logic or DB access. |
| `service/` | `PostRetrievalService` (validation + orchestration), `RerankerService` (scoring, latency tracking, timeout & fallback), `OllamaLlmRerankerClient`, `NeighborStitchingService` (adjacent merging by `chunk_index`, overlap deduplication, document boundaries, token budget), `GroundingService` & `OllamaGroundedAnswerGenerator` (citation headers, threshold `"I don't know."` fallback), `FaithfulnessEvaluator` (groundedness + citation check), `EvaluationHarnessService` & `RerankEvaluationService` (`MRR`, `Recall@k`, regression gates, baseline report export). |
| `repository/` | `VectorRetrievalRepository` wrapping Spring AI `VectorStore` (`pgvector`, `initialize-schema=false`) and parameterized `JdbcTemplate` neighbor queries by `doc_id`, `version`, and `chunk_index`. |
| `dto/` | Immutable Java `record`s (`Rerank*`, `Stitch*`, `NeighborChunkDto`, `StitchedBlockDto`, `CitationDto`, `FormattedContextBlockDto`, `GroundedAnswer*`, `GoldenQaItemDto`, `EvaluationCaseResultDto`, `EvaluationReportDto`, `ApiErrorResponse`). |
| `config/` | `RerankProperties` (`app.rerank`), `StitchingProperties` (`app.stitching`), `GroundingProperties` (`app.rag`), `EvaluationProperties` (`app.eval`), and `RetrievalPostConfig`. |

All prompts and model settings are externalized in `src/main/resources/application.properties` — no domain-specific terminology is hardcoded in Java code or tests.

---

## Pinned Models & Configuration

| Role | Model | Pinned Digest | Dimensions |
| --- | --- | --- | --- |
| Reranker LLM | `gemma3:1b` | `sha256:97558784bdc9175075a72655bf360b15da17df6b3b9e5182af9f8c0c8e58ba7c` | N/A |
| Embeddings | `nomic-embed-text:latest` | `sha256:0a109f422b47e3a30ba2b10eca18548e944e8a23073ee3f3e947efcf3c45e59f` | `768` |

### Environment Variables

| Variable | Default | Description |
| --- | --- | --- |
| `SERVER_PORT` | `8084` | HTTP port for `retrieval-post` |
| `EUREKA_URI` | `http://localhost:8761/eureka/` | Eureka service registry URL |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/ragdb` | PostgreSQL + pgvector JDBC URL |
| `POSTGRES_PASSWORD` | _(empty)_ | PostgreSQL password (set in `.env`, never committed) |
| `LLM_BASE_URL` | `http://localhost:11434/v1` | OpenAI-compatible endpoint (use `http://host.docker.internal:11434/v1` inside Docker) |
| `LLM_API_KEY` | `ollama` | API key (dummy value for local Ollama; real key for cloud OpenAI) |
| `EMBEDDING_MODEL` | `nomic-embed-text:latest` | Embedding model name |
| `EMBEDDING_DIMENSIONS` | `768` | Vector size — must match `ingest-static` |
| `APP_RERANK_ENABLED` | `true` | Toggle reranking globally |
| `APP_RERANK_TOP_N` | `20` | Default wider retrieval pool size |
| `APP_RERANK_TOP_K` | `5` | Default final returned chunk count |
| `APP_RERANK_MAX_TOP_N` | `50` | Maximum allowed `topN` / candidate pool size |
| `APP_RERANK_MODEL` | `gemma3:1b` | Pinned reranker model name |
| `APP_RERANK_MODEL_DIGEST` | `97558784bdc9...` | Pinned Ollama digest reported in API responses & logs |
| `APP_RERANK_TIMEOUT_MS` | `45000` | Reranking timeout before falling back to original vector order |
| `APP_RERANK_SYSTEM_PROMPT` | _(see `application.properties`)_ | Externalized scoring prompt |
| `APP_STITCHING_ENABLED` | `true` | Toggle neighbor stitching globally |
| `APP_STITCHING_WINDOW_BEFORE` | `1` | Default number of preceding adjacent chunks to stitch |
| `APP_STITCHING_WINDOW_AFTER` | `1` | Default number of following adjacent chunks to stitch |
| `APP_STITCHING_TOKEN_BUDGET` | `2000` | Default total token budget across all stitched blocks |
| `APP_STITCHING_MAX_BLOCK_TOKENS` | `800` | Maximum tokens permitted per individual stitched block |
| `APP_STITCHING_MIN_OVERLAP_CHARS` | `12` | Minimum overlap length required for suffix-prefix deduplication |
| `APP_STITCHING_CHARS_PER_TOKEN` | `4.0` | Character-to-token estimation ratio |
| `APP_RAG_SYSTEM_PROMPT` | _(see `application.properties`)_ | Externalized grounded-answer system prompt |
| `APP_RAG_SIMILARITY_THRESHOLD` | `0.65` | Minimum cosine similarity required; below this returns `"I don't know."` |
| `APP_RAG_RERANK_THRESHOLD` | `0.50` | Minimum reranker relevance score when rerank scores are present |
| `APP_RAG_CHAT_MODEL` | `gemma3:1b` | Model used for grounded answer generation |
| `APP_RAG_TIMEOUT_MS` | `30000` | Timeout for grounded answer generation before safe fallback |

---

## REST Endpoints (Routed via `api-gateway` `:8080`)

### 1. End-to-End Vector Retrieval + Rerank
- `POST /api/v1/retrieve/post/rerank`
- `GET /api/v1/retrieve/post/rerank?query=...&topN=20&topK=5&enableRerank=true`

```json
{
  "query": "What are the absolute contraindications for TECAR therapy?",
  "topN": 20,
  "topK": 5,
  "enableRerank": true
}
```

### 2. Direct Candidate Reranking (Pipeline Chaining / Evaluation)
- `POST /api/v1/retrieve/post/rerank/candidates`

```json
{
  "query": "What are the range-of-motion goals during Phase 1 of post-operative ACL recovery?",
  "topK": 3,
  "candidates": [
    {
      "id": "chunk-acl-4",
      "content": "...",
      "metadata": {"doc_id": "doc-acl-01", "version": "2.1", "source": "acl-postop-protocol.pdf", "page": 4, "chunk_index": 3},
      "vectorScore": 0.78
    }
  ]
}
```

### 3. End-to-End Retrieval + Rerank + Neighbor Stitching (Task 1 + Task 2)
- `POST /api/v1/retrieve/post/stitch`
- `GET /api/v1/retrieve/post/stitch?query=...&topN=20&topK=5&windowBefore=1&windowAfter=1&tokenBudget=2000`

```json
{
  "query": "What are the absolute contraindications for TECAR therapy?",
  "topN": 20,
  "topK": 5,
  "windowBefore": 1,
  "windowAfter": 1,
  "tokenBudget": 2000
}
```

### 4. Direct Neighbor Stitching (Testing / Pipeline Chaining)
- `POST /api/v1/retrieve/post/stitch/chunks`

```json
{
  "windowBefore": 1,
  "windowAfter": 1,
  "tokenBudget": 500,
  "hits": [
    {
      "id": "chunk-acl-1",
      "content": "shared boundary text continues with Phase 1 knee extension goals.",
      "metadata": {"doc_id": "doc-acl-01", "version": "2.1", "source": "acl-postop-protocol.pdf", "chunk_index": 1},
      "vectorScore": 0.84,
      "rerankScore": 0.95,
      "originalRank": 3,
      "finalRank": 1
    }
  ],
  "neighborPool": [
    {
      "id": "chunk-acl-0",
      "docId": "doc-acl-01",
      "version": "2.1",
      "chunkIndex": 0,
      "content": "Post-operative ACL protocol begins with shared boundary text",
      "metadata": {"doc_id": "doc-acl-01", "version": "2.1", "chunk_index": 0}
    }
  ]
}
```

### 5. End-to-End Grounded Answer with Citations (Task 1 + Task 2 + Task 3)
- `POST /api/v1/retrieve/post/answer`
- `GET /api/v1/retrieve/post/answer?query=...&topN=20&topK=5&similarityThreshold=0.65`

```json
{
  "query": "What are the absolute contraindications for TECAR therapy?",
  "topN": 20,
  "topK": 5,
  "windowBefore": 1,
  "windowAfter": 1,
  "tokenBudget": 2000,
  "similarityThreshold": 0.65
}
```

### 6. Direct Grounding & Citation Formatting on Stitched Blocks
- `POST /api/v1/retrieve/post/ground`

```json
{
  "query": "What are the absolute contraindications for TECAR therapy?",
  "similarityThreshold": 0.65,
  "blocks": [
    {
      "docId": "doc-tecar-01",
      "version": "1.0",
      "source": "tecar-device-manual.pdf",
      "startChunkIndex": 3,
      "endChunkIndex": 3,
      "stitchedChunkIndices": [3],
      "content": "Absolute contraindications for TECAR device use include implanted electronic devices such as cardiac pacemakers, pregnancy, active malignancy in the treatment area, and acute thrombophlebitis.",
      "metadata": {"page": 4},
      "rerankScore": 0.9,
      "vectorScore": 0.84,
      "estimatedTokens": 30,
      "overlapCharsRemoved": 0,
      "truncatedByTokenBudget": false
    }
  ]
}
```

### 7. Evaluation Harness Endpoint (Task 4)
- `GET /api/v1/retrieve/post/eval/run?topK=2`
- `POST /api/v1/retrieve/post/eval/run?topK=2`

---

## Evaluation Harness Baseline Report & Pre-Merge Regression Gate (Task 4)

Committed baseline report: [`eval/baseline-report.json`](eval/baseline-report.json) (32 Q&A pairs: 22 answerable clinic queries + 10 unanswerable queries, `topK = 2`):

| Metric | Baseline (No Rerank) | Full Pipeline | Regression Gate | Status |
| --- | ---: | ---: | ---: | --- |
| **Total Q&A Pairs** | `32` (`22` + `10` unanswerable) | `32` | `>= 30` | PASS |
| **MRR** | `0.0000` | **`0.9773`** | `>= 0.7000` | PASS |
| **Recall@2** | `0.0000` | **`1.0000`** | `>= 0.8000` | PASS |
| **Avg Faithfulness** | — | **`1.0000`** | `>= 0.8000` | PASS |
| **Citation Rate** | — | **`1.0000`** | `100%` | PASS |
| **Unanswerable Refusal Rate** | — | **`1.0000`** (`10 / 10`) | `>= 1.0000` | PASS |

### One-Command Regression Run (Required Before Every Merge)
- **Git Bash (MINGW64):**
  ```bash
  ./retrieval-post/run-eval-regression.sh
  ```
  Or directly via Maven:
  ```bash
  mvn -f retrieval-post/pom.xml test -Dtest=EvaluationRegressionTest
  ```
- **Regenerate committed baseline report:**
  ```bash
  ./retrieval-post/run-eval-regression.sh --write-report
  ```
  *(PowerShell: `mvn -f retrieval-post/pom.xml test "-Dtest=EvaluationRegressionTest" "-Deval.write.baseline=true"`)*

---

## Similarity Threshold Justification & Out-of-Scope Evaluation (Task 3)

Measured live with `nomic-embed-text:latest` (`768`-dim cosine similarity) comparing the **6 in-scope clinic questions** (`eval/golden-set.json`) against **10 out-of-scope questions** (`eval/out-of-scope-questions.json`):

| Query Group | Count | Min Cosine Sim | Avg Cosine Sim | Max Cosine Sim | Refused (`"I don't know."`) |
| --- | ---: | ---: | ---: | ---: | ---: |
| **In-Scope (Clinic)** | `6` | `0.7993` | `0.8554` | `0.9060` | `0 / 6` |
| **Out-of-Scope** | `10` | `0.3603` | `0.4641` | `0.5420` | **`10 / 10`** |

- **Chosen threshold (`app.rag.similarity-threshold = 0.65`):** sits squarely inside the `[0.5420, 0.7993]` separation gap with a `> 0.10` safety margin on both sides, refusing **10/10 out-of-scope questions** while admitting **6/6 in-scope clinic queries**.

---

## Golden-Set Evaluation & Measured Latency (Task 1)

Measured against `src/main/resources/eval/golden-set.json` (**6 medical rehabilitation clinic queries** covering post-op ACL protocols, TECAR device manuals, and Ministry of Health regulations; 5 candidates per query → `topK=2`) using live local Ollama (`gemma3:1b@sha256:97558784bdc9`):

| Metric | Baseline (No Rerank) | With Reranker (`gemma3:1b`) | Delta |
| --- | ---: | ---: | ---: |
| **MRR** | `0.0000` | `0.8333` | `+0.8333` |
| **Recall@2** | `0.0000` | `1.0000` | `+1.0000` |
| **Fallbacks** | — | `0 / 6` | — |
| **Avg Added Latency** | `0 ms` | `7,866.7 ms` (~1.57 s / candidate) | `+7.87 s` |
| **P95 Added Latency** | `0 ms` | `8,113 ms` | `+8.11 s` |

> **Latency scaling note:** With pointwise scoring on local CPU Ollama (`gemma3:1b`), each candidate takes ~1.5–1.6 s. For `topN = 20`, expect ~30–35 s total rerank latency (hence the `45000 ms` default timeout). Keep `APP_RERANK_TOP_N` tunable (e.g., `10–20`) depending on hardware.

---

## Running Tests

### Offline Unit + Integration Suite (CI-safe, no DB/Ollama required)
```bash
mvn -f retrieval-post/pom.xml test
```

### Full Suite Including Live Ollama `gemma3:1b` Benchmark
Make sure Ollama is running locally with `gemma3:1b` pulled, then run:

- **Git Bash (MINGW64):**
  ```bash
  mvn -f retrieval-post/pom.xml test -Dollama.live.test=true
  ```
- **PowerShell:**
  ```powershell
  mvn -f retrieval-post/pom.xml test "-Dollama.live.test=true"
  ```
