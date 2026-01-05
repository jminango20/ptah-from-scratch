package ptah.txnode

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import ptah.shared.model.BalanceResponse
import ptah.shared.model.ProofRecord
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end integration test for the full Ptah DvP flow (all 12 steps).
 *
 * PREREQUISITES — before running this test:
 *   1. Generate keys:    bash scripts/generate-env.sh
 *
 *
 * If the services are NOT running, the test is skipped automatically (Assumption).
 *
 * What this test verifies:
 *   Step 0   : all services are reachable (health checks)
 *   Steps 1-7: POST /dvp → returns IN_POOL + txId + merkleRoot
 *   Step 6   : Matcher has collected 2/2 signatures
 *   Step 7   : txId is IN_POOL in the execution pool
 *   Steps 8-12: POST /execute → returns COMMITTED
 *   Step 12  : Proof Service has the finality record
 *   FINAL    : balance assertions (the real integrity check)
 *              FI1 bonds:  100 → 0      (sold)
 *              FI1 CBDC:     0 → 2000   (received payment)
 *              FI2 bonds:    0 → 100    (received bonds)
 *              FI2 CBDC:  2000 → 0      (paid)
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class DvpIntegrationTest {

    companion object {

        // ── Service URLs (matches docker-compose ports) ──────────────────────
        private const val FI1_TX_NODE  = "http://localhost:8081"
        private const val FI2_TX_NODE  = "http://localhost:8082"
        private const val GOVERNANCE   = "http://localhost:8090"
        private const val MATCHER      = "http://localhost:8091"
        private const val BALANCE_FI1  = "http://localhost:8093"
        private const val BALANCE_FI2  = "http://localhost:8094"
        private const val PROOF_SVC    = "http://localhost:8095"

        // ── Shared state across test methods
        private var txId       = ""
        private var merkleRoot = ""

        // ── HTTP client (shared, created once) ──────────────────────────
        private lateinit var client: HttpClient

        @JvmStatic
        @BeforeAll
        fun setUpClient() {
            client = HttpClient(CIO) {
                install(ContentNegotiation) {
                    json(Json { ignoreUnknownKeys = true; isLenient = true })
                }
                expectSuccess = false
            }
        }

        private fun separator(title: String) {
            println("\n══════════════════════════════════════════════")
            println("  $title")
            println("══════════════════════════════════════════════")
        }

        private fun ok(msg: String)   = println("  ✓  $msg")
        private fun info(msg: String) = println("  →  $msg")
        private fun fail(msg: String) = println("  ✗  $msg")
    }

    // ────────────────────────────────────────────────────────────────────────
    // STEP 0 — Health checks (if any service is down, skip all other tests)
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(0)
    fun `step 0 - all services must be healthy`() = runBlocking {
        separator("STEP 0 — Health Checks")

        val services = mapOf(
            "fi1-tx-node"      to FI1_TX_NODE,
            "fi2-tx-node"      to FI2_TX_NODE,
            "governance"       to GOVERNANCE,
            "matcher"          to MATCHER,
            "balance-node-fi1" to BALANCE_FI1,
            "balance-node-fi2" to BALANCE_FI2,
            "proof-service"    to PROOF_SVC
        )

        var allHealthy = true
        for ((name, url) in services) {
            try {
                val resp = client.get("$url/health")
                if (resp.status.isSuccess()) {
                    ok("$name is UP")
                } else {
                    fail("$name returned ${resp.status}")
                    allHealthy = false
                }
            } catch (e: Exception) {
                fail("$name unreachable — ${e.message}")
                allHealthy = false
            }
        }

        assumeTrue(allHealthy,
            "One or more services are not running. Run: docker-compose up --build")
    }

    // ────────────────────────────────────────────────────────────────────────
    // STEP 0b — Register FI2's identity key with Governance
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(1)
    fun `step 0b - register FI2 identity key with governance`() = runBlocking {
        separator("STEP 0b — Register FI2 Key with Governance")

        // Get FI2's actual runtime public key
        val pubkeyResp = client.get("$FI2_TX_NODE/pubkey")
        assumeTrue(pubkeyResp.status.isSuccess(), "Could not reach FI2 TX Node")

        val body = pubkeyResp.body<String>()
        val json = Json.parseToJsonElement(body).jsonObject
        val fi2PubKey = json["identityPublicKey"]?.jsonPrimitive?.content
        assertNotNull(fi2PubKey, "FI2 public key should be present")
        info("FI2 public key: ${fi2PubKey.take(30)}...")

        // Register it
        val regResp = client.post("$GOVERNANCE/authorizers/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"institutionId":"FI2","publicKey":"$fi2PubKey"}""")
        }
        assertTrue(regResp.status.isSuccess(), "Governance registration failed: ${regResp.status}")
        ok("FI2 identity key registered with Governance")
    }

    // ────────────────────────────────────────────────────────────────────────
    // PRE-TRADE — Snapshot initial balances
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(2)
    fun `pre-trade - verify initial balances`() = runBlocking {
        separator("PRE-TRADE — Initial Balances")

        // bond custodian (fi1) holds ALL bond wallets; CBDC custodian (fi2) holds ALL CBDC wallets
        val fi1Bonds = client.get("$BALANCE_FI1/balance/fi1-bonds-wallet").body<BalanceResponse>()
        val fi1Cbdc  = client.get("$BALANCE_FI2/balance/fi1-cbdc-wallet").body<BalanceResponse>()
        val fi2Bonds = client.get("$BALANCE_FI1/balance/fi2-bonds-wallet").body<BalanceResponse>()
        val fi2Cbdc  = client.get("$BALANCE_FI2/balance/fi2-cbdc-wallet").body<BalanceResponse>()

        info("FI1 bonds wallet : ${fi1Bonds.balance}")
        info("FI1 CBDC  wallet : ${fi1Cbdc.balance}")
        info("FI2 bonds wallet : ${fi2Bonds.balance}")
        info("FI2 CBDC  wallet : ${fi2Cbdc.balance}")

        assertEquals(100L,  fi1Bonds.balance, "FI1 should start with 100 bonds")
        assertEquals(0L,    fi1Cbdc.balance,  "FI1 should start with 0 CBDC")
        assertEquals(0L,    fi2Bonds.balance,  "FI2 should start with 0 bonds")
        assertEquals(2000L, fi2Cbdc.balance,  "FI2 should start with 2000 CBDC")
        ok("All initial balances correct")
    }

    // ────────────────────────────────────────────────────────────────────────
    // STEPS 1-7 — Submit DvP → must return IN_POOL
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(3)
    fun `steps 1-7 - submit DvP and receive IN_POOL`() = runBlocking {
        separator("STEPS 1-7 — Submit DvP to FI1 TX Node")
        info("FI1 sells 100 BOND-001 to FI2 for 2000 CBDC")

        val resp = client.post("$FI1_TX_NODE/dvp") {
            contentType(ContentType.Application.Json)
            setBody("""
                {
                  "sellerId":              "FI1",
                  "buyerId":               "FI2",
                  "assetId":               "BOND-001",
                  "assetAmount":           100,
                  "paymentAssetId":        "CBDC",
                  "paymentAmount":         2000,
                  "sellerWalletId":        "fi1-bonds-wallet",
                  "buyerWalletId":         "fi2-bonds-wallet",
                  "sellerPaymentWalletId": "fi1-cbdc-wallet",
                  "buyerPaymentWalletId":  "fi2-cbdc-wallet"
                }
            """.trimIndent())
        }

        assertEquals(HttpStatusCode.Accepted, resp.status,
            "Expected 202 Accepted from /dvp, got ${resp.status}")

        val body = resp.body<String>()
        val json = Json.parseToJsonElement(body).jsonObject
        txId       = json["txId"]?.jsonPrimitive?.content ?: ""
        merkleRoot = json["merkleRoot"]?.jsonPrimitive?.content ?: ""
        val status = json["status"]?.jsonPrimitive?.content ?: ""

        assertTrue(txId.isNotBlank(),       "txId must not be blank")
        assertTrue(merkleRoot.isNotBlank(), "merkleRoot must not be blank")
        assertEquals("IN_POOL", status,    "Transaction must be IN_POOL after /dvp")

        ok("DvP accepted → txId: $txId")
        ok("Merkle root  : $merkleRoot")
    }

    // ────────────────────────────────────────────────────────────────────────
    // STEP 6 — Matcher must have collected both signatures
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(4)
    fun `step 6 - matcher has collected all signatures`() = runBlocking {
        separator("STEP 6 — Signature Collection at Matcher")

        assertTrue(txId.isNotBlank(), "txId not set — run steps 1-7 first")

        val resp = client.get("$MATCHER/signatures/$txId")
        assertEquals(HttpStatusCode.OK, resp.status, "Matcher should know this txId")

        val body = Json.parseToJsonElement(resp.body<String>()).jsonObject
        val required    = body["required"]?.jsonPrimitive?.content?.toInt() ?: 0
        val collected   = body["collected"]?.jsonPrimitive?.content?.toInt() ?: 0
        val allCollected = body["allCollected"]?.jsonPrimitive?.content?.toBoolean() ?: false
        val root        = body["merkleRoot"]?.jsonPrimitive?.content ?: ""

        info("Signatures: $collected / $required")
        info("All collected: $allCollected")

        assertEquals(merkleRoot, root, "Merkle root in Matcher must match the one from /dvp")
        assertTrue(allCollected, "Both FI1 and FI2 must have signed before execution")
        ok("All $collected/$required signatures verified")
    }

    // ────────────────────────────────────────────────────────────────────────
    // STEP 7 — Transaction must be visible in the execution pool
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(5)
    fun `step 7 - transaction is IN_POOL in execution pool`() = runBlocking {
        separator("STEP 7 — Execution Pool Check")

        assertTrue(txId.isNotBlank(), "txId not set — run steps 1-7 first")

        val resp = client.get("$FI1_TX_NODE/pool/$txId")
        assertEquals(HttpStatusCode.OK, resp.status, "Transaction should be in pool")

        val body   = Json.parseToJsonElement(resp.body<String>()).jsonObject
        val status = body["status"]?.jsonPrimitive?.content ?: ""

        info("Pool status for txId $txId: $status")
        assertEquals("IN_POOL", status, "Transaction must be IN_POOL before execution")
        ok("Transaction confirmed IN_POOL")
    }

    // ────────────────────────────────────────────────────────────────────────
    // STEPS 8-12 — Execute 2PC → must return COMMITTED
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(6)
    fun `steps 8-12 - execute 2PC and expect COMMITTED`() = runBlocking {
        separator("STEPS 8-12 — Execute Transaction (2PC)")

        assertTrue(txId.isNotBlank(), "txId not set — run steps 1-7 first")
        info("Calling POST /execute/$txId")

        val resp = client.post("$FI1_TX_NODE/execute/$txId")
        assertEquals(HttpStatusCode.OK, resp.status,
            "Execute should return 200, got ${resp.status}")

        val body    = Json.parseToJsonElement(resp.body<String>()).jsonObject
        val status  = body["status"]?.jsonPrimitive?.content ?: ""
        val message = body["message"]?.jsonPrimitive?.content ?: ""

        info("Execute result: $status — $message")
        assertEquals("COMMITTED", status,
            "Transaction must be COMMITTED after successful 2PC. Got: $status ($message)")
        ok("Transaction COMMITTED")
    }

    // ────────────────────────────────────────────────────────────────────────
    // STEP 12 — Proof Service must have finality record
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(7)
    fun `step 12 - proof service has finality record`() = runBlocking {
        separator("STEP 12 — Proof of Finality")

        assertTrue(txId.isNotBlank(), "txId not set — run steps 1-7 first")

        val resp = client.get("$PROOF_SVC/proof/$txId")
        assertEquals(HttpStatusCode.OK, resp.status,
            "Proof Service should have a record for txId=$txId")

        val proof = resp.body<ProofRecord>()
        info("txId      : ${proof.txId}")
        info("merkleRoot: ${proof.merkleRoot}")
        info("status    : ${proof.status}")
        info("timestamp : ${java.time.Instant.ofEpochMilli(proof.timestamp)}")

        assertEquals(txId,       proof.txId,       "Proof txId must match")
        assertEquals(merkleRoot, proof.merkleRoot, "Proof merkleRoot must match")
        assertEquals("COMMITTED", proof.status,    "Proof must be COMMITTED")
        ok("Finality record confirmed in Proof Service")
    }

    // ────────────────────────────────────────────────────────────────────────
    // FINAL — Integrity check: assert all 4 wallet balances moved correctly
    // ────────────────────────────────────────────────────────────────────────

    @Test
    @Order(8)
    fun `final integrity check - all wallet balances are correct`() = runBlocking {
        separator("FINAL — Balance Integrity Check")

        // bond custodian (fi1) holds ALL bond wallets; CBDC custodian (fi2) holds ALL CBDC wallets
        val fi1Bonds = client.get("$BALANCE_FI1/balance/fi1-bonds-wallet").body<BalanceResponse>()
        val fi1Cbdc  = client.get("$BALANCE_FI2/balance/fi1-cbdc-wallet").body<BalanceResponse>()
        val fi2Bonds = client.get("$BALANCE_FI1/balance/fi2-bonds-wallet").body<BalanceResponse>()
        val fi2Cbdc  = client.get("$BALANCE_FI2/balance/fi2-cbdc-wallet").body<BalanceResponse>()

        println()
        println("  Wallet              Expected   Actual   Pass?")
        println("  ─────────────────────────────────────────────")
        printBalanceLine("FI1 bonds wallet",  0L,    fi1Bonds.balance)
        printBalanceLine("FI1 CBDC  wallet",  2000L, fi1Cbdc.balance)
        printBalanceLine("FI2 bonds wallet",  100L,  fi2Bonds.balance)
        printBalanceLine("FI2 CBDC  wallet",  0L,    fi2Cbdc.balance)
        println()

        assertEquals(0L,    fi1Bonds.balance, "FI1 should have sold all bonds (0 remaining)")
        assertEquals(2000L, fi1Cbdc.balance,  "FI1 should have received 2000 CBDC as payment")
        assertEquals(100L,  fi2Bonds.balance, "FI2 should have received 100 bonds")
        assertEquals(0L,    fi2Cbdc.balance,  "FI2 should have spent all 2000 CBDC")

        println("  ══════════════════════════════════════════════")
        println("  ✓  DvP SCENARIO PASSED — all balances correct")
        println("  ══════════════════════════════════════════════")
    }

    private fun printBalanceLine(label: String, expected: Long, actual: Long) {
        val pass = if (expected == actual) "✓" else "✗ FAIL"
        println("  %-20s  %6d     %6d   %s".format(label, expected, actual, pass))
    }
}
