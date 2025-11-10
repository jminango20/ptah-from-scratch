package ptah.shared

import ptah.shared.crypto.EcdsaSigner
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EcdsaSignerTest {

    @Test
    fun `can generate key pair, sign, and verify`() {
        val kp = EcdsaSigner.generateKeyPair()
        val message = "merkle-root-0xdeadbeef"

        val signature = EcdsaSigner.sign(message, kp.privateKeyBase64)
        assertTrue(EcdsaSigner.verify(message, signature, kp.publicKeyBase64))
    }

    @Test
    fun `tampered message fails verification`() {
        val kp = EcdsaSigner.generateKeyPair()
        val message = "merkle-root-0xdeadbeef"
        val signature = EcdsaSigner.sign(message, kp.privateKeyBase64)

        assertFalse(EcdsaSigner.verify("merkle-root-0xdeadbeee", signature, kp.publicKeyBase64))
    }

    @Test
    fun `key separation - identity key and balance key are different pairs`() {
        val identityKey = EcdsaSigner.generateKeyPair()
        val balanceKey  = EcdsaSigner.generateKeyPair()

        // They must be different
        assert(identityKey.publicKeyBase64  != balanceKey.publicKeyBase64)
        assert(identityKey.privateKeyBase64 != balanceKey.privateKeyBase64)

        // Signing with identity key cannot be verified with balance key
        val signature = EcdsaSigner.sign("some-merkle-root", identityKey.privateKeyBase64)
        assertFalse(EcdsaSigner.verify("some-merkle-root", signature, balanceKey.publicKeyBase64))
    }
}
