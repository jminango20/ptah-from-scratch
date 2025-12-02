package ptah.balancenode

import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction
import ptah.shared.model.CommitRequest
import ptah.shared.model.ReserveRequest
import ptah.shared.model.ReserveResponse
import ptah.shared.model.RollbackRequest

/**
 * Two-Phase Commit implementation for the balance node.
 *
 * 2PC exists here to ensure atomic multi-wallet settlements:
 *   Phase 1 (reserve): All balance nodes must say YES before anyone commits.
 *   Phase 2a (commit): Apply the reserved delta — funds actually move.
 *   Phase 2b (rollback): Cancel the reservation — balance unchanged.
 *
 * The Dispatcher coordinates Phase 1 across ALL balance nodes.
 * Only when every node says YES does the Dispatcher issue Phase 2a.
 * If ANY node says NO, the Dispatcher issues Phase 2b to all nodes.
 *
 */
object TwoPhaseCommit {

    private fun reservationWhere(txId: String, movementId: String) =
        (Reservations.txId eq txId) and (Reservations.movementId eq movementId)

    /**
     * Phase 1: Check balance and lock funds.
     *
     * Success conditions:
     * - Wallet exists
     * - If delta < 0 (debit): currentBalance + delta >= 0
     * - No duplicate reservation for the same (txId, movementId)
     *
     * Idempotent: duplicate call returns success without double-reserving.
     */
    fun reserve(req: ReserveRequest): ReserveResponse = transaction {
        // Idempotency check
        val existing = Reservations.selectAll()
            .where(reservationWhere(req.txId, req.movementId))
            .singleOrNull()

        if (existing != null) {
            val status = existing[Reservations.status]
            return@transaction ReserveResponse(
                txId       = req.txId,
                movementId = req.movementId,
                success    = status == "RESERVED" || status == "COMMITTED",
                reason     = "Duplicate reservation (status=$status)"
            )
        }

        // Wallet must exist
        val wallet = Wallets.selectAll()
            .where { Wallets.walletId eq req.walletId }
            .singleOrNull()
            ?: return@transaction ReserveResponse(
                txId       = req.txId,
                movementId = req.movementId,
                success    = false,
                reason     = "Wallet ${req.walletId} not found"
            )

        val currentBalance = wallet[Wallets.balance]

        // Insufficient funds check: only debits (negative delta) can fail this
        if (req.delta < 0 && currentBalance + req.delta < 0) {
            return@transaction ReserveResponse(
                txId       = req.txId,
                movementId = req.movementId,
                success    = false,
                reason     = "Insufficient balance: have $currentBalance, need ${-req.delta}"
            )
        }

        // Record the reservation (the actual balance is NOT changed yet)
        Reservations.insert {
            it[txId]       = req.txId
            it[movementId] = req.movementId
            it[walletId]   = req.walletId
            it[assetId]    = req.assetId
            it[delta]      = req.delta
            it[status]     = "RESERVED"
        }

        ReserveResponse(txId = req.txId, movementId = req.movementId, success = true)
    }

    /**
     * Phase 2a: Commit — apply the delta and mark the reservation COMMITTED.
     *
     * `Wallets.update({ condition }) { it.update(col, expr) }` is Exposed's UPDATE DSL.
     * `SqlExpressionBuilder` provides `+` for column arithmetic in the UPDATE.
     */
    fun commit(req: CommitRequest) = transaction {
        val reservation = Reservations.selectAll()
            .where(reservationWhere(req.txId, req.movementId))
            .singleOrNull()
            ?: error("No reservation found for tx=${req.txId} movement=${req.movementId}")

        val status = reservation[Reservations.status]
        if (status == "COMMITTED") return@transaction  // idempotent

        require(status == "RESERVED") { "Cannot commit reservation in status $status" }

        val walletId = reservation[Reservations.walletId]
        val delta    = reservation[Reservations.delta]

        // Apply the delta to the wallet balance
        Wallets.update({ Wallets.walletId eq walletId }) {
            with(SqlExpressionBuilder) {
                it.update(Wallets.balance, Wallets.balance + delta)
            }
        }

        // Mark reservation as committed
        Reservations.update({ reservationWhere(req.txId, req.movementId) }) {
            it[Reservations.status] = "COMMITTED"
        }
    }

    /**
     * Phase 2b: Rollback — mark the reservation ROLLED_BACK.
     * Balance is NOT changed — the reservation never took effect.
     */
    fun rollback(req: RollbackRequest) = transaction {
        val reservation = Reservations.selectAll()
            .where(reservationWhere(req.txId, req.movementId))
            .singleOrNull()

        if (reservation == null) return@transaction  // nothing to roll back

        val status = reservation[Reservations.status]
        if (status == "ROLLED_BACK") return@transaction  // idempotent

        require(status == "RESERVED") { "Cannot rollback reservation in status $status" }

        Reservations.update({ reservationWhere(req.txId, req.movementId) }) {
            it[Reservations.status] = "ROLLED_BACK"
        }
    }

    fun getBalance(walletId: String): Pair<String, Long>? = transaction {
        Wallets.selectAll()
            .where { Wallets.walletId eq walletId }
            .singleOrNull()
            ?.let { it[Wallets.assetId] to it[Wallets.balance] }
    }
}
