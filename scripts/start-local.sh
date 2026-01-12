#!/usr/bin/env bash
# Start all Ptah services locally without Docker.
#
# Usage:
#   bash scripts/start-local.sh        # build + start all
#   bash scripts/start-local.sh stop   # kill all running services

set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PID_FILE="$ROOT/.local-pids"
LOG_DIR="$ROOT/.local-logs"
GRADLEW="$ROOT/gradlew"

# ── Stop mode ────────────────────────────────────────────────────────────────
if [ "${1:-}" = "stop" ]; then
    echo "Stopping all local services..."

    # Kill by saved PIDs
    if [ -f "$PID_FILE" ]; then
        while IFS= read -r pid; do
            if kill -0 "$pid" 2>/dev/null; then
                # taskkill works on Windows and force-kills the process tree
                taskkill //F //PID "$pid" > /dev/null 2>&1 \
                    || kill -9 "$pid" 2>/dev/null \
                    || true
                echo "  Stopped PID $pid"
            fi
        done < "$PID_FILE"
        rm -f "$PID_FILE"
    fi

    # Also kill any stray java processes using our ports (Windows safety net)
    for port in 8081 8082 8090 8091 8092 8093 8094 8095; do
        pid=$(netstat -ano 2>/dev/null | grep ":${port}.*LISTENING" | awk '{print $NF}' | head -1)
        if [ -n "$pid" ] && [ "$pid" != "0" ]; then
            taskkill //F //PID "$pid" > /dev/null 2>&1 || true
            echo "  Freed port $port (PID $pid)"
        fi
    done

    echo "Done. Waiting 3s for file handles to release..."
    sleep 3
    echo "All stopped."
    exit 0
fi

# ── Load .env ────────────────────────────────────────────────────────────────
ENV_FILE="$ROOT/.env"
if [ ! -f "$ENV_FILE" ]; then
    echo "ERROR: .env not found. Run:  bash scripts/generate-env.sh"
    exit 1
fi

FI1_PRIV=$(grep "^FI1_IDENTITY_PRIVATE_KEY=" "$ENV_FILE" | cut -d'=' -f2-)
FI1_PUB=$( grep "^FI1_IDENTITY_PUBLIC_KEY="  "$ENV_FILE" | cut -d'=' -f2-)
FI2_PRIV=$(grep "^FI2_IDENTITY_PRIVATE_KEY=" "$ENV_FILE" | cut -d'=' -f2-)
FI2_PUB=$( grep "^FI2_IDENTITY_PUBLIC_KEY="  "$ENV_FILE" | cut -d'=' -f2-)

if [ -z "$FI1_PRIV" ] || [ -z "$FI2_PRIV" ]; then
    echo "ERROR: Keys missing in .env. Run:  bash scripts/generate-env.sh"
    exit 1
fi

echo ""
echo "╔══════════════════════════════════════════════╗"
echo "║   Ptah — Build + Start all services locally  ║"
echo "╚══════════════════════════════════════════════╝"
echo ""

mkdir -p "$LOG_DIR"

# ── Step 1: Build all JARs (force rerun — no clean needed) ───────────────────
echo "  [1/2] Building all service JARs..."
echo "        First time: ~60s  |  After that: ~10s"
echo ""

# --rerun-tasks forces Gradle to rebuild even if it thinks outputs are up-to-date.
# This is safer than 'clean' because it does NOT delete files (avoids Windows file lock).
"$GRADLEW" -p "$ROOT" \
    :services:governance:jar \
    :services:matcher:jar \
    :services:dispatcher:jar \
    :services:balance-node:jar \
    :services:tx-node:jar \
    :services:proof-service:jar \
    -x test --rerun-tasks --quiet

echo ""
echo "  ✓  All JARs built"
echo ""

# ── Step 2: Start each service with java -jar ─────────────────────────────────
echo "  [2/2] Starting services..."
echo ""

PIDS=()

start_jar() {
    local name="$1"
    local jar="$2"
    local log="$LOG_DIR/${name}.log"
    shift 2

    local env_exports=""
    for kv in "$@"; do
        env_exports="export ${kv}; $env_exports"
    done

    eval "$env_exports java -jar \"$jar\" > \"$log\" 2>&1" &
    local pid=$!
    PIDS+=("$pid")
    echo "  ✓  $name  (PID $pid)"
}

GOVERNANCE_JAR=$(ls "$ROOT"/services/governance/build/libs/*.jar    | grep -v plain | head -1)
MATCHER_JAR=$(   ls "$ROOT"/services/matcher/build/libs/*.jar       | grep -v plain | head -1)
DISPATCHER_JAR=$(ls "$ROOT"/services/dispatcher/build/libs/*.jar    | grep -v plain | head -1)
BALANCE_JAR=$(   ls "$ROOT"/services/balance-node/build/libs/*.jar  | grep -v plain | head -1)
TXNODE_JAR=$(    ls "$ROOT"/services/tx-node/build/libs/*.jar       | grep -v plain | head -1)
PROOF_JAR=$(     ls "$ROOT"/services/proof-service/build/libs/*.jar | grep -v plain | head -1)

start_jar "governance" "$GOVERNANCE_JAR" \
    "PORT=8090" \
    "BALANCE_NODE_FI1_URL=http://localhost:8093" \
    "BALANCE_NODE_FI2_URL=http://localhost:8094" \
    "FI1_IDENTITY_PUBKEY=$FI1_PUB" \
    "FI2_IDENTITY_PUBKEY=$FI2_PUB"

start_jar "matcher"       "$MATCHER_JAR"    "PORT=8091"
start_jar "proof-service" "$PROOF_JAR"      "PORT=8095"

# balance-node-fi1 = BOND custodian: holds ALL bond wallets (both FIs)
start_jar "balance-node-fi1" "$BALANCE_JAR" \
    "PORT=8093" \
    "SEED_FI1_BONDS_WALLET=fi1-bonds-wallet" \
    "SEED_FI2_BONDS_WALLET=fi2-bonds-wallet"

# balance-node-fi2 = CBDC custodian: holds ALL CBDC wallets (both FIs)
start_jar "balance-node-fi2" "$BALANCE_JAR" \
    "PORT=8094" \
    "SEED_FI1_CBDC_WALLET=fi1-cbdc-wallet" \
    "SEED_FI2_CBDC_WALLET=fi2-cbdc-wallet"

echo ""
echo "  Waiting 6s for base services to start..."
sleep 6

start_jar "dispatcher" "$DISPATCHER_JAR" "PORT=8092"

sleep 3

start_jar "fi1-tx-node" "$TXNODE_JAR" \
    "PORT=8081" \
    "FI_ID=FI1" \
    "IDENTITY_PRIVATE_KEY=$FI1_PRIV" \
    "IDENTITY_PUBLIC_KEY=$FI1_PUB" \
    "FI1_IDENTITY_PUBKEY=$FI1_PUB" \
    "FI2_IDENTITY_PUBKEY=$FI2_PUB" \
    "GOVERNANCE_URL=http://localhost:8090" \
    "MATCHER_URL=http://localhost:8091" \
    "DISPATCHER_URL=http://localhost:8092" \
    "PROOF_SERVICE_URL=http://localhost:8095" \
    "COUNTERPARTY_TX_NODE_URL=http://localhost:8082"

# Small gap so fi1 grabs port 8081 before fi2 starts
sleep 2

start_jar "fi2-tx-node" "$TXNODE_JAR" \
    "PORT=8082" \
    "FI_ID=FI2" \
    "IDENTITY_PRIVATE_KEY=$FI2_PRIV" \
    "IDENTITY_PUBLIC_KEY=$FI2_PUB" \
    "FI1_IDENTITY_PUBKEY=$FI1_PUB" \
    "FI2_IDENTITY_PUBKEY=$FI2_PUB" \
    "GOVERNANCE_URL=http://localhost:8090" \
    "MATCHER_URL=http://localhost:8091" \
    "DISPATCHER_URL=http://localhost:8092" \
    "PROOF_SERVICE_URL=http://localhost:8095" \
    "COUNTERPARTY_TX_NODE_URL=http://localhost:8081"

printf "%s\n" "${PIDS[@]}" > "$PID_FILE"

# ── Health checks ─────────────────────────────────────────────────────────────
echo ""
echo "  Waiting 8s for all services to be ready..."
sleep 8

declare -A SERVICE_URLS=(
    [governance]="http://localhost:8090"
    [matcher]="http://localhost:8091"
    [dispatcher]="http://localhost:8092"
    [balance-node-fi1]="http://localhost:8093"
    [balance-node-fi2]="http://localhost:8094"
    [proof-service]="http://localhost:8095"
    [fi1-tx-node]="http://localhost:8081"
    [fi2-tx-node]="http://localhost:8082"
)

echo ""
ALL_UP=true
for name in governance matcher dispatcher balance-node-fi1 balance-node-fi2 proof-service fi1-tx-node fi2-tx-node; do
    url="${SERVICE_URLS[$name]}"
    if curl -sf "$url/health" > /dev/null 2>&1; then
        echo "  ✓  $name  ($url)"
    else
        echo "  ✗  $name  NOT READY — check: cat .local-logs/${name}.log"
        ALL_UP=false
    fi
done

echo ""
if $ALL_UP; then
    echo "  ══════════════════════════════════════════════"
    echo "  ✓  All services UP — run DvpIntegrationTest!"
    echo "  ══════════════════════════════════════════════"
else
    echo "  ⚠  Some services not ready. Check logs in .local-logs/"
fi

echo ""
echo "  Stop:  bash scripts/start-local.sh stop"
echo "  Logs:  cat .local-logs/<service>.log"
echo ""
