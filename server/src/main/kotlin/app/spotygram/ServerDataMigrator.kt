package app.spotygram

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.sql.Connection
import java.sql.DriverManager

/**
 * One-time, idempotent storage migration to the Wave 3 layout.
 *
 * Architecture decision:
 * - `<data>/server.db` is the global auth database (accounts, sessions, profiles,
 *   onboarding metadata).
 * - `<data>/profiles/<id>/` is profile-owned (library.db, preferences, telegram/db+files,
 *   tdlib.key, sync.key, cache).
 *
 * Legacy W1/W2 installs kept everything under `<data>/` with auth tables inside
 * `library.db`. On startup we:
 * 1. copy the legacy library into profile 1 when the profile copy is still absent
 *    (leaving the legacy file in place for auth extraction and rollback safety);
 * 2. copy legacy profile-1 auxiliary files (tdlib.key, sync.key, preferences, telegram)
 *    when the profile copies are absent;
 * 3. copy auth rows from legacy `library.db` into `server.db` once, guarded by a
 *    migration marker so later profile state is never overwritten by stale legacy rows.
 */
internal object ServerDataMigrator {
    private const val AUTH_MIGRATION_ID = "legacy-library-auth-v1"
    private val lock = Any()

    fun migrate(config: ServerConfig) {
        synchronized(lock) {
            FileSecurity.ensureDirectory(config.dataDir)
            val profile1 = config.profileRoot(1)
            FileSecurity.ensureDirectory(profile1)
            val legacyRoot = config.dataDir
            val legacyLibrary = File(legacyRoot, "library.db")
            val profileLibrary = File(profile1, "library.db")
            if (!profileLibrary.exists() && legacyLibrary.isFile) {
                copySqliteFamily(legacyLibrary, profileLibrary)
            }
            migrateLegacyFile(File(legacyRoot, "tdlib.key"), File(profile1, "tdlib.key"))
            migrateLegacyFile(File(legacyRoot, "sync.key"), File(profile1, "sync.key"))
            copyDirectoryIfAbsent(File(legacyRoot, "preferences"), File(profile1, "preferences"))
            copyDirectoryIfAbsent(File(legacyRoot, "telegram"), File(profile1, "telegram"))
            if (legacyLibrary.isFile) {
                migrateLegacyAuth(legacyLibrary, config.serverDbFile)
                // Auth tables belong to server.db; keep the profile library free of them.
                if (profileLibrary.isFile) stripAuthTables(profileLibrary)
            }
        }
    }

    private fun stripAuthTables(profileLibrary: File) {
        runCatching {
            DriverManager.getConnection("jdbc:sqlite:${profileLibrary.absolutePath}").use { connection ->
                for (table in listOf("server_sessions", "server_accounts", "server_profiles")) {
                    if (tableExists(connection, table)) {
                        connection.createStatement().use { it.executeUpdate("DROP TABLE $table") }
                    }
                }
            }
        }
    }

    private fun copySqliteFamily(source: File, target: File) {
        target.parentFile?.let(FileSecurity::ensureDirectory)
        copyAtomic(source, target)
        for (suffix in listOf("-wal", "-shm")) {
            val extra = File(source.absolutePath + suffix)
            if (extra.isFile) copyAtomic(extra, File(target.absolutePath + suffix))
        }
    }

    private fun copyAtomic(source: File, target: File) {
        val temp = File(target.parentFile, ".${target.name}.migrate.tmp")
        try {
            Files.copy(source.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            FileSecurity.setPrivateFile(temp)
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            FileSecurity.setPrivateFile(target)
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
        }
    }

    private fun migrateLegacyFile(source: File, target: File) {
        if (!source.isFile || target.exists()) return
        runCatching { copyAtomic(source, target) }
    }

    private fun copyDirectoryIfAbsent(source: File, target: File) {
        if (!source.isDirectory || target.exists()) return
        target.parentFile?.let(FileSecurity::ensureDirectory)
        target.mkdirs()
        FileSecurity.ensureDirectory(target)
        source.walkTopDown().forEach { item ->
            val relative = item.relativeTo(source).path
            if (relative.isEmpty()) return@forEach
            val destination = File(target, relative)
            if (item.isDirectory) {
                destination.mkdirs()
                FileSecurity.ensureDirectory(destination)
            } else if (item.isFile) {
                runCatching { copyAtomic(item, destination) }
            }
        }
    }

    private fun migrateLegacyAuth(legacyLibrary: File, serverDbFile: File) {
        DriverManager.getConnection("jdbc:sqlite:${legacyLibrary.absolutePath}").use { legacy ->
            if (!tableExists(legacy, "server_profiles") &&
                !tableExists(legacy, "server_accounts") &&
                !tableExists(legacy, "server_sessions")
            ) {
                return
            }
            val target = ServerDatabase(serverDbFile)
            try {
                ServerAuthSchema.ensure(target)
                val alreadyApplied =
                    target.rawQuery(
                        "SELECT 1 FROM server_migrations WHERE id=?",
                        arrayOf(AUTH_MIGRATION_ID),
                    ).use { it.moveToFirst() }
                if (alreadyApplied) return
                target.transaction {
                    copyProfiles(legacy, target)
                    copyAccounts(legacy, target)
                    copySessions(legacy, target)
                    target.execSQL(
                        "INSERT OR REPLACE INTO server_migrations(id,applied_at) VALUES(?,?)",
                        arrayOf<Any?>(AUTH_MIGRATION_ID, System.currentTimeMillis()),
                    )
                }
            } finally {
                target.close()
            }
        }
    }

    private fun copyProfiles(legacy: Connection, target: SqlDatabase) {
        if (!tableExists(legacy, "server_profiles")) return
        val legacyColumns = columns(legacy, "server_profiles")
        val targetColumns =
            listOf(
                "id",
                "name",
                "account_id",
                "setup_state",
                "telegram_user_id",
                "telegram_username",
                "telegram_linked_at",
                "bot_username",
                "bot_status",
                "destination_id",
                "destination_title",
                "destination_can_post",
                "cloud_sync_mode",
                "cloud_sync_state",
                "cloud_sync_message",
                "indexing_state",
                "indexing_processed",
                "indexing_total",
                "indexing_current_title",
                "indexing_message",
                "created_at",
                "updated_at",
                "ready_at",
            ).filter { it in legacyColumns && it in targetProfileColumns(target) }
        val select = "SELECT ${targetColumns.joinToString(",")} FROM server_profiles ORDER BY id"
        legacy.createStatement().use { statement ->
            statement.executeQuery(select).use { rows ->
                while (rows.next()) {
                    val values = targetColumns.map { rows.getObject(it) }
                    val id = rows.getObject("id") as? Number ?: continue
                    val existing =
                        target.rawQuery(
                            "SELECT COALESCE(account_id,0) FROM server_profiles WHERE id=?",
                            arrayOf(id.toString()),
                        ).use { cursor ->
                            if (!cursor.moveToFirst()) null else cursor.getLong(0)
                        }
                    if (existing == null) {
                        insertOrIgnore(target, "server_profiles", targetColumns, values)
                    } else if (existing == 0L) {
                        // Legacy auth replaces the auto-created default profile 1 row.
                        val updates =
                            targetColumns.filter { it != "id" }.joinToString(",") { "$it=?" }
                        val arguments =
                            values.filterIndexed { index, _ -> targetColumns[index] != "id" }
                                .toMutableList<Any?>()
                                .apply { add(id.toLong()) }
                                .toTypedArray()
                        target.execSQL(
                            "UPDATE server_profiles SET $updates WHERE id=?",
                            arguments,
                        )
                    }
                }
            }
        }
    }

    private fun targetProfileColumns(target: SqlDatabase): Set<String> =
        target.rawQuery("PRAGMA table_info(server_profiles)", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }

    private fun copyAccounts(legacy: Connection, target: SqlDatabase) {
        if (!tableExists(legacy, "server_accounts")) return
        val legacyColumns = columns(legacy, "server_accounts")
        val targetColumns =
            listOf(
                "id",
                "username",
                "display_name",
                "role",
                "status",
                "password_hash",
                "totp_secret_enc",
                "totp_confirmed",
                "profile_id",
                "created_at",
                "last_login_at",
                "invite_token_hash",
                "invite_expires_at",
            ).filter { it in legacyColumns }
        copyRows(legacy, target, "server_accounts", targetColumns)
    }

    private fun copySessions(legacy: Connection, target: SqlDatabase) {
        if (!tableExists(legacy, "server_sessions")) return
        val legacyColumns = columns(legacy, "server_sessions")
        val targetColumns =
            listOf(
                "token_hash",
                "account_id",
                "csrf_hash",
                "created_at",
                "expires_at",
                "revoked_at",
            ).filter { it in legacyColumns }
        copyRows(legacy, target, "server_sessions", targetColumns)
    }

    private fun copyRows(
        legacy: Connection,
        target: SqlDatabase,
        table: String,
        columns: List<String>,
    ) {
        if (columns.isEmpty()) return
        val select = "SELECT ${columns.joinToString(",")} FROM $table"
        legacy.createStatement().use { statement ->
            statement.executeQuery(select).use { rows ->
                while (rows.next()) {
                    val values = columns.map { rows.getObject(it) }
                    insertOrIgnore(target, table, columns, values)
                }
            }
        }
    }

    private fun insertOrIgnore(
        target: SqlDatabase,
        table: String,
        columns: List<String>,
        values: List<Any?>,
    ) {
        target.execSQL(
            "INSERT OR IGNORE INTO $table(${columns.joinToString(",")}) VALUES(" +
                columns.joinToString(",") { "?" } + ")",
            values.toTypedArray(),
        )
    }

    private fun tableExists(connection: Connection, table: String): Boolean =
        connection.prepareStatement(
            "SELECT name FROM sqlite_master WHERE type='table' AND name=?"
        ).use { statement ->
            statement.setString(1, table)
            statement.executeQuery().use { it.next() }
        }

    private fun columns(connection: Connection, table: String): Set<String> =
        connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA table_info($table)").use { rows ->
                buildSet { while (rows.next()) add(rows.getString("name")) }
            }
        }
}
