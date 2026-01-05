package ptah.txnode

import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import ptah.shared.crypto.EcdsaSigner
import ptah.shared.model.*
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Step 8 verification: Orchestrator execute() flow.
 *
 * The TX Node is the most complex service — it calls all others.
 * Tests use stubs for balance nodes and proof service.
 *
 * ExecutionPool unit tests: verify state transitions directly (no HTTP).
 * Integration tests: wire module-level state, put entries in pool, call execute().
 */
class TxNodeTest {

    private val balanceNodePort = 18095
    private val proofServicePort = 18096
    private var balanceStub: ApplicationEngine? = null
    private var proofStub: ApplicationEngine? = null

    @BeforeTest
    fun setUp() {
        ExecutionPool.clear()
    }

    @AfterTest
    fun tearDown() {
        ExecutionPool.clear()
        balanceStub?.stop(100, 200)
        proofStub?.stop(100, 200)
        Thread.sleep(150)
    }

    // ─── ExecutionPool unit tests ─────────────────────────────────────────────

    @Test
    fun `enqueue and poll work correctly`() {
        val movement = Movement("mov-1", "wallet-a", "BOND-001", -100L, "http://localhost:9999")
        ExecutionPool.enqueue("tx-1", "root-1", listOf(movement))

        val entry = ExecutionPool.poll()
        assertNotNull(entry)
        assertEquals("tx-1", entry.txId)
        assertEquals(TxStatus.IN_POOL, entry.status)
    }

    @Test
    fun `updateStatus changes the entry status`() {
        val movement = Movement("mov-2", "wallet-b", "CBDC", -2000L, "http://localhost:9999")
        ExecutionPool.enqueue("tx-2", "root-2", listOf(movement))

        ExecutionPool.updateStatus("tx-2", TxStatus.COMMITTED)
        assertEquals(TxStatus.COMMITTED, ExecutionPool.getEntry("tx-2")?.status)
    }

    @Test
    fun `execute unknown txId returns NOT_FOUND`() = runBlocking {
        // Set up module-level state for Orchestrator
        httpClient = HttpClient(CIO) {
            install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
        proofServiceUrl = "http://localhost:$proofServicePort"

        val result = Orchestrator.execute("does-not-exist")
        assertEquals("NOT_FOUND", result.status)
    }

    // ─── execute() integration test with stubs ────────────────────────────────

    @Test
    fun `execute happy path - all reserves succeed, status becomes COMMITTED`() = runBlocking {
        // Start stub balance node (always approves reserves and commits)
        balanceStub = startBalanceNodeStub(balanceNodePort, alwaysSucceed = true)
        // Start stub proof service
        proofStub = startProofServiceStub(proofServicePort)
        Thread.sleep(300)

        // Wire module-level state
        httpClient = HttpClient(CIO) {
            install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
        proofServiceUrl = "http://localhost:$proofServicePort"

        val movements = listOf(
            Movement("mov-a", "wallet-fi1-bonds", "BOND-001", -100L, "http://localhost:$balanceNodePort"),
            Movement("mov-b", "wallet-fi2-bonds", "BOND-001",  100L, "http://localhost:$balanceNodePort"),
        )
        ExecutionPool.enqueue("tx-execute-1", "root-abc", movements)

        val result = Orchestrator.execute("tx-execute-1")
        assertEquals("COMMITTED", result.status)
        assertEquals(TxStatus.COMMITTED, ExecutionPool.getEntry("tx-execute-1")?.status)
    }

    @Test
    fun `execute rollback path - one reserve fails, status becomes ROLLED_BACK`() = runBlocking {
        balanceStub = startBalanceNodeStub(balanceNodePort, alwaysSucceed = false, failMovementId = "mov-fail")
        proofStub = startProofServiceStub(proofServicePort)
        Thread.sleep(300)

        httpClient = HttpClient(CIO) {
            install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
        proofServiceUrl = "http://localhost:$proofServicePort"

        val movements = listOf(
            Movement("mov-ok",   "wallet-a", "CBDC",   100L, "http://localhost:$balanceNodePort"),
            Movement("mov-fail", "wallet-b", "CBDC",  -999L, "http://localhost:$balanceNodePort"),
        )
        ExecutionPool.enqueue("tx-execute-2", "root-def", movements)

        val result = Orchestrator.execute("tx-execute-2")
        assertEquals("ROLLED_BACK", result.status)
        assertEquals(TxStatus.ROLLED_BACK, ExecutionPool.getEntry("tx-execute-2")?.status)
    }

    // ─── Stub helpers ─────────────────────────────────────────────────────────

    private fun startBalanceNodeStub(
        port: Int,
        alwaysSucceed: Boolean,
        failMovementId: String = ""
    ): ApplicationEngine = embeddedServer(Netty, port = port) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        routing {
            post("/reserve") {
                val req = call.receive<ReserveRequest>()
                val ok = alwaysSucceed || req.movementId != failMovementId
                call.respond(ReserveResponse(req.txId, req.movementId, ok, if (ok) "" else "Insufficient funds"))
            }
            post("/commit") {
                val req = call.receive<CommitRequest>()
                call.respond(mapOf("status" to "COMMITTED", "txId" to req.txId))
            }
            post("/rollback") {
                val req = call.receive<RollbackRequest>()
                call.respond(mapOf("status" to "ROLLED_BACK", "txId" to req.txId))
            }
        }
    }.start(wait = false)

    private fun startProofServiceStub(port: Int): ApplicationEngine = embeddedServer(Netty, port = port) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        routing {
            post("/finality") {
                val proof = call.receive<ProofRecord>()
                call.respond(HttpStatusCode.Created, proof)
            }
        }
    }.start(wait = false)
}
