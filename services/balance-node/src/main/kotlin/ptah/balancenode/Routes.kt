package ptah.balancenode

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import ptah.shared.model.*

fun Application.configureRoutes() {
    routing {
        get("/health") {
            call.respond(mapOf("status" to "UP", "service" to "balance-node"))
        }

        // Query current balance for a wallet (used for demo verification and TX Node validation).
        get("/balance/{walletId}") {
            val walletId = call.parameters["walletId"]
                ?: return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing walletId"))

            val (assetId, balance) = TwoPhaseCommit.getBalance(walletId)
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "Wallet $walletId not found"))

            call.respond(BalanceResponse(walletId = walletId, assetId = assetId, balance = balance))
        }

        // Step 9: 2PC Phase 1 — Lock funds (Dispatcher calls this on all balance nodes first).
        // Returns 409 Conflict if insufficient balance.
        post("/reserve") {
            val req = call.receive<ReserveRequest>()
            val result = TwoPhaseCommit.reserve(req)
            val status = if (result.success) HttpStatusCode.OK else HttpStatusCode.Conflict
            call.respond(status, result)
        }

        // Step 11a: 2PC Phase 2 — Apply the delta and finalize.
        post("/commit") {
            val req = call.receive<CommitRequest>()
            TwoPhaseCommit.commit(req)
            call.respond(mapOf("status" to "COMMITTED", "txId" to req.txId, "movementId" to req.movementId))
        }

        // Step 11b: 2PC Phase 2 — Cancel the reservation (no balance change).
        post("/rollback") {
            val req = call.receive<RollbackRequest>()
            TwoPhaseCommit.rollback(req)
            call.respond(mapOf("status" to "ROLLED_BACK", "txId" to req.txId, "movementId" to req.movementId))
        }
    }
}
