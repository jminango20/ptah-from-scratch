package ptah.txnode

import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.callloging.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import kotlinx.serialization.json.Json
import org.slf4j.event.Level

/**
 * TX Node: The FI's private orchestrator
 *
 * Global state set in module() and read by Orchestrator, Routes, CounterpartySigningRoutes:
 * - httpClient
 * - governanceUrl, matcherUrl, etc.: URLs of downstream services (from env vars)
 * - identityPrivateKey/PublicKey: this FI's signing key pair
 * - fiId: this FI's logical name (e.g. "FI1")
 * - counterpartyTxNodeUrl: URL of the other FI's TX Node (for requesting FI2's signature)
 */
lateinit var httpClient: HttpClient

lateinit var governanceUrl:     String
lateinit var matcherUrl:        String
lateinit var dispatcherUrl:     String
lateinit var proofServiceUrl:   String

lateinit var identityPrivateKey: String
lateinit var identityPublicKey:  String
lateinit var fiId:               String
var counterpartyTxNodeUrl:       String = ""

fun main() {
    val port = System.getenv("PORT")?.toInt() ?: 8081
    embeddedServer(Netty, port = port, host = "0.0.0.0", module = Application::module)
        .start(wait = true)
}

fun Application.module() {
    // Load configuration from environment (Docker Compose injects these)
    governanceUrl       = System.getenv("GOVERNANCE_URL")       ?: "http://localhost:8090"
    matcherUrl          = System.getenv("MATCHER_URL")          ?: "http://localhost:8091"
    dispatcherUrl       = System.getenv("DISPATCHER_URL")       ?: "http://localhost:8092"
    proofServiceUrl     = System.getenv("PROOF_SERVICE_URL")    ?: "http://localhost:8095"
    identityPrivateKey  = System.getenv("IDENTITY_PRIVATE_KEY") ?: error("IDENTITY_PRIVATE_KEY env var required")
    identityPublicKey   = System.getenv("IDENTITY_PUBLIC_KEY")  ?: error("IDENTITY_PUBLIC_KEY env var required")
    fiId                = System.getenv("FI_ID")                ?: error("FI_ID env var required")
    counterpartyTxNodeUrl = System.getenv("COUNTERPARTY_TX_NODE_URL") ?: ""

    // Note: client ContentNegotiation is referred to by full name to avoid clash with server import
    httpClient = HttpClient(CIO) {
        install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true })
        }
        engine {
            requestTimeout = 30_000
        }
    }

    install(ContentNegotiation) {
        json(Json { prettyPrint = true; ignoreUnknownKeys = true })
    }
    install(CallLogging) { level = Level.INFO }
    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, mapOf("error" to (cause.message ?: "Bad request")))
        }
        exception<Exception> { call, cause ->
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to (cause.message ?: "Internal error")))
        }
    }

    configureRoutes()
    configureCounterpartyRoutes()
}
