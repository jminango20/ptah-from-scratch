package ptah.dispatcher

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ptah.shared.model.*
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Step 7 verification: Dispatcher with stub balance nodes.
 */
class DispatcherTest {

    private val json = Json { prettyPrint = false; ignoreUnknownKeys = true }

    private var stubServer: ApplicationEngine? = null
    private val stubPort = 18093
    private val failPort = 18094

    @BeforeTest
    fun setUp() {
        DispatchEngine.clear()
    }

    @AfterTest
    fun tearDown() {
        DispatchEngine.clear()
        stubServer?.stop(100, 200)
        Thread.sleep(150)
    }

    private fun startAlwaysSuccessStub(port: Int): ApplicationEngine =
        embeddedServer(Netty, port = port) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            routing {
                post("/reserve") {
                    val req = call.receive<ReserveRequest>()
                    call.respond(ReserveResponse(req.txId, req.movementId, success = true))
                }
            }
        }.start(wait = false)

    private fun startFailForMovementStub(port: Int, failMovementId: String): ApplicationEngine =
        embeddedServer(Netty, port = port) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            routing {
                post("/reserve") {
                    val req = call.receive<ReserveRequest>()
                    val ok = req.movementId != failMovementId
                    call.respond(ReserveResponse(req.txId, req.movementId, ok, if (ok) "" else "Insufficient funds"))
                }
            }
        }.start(wait = false)

    @Test
    fun `dispatch to all-success balance nodes returns PRE_VALIDATED`() {
        stubServer = startAlwaysSuccessStub(stubPort)
        Thread.sleep(300)

        testApplication {
            application { module() }

            val movements = listOf(
                DispatchMovement("mov-1", "wallet-a", "BOND-001", -100L, "http://localhost:$stubPort"),
                DispatchMovement("mov-2", "wallet-b", "BOND-001",  100L, "http://localhost:$stubPort"),
            )
            val resp = client.post("/dispatch") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(DispatchRequest("tx-001", "root-abc", movements)))
            }

            assertEquals(HttpStatusCode.OK, resp.status)
            val result = json.decodeFromString<DispatchStatusResponse>(resp.bodyAsText())
            assertEquals("PRE_VALIDATED", result.status)
            assertTrue(result.movementResults.values.all { it })
        }
    }

    @Test
    fun `dispatch when one reserve fails returns FAILED`() {
        stubServer = startFailForMovementStub(failPort, failMovementId = "mov-fail")
        Thread.sleep(300)

        testApplication {
            application { module() }

            val movements = listOf(
                DispatchMovement("mov-ok",   "wallet-a", "CBDC",   100L, "http://localhost:$failPort"),
                DispatchMovement("mov-fail", "wallet-b", "CBDC",  -100L, "http://localhost:$failPort"),
            )
            val resp = client.post("/dispatch") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(DispatchRequest("tx-002", "root-def", movements)))
            }

            assertEquals(HttpStatusCode.Conflict, resp.status)
            val result = json.decodeFromString<DispatchStatusResponse>(resp.bodyAsText())
            assertEquals("FAILED", result.status)
        }
    }

    @Test
    fun `dispatch when balance node is unreachable returns FAILED`() = testApplication {
        // No stub — connection refused on port 19999
        application { module() }

        val movements = listOf(
            DispatchMovement("mov-x", "wallet-x", "BOND-001", -10L, "http://localhost:19999")
        )
        val resp = client.post("/dispatch") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(DispatchRequest("tx-003", "root-xyz", movements)))
        }

        assertEquals(HttpStatusCode.Conflict, resp.status)
        val result = json.decodeFromString<DispatchStatusResponse>(resp.bodyAsText())
        assertEquals("FAILED", result.status)
    }
}
