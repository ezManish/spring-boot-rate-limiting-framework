#!/usr/bin/env bash
# Standalone Alpha-Test Runner for TrafficControl 0.1.0-beta.3
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PORT="${SERVER_PORT:-8090}"
STORE="${TRAFFICCONTROL_STORE:-local}"
REDIS="${REDIS_URL:-redis://localhost:6379}"
NS="${REDIS_NAMESPACE:-alpha-test}"
BASE_URL="http://localhost:${PORT}"
VERSION_OVERRIDE="${TRAFFICCONTROL_VERSION:-}"

MVN_ARGS=(-f "${SCRIPT_DIR}/pom.xml" -q)
if [[ -n "${VERSION_OVERRIDE}" ]]; then
  MVN_ARGS+=("-Dtrafficcontrol.version=${VERSION_OVERRIDE}")
fi

echo "=== 1. Packaging alpha-test app (store=${STORE}, port=${PORT}) ==="
mvn "${MVN_ARGS[@]}" package -DskipTests

JAR_PATH="${SCRIPT_DIR}/target/trafficcontrol-alpha-test-1.0.0.jar"
SERVER_PORT="${PORT}" TRAFFICCONTROL_STORE="${STORE}" REDIS_URL="${REDIS}" REDIS_NAMESPACE="${NS}" \
  java -jar "${JAR_PATH}" > "${SCRIPT_DIR}/target/alpha-test-${PORT}.log" 2>&1 &
APP_PID=$!

cleanup() {
  if kill -0 "${APP_PID}" 2>/dev/null; then
    kill "${APP_PID}" 2>/dev/null || true
    wait "${APP_PID}" 2>/dev/null || true
  fi
}
trap cleanup EXIT

for _ in $(seq 1 45); do
  if curl -sf "${BASE_URL}/actuator/health" >/dev/null 2>&1; then
    break
  fi
  sleep 1
done

if ! curl -sf "${BASE_URL}/actuator/health" >/dev/null 2>&1; then
  echo "Alpha-test app failed to start on ${BASE_URL}" >&2
  cat "${SCRIPT_DIR}/target/alpha-test-${PORT}.log" >&2 || true
  exit 1
fi

hit_endpoint() {
  local method="$1"
  local path="$2"
  local count="$3"
  echo "=== Testing ${method} ${path} (${count}x) ==="
  for i in $(seq 1 "${count}"); do
    local hdr code
    hdr=$(mktemp)
    code=$(curl -sS -D "${hdr}" -o /dev/null -w "%{http_code}" -X "${method}" "${BASE_URL}${path}")
    local lim rem retry
    lim=$(grep -i '^X-RateLimit-Limit:' "${hdr}" | tr -d '\r' | awk '{print $2}' || true)
    rem=$(grep -i '^X-RateLimit-Remaining:' "${hdr}" | tr -d '\r' | awk '{print $2}' || true)
    retry=$(grep -i '^Retry-After:' "${hdr}" | tr -d '\r' | awk '{print $2}' || true)
    echo "  Req #${i}: HTTP ${code} | Limit=${lim:-none}, Remaining=${rem:-none}, Retry-After=${retry:-none}"
    rm -f "${hdr}"
  done
}

hit_endpoint GET "/api/orders" 6
hit_endpoint GET "/api/search" 5
hit_endpoint POST "/api/login" 4
hit_endpoint GET "/api/public" 6

echo "=== Actuator Health ==="
curl -sS "${BASE_URL}/actuator/health"
echo
