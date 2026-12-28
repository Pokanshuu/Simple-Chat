package com.simplechat.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.simplechat.app.data.*
import com.simplechat.app.db.*
import com.simplechat.app.ui.chat.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import org.json.JSONObject

internal object DataIntegrityRegression {
    suspend fun run(ctx: Context, assets: android.content.res.AssetManager, repo: ChatRepository, db: AppDatabase) {
        val frozenTools = AgentSessionSnapshot.encode(AgentSessionSnapshot(
            providerId = "DEEPSEEK", modelId = "deepseek-flash", apiStyleId = "ANTHROPIC",
            enabledToolIds = setOf("web_search", "cross_chat_memory"), createdAt = 1,
        ))
        val backup = BackupFile(exportedAt = 1, conversations = listOf(
            BackupConversation("review-a", "Same title", "CREATIVE", createdAt = 1, updatedAt = 1,
                agentSession = frozenTools,
                messages = listOf(BackupMessage("review-a-msg", role = "user", content = "original", createdAt = 1))),
            BackupConversation("review-b", "Same title", "CREATIVE", createdAt = 1, updatedAt = 1,
                messages = listOf(BackupMessage("review-b-msg", role = "user", content = "second", createdAt = 1)))
        ))
        val imported = repo.importParsed(backup, ImportMode.REPLACE_SAME)
        check(imported.conversations == 2 && imported.failed == 0)
        check(db.conversationDao().findById("review-a")?.agentSession == frozenTools)
        check(db.messageDao().countFor("review-a") == 1 && db.messageDao().countFor("review-b") == 1)
        val collision = backup.copy(conversations = listOf(backup.conversations.first().copy(id = "review-c", title = "Collision")))
        check(repo.importParsed(collision, ImportMode.MERGE).failed == 1)
        check(db.conversationDao().findById("review-c") == null)
        check(db.messageDao().findById("review-a-msg")!!.content == "original")
        val preset = BackupPreset("review-p", "Preset", "instructions", createdAt = 1)
        val presetBackup = backup.copy(presets = listOf(preset), conversations = listOf(
            BackupConversation("review-preset", "Preset chat", "CREATIVE", createdAt = 1, updatedAt = 1, enabledPresetIds = listOf(preset.id))
        ))
        check(repo.importParsed(presetBackup, ImportMode.MERGE).failed == 0)
        check(repo.getEnabledPresetIds("review-preset") == listOf(preset.id))
        val single = File(ctx.cacheDir, "single-preset.json")
        try {
            repo.exportBackup(single, onlyConversation = "review-preset")
            val result = backupJson.decodeFromString(BackupFile.serializer(), single.readText())
            check(result.presets.map { it.id } == listOf(preset.id))
        } finally { single.delete() }

        val bytes = byteArrayOf(1, 2, 3, 4)
        val stored = AttachmentFiles.save(ctx, bytes.inputStream(), "image/png")
        val image = Attachment(Attachment.Kind.IMAGE, "shared", "image/png", "", path = stored)
        val original = repo.createConversation(
            ConversationMode.CREATIVE, "DEEPSEEK", "m", agentSession = frozenTools,
        )
        check(db.conversationDao().findById(original)?.agentSession == frozenTools) {
            "createConversation must persist the frozen agentSession with the new row"
        }
        val prompt = repo.appendUserMessage(original, "fork", listOf(image))
        val fork = checkNotNull(repo.forkConversation(prompt.id))
        check(db.conversationDao().findById(fork)?.agentSession == frozenTools)
        check(db.attachmentRefDao().pathsOf(fork) == listOf(stored))
        repo.deleteConversations(listOf(original))
        check(AttachmentFiles.read(ctx, stored)!!.contentEquals(bytes))
        check(repo.loadActivePath(fork).single().attachments.single().path == stored)
        repo.deleteConversations(listOf(fork))
        check(AttachmentFiles.read(ctx, stored) == null)

        val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settingsRoot = File(ctx.cacheDir, "settings-integrity-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val store = SettingsStore(
                ctx,
                PreferenceDataStoreFactory.create(scope = settingsScope) {
                    File(settingsRoot, "settings.preferences_pb")
                },
            )
            store.addLoadingWord("alpha")
            store.addLoadingWord("beta")
            store.addLoadingWord("alpha")
            check(store.flow.first().loadingWords == listOf("alpha", "beta"))
            store.renameLoadingWord("alpha", "gamma")
            check(store.flow.first().loadingWords == listOf("gamma", "beta"))
            store.removeLoadingWord("beta")
            check(store.flow.first().loadingWords == listOf("gamma"))
            store.removeLoadingWord("gamma")
            check(store.flow.first().loadingWords.isEmpty())
        } finally {
            settingsScope.cancel()
            settingsRoot.deleteRecursively()
        }

        // Edits must not immediately re-read a >CursorWindow row.
        val huge = "edit正文😀".repeat(300_000)
        check(repo.addActiveVariant("review-a", "", MessageRole.USER, huge).content == huge)

        val databaseName = "migration-review-${java.util.UUID.randomUUID()}.db"
        val path = ctx.getDatabasePath(databaseName)
        path.parentFile!!.mkdirs()
        val schema = assets.open("schema-v8.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        try {
            createLegacyDatabase(path, schema, version = 8) { old ->
                old.execSQL("INSERT INTO attachment_refs VALUES ('old.png','old-chat')")
            }
            val migrated = AppDatabase.build(ctx, databaseName)
            try {
                check(migrated.attachmentRefDao().pathsOf("old-chat") == listOf("old.png"))
                migrated.attachmentRefDao().upsertAll(listOf(AttachmentRefEntity("old.png", "fork-chat")))
                check(migrated.attachmentRefDao().pathsOf("old-chat") == listOf("old.png"))
                check(migrated.attachmentRefDao().pathsOf("fork-chat") == listOf("old.png"))
            } finally { migrated.close() }
        } finally { ctx.deleteDatabase(databaseName) }

        // v18 → v19 specifically: the migration only adds the nullable `agentSession` column.
        // Rows written before tools were frozen must come back as legacy (null), keep their
        // fields/messages untouched, and the new column must then accept a frozen contract.
        val legacyDatabaseName = "migration-review-v18-${java.util.UUID.randomUUID()}.db"
        val legacyPath = ctx.getDatabasePath(legacyDatabaseName)
        legacyPath.parentFile!!.mkdirs()
        val schema18 = assets.open("schema-v18.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        try {
            createLegacyDatabase(legacyPath, schema18, version = 18) { old ->
                old.execSQL(
                    "INSERT INTO conversations " +
                        "(id, title, mode, provider, model, systemPrompt, createdAt, updatedAt, pinned, pinnedAt, memoryEnabled, deletedAt, wallpaperOverride) " +
                        "VALUES ('legacy-18', 'Before tools were frozen', 'CREATIVE', 'DEEPSEEK', 'deepseek-flash', NULL, 11, 12, 0, NULL, 1, NULL, NULL)",
                )
                old.execSQL(
                    "INSERT INTO messages " +
                        "(id, conversationId, parentId, variantIndex, active, role, content, status, excluded, createdAt) " +
                        "VALUES ('legacy-18-m', 'legacy-18', '', 0, 1, 'user', 'hello from v18', 'DONE', 0, 12)",
                )
            }
            val migrated = AppDatabase.build(ctx, legacyDatabaseName)
            try {
                val legacy = checkNotNull(migrated.conversationDao().findById("legacy-18"))
                check(legacy.agentSession == null) {
                    "a conversation migrated from v18 must stay legacy, not be treated as frozen"
                }
                check(legacy.title == "Before tools were frozen" && legacy.createdAt == 11L && legacy.updatedAt == 12L)
                check(legacy.memoryEnabled)
                check(migrated.messageDao().countFor("legacy-18") == 1)
                check(migrated.messageDao().findById("legacy-18-m")!!.content == "hello from v18")

                // The ALTER-ed column is writable and stores the snapshot byte-for-byte.
                val frozen = AgentSessionSnapshot.encode(AgentSessionSnapshot(
                    providerId = "DEEPSEEK", modelId = "deepseek-flash", apiStyleId = "ANTHROPIC",
                    enabledToolIds = setOf("web_search", "image_generation"), createdAt = 13,
                ))
                migrated.conversationDao().upsert(legacy.copy(agentSession = frozen))
                check(migrated.conversationDao().findById("legacy-18")?.agentSession == frozen)
            } finally { migrated.close() }
        } finally { ctx.deleteDatabase(legacyDatabaseName) }
    }

    /** Build an old-version database straight from a checked-in Room schema JSON, then stamp its version. */
    private fun createLegacyDatabase(
        path: File,
        schema: JSONObject,
        version: Int,
        seed: (SQLiteDatabase) -> Unit = {},
    ) {
        SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
                for (j in 0 until indices.length()) {
                    old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
            seed(old)
            old.version = version
        }
    }
}
