# Privacy Contracts

Each service only sees the minimum information needed to perform its role.
This is the core privacy guarantee of the Ptah framework.

---

## Summary Table

| Service | Sees | Does NOT see |
|---------|------|-------------|
| governance | asset IDs, FI public keys | amounts, wallet IDs, counterparty identity |
| matcher | txId, merkle root, public keys, ECDSA signatures | amounts, wallet IDs, asset IDs |
| dispatcher | txId, movementId, walletId, assetId, delta | which FI owns the wallet, other movements |
| balance-node | walletId, assetId, delta, reservationId | txId, counterparty, other movements |
| proof-service | txId, merkle root, status, timestamp | amounts, wallet IDs, asset IDs, FI identities |
| tx-node | everything (within its own FI domain) | counterparty FI's private keys |

---

## Per-Service Detail

### governance
- **Receives**: `GET /routes/{assetId}`, `POST /authorizers/confirm`, `POST /authorizers/register`
- **Knows**: which balance node custodies each asset type; which public keys are authorized FIs
- **Does not know**: how much is being traded, which wallets are involved, who is buying/selling

---

### matcher
- **Receives**: `POST /sign-request` (txId + merkleRoot + pubkeys), `POST /signatures/{txId}` (signature)
- **Knows**: that two parties agreed to a transaction whose hash is `merkleRoot`
- **Does not know**: what movements are inside the root, any amounts, any wallet IDs
- **Security property**: a compromised Matcher cannot reconstruct the trade — it only has a hash

---

### dispatcher
- **Receives**: `POST /dispatch` (list of movements, each with walletId + assetId + delta)
- **Knows**: each individual movement it routes; which balance node to call for each
- **Does not know**: the full set of movements simultaneously (routes one at a time); no txId linkage per movement
- **Security property**: Dispatcher sees deltas but cannot link them to identities or the merkle commitment

---

### balance-node
- **Receives**: `/reserve`, `/commit`, `/rollback` with `(txId, movementId, walletId, assetId, delta)`
- **Knows**: wallet balances within its custody; reservation status per movement
- **Does not know**: other movements in the same transaction; counterparty wallets; merkle root
- **Security property**: balance-node-fi1 (bond custodian) never sees CBDC amounts; balance-node-fi2 never sees bond amounts

---

### proof-service
- **Receives**: `POST /finality` (txId + merkleRoot + status)
- **Knows**: that transaction `txId` with commitment `merkleRoot` reached `COMMITTED` status
- **Does not know**: any amounts, wallet IDs, asset types, or which FIs were involved
- **Purpose**: anyone can later request `GET /proof/{txId}` and verify the merkleRoot matches — proving a specific movement was part of this finalized transaction without revealing others

---

### tx-node (FI orchestrator)
- **Knows everything within its FI domain**: the full DvpRequest, all 4 movements, the merkle root, private signing key
- **Sends each service only what it needs** (enforced by the data models passed to each HTTP call)
- **Does not know**: counterparty FI's private key; cannot forge the counterparty's signature

---

## Why This Matters

The Matcher authorizes the transaction without knowing what it's authorizing (only the hash).
The Dispatcher routes movements without knowing the full transaction.
The balance nodes apply changes without knowing the trade context.

Only the TX Node (inside each FI's private domain) has the complete picture —
and it never needs to trust a central party with that picture.
