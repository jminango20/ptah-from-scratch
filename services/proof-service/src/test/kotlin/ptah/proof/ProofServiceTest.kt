package ptah.proof

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.testing.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ptah.shared.model.ProofRecord
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProofServiceTest {

    private val json = Json { prettyPrint = false; ignoreUnknownKeys = true }

    @BeforeTest
    fun setUp() {
        ProofStore.clear()
    }

    @AfterTest
    fun tearDown() {
        ProofStore.clear()
    }

    @Test
    fun `POST finality returns 201 and stores the record`() = testApplication {
        application { module() }

        val proof = ProofRecord(
            txId       = "tx-001",
            merkleRoot = "abc123def456",
            timestamp  = 1000L,
            status     = "COMMITTED"
        )

        val response = client.post("/finality") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(proof))
        }

        assertEquals(HttpStatusCode.Created, response.status)
        val body = response.bodyAsText()
        assertTrue(body.contains("tx-001"))
        assertTrue(body.contains("COMMITTED"))
    }

    @Test
    fun `GET proof by txId returns the stored record`() = testApplication {
        application { module() }

        // Store a proof first
        val proof = ProofRecord(
            txId       = "tx-002",
            merkleRoot = "deadbeef",
            timestamp  = 2000L,
            status     = "COMMITTED"
        )
        client.post("/finality") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(proof))
        }

        // Retrieve it
        val response = client.get("/proof/tx-002")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertTrue(body.contains("tx-002"))
        assertTrue(body.contains("deadbeef"))
    }

    @Test
    fun `GET proof for unknown txId returns 404`() = testApplication {
        application { module() }

        val response = client.get("/proof/does-not-exist")
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `POST finality is idempotent - second call returns existing record`() = testApplication {
        application { module() }

        val proof = ProofRecord(
            txId       = "tx-003",
            merkleRoot = "root-original",
            timestamp  = 1000L,
            status     = "COMMITTED"
        )

        // Post twice
        client.post("/finality") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(proof))
        }
        val second = client.post("/finality") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(proof.copy(merkleRoot = "root-attempt-2")))
        }

        // Should return 201 but with the ORIGINAL record, not the second
        assertEquals(HttpStatusCode.Created, second.status)
        val body = second.bodyAsText()
        assertTrue(body.contains("root-original"), "Idempotent: must return original record")
    }

    @Test
    fun `GET health returns UP`() = testApplication {
        application { module() }

        val response = client.get("/health")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("UP"))
    }

    @Test
    fun `GET proofs returns list of all records`() = testApplication {
        application { module() }

        val proof1 = ProofRecord("tx-a", "root-a", 1000L, "COMMITTED")
        val proof2 = ProofRecord("tx-b", "root-b", 2000L, "ROLLED_BACK")

        client.post("/finality") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(proof1))
        }
        client.post("/finality") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(proof2))
        }

        val response = client.get("/proofs")
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertTrue(body.contains("tx-a"))
        assertTrue(body.contains("tx-b"))
    }
}
