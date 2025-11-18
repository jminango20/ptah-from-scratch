package ptah.governance

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ptah.shared.model.AuthorizersConfirmRequest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GovernanceServiceTest {

    private val json = Json { prettyPrint = false; ignoreUnknownKeys = true }

    @BeforeTest
    fun setUp() {
        GovernanceRegistry.reset()
    }

    @AfterTest
    fun tearDown() {
        GovernanceRegistry.reset()
    }

    @Test
    fun `GET routes by assetId returns pre-seeded BOND-001`() = testApplication {
        application { module() }

        val response = client.get("/routes/BOND-001")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertTrue(body.contains("BOND-001"))
        assertTrue(body.contains("FI1"))
    }

    @Test
    fun `GET routes by assetId returns pre-seeded CBDC`() = testApplication {
        application { module() }

        val response = client.get("/routes/CBDC")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("CBDC"))
    }

    @Test
    fun `GET routes for unknown assetId returns 404`() = testApplication {
        application { module() }

        val response = client.get("/routes/UNKNOWN-ASSET")
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `POST routes registers a new route and GET retrieves it`() = testApplication {
        application { module() }

        val req = RegisterRouteRequest("EQUITY-007", "FI3", "http://balance-node-fi3:8096")
        client.post("/routes") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(req))
        }

        val response = client.get("/routes/EQUITY-007")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("FI3"))
    }

    @Test
    fun `POST authorizers confirm returns allAuthorized true for pre-seeded keys`() = testApplication {
        application { module() }

        // Register known keys first so they're definitely in the registry
        client.post("/authorizers/register") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(RegisterKeyRequest("FI1", "fi1-test-key")))
        }
        client.post("/authorizers/register") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(RegisterKeyRequest("FI2", "fi2-test-key")))
        }

        val req = AuthorizersConfirmRequest("tx-001", listOf("fi1-test-key", "fi2-test-key"))
        val response = client.post("/authorizers/confirm") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(req))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val result = json.decodeFromString<AuthorizersConfirmResponse>(response.bodyAsText())
        assertTrue(result.allAuthorized, "Both registered keys should be authorized")
        assertTrue(result.unauthorizedKeys.isEmpty())
    }

    @Test
    fun `POST authorizers confirm returns unauthorized keys for unknown pubkeys`() = testApplication {
        application { module() }

        val req = AuthorizersConfirmRequest("tx-002", listOf("unknown-attacker-key"))
        val response = client.post("/authorizers/confirm") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(req))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val result = json.decodeFromString<AuthorizersConfirmResponse>(response.bodyAsText())
        assertFalse(result.allAuthorized, "Unknown key must not be authorized")
        assertTrue(result.unauthorizedKeys.contains("unknown-attacker-key"))
    }

    @Test
    fun `POST authorizers register adds a key that confirm then accepts`() = testApplication {
        application { module() }

        val newKey = "new-fi3-identity-pubkey"

        client.post("/authorizers/register") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(RegisterKeyRequest("FI3", newKey)))
        }

        val req = AuthorizersConfirmRequest("tx-003", listOf(newKey))
        val response = client.post("/authorizers/confirm") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(req))
        }

        val result = json.decodeFromString<AuthorizersConfirmResponse>(response.bodyAsText())
        assertTrue(result.allAuthorized, "Freshly registered key should be authorized")
    }
}
