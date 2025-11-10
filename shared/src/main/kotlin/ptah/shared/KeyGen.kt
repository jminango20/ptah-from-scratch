package ptah.shared

import ptah.shared.crypto.EcdsaSigner

/**
 * CLI utility: generate ECDSA key pairs for Docker Compose environment variables.
 *
 * Run once at deployment setup:
 *   ./gradlew :shared:run --args="keygen"
 *
 * Copy the output into your .env file.
 * FI1 and FI2 each get separate identity key pairs (KEY SEPARATION PRINCIPLE).
 */
fun main(args: Array<String>) {
    println("Generating ECDSA key pairs for ptah-from-scratch...")
    println()

    val fi1Identity = EcdsaSigner.generateKeyPair()
    val fi2Identity = EcdsaSigner.generateKeyPair()

    println("# FI1 Identity Key (used for Matcher authorization — NOT the wallet key)")
    println("FI1_IDENTITY_PRIVATE_KEY=${fi1Identity.privateKeyBase64}")
    println("FI1_IDENTITY_PUBLIC_KEY=${fi1Identity.publicKeyBase64}")
    println()
    println("# FI2 Identity Key")
    println("FI2_IDENTITY_PRIVATE_KEY=${fi2Identity.privateKeyBase64}")
    println("FI2_IDENTITY_PUBLIC_KEY=${fi2Identity.publicKeyBase64}")
    println()
    println("# Paste these into your .env file or docker-compose.yml")
}
