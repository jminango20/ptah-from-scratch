package ptah.governance

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import ptah.shared.model.AuthorizersConfirmRequest
import ptah.shared.model.RouteInfo

/** Request body for registering a new identity key. */
@Serializable
data class RegisterKeyRequest(val institutionId: String, val publicKey: String)

/** Request body for registering a new asset route. */
@Serializable
data class RegisterRouteRequest(val assetId: String, val custodianId: String, val balanceNodeUrl: String)

/** Response from the authorizers/confirm endpoint. */
@Serializable
data class AuthorizersConfirmResponse(
    val txId: String,
    val allAuthorized: Boolean,
    val unauthorizedKeys: List<String>
)

/**
 * Governance routes.
 *
 * call.parameters["assetId"]
 * This reads from URL path segments defined in braces: /routes/{assetId}
 * Returns null if the segment is missing.
 */
fun Application.configureRoutes() {
    routing {
        get("/health") {
            call.respond(mapOf("status" to "UP", "service" to "governance"))
        }

        // Step 2 of the Ptah flow: TX Node queries which balance node holds an asset type.
        // Returns 404 if the asset is not registered — TX Node aborts the transaction.
        get("/routes/{assetId}") {
            val assetId = call.parameters["assetId"]
                ?: return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing assetId"))

            val route = GovernanceRegistry.getRoute(assetId)
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "No route for asset $assetId"))

            call.respond(route)
        }

        get("/routes") {
            call.respond(GovernanceRegistry.getAllRoutes())
        }

        post("/routes") {
            val req = call.receive<RegisterRouteRequest>()
            GovernanceRegistry.registerRoute(RouteInfo(req.assetId, req.custodianId, req.balanceNodeUrl))
            call.respond(HttpStatusCode.Created, mapOf("message" to "Route registered for ${req.assetId}"))
        }

        // Step 5b: Matcher asks Governance to confirm the signers are authorized participants.
        // Returns which keys (if any) are NOT in the authorized set.
        post("/authorizers/confirm") {
            val req = call.receive<AuthorizersConfirmRequest>()
            val unauthorized = GovernanceRegistry.confirmAuthorizers(req.publicKeys)
            call.respond(
                AuthorizersConfirmResponse(
                    txId             = req.txId,
                    allAuthorized    = unauthorized.isEmpty(),
                    unauthorizedKeys = unauthorized
                )
            )
        }

        post("/authorizers/register") {
            val req = call.receive<RegisterKeyRequest>()
            GovernanceRegistry.registerAuthorizedKey(req.institutionId, req.publicKey)
            call.respond(HttpStatusCode.Created, mapOf("message" to "Key registered for ${req.institutionId}"))
        }
    }
}
