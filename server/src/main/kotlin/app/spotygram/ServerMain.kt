package app.spotygram

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch

fun main() {
    val config = ServerConfig()
    val streamToken = config.streamToken
    println("MLib Server ${BuildConfig.VERSION_NAME} starting")
    println("  data: ${config.dataDir}")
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

    val platform = ServerPlatform(config)
    val app = SpotygramApp(platform)
    app.start()
    runBlocking {
        app.awaitLibrary()
        app.prefs.edit().putBoolean("telegram_connected", true).commit()
        if (config.telegramEnabled) {
            runCatching { app.telegram.start() }
                .onFailure { System.err.println("Telegram start failed: ${it.message}") }
        } else {
            println("Telegram disabled by MLIB_TELEGRAM_ENABLED=0")
        }
    }

    val cache = MediaCache(app, config)
    cache.start()
    val http = HttpApi(app, cache, config)
    http.start()

    if (config.telegramEnabled && config.sourceChat != null) {
        app.scope.launch {
            while (app.telegram.auth.value.type != "authorizationStateReady") {
                delay(2_000)
            }
            val id = config.sourceChat ?: return@launch
            println("Indexing source $id (${config.sourceTitle})")
            runCatching {
                app.library.source(ChatChoice(id, config.sourceTitle), true)
                app.refresh()
            }.onFailure { System.err.println("Source indexing failed: ${it.message}") }
            println("Indexed tracks: ${app.library.state.value.tracks.size}")
        }
    }

    if (config.consoleLogin && config.telegramEnabled) {
        Thread(
            {
                runBlocking {
                    runCatching { ConsoleAuth.login(app, config) }
                        .onFailure { System.err.println("Telegram login: ${it.message}") }
                }
            },
            "MLib console login",
        )
            .apply { isDaemon = true }
            .start()
    }

    val stopped = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread(
            {
                println("MLib Server stopping")
                http.stop()
                runBlocking { runCatching { app.close() } }
                TdRouter.closeAll()
                stopped.countDown()
            },
            "MLib shutdown",
        )
    )
    println("MLib Server ready: listening on ${config.host}:${config.port}/healthz")
    stopped.await()
}

object ConsoleAuth {
    suspend fun login(app: SpotygramApp, config: ServerConfig) {
        val input = System.`in`.bufferedReader()
        var handled = ""
        while (true) {
            val state = app.telegram.auth.value
            when (state.type) {
                "authorizationStateReady" -> {
                    println("Telegram: ready")
                    return
                }
                "authorizationStateClosed" -> return
                "authorizationStateWaitPhoneNumber" -> {
                    if (handled != state.type) {
                        handled = state.type
                        val value =
                            config.phone ?: withContext(Dispatchers.IO) {
                                print("Telegram phone (international): ")
                                System.out.flush()
                                input.readLine().orEmpty()
                            }
                        if (value.isNotBlank()) app.telegram.submit(value, state)
                    }
                }
                "authorizationStateWaitCode" -> {
                    if (handled != state.type) {
                        handled = state.type
                        val value =
                            config.code ?: withContext(Dispatchers.IO) {
                                print("Telegram code: ")
                                System.out.flush()
                                input.readLine().orEmpty()
                            }
                        if (value.isNotBlank()) app.telegram.submit(value, state)
                    }
                }
                "authorizationStateWaitPassword" -> {
                    if (handled != state.type) {
                        handled = state.type
                        val value =
                            config.password ?: withContext(Dispatchers.IO) {
                                readSecret("Telegram 2FA password: ", input)
                            }
                        if (value.isNotBlank()) app.telegram.submit(value, state)
                    }
                }
                else -> {
                    handled = ""
                }
            }
            delay(1_000)
        }
    }

    /**
     * Reads a secret without echo when a console is attached. Redirected input
     * cannot hide characters, so warn rather than pretending it is private.
     */
    private fun readSecret(prompt: String, input: java.io.BufferedReader): String {
        val console = System.console()
        if (console != null) {
            return console.readPassword("%s", prompt)?.concatToString().orEmpty()
        }
        System.err.println(
            "WARNING: no interactive console available; the 2FA password will be visible in terminal input"
        )
        print(prompt)
        System.out.flush()
        return input.readLine().orEmpty()
    }
}
