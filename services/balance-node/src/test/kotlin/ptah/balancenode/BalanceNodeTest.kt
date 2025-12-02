package ptah.balancenode

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction
import ptah.shared.model.*
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Step 6 verification: Exposed ORM + 2PC state machine.
 *
 * All tests share the `mem:balance` in-memory DB (same name as production default).
 * Each test starts fresh: @BeforeTest drops and recreates tables.
 *
 * This avoids a tricky problem: BalanceDatabase.init() (called inside module())
 * connects to `mem:balance`. If tests use a different DB name, they'd be talking
 * to different in-memory databases and wallet inserts would be invisible to module().
 */
class BalanceNodeTest {

    private val json = Json { prettyPrint = false; ignoreUnknownKeys = true }

    @BeforeTest
    fun setUp() {
        // Connect to the same DB that BalanceDatabase.init() uses, then wipe it clean
        Database.connect("jdbc:h2:mem:balance;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        transaction {
            SchemaUtils.drop(Reservations, Wallets)  // drop in reverse dependency order
            SchemaUtils.create(Wallets, Reservations)
        }
    }

    // ─── 2PC unit tests (direct calls — no HTTP) ─────────────────────────────

    @Test
    fun `reserve does NOT change balance — only records the lock`() {
        BalanceDatabase.insertWallet("wallet-a", "BOND-001", 100L)

        val result = TwoPhaseCommit.reserve(
            ReserveRequest("tx-1", "mov-1", "wallet-a", "BOND-001", -50L)
        )
        assertTrue(result.success)

        val (_, balance) = TwoPhaseCommit.getBalance("wallet-a")!!
        assertEquals(100L, balance, "Reserve must NOT change balance (Phase 1 only locks)")
    }

    @Test
    fun `reserve then commit decrements balance`() {
        BalanceDatabase.insertWallet("wallet-b", "BOND-001", 100L)

        TwoPhaseCommit.reserve(ReserveRequest("tx-2", "mov-2", "wallet-b", "BOND-001", -100L))
        TwoPhaseCommit.commit(CommitRequest("tx-2", "mov-2"))

        val (_, balance) = TwoPhaseCommit.getBalance("wallet-b")!!
        assertEquals(0L, balance, "After commit, balance must be decremented")
    }

    @Test
    fun `reserve then rollback leaves balance unchanged`() {
        BalanceDatabase.insertWallet("wallet-c", "CBDC", 2000L)

        TwoPhaseCommit.reserve(ReserveRequest("tx-3", "mov-3", "wallet-c", "CBDC", -2000L))
        TwoPhaseCommit.rollback(RollbackRequest("tx-3", "mov-3"))

        val (_, balance) = TwoPhaseCommit.getBalance("wallet-c")!!
        assertEquals(2000L, balance, "After rollback, balance must be unchanged")
    }

    @Test
    fun `reserve with insufficient balance returns failure`() {
        BalanceDatabase.insertWallet("wallet-d", "BOND-001", 50L)

        val result = TwoPhaseCommit.reserve(
            ReserveRequest("tx-4", "mov-4", "wallet-d", "BOND-001", -100L)  // have 50, need 100
        )
        assertFalse(result.success)
        assertTrue(result.reason.contains("Insufficient"))
    }

    @Test
    fun `credit movement (positive delta) always succeeds reserve even from zero balance`() {
        BalanceDatabase.insertWallet("wallet-e", "BOND-001", 0L)

        val result = TwoPhaseCommit.reserve(
            ReserveRequest("tx-5", "mov-5", "wallet-e", "BOND-001", 100L)  // credit: no balance check
        )
        assertTrue(result.success)
    }

    @Test
    fun `reserve for unknown wallet returns failure`() {
        val result = TwoPhaseCommit.reserve(
            ReserveRequest("tx-6", "mov-6", "does-not-exist", "BOND-001", -10L)
        )
        assertFalse(result.success)
        assertTrue(result.reason.contains("not found"))
    }

    // ─── HTTP integration tests ───────────────────────────────────────────────
    // module() calls BalanceDatabase.init() which reconnects to mem:balance (already set up by @BeforeTest)
    // Wallet inserts happen after module() so the DB is ready

    @Test
    fun `POST reserve returns 200 for sufficient balance`() = testApplication {
        application { module() }
        BalanceDatabase.insertWallet("wallet-http-1", "CBDC", 5000L)

        val resp = client.post("/reserve") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ReserveRequest("tx-h1", "mov-h1", "wallet-http-1", "CBDC", -1000L)))
        }

        assertEquals(HttpStatusCode.OK, resp.status)
        val result = json.decodeFromString<ReserveResponse>(resp.bodyAsText())
        assertTrue(result.success)
    }

    @Test
    fun `POST reserve returns 409 for insufficient balance`() = testApplication {
        application { module() }
        BalanceDatabase.insertWallet("wallet-http-2", "BOND-001", 10L)

        val resp = client.post("/reserve") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ReserveRequest("tx-h2", "mov-h2", "wallet-http-2", "BOND-001", -100L)))
        }

        assertEquals(HttpStatusCode.Conflict, resp.status)
    }

    @Test
    fun `full HTTP 2PC flow - reserve then commit updates balance`() = testApplication {
        application { module() }
        BalanceDatabase.insertWallet("wallet-http-3", "CBDC", 2000L)

        client.post("/reserve") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ReserveRequest("tx-h3", "mov-h3", "wallet-http-3", "CBDC", -2000L)))
        }
        client.post("/commit") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(CommitRequest("tx-h3", "mov-h3")))
        }

        val balResp = client.get("/balance/wallet-http-3")
        assertEquals(HttpStatusCode.OK, balResp.status)
        val bal = json.decodeFromString<BalanceResponse>(balResp.bodyAsText())
        assertEquals(0L, bal.balance)
    }
}
