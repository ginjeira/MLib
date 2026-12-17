package app.spotygram

import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking

fun main() {
    val config = ServerConfig()
    val streamToken = config.streamToken
    println("MLib Server ${BuildConfig.VERSION_NAME} starting")
    println("  data: ${config.dataDir}")
    println("  auth: ${config.serverDbFile}")
    println("  profiles: ${File(config.dataDir, "profiles")}")
    println("  cache: ${config.cacheDir} (ttl ${config.cacheTtlMillis / 60_000} min, max ${config.cacheMaxBytes / 1_048_576} MB)")
    println("  http: ${config.host}:${config.port} (plain HTTP; use a TLS reverse proxy for remote access)")
    if (config.generatedStreamToken) {
        println("  stream token (generated once, stored 0600 in ${config.dataDir}/stream-token): $streamToken")
    }
    val bootstrapToken = config.adminBootstrapToken
    if (config.generatedAdminBootstrapToken) {
        println(
            "  admin bootstrap token (generated once, stored 0600 in ${config.dataDir}/admin-bootstrap-token): $bootstrapToken"
        )
    }
    val loopback = config.host in setOf("127.0.0.1", "localhost", "::1", "[::1]")
    if (!loopback) {
        println(
            "  WARNING: MLIB_SERVER_HOST exposes plain HTTP beyond loopback; " +
                "terminate TLS at a reverse proxy and do not route it publicly without one"
        )
    }

    ServerDataMigrator.migrate(config)
    // Wave 3: runtimes and Telegram are strictly lazy per profile; the server no longer
    // opens profile 1 or forces telegram_connected=true at startup. Onboarding actions and
    // ready profile product requests activate the single active runtime through the manager.
    val runtimeManager = ProfileRuntimeManager(config)
    val http =
        HttpApi(
            config = config,
            state = RuntimeHttpState(config, runtimeManager),
            runtimeProvider = runtimeManager,
        )
    http.start()

    val stopped = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread(
            {
                println("MLib Server stopping")
                http.stop()
                runBlocking { runCatching { runtimeManager.close() } }
                TdRouter.closeAll()
                stopped.countDown()
            },
            "MLib shutdown",
        )
    )
    println("MLib Server ready: listening on ${config.host}:${config.port}/healthz")
    stopped.await()
}
