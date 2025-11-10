package ptah.shared

import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import ptah.shared.model.Movement
import ptah.shared.model.TxStatus
import ptah.shared.model.Transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Step 1 verification: pure data-class serialization.
 *
 * No HTTP, no crypto — just prove that kotlinx.serialization encodes
 * and decodes our model correctly.
 */
class MovementSerializationTest {

    private val json = Json { prettyPrint = false }

    @Test
    fun `Movement round-trips through JSON`() {
        val original = Movement(
            movementId = "mov-1",
            walletId   = "wallet-fi1-bonds",
            assetId    = "BOND-001",
            delta      = -100L,
            balanceNodeUrl = "http://balance-node-fi1:8093"
        )

        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<Movement>(encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun `Movement JSON contains expected field names`() {
        val movement = Movement(
            movementId = "mov-42",
            walletId   = "wallet-abc",
            assetId    = "CBDC",
            delta      = 2000L,
            balanceNodeUrl = "http://localhost:8093"
        )

        val encoded = json.encodeToString(movement)

        // Verify the wire format uses the exact field names the services will parse
        assertTrue(encoded.contains("\"movementId\""))
        assertTrue(encoded.contains("\"walletId\""))
        assertTrue(encoded.contains("\"assetId\""))
        assertTrue(encoded.contains("\"delta\""))
        assertTrue(encoded.contains("\"balanceNodeUrl\""))
        assertTrue(encoded.contains("\"mov-42\""))
        assertTrue(encoded.contains("2000"))
    }

    @Test
    fun `negative delta (debit) survives round-trip`() {
        // Debit movements have negative delta — this is a critical invariant
        val debit = Movement(
            movementId = "mov-debit",
            walletId   = "wallet-seller",
            assetId    = "BOND-001",
            delta      = -100L,
            balanceNodeUrl = "http://balance-node-fi1:8093"
        )

        val decoded = json.decodeFromString<Movement>(json.encodeToString(debit))
        assertTrue(decoded.delta < 0, "Debit delta must remain negative after serialization")
        assertEquals(-100L, decoded.delta)
    }

    @Test
    fun `Transaction with multiple movements round-trips`() {
        val movements = listOf(
            Movement("mov-1", "wallet-fi1-bonds", "BOND-001", -100L, "http://balance-node-fi1:8093"),
            Movement("mov-2", "wallet-fi2-bonds", "BOND-001",  100L, "http://balance-node-fi1:8093"),
            Movement("mov-3", "wallet-fi2-cbdc",  "CBDC",    -2000L, "http://balance-node-fi2:8094"),
            Movement("mov-4", "wallet-fi1-cbdc",  "CBDC",     2000L, "http://balance-node-fi2:8094"),
        )
        val tx = Transaction(
            txId      = "tx-001",
            movements = movements,
            merkleRoot = "abc123",
            status    = TxStatus.PENDING
        )

        val decoded = json.decodeFromString<Transaction>(json.encodeToString(tx))

        assertEquals(tx.txId, decoded.txId)
        assertEquals(4, decoded.movements.size)
        assertEquals(TxStatus.PENDING, decoded.status)
        // Net sum must be zero: every debit has a matching credit
        val netSum = decoded.movements.sumOf { it.delta }
        assertEquals(0L, netSum, "DvP must be zero-sum: debits == credits")
    }

    @Test
    fun `TxStatus enum values are all representable as JSON strings`() {
        // Ensure no status value throws during serialization
        TxStatus.values().forEach { status ->
            val encoded = json.encodeToString(status)
            val decoded = json.decodeFromString<TxStatus>(encoded)
            assertEquals(status, decoded)
        }
    }
}
