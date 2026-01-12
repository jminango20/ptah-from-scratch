#!/usr/bin/env bash
# ptah-from-scratch: End-to-end DvP happy-path demonstration
#
# Drives all 12 steps of the Ptah transaction flow via curl.
# Prerequisites: docker-compose up (all services healthy)
#
# Usage:
#   ./demo/dvp-scenario.sh             # waits for services
#   ./demo/dvp-scenario.sh --skip-wait # skips health-check wait

set -euo pipefail

FI1_TX_NODE="http://localhost:8081"
FI2_TX_NODE="http://localhost:8082"
GOVERNANCE="http://localhost:8090"
MATCHER="http://localhost:8091"
DISPATCHER="http://localhost:8092"
BALANCE_FI1="http://localhost:8093"
BALANCE_FI2="http://localhost:8094"
PROOF_SERVICE="http://localhost:8095"

SKIP_WAIT="${1:-}"

# ── Pretty-print helpers ──────────────────────────────────────────────────────
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
CYAN='\033[0;36m'
BOLD='\033[1m'
NC='\033[0m'

step() { echo -e "\n${BOLD}${BLUE}── Step $1: $2${NC}"; }
ok()   { echo -e "   ${GREEN}✓ $1${NC}"; }
info() { echo -e "   ${CYAN}→ $1${NC}"; }
warn() { echo -e "   ${YELLOW}⚠ $1${NC}"; }
fail() { echo -e "   ${RED}✗ $1${NC}"; exit 1; }

# ── Wait for services to be ready ─────────────────────────────────────────────
wait_for_service() {
    local name="$1"
    local url="$2"
    local max_attempts=30
    local attempt=0
    echo -n "   Waiting for $name..."
    while ! curl -sf "$url/health" > /dev/null 2>&1; do
        sleep 2
        attempt=$((attempt + 1))
        echo -n "."
        if [ $attempt -ge $max_attempts ]; then
            echo ""
            fail "$name did not become healthy after ${max_attempts} attempts"
        fi
    done
    echo -e " ${GREEN}ready${NC}"
}

echo -e "${BOLD}╔════════════════════════════════════════════════════════╗${NC}"
echo -e "${BOLD}║   ptah-from-scratch: DvP Scenario (12-Step Flow)       ║${NC}"
echo -e "${BOLD}╚════════════════════════════════════════════════════════╝${NC}"
echo ""
echo "Scenario: FI1 sells 100 Bonds → FI2 pays 2000 CBDC (atomic DvP)"
echo ""

if [ "$SKIP_WAIT" != "--skip-wait" ]; then
    echo -e "${YELLOW}Waiting for all services to be healthy...${NC}"
    wait_for_service "governance"       "$GOVERNANCE"
    wait_for_service "matcher"          "$MATCHER"
    wait_for_service "dispatcher"       "$DISPATCHER"
    wait_for_service "balance-node-fi1" "$BALANCE_FI1"
    wait_for_service "balance-node-fi2" "$BALANCE_FI2"
    wait_for_service "fi1-tx-node"      "$FI1_TX_NODE"
    wait_for_service "fi2-tx-node"      "$FI2_TX_NODE"
    wait_for_service "proof-service"    "$PROOF_SERVICE"
fi

# ── Step 0: Register identity keys ────────────────────────────────────────────
step "0" "Setup: Register FI identity keys with Governance"

FI2_PUBKEY=$(curl -sf "$FI2_TX_NODE/pubkey" | python3 -c "import sys,json; print(json.load(sys.stdin)['identityPublicKey'])" 2>/dev/null || \
             curl -sf "$FI2_TX_NODE/pubkey" | grep -o '"identityPublicKey":"[^"]*"' | cut -d'"' -f4)

if [ -z "$FI2_PUBKEY" ]; then
    warn "Could not extract FI2 pubkey — using placeholder"
    FI2_PUBKEY="fi2-identity-pubkey-placeholder"
fi

curl -sf -X POST "$GOVERNANCE/authorizers/register" \
    -H "Content-Type: application/json" \
    -d "{\"institutionId\":\"FI2\",\"publicKey\":\"$FI2_PUBKEY\"}" > /dev/null
ok "FI2 identity key registered with Governance"

# ── Initial balances ──────────────────────────────────────────────────────────
step "PRE" "Initial balances"

extract_balance() { python3 -c "import sys,json; print(json.load(sys.stdin)['balance'])" 2>/dev/null || echo "?"; }

FI1_BONDS_BEFORE=$(curl -sf "$BALANCE_FI1/balance/fi1-bonds-wallet" | extract_balance)
FI1_CBDC_BEFORE=$(curl  -sf "$BALANCE_FI1/balance/fi1-cbdc-wallet"  | extract_balance)
FI2_BONDS_BEFORE=$(curl -sf "$BALANCE_FI2/balance/fi2-bonds-wallet" | extract_balance)
FI2_CBDC_BEFORE=$(curl  -sf "$BALANCE_FI2/balance/fi2-cbdc-wallet"  | extract_balance)

echo "   FI1: bonds=$FI1_BONDS_BEFORE  CBDC=$FI1_CBDC_BEFORE"
echo "   FI2: bonds=$FI2_BONDS_BEFORE  CBDC=$FI2_CBDC_BEFORE"

# ── Steps 1-7: Submit DvP ─────────────────────────────────────────────────────
step "1-7" "Submit DvP to FI1 TX Node (steps 1-7: design → auth → dispatch → pool)"

RESPONSE=$(curl -sf -X POST "$FI1_TX_NODE/dvp" \
    -H "Content-Type: application/json" \
    -d '{
        "sellerId": "FI1",
        "buyerId": "FI2",
        "assetId": "BOND-001",
        "assetAmount": 100,
        "paymentAssetId": "CBDC",
        "paymentAmount": 2000,
        "sellerWalletId": "fi1-bonds-wallet",
        "buyerWalletId": "fi2-bonds-wallet",
        "sellerPaymentWalletId": "fi1-cbdc-wallet",
        "buyerPaymentWalletId": "fi2-cbdc-wallet"
    }')

TX_ID=$(echo "$RESPONSE" | python3 -c "import sys,json; print(json.load(sys.stdin)['txId'])" 2>/dev/null || \
        echo "$RESPONSE" | grep -o '"txId":"[^"]*"' | cut -d'"' -f4)
MERKLE_ROOT=$(echo "$RESPONSE" | python3 -c "import sys,json; print(json.load(sys.stdin)['merkleRoot'])" 2>/dev/null || \
              echo "$RESPONSE" | grep -o '"merkleRoot":"[^"]*"' | cut -d'"' -f4)

if [ -z "$TX_ID" ]; then
    echo "Response: $RESPONSE"
    fail "Failed to get txId from DvP response"
fi

ok "DvP submitted → txId: $TX_ID"
info "Merkle root: $MERKLE_ROOT"

# ── Step 6: Check signatures ──────────────────────────────────────────────────
step "6" "Check: signatures collected at Matcher?"

SIG_STATUS=$(curl -sf "$MATCHER/signatures/$TX_ID")
COLLECTED=$(echo "$SIG_STATUS" | python3 -c "import sys,json; d=json.load(sys.stdin); print(f\"{d['collected']}/{d['required']}\")" 2>/dev/null || echo "?")
info "Signatures collected: $COLLECTED"
info "allCollected: $(echo "$SIG_STATUS" | python3 -c "import sys,json; print(json.load(sys.stdin)['allCollected'])" 2>/dev/null || echo '?')"

# ── Step 7: Execution pool ────────────────────────────────────────────────────
step "7" "Transaction in execution pool?"

POOL_STATUS=$(curl -sf "$FI1_TX_NODE/pool/$TX_ID" 2>/dev/null || echo '{"status":"not found"}')
info "Pool status: $POOL_STATUS"

# ── Steps 8-12: Execute 2PC ───────────────────────────────────────────────────
step "8-12" "Execute transaction via 2PC (reserve → commit → proof)"

EXEC_RESPONSE=$(curl -sf -X POST "$FI1_TX_NODE/execute/$TX_ID")
EXEC_STATUS=$(echo "$EXEC_RESPONSE" | python3 -c "import sys,json; print(json.load(sys.stdin)['status'])" 2>/dev/null || \
              echo "$EXEC_RESPONSE" | grep -o '"status":"[^"]*"' | cut -d'"' -f4)

if [ "$EXEC_STATUS" = "COMMITTED" ]; then
    ok "Transaction COMMITTED ✓"
else
    warn "Transaction status: $EXEC_STATUS"
fi

# ── Step 12: Proof of finality ────────────────────────────────────────────────
step "12" "Proof of finality"

PROOF=$(curl -sf "$PROOF_SERVICE/proof/$TX_ID" 2>/dev/null || echo '{"error":"not found"}')
info "Proof: $PROOF"
PROOF_STATUS=$(echo "$PROOF" | python3 -c "import sys,json; print(json.load(sys.stdin)['status'])" 2>/dev/null || echo "?")
if [ "$PROOF_STATUS" = "COMMITTED" ]; then
    ok "Proof Service confirms COMMITTED ✓"
fi

# ── Final balances ────────────────────────────────────────────────────────────
step "FINAL" "Final balances (expected: FI1 gets 2000 CBDC, FI2 gets 100 bonds)"

FI1_BONDS_AFTER=$(curl -sf "$BALANCE_FI1/balance/fi1-bonds-wallet" | extract_balance)
FI1_CBDC_AFTER=$(curl  -sf "$BALANCE_FI1/balance/fi1-cbdc-wallet"  | extract_balance)
FI2_BONDS_AFTER=$(curl -sf "$BALANCE_FI2/balance/fi2-bonds-wallet" | extract_balance)
FI2_CBDC_AFTER=$(curl  -sf "$BALANCE_FI2/balance/fi2-cbdc-wallet"  | extract_balance)

echo ""
echo -e "   ${BOLD}Wallet         Before → After   Expected${NC}"
echo    "   ─────────────────────────────────────────────"
echo -e "   FI1 bonds:     $FI1_BONDS_BEFORE → $FI1_BONDS_AFTER        (100 → 0)"
echo -e "   FI1 CBDC:      $FI1_CBDC_BEFORE → $FI1_CBDC_AFTER       (0 → 2000)"
echo -e "   FI2 bonds:     $FI2_BONDS_BEFORE → $FI2_BONDS_AFTER        (0 → 100)"
echo -e "   FI2 CBDC:      $FI2_CBDC_BEFORE → $FI2_CBDC_AFTER       (2000 → 0)"

PASS=true
[ "$FI1_BONDS_AFTER" = "0" ]    || { warn "FI1 bonds should be 0, got $FI1_BONDS_AFTER";   PASS=false; }
[ "$FI1_CBDC_AFTER"  = "2000" ] || { warn "FI1 CBDC should be 2000, got $FI1_CBDC_AFTER";  PASS=false; }
[ "$FI2_BONDS_AFTER" = "100" ]  || { warn "FI2 bonds should be 100, got $FI2_BONDS_AFTER"; PASS=false; }
[ "$FI2_CBDC_AFTER"  = "0" ]    || { warn "FI2 CBDC should be 0, got $FI2_CBDC_AFTER";     PASS=false; }

echo ""
if $PASS; then
    echo -e "${GREEN}${BOLD}══════════════════════════════════════════════════${NC}"
    echo -e "${GREEN}${BOLD}  DvP SCENARIO PASSED ✓  All balances correct     ${NC}"
    echo -e "${GREEN}${BOLD}══════════════════════════════════════════════════${NC}"
else
    echo -e "${YELLOW}${BOLD}══════════════════════════════════════════════════${NC}"
    echo -e "${YELLOW}${BOLD}  Some balance checks failed — see warnings above  ${NC}"
    echo -e "${YELLOW}${BOLD}══════════════════════════════════════════════════${NC}"
fi
