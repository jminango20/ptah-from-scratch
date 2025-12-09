package ptah.dispatcher

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import ptah.shared.model.DispatchRequest

@Serializable
data class DispatchStatusResponse(
    val txId: String,
    val status: String,
    val movementResults: Map<String, Boolean>
)

fun Application.configureRoutes() {
    routing {
        get("/health") {
            call.respond(mapOf("status" to "UP", "service" to "dispatcher"))
        }

        // Steps 9-10 of the Ptah flow: TX Node sends movements for 2PC Phase 1.
        // Dispatcher calls /reserve on each balance node. Returns PRE_VALIDATED or FAILED.
        post("/dispatch") {
            val req = call.receive<DispatchRequest>()
            val record = DispatchEngine.dispatch(req.txId, req.merkleRoot, req.movements)

            val statusCode = when (record.status) {
                DispatchEngine.DispatchStatus.PRE_VALIDATED -> HttpStatusCode.OK
                DispatchEngine.DispatchStatus.FAILED        -> HttpStatusCode.Conflict
                DispatchEngine.DispatchStatus.PENDING       -> HttpStatusCode.Accepted
            }

            call.respond(
                statusCode,
                DispatchStatusResponse(
                    txId            = req.txId,
                    status          = record.status.name,
                    movementResults = record.results
                )
            )
        }

        get("/status/{txId}") {
            val txId = call.parameters["txId"]
                ?: return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing txId"))

            val record = DispatchEngine.getStatus(txId)
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "No dispatch found for txId=$txId"))

            call.respond(
                DispatchStatusResponse(
                    txId            = txId,
                    status          = record.status.name,
                    movementResults = record.results
                )
            )
        }
    }
}
