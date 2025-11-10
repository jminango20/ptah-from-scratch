package ptah.shared

import ptah.shared.crypto.MerkleTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Step 2 verification: Merkle tree correctness.
 *
 * Key invariant to understand: ANY change to ANY movement changes the root.
 * This means all signing parties commit to the EXACT transaction set.
 */
class MerkleTreeTest {

    @Test
    fun `root is deterministic for same inputs`() {
        val movements = listOf("move1", "move2", "move3", "move4")
        val root1 = MerkleTree.computeRoot(movements)
        val root2 = MerkleTree.computeRoot(movements)
        assertEquals(root1, root2)
    }

    @Test
    fun `tampering any movement changes the root`() {
        val movements = listOf(
            """{"movementId":"m1","walletId":"fi1-bonds","delta":-100}""",
            """{"movementId":"m2","walletId":"fi2-bonds","delta":100}""",
            """{"movementId":"m3","walletId":"fi2-cbdc","delta":-2000}""",
            """{"movementId":"m4","walletId":"fi1-cbdc","delta":2000}"""
        )

        val originalRoot = MerkleTree.computeRoot(movements)

        // Attacker changes the amount on movement 1
        val tampered = movements.toMutableList()
        tampered[0] = """{"movementId":"m1","walletId":"fi1-bonds","delta":-50}"""
        val tamperedRoot = MerkleTree.computeRoot(tampered)

        assertNotEquals(originalRoot, tamperedRoot, "Tampering should change the Merkle root")
    }

    @Test
    fun `merkle proof allows verifying one movement without seeing others`() {
        val movements = listOf(
            """{"movementId":"m1","walletId":"fi1-bonds","delta":-100}""",
            """{"movementId":"m2","walletId":"fi2-bonds","delta":100}""",
            """{"movementId":"m3","walletId":"fi2-cbdc","delta":-2000}""",
            """{"movementId":"m4","walletId":"fi1-cbdc","delta":2000}"""
        )

        val root  = MerkleTree.computeRoot(movements)
        val proof = MerkleTree.computeProof(movements, leafIndex = 2)  // FI2's CBDC movement

        // FI2 can prove their CBDC movement is included without seeing FI1's movements
        assertTrue(
            MerkleTree.verifyProof(movements[2], proof, root),
            "Proof should verify that movement[2] is in the tree"
        )
    }

    @Test
    fun `single leaf tree works`() {
        val root = MerkleTree.computeRoot(listOf("only-movement"))
        assertTrue(root.isNotEmpty())
    }

    @Test
    fun `two leaf tree combines correctly`() {
        val root = MerkleTree.computeRoot(listOf("left", "right"))
        assertEquals(64, root.length)  // SHA-256 hex = 64 chars
    }
}
