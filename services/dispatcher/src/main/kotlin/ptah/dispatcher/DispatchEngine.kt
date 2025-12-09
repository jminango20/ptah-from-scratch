package ptah.dispatcher

import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import ptah.shared.model.DispatchMovement
import ptah.shared.model.ReserveRequest
import ptah.shared.model.ReserveResponse
import java.util.concurrent.ConcurrentHashMap

/**
 * Dispatch engine: routes each movement to its balance node via HTTP.
 *
 * PRIVACY CONTRACT — what the Dispatcher sees:
 *   YES: movementId, walletId (opaque address), assetId, delta, balanceNodeUrl
 *   NO:  FI names, counterparty identity, authorization signers
 *
 * Wallet IDs are pseudonymous addresses. The Dispatcher cannot link
 * a wallet to an institution just by looking at the movement.
 */
object DispatchEngine {

    enum class DispatchStatus { PENDING, PRE_VALIDATED, FAILED }

    data class DispatchRecord(
        val txId: String,
        val merkleRoot: String,
        val movements: List<DispatchMovement>,
        var status: DispatchStatus = DispatchStatus.PENDING,
        val results: MutableMap<String, Boolean> = ConcurrentHashMap()  // movementId → success
    )

    private val dispatches: ConcurrentHashMap<String, DispatchRecord> = ConcurrentHashMap()

    /**
     * Phase 1 of 2PC: call /reserve on each balance node.
     *
     * The Dispatcher sends each movement to its designated balance node.
     * If ALL nodes respond success → status = PRE_VALIDATED
     * If ANY node fails → status = FAILED (TX Node will then issue rollbacks)
     *
     * This is a `suspend` function because httpClient calls are non-blocking coroutines.
     */
    suspend fun dispatch(txId: String, merkleRoot: String, movements: List<DispatchMovement>): DispatchRecord {
        println("[DISPATCHER] Dispatching txId=$txId | ${movements.size} movements")
        movements.forEach { m ->
            println("[DISPATCHER]   movement=${m.movementId} wallet=${m.walletId} delta=${m.delta} → ${m.balanceNodeUrl}")
        }

        val record = DispatchRecord(txId, merkleRoot, movements)
        dispatches[txId] = record

        var allValid = true
        for (movement in movements) {
            try {
                val response = httpClient.post("${movement.balanceNodeUrl}/reserve") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        ReserveRequest(
                            txId       = txId,
                            movementId = movement.movementId,
                            walletId   = movement.walletId,
                            assetId    = movement.assetId,
                            delta      = movement.delta
                        )
                    )
                }
                val result = response.body<ReserveResponse>()
                record.results[movement.movementId] = result.success
                if (!result.success) {
                    println("[DISPATCHER] Reserve FAILED for movement=${movement.movementId}: ${result.reason}")
                    allValid = false
                }
            } catch (e: Exception) {
                println("[DISPATCHER] Error contacting balance node for movement=${movement.movementId}: ${e.message}")
                record.results[movement.movementId] = false
                allValid = false
            }
        }

        record.status = if (allValid) DispatchStatus.PRE_VALIDATED else DispatchStatus.FAILED
        println("[DISPATCHER] Result: txId=$txId status=${record.status}")
        return record
    }

    fun getStatus(txId: String): DispatchRecord? = dispatches[txId]

    /** For test isolation. */
    fun clear() = dispatches.clear()
}
