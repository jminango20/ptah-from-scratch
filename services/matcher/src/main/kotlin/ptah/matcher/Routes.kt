package ptah.matcher

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import ptah.shared.model.MatcherRequest
import ptah.shared.model.SignatureSubmission

/** Serializable response for signature status queries. */
@Serializable
data class SignatureStatusResponse(
    val txId: String,
    val merkleRoot: String,
    val required: Int,
    val collected: Int,
    val allCollected: Boolean
)

/** Serializable response after submitting a signature. */
@Serializable
data class SubmitResultResponse(
    val success: Boolean,
    val message: String,
    val allCollected: Boolean
)

fun Application.configureRoutes() {
    routing {
        get("/health") {
            call.respond(mapOf("status" to "UP", "service" to "matcher"))
        }

        // Step 4: TX Node registers the sign-request (txId + merkleRoot + required signers).
        // The Matcher sees only public keys — no FI names, no amounts.
        post("/sign-request") {
            val req = call.receive<MatcherRequest>()
            val txId = SignatureStore.createRequest(req)
            call.respond(HttpStatusCode.Created, mapOf("txId" to txId, "message" to "Sign request created"))
        }

        // Step 5a: An FI submits their ECDSA signature over the Merkle Root.
        // Returns 400 if the signature is invalid or the signer is not expected.
        post("/signature") {
            val sub = call.receive<SignatureSubmission>()
            val result = SignatureStore.submitSignature(sub)
            val statusCode = if (result.success) HttpStatusCode.OK else HttpStatusCode.BadRequest
            call.respond(statusCode, SubmitResultResponse(result.success, result.message, result.allCollected))
        }

        // Step 6: TX Node polls until allCollected is true, then proceeds to dispatch.
        get("/signatures/{txId}") {
            val txId = call.parameters["txId"]
                ?: return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing txId"))

            val status = SignatureStore.getStatus(txId)
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "No sign request for txId=$txId"))

            call.respond(
                SignatureStatusResponse(
                    txId         = status.txId,
                    merkleRoot   = status.merkleRoot,
                    required     = status.required,
                    collected    = status.collected,
                    allCollected = status.allCollected
                )
            )
        }
    }
}
