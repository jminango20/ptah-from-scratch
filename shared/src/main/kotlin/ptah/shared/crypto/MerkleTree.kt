package ptah.shared.crypto

import java.security.MessageDigest

/**
 * Merkle Tree for privacy-preserving transaction integrity.
 *
 * Core property: each party can prove their movement is in the tree
 * by presenting sibling hashes — WITHOUT revealing the other movements.
 *
 * In the Ptah DvP flow:
 * 1. TX Node builds movements, computes Merkle root.
 * 2. FI1 and FI2 each sign the root — committing to the full set without seeing each other's details.
 * 3. Any party can later use a proof to verify a single movement is in the signed set.
 *
 * If anyone tampers with any movement, the root changes → signatures become invalid.
 */
object MerkleTree {

    private fun sha256(data: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(data.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun combineHashes(left: String, right: String): String = sha256(left + right)

    /**
     * Compute the Merkle root from a list of leaf values (e.g. movement JSON strings).
     *
     * Algorithm:
     * 1. Hash each leaf individually (level 0).
     * 2. Pairwise-combine adjacent hashes until one hash remains (the root).
     * 3. If an odd number of nodes exists, duplicate the last one.
     *
     * Returns a deterministic 64-char hex string.
     */
    fun computeRoot(leaves: List<String>): String {
        require(leaves.isNotEmpty()) { "Cannot compute Merkle root of empty list" }

        var level = leaves.map { sha256(it) }

        while (level.size > 1) {
            val next = mutableListOf<String>()
            var i = 0
            while (i < level.size) {
                val left  = level[i]
                val right = if (i + 1 < level.size) level[i + 1] else left  // duplicate last if odd
                next.add(combineHashes(left, right))
                i += 2
            }
            level = next
        }

        return level[0]
    }

    /**
     * Compute the proof path (sibling hashes) for a specific leaf index.
     *
     * The proof is a list of (siblingHash, isRightSibling) steps.
     * To verify, start from hash(leaf) and repeatedly combine with each sibling.
     * If the final hash equals the root, the leaf is in the tree.
     *
     * This allows a party to prove their movement is included
     * without revealing the other movements to the verifier.
     */
    fun computeProof(leaves: List<String>, leafIndex: Int): List<ProofStep> {
        require(leafIndex in leaves.indices) { "Leaf index out of bounds" }

        val proof = mutableListOf<ProofStep>()
        var level = leaves.map { sha256(it) }
        var idx = leafIndex

        while (level.size > 1) {
            val next = mutableListOf<String>()
            var i = 0
            while (i < level.size) {
                val left  = level[i]
                val right = if (i + 1 < level.size) level[i + 1] else left

                next.add(combineHashes(left, right))

                // Track the sibling needed to reconstruct the path from our leaf to root
                if (i == idx || i + 1 == idx) {
                    val siblingIdx  = if (i == idx) i + 1 else i
                    val siblingHash = if (siblingIdx < level.size) level[siblingIdx] else level[i]
                    val isRight     = (i == idx)  // sibling is to the right of our node
                    proof.add(ProofStep(siblingHash, isRight))
                }

                i += 2
            }
            idx /= 2
            level = next
        }

        return proof
    }

    /**
     * Verify that a leaf value is included in the Merkle tree with the given root.
     *
     * Walk the proof: combine hash(leaf) with each sibling in order.
     * Final result must equal the root.
     */
    fun verifyProof(leaf: String, proof: List<ProofStep>, root: String): Boolean {
        var current = sha256(leaf)
        for (step in proof) {
            current = if (step.isRightSibling) {
                combineHashes(current, step.siblingHash)
            } else {
                combineHashes(step.siblingHash, current)
            }
        }
        return current == root
    }

    /** Hash a single leaf value (used when constructing SignedMovements). */
    fun hashLeaf(value: String): String = sha256(value)
}

/**
 * One step in a Merkle proof path.
 * @param siblingHash     The hash of the sibling node at this level.
 * @param isRightSibling  True if the sibling is to the RIGHT of our current node.
 */
data class ProofStep(
    val siblingHash: String,
    val isRightSibling: Boolean
)
