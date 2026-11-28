# `retrieval-post` — Epic 1, Story 4: Post-Retrieval & Grounding

## Task 1: Reranker (`gemma3:1b` via Ollama)

Retrieves a wider `topN` candidate set (default `20`) from `pgvector` and reranks down to `topK` (default `5`) using a pinned local Ollama model (`gemma3:1b`) via Spring AI's OpenAI-compatible endpoint. If the reranker times out or encounters any error, the service logs the failure and falls back to the original vector-search order.

---

## Architecture (Layered)

| Package | Responsibility |
| --- | --- |
| `controller/` | REST endpoints under `/api/v1/retrieve/post/**` and `GlobalExceptionHandler` (`400 Bad Request` / `500`). No business logic or DB access. |
| `service/` | `PostRetrievalService` (validation + orchestration), `RerankerService` (scoring, deterministic sorting, latency tracking, timeout & fallback), `OllamaLlmRerankerClient` (Spring AI `ChatClient` integration), `RerankEvaluationService` (MRR & Recall@k metrics). |
| `repository/` | `VectorRetrievalRepository` wrapping Spring AI `VectorStore` (`pgvector`, `initialize-schema=false`). |
| `dto/` | Immutable Java `record`s (`RerankRequest`, `DirectRerankRequest`, `RerankCandidateDto`, `RankedChunkDto`, `RerankResponse`, `ApiErrorResponse`). |
| `config/` | `RerankProperties` (`@ConfigurationProperties("app.rerank")`) and `RetrievalPostConfig`. |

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

---

## Golden-Set Evaluation & Measured Latency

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
