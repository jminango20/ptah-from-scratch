package ptah.shared.crypto

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.*
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * ECDSA key generation and signing using secp256k1 (same curve as Bitcoin/Ethereum).
 *
 * KEY SEPARATION PRINCIPLE (enforced by the Ptah framework):
 * - Identity Key: Used to authorize transactions. The Matcher knows this key.
 * - Balance Key:  The wallet address. The Dispatcher/Balance Node know this key.
 *
 * These MUST be different key pairs. This ensures:
 * - The Matcher cannot link authorization to wallet balances.
 * - The Balance Node cannot link movements to authorizing FIs.
 *
 * Why secp256k1? It is well-audited, widely supported, and deterministic.
 * The Bouncy Castle library provides the JCE provider for this curve.
 */
object EcdsaSigner {

    init {
        // Register BC provider once when the object is first used
        if (Security.getProvider("BC") == null) {
            Security.addProvider(BouncyCastleProvider())
        }
    }

    /** A Base64-encoded key pair. Store the private key securely (e.g. in .env). */
    data class KeyPair(
        val privateKeyBase64: String,
        val publicKeyBase64: String
    )

    /**
     * Generate a new ECDSA key pair on secp256k1.
     * Call once per FI at deployment time; store in environment variables.
     */
    fun generateKeyPair(): KeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance("EC", "BC")
        keyPairGenerator.initialize(ECGenParameterSpec("secp256k1"), SecureRandom())
        val kp = keyPairGenerator.generateKeyPair()
        return KeyPair(
            privateKeyBase64 = Base64.getEncoder().encodeToString(kp.private.encoded),
            publicKeyBase64  = Base64.getEncoder().encodeToString(kp.public.encoded)
        )
    }

    /**
     * Sign a message with a PKCS#8-encoded private key.
     * Returns a Base64-encoded DER signature.
     *
     * In the Ptah flow, the message is typically the Merkle root — not the raw movements.
     * Signing the root means "I authorize the entire transaction set."
     */
    fun sign(message: String, privateKeyBase64: String): String {
        val privateKey = decodePrivateKey(privateKeyBase64)
        val signer = Signature.getInstance("SHA256withECDSA", "BC")
        signer.initSign(privateKey)
        signer.update(message.toByteArray(Charsets.UTF_8))
        val signatureBytes = signer.sign()
        return Base64.getEncoder().encodeToString(signatureBytes)
    }

    /**
     * Verify a signature against an X.509-encoded public key.
     * Returns false (not throws) on any verification failure.
     */
    fun verify(message: String, signatureBase64: String, publicKeyBase64: String): Boolean {
        return try {
            val publicKey = decodePublicKey(publicKeyBase64)
            val verifier = Signature.getInstance("SHA256withECDSA", "BC")
            verifier.initVerify(publicKey)
            verifier.update(message.toByteArray(Charsets.UTF_8))
            val signatureBytes = Base64.getDecoder().decode(signatureBase64)
            verifier.verify(signatureBytes)
        } catch (e: Exception) {
            false
        }
    }

    private fun decodePrivateKey(base64: String): PrivateKey {
        val keyBytes = Base64.getDecoder().decode(base64)
        val keyFactory = java.security.KeyFactory.getInstance("EC", "BC")
        return keyFactory.generatePrivate(java.security.spec.PKCS8EncodedKeySpec(keyBytes))
    }

    private fun decodePublicKey(base64: String): PublicKey {
        val keyBytes = Base64.getDecoder().decode(base64)
        val keyFactory = java.security.KeyFactory.getInstance("EC", "BC")
        return keyFactory.generatePublic(java.security.spec.X509EncodedKeySpec(keyBytes))
    }
}
