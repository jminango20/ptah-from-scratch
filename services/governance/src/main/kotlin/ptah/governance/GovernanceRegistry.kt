package ptah.governance

import ptah.shared.model.RouteInfo

/**
 * Governance Registry: maps asset IDs to their custodian balance nodes.
 *
 * PRIVACY CONTRACT — what the Governance service knows:
 *   YES: assetId → custodian → balance-node URL
 *   YES: which identity public keys are authorized per institution
 *   NO:  transaction amounts, wallet IDs, movement details — never
 *
 * The FI public keys stored here are IDENTITY keys only.
 * Balance/wallet keys live exclusively in the FI's own TX Node.
 */
object GovernanceRegistry {

    // assetId → RouteInfo (which balance node holds this asset type)
    private val routes: MutableMap<String, RouteInfo> = mutableMapOf()

    // institutionId → set of authorized identity public keys
    private val authorizedKeys: MutableMap<String, MutableSet<String>> = mutableMapOf()

    init {
        seed()
    }

    private fun seed() {
        // Read URLs from environment (set by Docker Compose); fall back to localhost for local dev
        val balanceNodeFi1Url = System.getenv("BALANCE_NODE_FI1_URL") ?: "http://localhost:8093"
        val balanceNodeFi2Url = System.getenv("BALANCE_NODE_FI2_URL") ?: "http://localhost:8094"

        // FI1 is the bond custodian; FI2 is the CBDC custodian
        routes["BOND-001"] = RouteInfo(
            assetId        = "BOND-001",
            custodianId    = "FI1",
            balanceNodeUrl = balanceNodeFi1Url
        )
        routes["CBDC"] = RouteInfo(
            assetId        = "CBDC",
            custodianId    = "FI2",
            balanceNodeUrl = balanceNodeFi2Url
        )

        // In a real system, onboarding submits the key to a permissioned ledger.
        val fi1Key = System.getenv("FI1_IDENTITY_PUBKEY") ?: "fi1-identity-pubkey-placeholder"
        val fi2Key = System.getenv("FI2_IDENTITY_PUBKEY") ?: "fi2-identity-pubkey-placeholder"
        authorizedKeys["FI1"] = mutableSetOf(fi1Key)
        authorizedKeys["FI2"] = mutableSetOf(fi2Key)
    }

    fun getRoute(assetId: String): RouteInfo? = routes[assetId]

    fun getAllRoutes(): List<RouteInfo> = routes.values.toList()

    fun registerRoute(route: RouteInfo) {
        routes[route.assetId] = route
    }

    /**
     * Check which (if any) of the given public keys are NOT in the authorized set.
     * Used by the Matcher in Step 5b to validate signers before accepting signatures.
     *
     * Returns empty list if all keys are authorized (happy path).
     */
    fun confirmAuthorizers(publicKeys: List<String>): List<String> {
        val allAuthorized = authorizedKeys.values.flatten().toSet()
        return publicKeys.filter { it !in allAuthorized }
    }

    fun registerAuthorizedKey(institutionId: String, publicKey: String) {
        authorizedKeys.getOrPut(institutionId) { mutableSetOf() }.add(publicKey)
    }

    /** For test isolation. */
    fun reset() {
        routes.clear()
        authorizedKeys.clear()
        seed()
    }
}
