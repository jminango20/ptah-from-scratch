package ptah.matcher

import ptah.shared.crypto.EcdsaSigner
import ptah.shared.model.MatcherRequest
import ptah.shared.model.SignatureSubmission
import java.util.concurrent.ConcurrentHashMap

/**
 * Matcher state store: manages ECDSA signature collection for each transaction.
 *
 * PRIVACY CONTRACT — what the Matcher sees:
 *   YES: txId, merkleRoot (a hash), required signer public keys, their signatures
 *   NO:  movement amounts, wallet IDs, FI names — never
 *
 * Multi-step state machine per transaction:
 *   PENDING (1 signer) → PENDING (2 signers) → COMPLETE (all collected)
 *
 * Thread safety: ConcurrentHashMap used because Ktor dispatches
 * requests on coroutines that may run on multiple threads.
 *
 * Signature verification (Step 5a): each submitted signature is verified
 * against the Merkle Root BEFORE being accepted. This ensures:
 * - The signer agreed to the exact movement set (not a different root).
 * - An attacker cannot submit a forged signature.
 */
object SignatureStore {

    /**
     * Internal state for one pending sign-request.
     * collectedSignatures is itself a ConcurrentHashMap so parallel
     * signature submissions from FI1 and FI2 don't race.
     */
    data class SignRequest(
        val txId: String,
        val merkleRoot: String,
        val requiredSigners: Set<String>,
        val collectedSignatures: MutableMap<String, String> = ConcurrentHashMap()  // pubKey → signature
    )

    private val requests: ConcurrentHashMap<String, SignRequest> = ConcurrentHashMap()

    /**
     * Register a new sign-request from the TX Node (Step 4 of the Ptah flow).
     * Throws if a request for the same txId already exists.
     */
    fun createRequest(req: MatcherRequest): String {
        require(!requests.containsKey(req.txId)) {
            "Sign request already exists for txId=${req.txId}"
        }
        requests[req.txId] = SignRequest(
            txId             = req.txId,
            merkleRoot       = req.merkleRoot,
            requiredSigners  = req.requiredSigners.toSet()
        )
        println("[MATCHER] Sign request created | txId=${req.txId} | root=${req.merkleRoot} | signers=${req.requiredSigners.size}")
        return req.txId
    }

    /**
     * Accept a signature from an FI (Step 5a).
     *
     * Three checks:
     * 1. The txId must exist.
     * 2. The signer public key must be in the required list.
     * 3. The signature must verify against the stored Merkle Root.
     */
    fun submitSignature(sub: SignatureSubmission): SubmitResult {
        val req = requests[sub.txId]
            ?: return SubmitResult(false, "No sign request found for txId=${sub.txId}")

        if (sub.signerPublicKey !in req.requiredSigners) {
            return SubmitResult(false, "Signer not in required signers list")
        }

        val valid = EcdsaSigner.verify(req.merkleRoot, sub.signature, sub.signerPublicKey)
        if (!valid) {
            return SubmitResult(false, "Invalid ECDSA signature from signer")
        }

        req.collectedSignatures[sub.signerPublicKey] = sub.signature
        println("[MATCHER] Signature accepted | txId=${sub.txId} | collected=${req.collectedSignatures.size}/${req.requiredSigners.size}")

        val allCollected = req.collectedSignatures.keys.containsAll(req.requiredSigners)
        return SubmitResult(success = true, message = "Signature accepted", allCollected = allCollected)
    }

    fun getStatus(txId: String): SignatureStatus? {
        val req = requests[txId] ?: return null
        return SignatureStatus(
            txId         = txId,
            merkleRoot   = req.merkleRoot,
            required     = req.requiredSigners.size,
            collected    = req.collectedSignatures.size,
            allCollected = req.collectedSignatures.keys.containsAll(req.requiredSigners)
        )
    }

    fun getRequest(txId: String): SignRequest? = requests[txId]

    /** For test isolation. */
    fun clear() = requests.clear()
}

data class SubmitResult(
    val success: Boolean,
    val message: String,
    val allCollected: Boolean = false
)

data class SignatureStatus(
    val txId: String,
    val merkleRoot: String,
    val required: Int,
    val collected: Int,
    val allCollected: Boolean
)
