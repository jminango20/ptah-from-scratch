package ptah.txnode

import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.Serializable
import ptah.shared.crypto.EcdsaSigner
import ptah.shared.crypto.MerkleTree
import ptah.shared.model.*
import java.util.UUID

/**
 * Orchestrator: the brain of the TX Node.
 *
 * Drives all 12 steps of the Ptah privacy-by-design DvP flow:
 *
 *  Steps 1-7  (initiateDvp):  Design → Signature collection → Dispatch → Pool
 *  Steps 8-12 (execute):      2PC Phase 1 → Phase 2 → Finality proof
 *
 * Each service call reveals only what that service is permitted to see:
 * - Governance: only assetId (no amounts)
 * - Matcher: only merkleRoot + identity pubkeys (no amounts, no wallets)
 * - Dispatcher/Balance Nodes: only walletId + delta (no FI names)
 * - Proof Service: only txId + merkleRoot + status (no amounts)
 */
object Orchestrator {

    @Serializable
    data class OrchestratorResult(
        val txId: String,
        val step: Int,
        val status: String,
        val message: String,
        val merkleRoot: String = ""
    )

    /**
     * Steps 1-7: Receive DvP request, build movements, collect signatures, enqueue.
     *
     * Returns after placing the transaction in the execution pool.
     * The caller then triggers `execute()` to complete steps 8-12.
     */
    suspend fun initiateDvp(req: DvpRequest): OrchestratorResult {
        val txId = UUID.randomUUID().toString()
        println("\n═══════════════════════════════════════")
        println("[ORCHESTRATOR] Step 1: DvP request | txId=$txId")
        println("[ORCHESTRATOR]   ${req.sellerId} → ${req.buyerId} | ${req.assetId} x${req.assetAmount} for ${req.paymentAssetId} x${req.paymentAmount}")

        // Step 2: Ask Governance which balance node holds each asset type
        println("[ORCHESTRATOR] Step 2: Querying Governance for asset routes...")
        val bondRoute = httpClient.get("$governanceUrl/routes/${req.assetId}").body<RouteInfo>()
        val cbdcRoute = httpClient.get("$governanceUrl/routes/${req.paymentAssetId}").body<RouteInfo>()
        println("[ORCHESTRATOR]   ${req.assetId} → ${bondRoute.balanceNodeUrl}")
        println("[ORCHESTRATOR]   ${req.paymentAssetId} → ${cbdcRoute.balanceNodeUrl}")

        // Step 3: Build the 4 movements (seller debit, buyer credit for bonds; mirror for CBDC)
        println("[ORCHESTRATOR] Step 3: Assembling movements...")
        val movements = listOf(
            Movement("$txId-m1", req.sellerWalletId,        req.assetId,        -req.assetAmount,   bondRoute.balanceNodeUrl),
            Movement("$txId-m2", req.buyerWalletId,         req.assetId,        +req.assetAmount,   bondRoute.balanceNodeUrl),
            Movement("$txId-m3", req.buyerPaymentWalletId,  req.paymentAssetId, -req.paymentAmount, cbdcRoute.balanceNodeUrl),
            Movement("$txId-m4", req.sellerPaymentWalletId, req.paymentAssetId, +req.paymentAmount, cbdcRoute.balanceNodeUrl),
        )

        // Step 4: Compute Merkle Root of movements → send to Matcher
        println("[ORCHESTRATOR] Step 4: Computing Merkle Root and registering with Matcher...")
        val leaves     = movements.map { "${it.movementId}:${it.walletId}:${it.delta}" }
        val merkleRoot = MerkleTree.computeRoot(leaves)
        println("[ORCHESTRATOR]   Merkle root: $merkleRoot")

        val fi1PubKey = System.getenv("FI1_IDENTITY_PUBKEY") ?: identityPublicKey
        val fi2PubKey = System.getenv("FI2_IDENTITY_PUBKEY") ?: identityPublicKey

        httpClient.post("$matcherUrl/sign-request") {
            contentType(ContentType.Application.Json)
            setBody(MatcherRequest(txId = txId, merkleRoot = merkleRoot, requiredSigners = listOf(fi1PubKey, fi2PubKey)))
        }

        // Step 5a: This FI signs the Merkle Root
        println("[ORCHESTRATOR] Step 5a: Signing Merkle Root...")
        val sig = EcdsaSigner.sign(merkleRoot, identityPrivateKey)
        httpClient.post("$matcherUrl/signature") {
            contentType(ContentType.Application.Json)
            setBody(SignatureSubmission(txId = txId, signerPublicKey = identityPublicKey, signature = sig))
        }

        // Step 5a (FI2): Ask counterparty to sign via their TX Node
        if (counterpartyTxNodeUrl.isNotBlank()) {
            println("[ORCHESTRATOR] Step 5a (counterparty): Requesting FI2 signature...")
            try {
                httpClient.post("$counterpartyTxNodeUrl/request-signature") {
                    contentType(ContentType.Application.Json)
                    setBody(SigningRequest(txId = txId, merkleRoot = merkleRoot, requestedBy = fiId))
                }
            } catch (e: Exception) {
                println("[ORCHESTRATOR]   Warning: Could not reach counterparty TX Node: ${e.message}")
            }
        }

        // Step 5b: Governance confirms all authorizers are legitimate
        println("[ORCHESTRATOR] Step 5b: Confirming authorizers with Governance...")
        httpClient.post("$governanceUrl/authorizers/confirm") {
            contentType(ContentType.Application.Json)
            setBody(AuthorizersConfirmRequest(txId = txId, publicKeys = listOf(fi1PubKey, fi2PubKey)))
        }

        // Steps 5c-5d: Dispatcher calls /reserve on each balance node (2PC Phase 1 pre-validation)
        println("[ORCHESTRATOR] Steps 5c-5d: Dispatching to balance nodes...")
        val dispatchResult = httpClient.post("$dispatcherUrl/dispatch") {
            contentType(ContentType.Application.Json)
            setBody(DispatchRequest(
                txId      = txId,
                merkleRoot = merkleRoot,
                movements  = movements.map { m ->
                    DispatchMovement(m.movementId, m.walletId, m.assetId, m.delta, m.balanceNodeUrl)
                }
            ))
        }

        if (!dispatchResult.status.isSuccess()) {
            return OrchestratorResult(txId, 5, "FAILED", "Dispatch pre-validation failed", merkleRoot)
        }

        // Step 7: Enqueue for execution
        println("[ORCHESTRATOR] Step 7: Placing in execution pool...")
        ExecutionPool.enqueue(txId, merkleRoot, movements)

        return OrchestratorResult(txId, 7, "IN_POOL", "Transaction placed in execution pool", merkleRoot)
    }

    /**
     * Steps 8-12: Dequeue from pool, run 2PC, record finality.
     */
    suspend fun execute(txId: String): OrchestratorResult {
        val entry = ExecutionPool.getEntry(txId)
            ?: return OrchestratorResult(txId, 8, "NOT_FOUND", "Transaction not in pool")

        if (entry.status != TxStatus.IN_POOL && entry.status != TxStatus.AUTHORIZED) {
            return OrchestratorResult(txId, 8, entry.status.name, "Already processed")
        }

        println("\n[EXECUTOR] Step 8: Executing txId=$txId from pool")
        ExecutionPool.updateStatus(txId, TxStatus.RESERVING)

        // Step 9: 2PC Phase 1 — reserve on all balance nodes
        println("[EXECUTOR] Step 9: Reserving movements...")
        val reservations = mutableListOf<ReserveResponse>()
        var allReserved  = true

        for (movement in entry.movements) {
            try {
                val resp   = httpClient.post("${movement.balanceNodeUrl}/reserve") {
                    contentType(ContentType.Application.Json)
                    setBody(ReserveRequest(
                        txId       = txId,
                        movementId = movement.movementId,
                        walletId   = movement.walletId,
                        assetId    = movement.assetId,
                        delta      = movement.delta
                    ))
                }
                val result = resp.body<ReserveResponse>()
                reservations.add(result)
                if (!result.success) {
                    println("[EXECUTOR]   FAILED for movement=${movement.movementId}: ${result.reason}")
                    allReserved = false
                } else {
                    println("[EXECUTOR]   Reserved movement=${movement.movementId} ✓")
                }
            } catch (e: Exception) {
                println("[EXECUTOR]   ERROR: ${e.message}")
                reservations.add(ReserveResponse(txId, movement.movementId, false, e.message ?: "Error"))
                allReserved = false
            }
        }

        // Step 10: Decision point
        println("[EXECUTOR] Step 10: All reservations: ${if (allReserved) "YES ✓" else "NO ✗"}")

        return if (allReserved) {
            // Step 11a: COMMIT
            println("[EXECUTOR] Step 11a: Committing all movements...")
            ExecutionPool.updateStatus(txId, TxStatus.RESERVED)
            for (movement in entry.movements) {
                httpClient.post("${movement.balanceNodeUrl}/commit") {
                    contentType(ContentType.Application.Json)
                    setBody(CommitRequest(txId = txId, movementId = movement.movementId))
                }
                println("[EXECUTOR]   Committed movement=${movement.movementId} ✓")
            }
            ExecutionPool.updateStatus(txId, TxStatus.COMMITTED)

            // Step 12: Record finality in Proof Service
            println("[EXECUTOR] Step 12: Recording finality...")
            httpClient.post("$proofServiceUrl/finality") {
                contentType(ContentType.Application.Json)
                setBody(ProofRecord(
                    txId       = txId,
                    merkleRoot = entry.merkleRoot,
                    timestamp  = System.currentTimeMillis(),
                    status     = "COMMITTED"
                ))
            }
            println("[EXECUTOR]   Proof recorded for txId=$txId ✓")
            println("═══════════════════════════════════════\n")

            OrchestratorResult(txId, 12, "COMMITTED", "Transaction committed and proof recorded", entry.merkleRoot)
        } else {
            // Step 11b: ROLLBACK
            println("[EXECUTOR] Step 11b: Rolling back all movements...")
            for (movement in entry.movements) {
                try {
                    httpClient.post("${movement.balanceNodeUrl}/rollback") {
                        contentType(ContentType.Application.Json)
                        setBody(RollbackRequest(txId = txId, movementId = movement.movementId))
                    }
                    println("[EXECUTOR]   Rolled back movement=${movement.movementId}")
                } catch (e: Exception) {
                    println("[EXECUTOR]   Warning: rollback call failed: ${e.message}")
                }
            }
            ExecutionPool.updateStatus(txId, TxStatus.ROLLED_BACK)

            httpClient.post("$proofServiceUrl/finality") {
                contentType(ContentType.Application.Json)
                setBody(ProofRecord(
                    txId       = txId,
                    merkleRoot = entry.merkleRoot,
                    timestamp  = System.currentTimeMillis(),
                    status     = "ROLLED_BACK"
                ))
            }
            println("═══════════════════════════════════════\n")

            OrchestratorResult(txId, 11, "ROLLED_BACK", "Transaction rolled back", entry.merkleRoot)
        }
    }
}
