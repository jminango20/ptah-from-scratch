package ptah.shared.model

import kotlinx.serialization.Serializable

/**
 * Client request to initiate a DvP (Delivery versus Payment) transaction.
 * FI1 (Seller) submits this to their TX Node.
 *
 * Contains the full business intent: who trades what with whom.
 * The TX Node uses this to build the four Movements that will flow through the system.
 */
@Serializable
data class DvpRequest(
    val sellerId: String,               // e.g. "FI1"
    val buyerId: String,                // e.g. "FI2"
    val assetId: String,                // Asset being sold, e.g. "BOND-001"
    val assetAmount: Long,              // Amount of asset, e.g. 100
    val paymentAssetId: String,         // Payment asset, e.g. "CBDC"
    val paymentAmount: Long,            // Payment amount, e.g. 2000
    val sellerWalletId: String,         // FI1's bond wallet (source of bonds)
    val buyerWalletId: String,          // FI2's bond wallet (receives bonds)
    val sellerPaymentWalletId: String,  // FI1's CBDC wallet (receives payment)
    val buyerPaymentWalletId: String    // FI2's CBDC wallet (source of payment)
)

/** Response returned after submitting a DvP request. */
@Serializable
data class TxResponse(
    val txId: String,
    val status: TxStatus,
    val message: String = ""
)

/** Routing info stored by the Governance service: maps assetId → balance node. */
@Serializable
data class RouteInfo(
    val assetId: String,
    val custodianId: String,
    val balanceNodeUrl: String
)

/** Sent from TX Node to Matcher to register which public keys must sign. */
@Serializable
data class AuthorizersConfirmRequest(
    val txId: String,
    val publicKeys: List<String>
)

/** Sent from TX Node to Dispatcher to trigger the 2PC execution phase. */
@Serializable
data class DispatchRequest(
    val txId: String,
    val merkleRoot: String,
    val movements: List<DispatchMovement>
)

/** Sent from Dispatcher to a Balance Node to reserve funds (2PC Phase 1). */
@Serializable
data class ReserveRequest(
    val txId: String,
    val movementId: String,
    val walletId: String,
    val assetId: String,
    val delta: Long
)

/** Sent from Dispatcher to a Balance Node to finalize a reservation. */
@Serializable
data class CommitRequest(
    val txId: String,
    val movementId: String
)

/** Sent from Dispatcher to a Balance Node to cancel a reservation. */
@Serializable
data class RollbackRequest(
    val txId: String,
    val movementId: String
)

/** Balance Node's answer to a ReserveRequest. */
@Serializable
data class ReserveResponse(
    val txId: String,
    val movementId: String,
    val success: Boolean,
    val reason: String = ""
)

/** Current balance of a wallet returned by a Balance Node. */
@Serializable
data class BalanceResponse(
    val walletId: String,
    val assetId: String,
    val balance: Long
)

/**
 * Finality record stored by the Proof Service.
 * Written after COMMITTED or ROLLED_BACK — immutable audit trail.
 */
@Serializable
data class ProofRecord(
    val txId: String,
    val merkleRoot: String,
    val timestamp: Long,
    val status: String
)
