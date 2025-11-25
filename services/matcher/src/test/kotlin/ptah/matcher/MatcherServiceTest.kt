package ptah.matcher

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ptah.shared.crypto.EcdsaSigner
import ptah.shared.model.MatcherRequest
import ptah.shared.model.SignatureSubmission
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Step 5 verification: Matcher multi-step state.
 *
 * Tests the core Ptah flow:
 * 1. Create sign-request (POST /sign-request)
 * 2. Submit FI1's signature (POST /signature)
 * 3. Status shows 1/2 collected
 * 4. Submit FI2's signature (POST /signature)
 * 5. Status shows allCollected=true
 */
class MatcherServiceTest {

    private val json = Json { prettyPrint = false; ignoreUnknownKeys = true }

    @BeforeTest
    fun setUp() { SignatureStore.clear() }

    @AfterTest
    fun tearDown() { SignatureStore.clear() }

    @Test
    fun `full happy path - create request, submit both signatures, status complete`() = testApplication {
        application { module() }

        val kp1 = EcdsaSigner.generateKeyPair()
        val kp2 = EcdsaSigner.generateKeyPair()
        val merkleRoot = "abc123root"
        val txId = "tx-happy-001"

        // Step 1: Create sign-request
        val createResp = client.post("/sign-request") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(MatcherRequest(txId, merkleRoot, listOf(kp1.publicKeyBase64, kp2.publicKeyBase64))))
        }
        assertEquals(HttpStatusCode.Created, createResp.status)

        // Step 2: FI1 submits signature
        val sig1 = EcdsaSigner.sign(merkleRoot, kp1.privateKeyBase64)
        val sub1 = client.post("/signature") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(SignatureSubmission(txId, kp1.publicKeyBase64, sig1)))
        }
        assertEquals(HttpStatusCode.OK, sub1.status)
        val result1 = json.decodeFromString<SubmitResultResponse>(sub1.bodyAsText())
        assertTrue(result1.success)
        assertFalse(result1.allCollected, "Only 1 of 2 signatures collected")

        // Step 3: Check intermediate status
        val status1 = json.decodeFromString<SignatureStatusResponse>(
            client.get("/signatures/$txId").bodyAsText()
        )
        assertEquals(1, status1.collected)
        assertEquals(2, status1.required)
        assertFalse(status1.allCollected)

        // Step 4: FI2 submits signature
        val sig2 = EcdsaSigner.sign(merkleRoot, kp2.privateKeyBase64)
        val sub2 = client.post("/signature") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(SignatureSubmission(txId, kp2.publicKeyBase64, sig2)))
        }
        assertEquals(HttpStatusCode.OK, sub2.status)
        val result2 = json.decodeFromString<SubmitResultResponse>(sub2.bodyAsText())
        assertTrue(result2.success)
        assertTrue(result2.allCollected, "Both signatures now collected")

        // Step 5: Final status
        val status2 = json.decodeFromString<SignatureStatusResponse>(
            client.get("/signatures/$txId").bodyAsText()
        )
        assertTrue(status2.allCollected)
        assertEquals(2, status2.collected)
    }

    @Test
    fun `invalid signature is rejected with 400`() = testApplication {
        application { module() }

        val kp = EcdsaSigner.generateKeyPair()
        val txId = "tx-bad-sig"

        client.post("/sign-request") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(MatcherRequest(txId, "root-xyz", listOf(kp.publicKeyBase64))))
        }

        val badSig = client.post("/signature") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(SignatureSubmission(txId, kp.publicKeyBase64, "this-is-not-a-valid-signature")))
        }

        assertEquals(HttpStatusCode.BadRequest, badSig.status)
        val result = json.decodeFromString<SubmitResultResponse>(badSig.bodyAsText())
        assertFalse(result.success)
    }

    @Test
    fun `signer not in required list is rejected`() = testApplication {
        application { module() }

        val kp1 = EcdsaSigner.generateKeyPair()
        val kp2 = EcdsaSigner.generateKeyPair()  // not registered as a signer
        val txId = "tx-wrong-signer"
        val merkleRoot = "root-abc"

        client.post("/sign-request") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(MatcherRequest(txId, merkleRoot, listOf(kp1.publicKeyBase64))))
        }

        // kp2 is not a required signer
        val sig = EcdsaSigner.sign(merkleRoot, kp2.privateKeyBase64)
        val resp = client.post("/signature") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(SignatureSubmission(txId, kp2.publicKeyBase64, sig)))
        }

        assertEquals(HttpStatusCode.BadRequest, resp.status)
    }

    @Test
    fun `GET signatures for unknown txId returns 404`() = testApplication {
        application { module() }

        val resp = client.get("/signatures/does-not-exist")
        assertEquals(HttpStatusCode.NotFound, resp.status)
    }

    @Test
    fun `duplicate sign-request for same txId returns 400`() = testApplication {
        application { module() }

        val req = MatcherRequest("tx-dup", "root", listOf("pubkey1"))
        client.post("/sign-request") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(req))
        }

        // Second identical request should fail
        val second = client.post("/sign-request") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(req))
        }
        assertEquals(HttpStatusCode.BadRequest, second.status)
    }
}
