# The 12-Step Ptah Transaction Flow

## Scenario
FI1 sells 100 bonds to FI2. FI2 pays 2000 CBDC. Both legs settle atomically.

---

## Flow Diagram

```
  Client              fi1-tx-node       governance   matcher    dispatcher   balance nodes   proof-service
    │                      │                │            │            │            │               │
    │──POST /dvp──────────▶│                │            │            │            │               │
    │  (DvpRequest)        │                │            │            │            │               │
    │                      │                │            │            │            │               │
    │              [Step 1: DvP received, txId generated]             │            │               │
    │                      │                │            │            │            │               │
    │              [Step 2]│──GET /routes/BOND-001──────▶│            │            │               │
    │                      │◀── RouteInfo ──│            │            │            │               │
    │                      │──GET /routes/CBDC──────────▶│            │            │               │
    │                      │◀── RouteInfo ──│            │            │            │               │
    │                      │                │            │            │            │               │
    │              [Step 3: Build 4 movements, compute Merkle root]   │            │               │
    │                      │                │            │            │            │               │
    │              [Step 4]│──POST /sign-request─────────────────────▶│           │               │
    │                      │                │            │            │            │               │
    │              [Step 5a]│─POST /signature (FI1 sig)──────────────▶│           │               │
    │                      │──POST /request-signature──▶ fi2-tx-node  │            │               │
    │                      │                │    fi2-tx-node──POST /signature (FI2 sig)────────────▶│
    │                      │                │            │            │            │               │
    │              [Step 5b]│─POST /authorizers/confirm──▶│           │            │               │
    │                      │                │            │            │            │               │
    │              [Steps 5c-5d]            │            │──POST /dispatch─────────▶│              │
    │                      │                │            │            │──POST /reserve─────────────▶│
    │                      │                │            │            │◀── ReserveResponse ─────────│
    │                      │                │            │            │            │               │
    │              [Step 7: Enqueue in ExecutionPool]    │            │            │               │
    │◀── 202 Accepted ─────│                │            │            │            │               │
    │   (txId, IN_POOL)     │                │            │            │            │               │
    │                      │                │            │            │            │               │
    │──POST /execute/{txId}▶│                │            │            │            │               │
    │                      │                │            │            │            │               │
    │              [Step 8: Dequeue from pool]           │            │            │               │
    │              [Step 9]│──────────────────────────────────────────────POST /reserve────────────▶│
    │                      │◀────────────────────────────────────────────── ReserveResponse(YES) ───│
    │                      │                │            │            │            │               │
    │              [Step 10: All YES?]       │            │            │            │               │
    │                      │                │            │            │            │               │
    │              [Step 11a]│─────────────────────────────────────────────POST /commit────────────▶│
    │                      │                │            │            │            │               │
    │              [Step 12]│──────────────────────────────────────────────────────POST /finality──▶│
    │                      │                │            │            │            │               │
    │◀── 200 COMMITTED ────│                │            │            │            │               │
```

---

## Steps in Detail

### Step 1 — DvP Received
The client POSTs a `DvpRequest` to FI1's TX Node.
The TX Node generates a UUID `txId` and starts the flow.

**Who sees what:** TX Node sees everything — it is within FI1's private domain.

---

### Step 2 — Route Discovery
TX Node asks Governance: "Which balance node holds BOND-001? Which holds CBDC?"

**Governance sees:** only asset IDs. Not amounts, not parties.

---

### Step 3 — Movement Assembly
TX Node builds exactly 4 movements:

| # | Wallet | Asset | Delta | Balance Node |
|---|--------|-------|-------|-------------|
| m1 | fi1-bonds-wallet | BOND-001 | -100 | balance-node-fi1 |
| m2 | fi2-bonds-wallet | BOND-001 | +100 | balance-node-fi1 |
| m3 | fi2-cbdc-wallet | CBDC | -2000 | balance-node-fi2 |
| m4 | fi1-cbdc-wallet | CBDC | +2000 | balance-node-fi2 |

Sum of deltas = 0 (every debit has a matching credit).

TX Node also computes the **Merkle root** of these movements:
```
leaf_i = hash("movementId:walletId:delta")
root   = MerkleTree.computeRoot(leaves)
```

---

### Step 4 — Register with Matcher
TX Node sends `MatcherRequest(txId, merkleRoot, [fi1PubKey, fi2PubKey])` to Matcher.

**Matcher sees:** only the root hash and two public keys. No amounts. No wallet IDs.

---

### Step 5a — Signature Collection
FI1's TX Node signs the Merkle root with its identity private key and submits to Matcher.
FI1 then contacts FI2's TX Node via `POST /request-signature`.
FI2 signs the same root with its own identity key and submits directly to Matcher.

**What signing the root means:** "I authorize the exact set of movements whose hash is this root."
Neither FI reveals the movements to the Matcher — just the signature.

---

### Step 5b — Authorizer Confirmation
TX Node asks Governance: "Are both public keys authorized participants?"
Governance checks its registry and returns `allAuthorized: true/false`.

---

### Steps 5c-5d — Dispatch (2PC Phase 1 pre-validation)
TX Node sends all movements to the Dispatcher.
Dispatcher calls `POST /reserve` on each balance node.
Balance nodes check: "Do I have enough balance? Is this a valid reservation?"

If all return `success: true` → continue.
If any returns `success: false` → TX Node receives `FAILED` and can abort.

---

### Step 7 — Execution Pool
TX Node enqueues the transaction. Returns `202 Accepted` to the client.

The transaction is now **IN_POOL** and ready for the execution phase.

---

### Step 8 — Dequeue
TX Node dequeues the transaction and sets status to `RESERVING`.

---

### Step 9 — 2PC Phase 1: Reserve
TX Node calls `POST /reserve` on each balance node directly.
Balance nodes:
1. Check wallet exists
2. Check sufficient balance (for debits)
3. Record a reservation row (`status = RESERVED`)
4. Return `ReserveResponse(success = true)`

The **actual balance is NOT changed yet** — only locked.

---

### Step 10 — Decision Point
All reservations succeeded → proceed to commit.
Any reservation failed → proceed to rollback.

---

### Step 11a — 2PC Phase 2: Commit
TX Node calls `POST /commit` on each balance node.
Balance nodes apply the delta: `balance = balance + delta`.
Reservation row updated to `status = COMMITTED`.

---

### Step 11b — 2PC Phase 2: Rollback (failure path)
TX Node calls `POST /rollback` on each balance node.
Balance nodes update reservation to `status = ROLLED_BACK`.
Balance is unchanged.

---

### Step 12 — Finality Record
TX Node posts a `ProofRecord(txId, merkleRoot, timestamp, "COMMITTED")` to the Proof Service.

**Proof Service sees:** only txId + merkleRoot + status. No amounts. No wallets.

The Merkle root in this record is a permanent cryptographic commitment: anyone can later
prove that a specific movement was part of this finalized transaction.

---

## Final State After Successful DvP

| Wallet | Before | After |
|--------|--------|-------|
| fi1-bonds-wallet | 100 | 0 |
| fi1-cbdc-wallet | 0 | 2000 |
| fi2-bonds-wallet | 0 | 100 |
| fi2-cbdc-wallet | 2000 | 0 |
