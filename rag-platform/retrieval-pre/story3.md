# Story 3 - Pre-retrieval pipeline (retrieval-pre)

This module handles everything that happens to a user's query before we hit pgvector for similarity search. All routes are exposed behind the API gateway under /api/v1/retrieve/pre/**.

## What's done so far

### Task 1 - Safe metadata filtering
Instead of forwarding raw filter strings from the URL into the vector store, MetadataFilterService parses the query params into a validated MetadataFilter object and builds a Spring AI Filter.Expression via FilterExpressionBuilder. VectorSearchRepository only accepts a typed Filter.Expression (or null), so raw strings can't reach the database.

- Allowed fields and operators live in src/main/resources/application.properties (app.filter.allowed-fields and app.filter.allowed-operators), so nothing domain-specific is hardcoded.
- Supported fields right now: doc_id, version, source, source_url, source_type, page, chunk_index, checksum, is_latest, valid_from, fetch_date, org_unit, organization_unit, security_clearance.
- Supported operators: eq, ne, gt, gte, lt, lte, in.
- Values are type-checked (STRING, INTEGER, DOUBLE, BOOLEAN) and rejected if they are too long or contain control characters.
- Multi-variable filters work with AND / OR (via repeatable filter=field:op:value + logic=AND|OR, direct params like page.gte=2 or is_latest=true, and grouped AND/OR via filterGroup=field:op:val;field2:op:val2).
- If no filter params are sent, the request just falls through to standard unfiltered search.
- Any invalid field, operator, or value returns HTTP 400 with the list of valid fields and operators.

### Task 2 - Query normalization
Before running the search, QueryNormalizationService cleans up the user's input using a fixed list of precompiled Pattern rules.

- The regex rules are anchored and use possessive quantifiers and bounded regions so they run in linear time and don't backtrack on adversarial inputs (tested against 50k+ char ReDoS payloads under a 500 ms limit).
- Running normalization twice gives the same result with no extra rules applied on the second pass.
- It collapses extra spaces/tabs, removes greetings and polite prefixes (hi, please, could you please tell me, would you mind, i would like to know, etc.), strips trailing polite suffixes (please, thanks), and trims trailing question marks (?, ???, ? ? ?) while keeping question marks inside the text.
- The original unmodified query is always written to the INFO logs.
- Blank queries, oversized queries, or queries that end up empty after stripping filler (like "Please???") return 400.

### Task 3 - Acronym and synonym expansion
After normalization, AcronymExpansionService expands acronyms and synonyms using an external editable YAML dictionary so the downstream vector search sees both the original acronym and its full form.

- The dictionary lives in src/main/resources/acronyms.yml (and can also be pointed to any external file at runtime via APP_ACRONYMS_FILE=file:/path/to/acronyms.yml), keeping the Java code completely domain-agnostic.
- When an acronym or synonym matches, the full form is appended right next to it in parentheses, for example MFA becomes MFA (Multi-Factor Authentication), so both forms stay in the query.
- Matching uses Unicode word boundaries, so partial matches inside other words (like "api" in "capital" or "pt" in "chapter") never trigger.
- If nothing in the dictionary matches, the query passes straight through unchanged without throwing an error.
- Already-present full forms are skipped so expansion doesn't duplicate text.

## Endpoints

- GET /api/v1/retrieve/pre/search - normalizes the query, expands acronyms/synonyms, validates any metadata filters, and queries pgvector
- GET /api/v1/retrieve/pre/normalize?query=... - runs just the query normalization step and shows originalQuery, normalizedQuery, and appliedRules
- GET /api/v1/retrieve/pre/expand?query=... - runs just the acronym/synonym expansion step and shows originalQuery, expandedQuery, and appliedExpansions
- GET /api/v1/retrieve/pre/expansions/dictionary - returns the acronyms and synonyms currently loaded from acronyms.yml
- GET /api/v1/retrieve/pre/filters/metadata - returns the currently configured allowed fields, types, and operators

Quick examples:
- GET /api/v1/retrieve/pre/normalize?query=Hi,%20please%20could%20you%20tell%20me%20the%20audit%20retention%20rules???
- GET /api/v1/retrieve/pre/expand?query=MFA%20policy%20for%20RBAC%20breach%20response
- GET /api/v1/retrieve/pre/search?query=Please%20explain%20MFA%20and%20RBAC%20rules???&filter=is_latest:eq:true
- GET /api/v1/retrieve/pre/search?query=compliance%20requirements&topK=5
- GET /api/v1/retrieve/pre/search?query=retention%20policy&filter=source:eq:handbook.pdf&filter=page:gte:2&filter=is_latest:eq:true&logic=AND
- GET /api/v1/retrieve/pre/search?query=audit%20scope&filter=doc_id:eq:doc-001&filter=doc_id:eq:doc-002&logic=OR
- GET /api/v1/retrieve/pre/search?query=governance&filterGroup=org_unit:eq:unit-a;page:gte:2&filterGroup=org_unit:eq:unit-b;is_latest:eq:true

## Config

Database schema creation is disabled here (spring.ai.vectorstore.pgvector.initialize-schema=false) since ingest-static owns the vector_store table. No secrets are committed.

Main env vars you might override locally:
- SERVER_PORT (default 8083)
- EUREKA_URI (default http://localhost:8761/eureka/)
- SPRING_DATASOURCE_URL (default jdbc:postgresql://localhost:5432/ragdb)
- SPRING_DATASOURCE_USERNAME (default rag) / POSTGRES_PASSWORD
- OLLAMA_BASE_URL (default http://localhost:11434)
- OLLAMA_CHAT_MODEL (default llama3.2:1b) / OLLAMA_EMBEDDING_MODEL (default nomic-embed-text:latest)
- EMBEDDING_DIMENSIONS (default 768)
- APP_RETRIEVAL_DEFAULT_TOP_K (5), APP_RETRIEVAL_MAX_TOP_K (50)
- APP_FILTER_MAX_CONDITIONS (20), APP_FILTER_MAX_VALUE_LENGTH (256)
- APP_QUERY_NORMALIZATION_ENABLED (true), APP_QUERY_MAX_LENGTH (2000)
- APP_ACRONYM_EXPANSION_ENABLED (true), APP_ACRONYMS_FILE (classpath:acronyms.yml)

## Tests & Postman

Run the full test suite (74 tests: JUnit 5 + Mockito unit tests, 19-case normalization table, ReDoS timing test, log verification, acronym/word-boundary/external-file tests, and SpringBootTest HTTP tests; no Postgres or Ollama needed):
mvn -f retrieval-pre/pom.xml test

Postman collections:
- retrieval-pre/postman/retrieval-pre-task1.postman_collection.json
- retrieval-pre/postman/retrieval-pre-task2.postman_collection.json
- retrieval-pre/postman/retrieval-pre-task3.postman_collection.json
