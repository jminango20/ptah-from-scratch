package ptah.txnode

import ptah.shared.model.Movement
import ptah.shared.model.TxStatus
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * In-memory execution pool: holds transactions ready for 2PC.
 *
 * Step 7: Orchestrator enqueues after all signatures collected.
 * Step 8: Executor dequeues and drives reserve → commit/rollback.
 *
 * Two data structures:
 * - `pool`: FIFO queue for ordered processing (ConcurrentLinkedQueue)
 * - `allEntries`: map for status lookups by txId (ConcurrentHashMap)
 *
 * In production this would be a durable queue (Kafka, database) so transactions
 * survive restarts. Here in-memory is sufficient for the PoC demo.
 */
object ExecutionPool {

    data class PoolEntry(
        val txId: String,
        val merkleRoot: String,
        val movements: List<Movement>,
        @Volatile var status: TxStatus = TxStatus.IN_POOL
    )

    private val pool       = ConcurrentLinkedQueue<PoolEntry>()
    private val allEntries = ConcurrentHashMap<String, PoolEntry>()

    fun enqueue(txId: String, merkleRoot: String, movements: List<Movement>): PoolEntry {
        require(!allEntries.containsKey(txId)) { "Transaction $txId already in pool" }
        val entry = PoolEntry(txId, merkleRoot, movements)
        pool.add(entry)
        allEntries[txId] = entry
        println("[EXEC_POOL] Enqueued txId=$txId | movements=${movements.size}")
        return entry
    }

    fun poll(): PoolEntry? = pool.poll()

    fun updateStatus(txId: String, status: TxStatus) {
        allEntries[txId]?.status = status
    }

    fun getEntry(txId: String): PoolEntry? = allEntries[txId]

    fun allEntries(): List<PoolEntry> = allEntries.values.toList()

    fun clear() {
        pool.clear()
        allEntries.clear()
    }
}
