# Getting Started

## Prerequisites

- JDK 17+
- Bash (Git Bash on Windows)
- Docker Desktop (optional — local run works without it)

---

## 1. Generate Keys

```bash
bash scripts/generate-env.sh
```

Creates `.env` with two ECDSA key pairs (FI1 + FI2). Required before anything else.

---

## 2a. Run Locally (no Docker)

```bash
bash scripts/start-local.sh        # build all JARs + start 8 services
bash scripts/start-local.sh stop   # kill all
```

Logs: `.local-logs/<service>.log`

**Startup order**: governance → matcher → proof-service → balance-nodes → (6s) → dispatcher → (3s) → fi1-tx-node → (2s) → fi2-tx-node

---

## 2b. Run with Docker

```bash
docker-compose up --build
```

---

## 3. Run the Integration Test

In IntelliJ: right-click `DvpIntegrationTest` → Run.

Or via Gradle:
```bash
./gradlew :services:tx-node:test --tests "ptah.txnode.DvpIntegrationTest"
```

---

## 4. Manual Test with Postman (or curl)

Run requests **in order**. All bodies are `Content-Type: application/json`.

### Step 0a — Get FI2's public key

```
GET http://localhost:8082/pubkey
```

Copy `identityPublicKey` from the response — you need it in the next step.

---

### Step 0b — Register FI2 with Governance

```
POST http://localhost:8090/authorizers/register

{
  "institutionId": "FI2",
  "publicKey": "<paste identityPublicKey from step 0a>"
}
```

Expected: `200 OK`

---

### Step 1 — Check initial balances

> balance-node-fi1 (:8093) is the **bond custodian** — holds both bond wallets.
> balance-node-fi2 (:8094) is the **CBDC custodian** — holds both CBDC wallets.

```
GET http://localhost:8093/balance/fi1-bonds-wallet    → balance: 100
GET http://localhost:8093/balance/fi2-bonds-wallet    → balance: 0
GET http://localhost:8094/balance/fi1-cbdc-wallet     → balance: 0
GET http://localhost:8094/balance/fi2-cbdc-wallet     → balance: 2000
```

---

### Step 2 — Submit DvP (triggers steps 1–7 internally)

```
POST http://localhost:8081/dvp

{
  "sellerId":              "FI1",
  "buyerId":               "FI2",
  "assetId":               "BOND-001",
  "assetAmount":           100,
  "paymentAssetId":        "CBDC",
  "paymentAmount":         2000,
  "sellerWalletId":        "fi1-bonds-wallet",
  "buyerWalletId":         "fi2-bonds-wallet",
  "sellerPaymentWalletId": "fi1-cbdc-wallet",
  "buyerPaymentWalletId":  "fi2-cbdc-wallet"
}
```

Expected: `202 Accepted`
```json
{ "txId": "<uuid>", "status": "IN_POOL", "merkleRoot": "<hex>" }
```

**Save the `txId`** — you need it for every remaining step.

---

### Step 3 — Confirm Matcher collected both signatures

```
GET http://localhost:8091/signatures/<txId>
```

Expected: `allCollected: true`, `collected: 2`, `required: 2`

---

### Step 4 — Execute 2PC (triggers steps 8–12 internally)

```
POST http://localhost:8081/execute/<txId>

(no body)
```

Expected: `200 OK`
```json
{ "status": "COMMITTED" }
```

---

### Step 5 — Verify proof of finality

```
GET http://localhost:8095/proof/<txId>
```

Expected:
```json
{ "txId": "...", "merkleRoot": "...", "status": "COMMITTED", "timestamp": <millis> }
```

---

### Step 6 — Verify final balances

```
GET http://localhost:8093/balance/fi1-bonds-wallet    → 0     (FI1 sold all bonds)
GET http://localhost:8094/balance/fi1-cbdc-wallet     → 2000  (FI1 received payment)
GET http://localhost:8093/balance/fi2-bonds-wallet    → 100   (FI2 received bonds)
GET http://localhost:8094/balance/fi2-cbdc-wallet     → 0     (FI2 paid)
```

---

## Troubleshooting

| Symptom | Fix |
|---------|-----|
| `env: 'gradle': No such file or directory` | Use `./gradlew` not `gradle` |
| `Invalid signature file digest` | Stop + restart; JARs must be rebuilt with `--rerun-tasks` |
| `Wallet not found` on balance query | Wrong node — check custodian note in Step 1 above |
| `500` on `/dvp` | Check `.local-logs/fi1-tx-node.log`; Governance or Matcher likely not healthy yet |
| Port already in use | `bash scripts/start-local.sh stop` waits 3s for Windows to release handles |
