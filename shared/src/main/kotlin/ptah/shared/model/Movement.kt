package ptah.shared.model

import kotlinx.serialization.Serializable

/**
 * A single balance movement: debit or credit on a specific wallet.
 *
 * Privacy design:
 * - The balance node only sees walletId + delta — no FI names, no asset names.
 * - The matcher only sees signerPublicKey — no amounts, no wallet IDs.
 *
 * This is the core data unit in the Ptah flow. Each DvP produces 4 movements
 * (2 asset legs × 2 sides: seller debit, buyer credit, buyer CBDC debit, seller CBDC credit).
 */
@Serializable
data class Movement(
    val movementId: String,       // Unique ID for this movement
    val walletId: String,         // Balance key — the wallet address (NOT identity)
    val assetId: String,          // Asset type (bonds, CBDC)
    val delta: Long,              // Positive = credit, Negative = debit
    val balanceNodeUrl: String    // Which balance node owns this wallet
)

/**
 * A movement signed by the owning FI's identity key.
 *
 * The signature proves authorization without revealing the full movement to the matcher.
 * The matcher sees: signerPublicKey + signature — but NOT the movement details.
 */
@Serializable
data class SignedMovement(
    val movement: Movement,
    val signerPublicKey: String,  // Identity key (NOT the balance/wallet key)
    val signature: String         // ECDSA signature over movement hash
)

/**
 * A complete transaction: all movements that must atomically succeed or fail.
 *
 * The merkleRoot is computed from all movements, making the set tamper-evident.
 * Any party can verify a single movement belongs to the set without seeing all movements.
 */
@Serializable
data class Transaction(
    val txId: String,
    val movements: List<Movement>,
    val merkleRoot: String,       // Hash of all movements — tamper-evident
    val status: TxStatus = TxStatus.PENDING
)

/**
 * Lifecycle of a Ptah transaction.
 *
 * PENDING → AUTHORIZED → IN_POOL → RESERVING → RESERVED → COMMITTED
 *                                                         ↘ ROLLED_BACK
 */
@Serializable
enum class TxStatus {
    PENDING,
    AUTHORIZED,     // All signatures collected
    IN_POOL,        // Placed in execution pool
    RESERVING,      // 2PC Phase 1 in progress
    RESERVED,       // All balance nodes said YES
    COMMITTED,      // Finalized
    ROLLED_BACK     // At least one NO → all rolled back
}

/**
 * Dispatcher-facing movement: same fields as Movement but separated
 * to allow independent evolution of the dispatcher API.
 */
@Serializable
data class DispatchMovement(
    val movementId: String,
    val walletId: String,
    val assetId: String,
    val delta: Long,
    val balanceNodeUrl: String
)

/**
 * What the Matcher sees: just public keys + merkle root.
 * No amounts, no wallet IDs — the matcher is blind to the transaction contents.
 */
@Serializable
data class MatcherRequest(
    val txId: String,
    val merkleRoot: String,
    val requiredSigners: List<String>  // Identity public keys
)

/**
 * A FI submits this to the matcher to authorize a transaction.
 * The FI signs the merkleRoot — confirming they agree to the full movement set.
 */
@Serializable
data class SignatureSubmission(
    val txId: String,
    val signerPublicKey: String,
    val signature: String  // Signature over merkleRoot
)
