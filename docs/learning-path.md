# Learning Path

Concepts introduced in this codebase, organized by topic.
Each entry points to where in the code you can see it in action.

---

## Kotlin

| Concept | Where |
|---------|-------|
| `data class` with `@Serializable` | `shared/model/DvpRequest.kt`, `Movement.kt` |
| `sealed class` / `enum class` | `TxStatus` in `Movement.kt` |
| Extension functions | `Application.configureRoutes()` in every service |
| `companion object` | `EcdsaSigner.kt`, `MerkleTree.kt` |
| Coroutines (`runBlocking`, `launch`) | `Orchestrator.kt`, `DvpIntegrationTest.kt` |
| `when` expression | `Orchestrator.execute()` — commit vs rollback branch |
| Destructuring | `val (assetId, balance) = TwoPhaseCommit.getBalance(walletId)` in `Routes.kt` |
| Named + default parameters | All data class constructors |

---

## Ktor (server)

| Concept | Where |
|---------|-------|
| `embeddedServer(Netty)` startup | `Application.kt` in every service |
| `routing { get/post }` | `Routes.kt` in every service |
| `call.receive<T>()` — deserialize request body | All POST handlers |
| `call.respond(status, body)` | All route handlers |
| `call.parameters["id"]` — path variables | `/balance/{walletId}`, `/proof/{txId}` |
| `ContentNegotiation` + `kotlinx.json` | `Application.kt` `configurePlugins()` |
| `StatusPages` — global error handler | `Application.kt` in every service |
| `CallLogging` — request logs | `Application.kt` in every service |

---

## Ktor (client)

| Concept | Where |
|---------|-------|
| `HttpClient(CIO)` | `tx-node/Application.kt` (module-level `httpClient`) |
| `client.get/post { }` with body | `Orchestrator.kt`, `DispatchEngine.kt` |
| `response.body<T>()` — typed deserialization | `Orchestrator.kt` |
| `ContentNegotiation` on client | `tx-node/Application.kt` client setup |
| `expectSuccess = false` — manual status handling | `DvpIntegrationTest.kt` |

---

## Kotlinx Serialization

| Concept | Where |
|---------|-------|
| `@Serializable` data class | All models in `shared/` |
| `Json { ignoreUnknownKeys = true }` | Test client, `Orchestrator.kt` |
| `Json.parseToJsonElement(string).jsonObject` | `DvpIntegrationTest.kt` — raw JSON parsing |
| `jsonPrimitive.content` / `.long` | `DvpIntegrationTest.kt` — extracting fields |

---

## Cryptography

| Concept | Where |
|---------|-------|
| ECDSA key pair generation (secp256k1) | `EcdsaSigner.generateKeyPair()` |
| Sign a message (SHA-256 + ECDSA) | `EcdsaSigner.sign(privateKeyHex, message)` |
| Verify a signature | `EcdsaSigner.verify(publicKeyHex, message, signature)` |
| Bouncy Castle library (`bcprov`) | `shared/build.gradle.kts` dependency |
| Merkle tree root from leaf hashes | `MerkleTree.computeRoot(leaves)` |
| Merkle inclusion proof | `MerkleTree.computeProof(leaves, index)` |
| Verify inclusion proof | `MerkleTree.verifyProof(root, leaf, proof)` |
| Fat JAR signature exclusion | All `tasks.jar { exclude("META-INF/*.SF" ...) }` |

---

## Database (Exposed ORM + H2)

| Concept | Where |
|---------|-------|
| `object WalletTable : Table()` — schema definition | `BalanceDatabase.kt` |
| `Database.connect(url)` + `SchemaUtils.create()` | `BalanceDatabase.init()` |
| `transaction { }` block | `TwoPhaseCommit.kt` — all DB operations |
| `insert { }`, `update { }`, `select { }` | `TwoPhaseCommit.reserve/commit/rollback` |
| In-memory H2 (`jdbc:h2:mem:`)  | `docker-compose.yml`, `start-local.sh` env vars |
| Seeding initial data from env vars | `BalanceDatabase.seedWallets()` |

---

## Two-Phase Commit (2PC)

| Phase | Code | What happens |
|-------|------|-------------|
| Phase 1: Reserve | `TwoPhaseCommit.reserve()` | Lock funds; insert RESERVED row; balance unchanged |
| Decision | `Orchestrator.execute()` — check all `success=true` | If any failed → rollback path |
| Phase 2a: Commit | `TwoPhaseCommit.commit()` | Apply delta; update row to COMMITTED |
| Phase 2b: Rollback | `TwoPhaseCommit.rollback()` | Update row to ROLLED_BACK; balance unchanged |

---

## Build & Packaging

| Concept | Where |
|---------|-------|
| Gradle multi-module project | `settings.gradle.kts` — `include(":shared", ":services:tx-node" ...)` |
| Version catalog | `gradle/libs.versions.toml` — single source of truth for all versions |
| `alias(libs.plugins.kotlin.jvm)` | Every `build.gradle.kts` |
| Fat JAR (`tasks.jar { from(runtimeClasspath) }`) | Every service `build.gradle.kts` |
| `DuplicatesStrategy.EXCLUDE` | Every `tasks.jar` — needed when merging deps |
| `application { mainClass }` | Every service `build.gradle.kts` |
| Gradle wrapper (`./gradlew`) | Root `gradlew` — never use system `gradle` |
| `--rerun-tasks` flag | `start-local.sh` — forces rebuild without `clean` (avoids Windows file locks) |

---

## Docker

| Concept | Where |
|---------|-------|
| Multi-stage build | `Dockerfile.base` — stage 1: Gradle build; stage 2: JRE runtime |
| Build ARG to select service | `Dockerfile.base` `ARG SERVICE` → copies correct JAR |
| YAML anchor (`&`) and alias (`*`) | `docker-compose.yml` `x-build-args: &build-base` |
| YAML merge key (`<<:`) | `docker-compose.yml` each service `build: <<: *build-base` |
| `healthcheck` with `wget` | `docker-compose.yml` — all services |
| `depends_on: condition: service_healthy` | `docker-compose.yml` — dispatcher, tx-nodes |
| Environment variable injection | `docker-compose.yml` `environment:` block reads from `.env` |

---

## Testing

| Concept | Where |
|---------|-------|
| `@TestMethodOrder(MethodOrderer.OrderAnnotation::class)` | `DvpIntegrationTest.kt` |
| `@Order(n)` — ordered test execution | `DvpIntegrationTest.kt` |
| `assumeTrue` — skip test if precondition fails | `DvpIntegrationTest.kt` Step 0 health check |
| Shared state across tests via `companion object` | `DvpIntegrationTest.kt` — `txId`, `merkleRoot` |
| `runBlocking` — bridge coroutines in JUnit | Every test method |
| `ktor-server-test-host` — in-process server testing | Unit tests in each service |
