# Architecture

## Overview

ptah-from-scratch is a learning implementation of the **Ptah privacy-by-design framework**
for atomic Delivery-versus-Payment (DvP) settlements between financial institutions.

The system proves that two parties can atomically swap assets — without any single
intermediary ever seeing the complete picture of the trade.

---

## Gradle Module Structure

```
ptah-from-scratch/
├── shared/                         # Shared library (models + crypto)
│   └── src/main/kotlin/ptah/shared/
│       ├── model/
│       │   ├── Movement.kt         # Core data unit: walletId + delta
│       │   └── DvpRequest.kt       # All shared request/response types
│       ├── crypto/
│       │   ├── EcdsaSigner.kt      # secp256k1 ECDSA sign + verify
│       │   └── MerkleTree.kt       # Merkle root, proof, verify
│       └── KeyGen.kt               # CLI key pair generator
│
└── services/
    ├── governance/                 # Asset routing registry
    ├── matcher/                    # Signature collection
    ├── dispatcher/                 # Movement routing to balance nodes
    ├── balance-node/               # Wallet balances + 2PC
    ├── tx-node/                    # FI orchestrator (the core)
    └── proof-service/              # Finality audit log
```

---

## Service Map

```
                         ┌─────────────────────────────────────────┐
                         │          SHARED NETWORK LAYER            │
                         │                                          │
  ┌──────────────┐       │  ┌────────────┐    ┌──────────────────┐ │
  │  Client app  │──────▶│  │ governance │    │     matcher      │ │
  └──────────────┘       │  │  :8090     │    │     :8091        │ │
         │               │  └────────────┘    └──────────────────┘ │
         │               │                                          │
         ▼               │  ┌────────────┐    ┌──────────────────┐ │
  ┌──────────────┐       │  │ dispatcher │    │  proof-service   │ │
  │ fi1-tx-node  │──────▶│  │  :8092     │    │     :8095        │ │
  │   :8081      │       │  └────────────┘    └──────────────────┘ │
  └──────────────┘       └─────────────────────────────────────────┘
         │
         │  counterparty request
         ▼
  ┌──────────────┐       ┌─────────────────────────────────────────┐
  │ fi2-tx-node  │       │             FI DOMAINS                   │
  │   :8082      │       │                                          │
  └──────────────┘       │  ┌─────────────────┐  ┌──────────────┐ │
                         │  │ balance-node-fi1 │  │balance-node  │ │
                         │  │     :8093        │  │  -fi2 :8094  │ │
                         │  └─────────────────┘  └──────────────┘ │
                         └─────────────────────────────────────────┘
```

---

## Port Reference

| Container | Port | Role |
|-----------|------|------|
| governance | 8090 | Asset routing + identity key registry |
| matcher | 8091 | ECDSA signature collection |
| dispatcher | 8092 | Routes movements to balance nodes |
| balance-node-fi1 | 8093 | FI1's wallet balances (bonds) |
| balance-node-fi2 | 8094 | FI2's wallet balances (CBDC) |
| fi1-tx-node | 8081 | FI1's orchestrator |
| fi2-tx-node | 8082 | FI2's orchestrator (maps to internal port 8081) |
| proof-service | 8095 | Finality audit records |

---

## Service Responsibilities

### `shared`
Pure Kotlin library. No HTTP. Used by every service.
- **Models**: `Movement`, `Transaction`, `DvpRequest`, all request/response types
- **EcdsaSigner**: generates key pairs, signs and verifies messages (secp256k1)
- **MerkleTree**: computes root, generates inclusion proofs, verifies proofs

### `governance`
Routing registry. Knows which balance node holds which asset type.
Stores authorized identity public keys per institution.

### `matcher`
Blind authorization service. Collects ECDSA signatures over the Merkle Root.
Does NOT know movement amounts or wallet IDs — only public keys and hashes.

### `dispatcher`
Movement router. Sends each movement to its designated balance node via HTTP.
Implements the first phase of 2PC (calls `/reserve` on each balance node).

### `balance-node`
Per-FI wallet ledger. Stores balances in H2 via Exposed ORM.
Implements the full 2PC state machine: `reserve → commit` or `reserve → rollback`.

### `tx-node`
The FI's private orchestrator. Drives all 12 steps. Two instances run: one per FI.
Knows the full transaction — but only sends each service the minimum needed.

### `proof-service`
Immutable audit log. Records `(txId, merkleRoot, timestamp, status)` after finality.
Never stores amounts, wallets, or FI identities.

---

## Key Design Decisions

### Key Separation
Each FI has two key pairs:
- **Identity key** — used for Matcher authorization. The Matcher knows this.
- **Balance key** — the wallet address. The Dispatcher/Balance Node know this.

Neither service can link authorization to balances.

### Merkle Root as Commitment
The TX Node hashes all movements into a Merkle root.
Each FI signs the root — committing to the exact set without revealing it to the Matcher.
Any party can later prove a specific movement is in the signed set.

### Two-Phase Commit
All balance changes happen atomically:
- **Phase 1** (reserve): every balance node must say YES
- **Phase 2a** (commit): all nodes apply the delta
- **Phase 2b** (rollback): if any node said NO, all nodes cancel

---

## Test Coverage

| Module | Tests | What is tested |
|--------|-------|---------------|
| shared | 13 | JSON round-trips, ECDSA sign/verify, Merkle root + proof |
| proof-service | 6 | POST/GET finality, 404, idempotency |
| governance | 7 | Route lookup, 404, authorizer confirm/register |
| matcher | 5 | Full signature collection flow, invalid sig rejection |
| balance-node | 9 | 2PC reserve/commit/rollback, insufficient funds, HTTP endpoints |
| dispatcher | 3 | All-success, one-fail, unreachable node |
| tx-node | 5 | ExecutionPool state, execute happy path, execute rollback |
| **Total** | **48** | **0 failures** |
