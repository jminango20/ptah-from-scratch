package ptah.proof

import ptah.shared.model.ProofRecord
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory finality store.
 *
 * PRIVACY CONTRACT — what the Proof Service sees:
 *   YES: txId, merkleRoot (a hash), timestamp, final status
 *   NO:  movement amounts, wallet IDs, FI identities — never stored here
 */
object ProofStore {

    private val proofs: ConcurrentHashMap<String, ProofRecord> = ConcurrentHashMap()

    fun record(proof: ProofRecord): ProofRecord {
        val existing = proofs[proof.txId]
        if (existing != null) {
            println("[PROOF] txId=${proof.txId} already recorded (idempotent, returning existing)")
            return existing
        }

        proofs[proof.txId] = proof
        println("[PROOF] Finality recorded | txId=${proof.txId} | root=${proof.merkleRoot} | status=${proof.status}")
        return proof
    }

    fun get(txId: String): ProofRecord? = proofs[txId]

    fun all(): List<ProofRecord> = proofs.values.toList()

    /** For test isolation: clear all stored proofs. */
    fun clear() = proofs.clear()
}
