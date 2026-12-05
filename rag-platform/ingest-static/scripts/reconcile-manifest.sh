#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${INGEST_BASE_URL:-http://localhost:8081}"
ENDPOINT="${BASE_URL}/api/v1/ingest/manifest/reconcile"

echo "Running manifest reconciliation against ${ENDPOINT}..."
RESPONSE=$(curl -sS -f "${ENDPOINT}")
echo "${RESPONSE}"

if echo "${RESPONSE}" | grep -q '"status":"ZERO_DRIFT"'; then
  echo "OK: Zero drift between ingestion_manifest and vector_store."
  exit 0
else
  echo "ERROR: Drift detected between ingestion_manifest and vector_store!"
  exit 1
fi