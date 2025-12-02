package ptah.balancenode

import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction

/**
 * Exposed ORM table definitions.
 */

/** One row = one wallet's current balance. */
object Wallets : Table("wallets") {
    val walletId = varchar("wallet_id", 64).uniqueIndex()
    val assetId  = varchar("asset_id",  64)
    val balance  = long("balance")
    override val primaryKey = PrimaryKey(walletId)
}

/**
 * 2PC reservation log — one row per (txId, movementId) pair.
 *
 * State machine per row:
 *   RESERVED → COMMITTED  (Phase 2a: funds moved)
 *   RESERVED → ROLLED_BACK (Phase 2b: reservation cancelled, balance unchanged)
 *
 * Why keep the log? Idempotency: if the Dispatcher retries, the balance
 * node can detect a duplicate and return the same result.
 */
object Reservations : Table("reservations") {
    val txId       = varchar("tx_id",       128)
    val movementId = varchar("movement_id", 128)
    val walletId   = varchar("wallet_id",    64)
    val assetId    = varchar("asset_id",     64)
    val delta      = long("delta")
    val status     = varchar("status", 32).default("RESERVED")  // RESERVED | COMMITTED | ROLLED_BACK
    override val primaryKey = PrimaryKey(txId, movementId)
}

object BalanceDatabase {
    /**
     * Initialize the H2 in-memory database and create schema.
     *
     * `jdbc:h2:mem:balance;DB_CLOSE_DELAY=-1` — the `;DB_CLOSE_DELAY=-1` keeps the
     * in-memory database alive as long as the JVM is running (not just while a connection is open).
     *
     * `Database.connect(url, driver)` registers the DB with Exposed.
     * `transaction { }` runs the block in a single DB transaction.
     * `SchemaUtils.create(...)` emits CREATE TABLE IF NOT EXISTS statements.
     */
    fun init() {
        val jdbcUrl = System.getenv("JDBC_URL") ?: "jdbc:h2:mem:balance;DB_CLOSE_DELAY=-1"
        Database.connect(jdbcUrl, driver = "org.h2.Driver")

        transaction {
            SchemaUtils.create(Wallets, Reservations)
            seedWallets()
        }
    }

    /**
     * Seed wallets from environment variables.
     *
     * Each balance-node instance manages one FI's wallets.
     * In Docker Compose, the env vars tell the node which wallet IDs to seed.
     * Wallet IDs are pseudonymous addresses — NOT FI names.
     */
    private fun seedWallets() {
        val fi1BondsWallet = System.getenv("SEED_FI1_BONDS_WALLET")
        val fi1CbdcWallet  = System.getenv("SEED_FI1_CBDC_WALLET")
        val fi2BondsWallet = System.getenv("SEED_FI2_BONDS_WALLET")
        val fi2CbdcWallet  = System.getenv("SEED_FI2_CBDC_WALLET")

        if (fi1BondsWallet != null) upsertWallet(fi1BondsWallet, "BOND-001", 100L)
        if (fi1CbdcWallet  != null) upsertWallet(fi1CbdcWallet,  "CBDC",     0L)
        if (fi2BondsWallet != null) upsertWallet(fi2BondsWallet, "BOND-001", 0L)
        if (fi2CbdcWallet  != null) upsertWallet(fi2CbdcWallet,  "CBDC",     2000L)
    }

    private fun upsertWallet(walletId: String, assetId: String, balance: Long) {
        val existing = Wallets.selectAll().where { Wallets.walletId eq walletId }.singleOrNull()
        if (existing == null) {
            Wallets.insert {
                it[Wallets.walletId] = walletId
                it[Wallets.assetId]  = assetId
                it[Wallets.balance]  = balance
            }
        }
    }

    /**
     * Insert a wallet directly — used in tests to set up known starting balances
     * without relying on environment variables.
     */
    fun insertWallet(walletId: String, assetId: String, balance: Long) = transaction {
        upsertWallet(walletId, assetId, balance)
    }
}
