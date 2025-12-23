package ptah.txnode

import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import ptah.shared.model.DvpRequest
import ptah.shared.model.SignatureSubmission
import ptah.shared.model.TxResponse
import ptah.shared.model.TxStatus

fun Application.configureRoutes() {
    routing {
        get("/health") {
            call.respond(mapOf("status" to "UP", "service" to "tx-node", "fi" to fiId))
        }

        // Step 1: Client submits a DvP request. Runs steps 1-7 synchronously, returns IN_POOL.
        post("/dvp") {
            val req = call.receive<DvpRequest>()
            val result = Orchestrator.initiateDvp(req)
            val statusCode = if (result.status == "IN_POOL") HttpStatusCode.Accepted else HttpStatusCode.InternalServerError
            call.respond(statusCode, result)
        }

        // Step 5a (proxy): FI2 TX Node forwards its signature to the Matcher via FI1's TX Node.
        post("/sign") {
            val sub = call.receive<SignatureSubmission>()
            val response = httpClient.post("$matcherUrl/signature") {
                contentType(ContentType.Application.Json)
                setBody(sub)
            }
            call.respond(response.status, response.body<String>())
        }

        // Steps 8-12: Execute a specific transaction from the pool.
        // Client calls this after /dvp returns IN_POOL.
        post("/execute/{txId}") {
            val txId = call.parameters["txId"]
                ?: return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing txId"))

            val result   = Orchestrator.execute(txId)
            val txStatus = when (result.status) {
                "COMMITTED"   -> TxStatus.COMMITTED
                "ROLLED_BACK" -> TxStatus.ROLLED_BACK
                else          -> TxStatus.IN_POOL
            }
            call.respond(TxResponse(txId = txId, status = txStatus, message = result.message))
        }

        get("/pool") {
            val entries = ExecutionPool.allEntries().map { e ->
                mapOf("txId" to e.txId, "status" to e.status.name, "movements" to e.movements.size)
            }
            call.respond(entries)
        }

        get("/pool/{txId}") {
            val txId = call.parameters["txId"]
                ?: return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing txId"))
            val entry = ExecutionPool.getEntry(txId)
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "Not found"))
            call.respond(mapOf("txId" to entry.txId, "status" to entry.status.name, "merkleRoot" to entry.merkleRoot))
        }

        get("/pubkey") {
            call.respond(mapOf("fiId" to fiId, "identityPublicKey" to identityPublicKey))
        }
    }
}
