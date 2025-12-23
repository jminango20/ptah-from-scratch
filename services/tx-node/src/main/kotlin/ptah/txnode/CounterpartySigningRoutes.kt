package ptah.txnode

import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import ptah.shared.crypto.EcdsaSigner
import ptah.shared.model.SignatureSubmission

/**
 * Counterparty signing endpoint.
 *
 * When FI1's Orchestrator contacts FI2's TX Node with POST /request-signature:
 * - FI2 receives only the Merkle Root (a hash) — NOT the movement amounts
 * - FI2 signs the root and submits directly to the Matcher
 *
 * Privacy: FI2 commits to the transaction set (via the root) without seeing it.
 *
 * In a real system, FI2 would independently verify the Merkle Root against
 * its own copy of the movements before signing. Here, the PoC trusts the root.
 */
@Serializable
data class SigningRequest(
    val txId: String,
    val merkleRoot: String,   // FI2 signs this — it's a commitment to all movements
    val requestedBy: String   // For audit — which FI is requesting the signature
)

fun Application.configureCounterpartyRoutes() {
    routing {
        post("/request-signature") {
            val req = call.receive<SigningRequest>()
            println("[TX-NODE-${fiId}] Signing request for txId=${req.txId} from ${req.requestedBy}")
            println("[TX-NODE-${fiId}] NOTE: Only the Merkle Root is visible — not movement amounts")

            // Sign the Merkle Root with this FI's identity key
            val signature = EcdsaSigner.sign(req.merkleRoot, identityPrivateKey)

            // Submit directly to Matcher
            val result = httpClient.post("$matcherUrl/signature") {
                contentType(ContentType.Application.Json)
                setBody(SignatureSubmission(
                    txId            = req.txId,
                    signerPublicKey = identityPublicKey,
                    signature       = signature
                ))
            }

            val responseBody = result.body<String>()
            println("[TX-NODE-${fiId}] Signature submitted to Matcher: ${result.status}")

            call.respond(mapOf(
                "txId"            to req.txId,
                "signed"          to true,
                "signerPublicKey" to identityPublicKey,
                "matcherResponse" to responseBody
            ))
        }
    }
}
