#!/usr/bin/env bash
set -euo pipefail

# One-command pre-merge regression run for retrieval-post (Epic 1, Story 4, Task 4).
# Usage:
#   ./run-eval-regression.sh                # Run full regression check
#   ./run-eval-regression.sh --write-report # Run and regenerate eval/baseline-report.json

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WRITE_FLAG=""
if [[ "${1:-}" == "--write-report" ]]; then
  WRITE_FLAG="-Deval.write.baseline=true"
fi

echo "Running retrieval-post pre-merge evaluation regression suite..."
mvn -f "${SCRIPT_DIR}/pom.xml" test -Dtest=EvaluationRegressionTest ${WRITE_FLAG}
