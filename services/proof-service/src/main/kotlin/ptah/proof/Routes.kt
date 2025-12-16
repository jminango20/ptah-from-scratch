package ptah.proof

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import ptah.shared.model.ProofRecord

/**
 * Proof Service routes.
 */
fun Application.configureRoutes() {
    routing {
        get("/health") {
            call.respond(mapOf("status" to "UP", "service" to "proof-service"))
        }

        // Step 12 of the Ptah flow: TX Node records finality after commit or rollback.
        // Returns 201 Created with the stored record (idempotent on duplicate txId).
        post("/finality") {
            val proof = call.receive<ProofRecord>()
            val recorded = ProofStore.record(proof)
            call.respond(HttpStatusCode.Created, recorded)
        }

        // Query the finality record for a specific transaction.
        // The balance node's Merkle root is here — verifiable by anyone.
        get("/proof/{txId}") {
            val txId = call.parameters["txId"]
                ?: return@get call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf("error" to "Missing txId")
                )

            val proof = ProofStore.get(txId)
                ?: return@get call.respond(
                    HttpStatusCode.NotFound,
                    mapOf("error" to "No proof for txId=$txId")
                )

            call.respond(proof)
        }

        // List all finality records (for demo and debugging).
        get("/proofs") {
            call.respond(ProofStore.all())
        }
    }
}
