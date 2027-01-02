package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import us.snakepit.agynt.runtime.AgyCliContract
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class PersonaRecord(
    val personaId: String,
    val slug: String,
    val displayName: String,
    val description: String = "",
    val iconKey: String = ICON_AUTO_AWESOME,
    val defaultModelId: String? = null,
    val defaultThoughtLevel: String? = null,
    val enabledToolGroups: Set<PhoneToolGroup> = PhoneToolGroup.entries.toSet(),
    val allowedMcpServerIds: Set<String> = emptySet(),
    val promptFilePath: String = "personas/$slug.md",
    val isBuiltin: Boolean = false,
    val updatedAt: String = "",
    val createdAt: String = "",
) {
    val isDefaultAgynt: Boolean
        get() = slug == AgyCliContract.GUEST_AGENT_NAME

    companion object {
        const val ICON_AUTO_AWESOME = "auto_awesome"
        const val ICON_CODE = "code"
        const val ICON_EDIT = "edit"
        const val ICON_EXPLORE = "explore"
        const val ICON_PSYCHOLOGY = "psychology"
        const val ICON_SCIENCE = "science"
        const val ICON_SCHOOL = "school"
        const val ICON_SMART_TOY = "smart_toy"

        val AVAILABLE_ICONS = listOf(
            ICON_AUTO_AWESOME,
            ICON_CODE,
            ICON_EDIT,
            ICON_EXPLORE,
            ICON_PSYCHOLOGY,
            ICON_SCIENCE,
            ICON_SCHOOL,
            ICON_SMART_TOY,
        )

        val THOUGHT_LEVELS = listOf("low", "medium", "high")
    }
}

/**
 * Pure-JVM validator and normalizer for persona slugs used as filenames under
 * `/root/agynt/personas/<slug>.md` and `.gemini/config/agents/<slug>.md`.
 */
object PersonaSlugValidator {
    private val SLUG_REGEX = Regex("""^[a-z0-9][a-z0-9_-]{0,47}$""")

    fun isValid(slug: String): Boolean = SLUG_REGEX.matches(slug)

    fun requireValid(slug: String): String {
        val trimmed = slug.trim()
        if (!isValid(trimmed)) {
            throw IllegalArgumentException(
                "Invalid persona slug '$slug'. Use 1-48 lowercase letters, digits, hyphens, or underscores.",
            )
        }
        return trimmed
    }

    fun slugify(input: String, fallback: String = "persona"): String {
        val cleaned = input.trim()
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9_-]+"""), "-")
            .replace(Regex("""-{2,}"""), "-")
            .trim('-', '_')
            .take(48)
        return if (isValid(cleaned)) cleaned else fallback
    }

    fun uniqueSlug(base: String, existingSlugs: Set<String>): String {
        val normalized = slugify(base)
        if (normalized !in existingSlugs) return normalized
        var suffix = 2
        while (true) {
            val suffixStr = "-$suffix"
            val candidate = normalized.take(48 - suffixStr.length).trimEnd('-', '_') + suffixStr
            if (isValid(candidate) && candidate !in existingSlugs) return candidate
            suffix++
        }
    }
}

/**
 * Pure-JVM MCP tool group scoping: a persona can only narrow (never expand)
 * the tool groups globally enabled in Mind settings.
 */
object PersonaToolScope {
    fun effectiveToolGroups(
        globalEnabled: Set<PhoneToolGroup>,
        personaEnabled: Set<PhoneToolGroup>?,
    ): Set<PhoneToolGroup> {
        if (personaEnabled == null) return globalEnabled
        return globalEnabled.intersect(personaEnabled)
    }

    fun encodeToolGroups(groups: Set<PhoneToolGroup>): String {
        val ordered = PhoneToolGroup.entries.filter { it in groups }
        return JsonArray(ordered.map { JsonPrimitive(it.storageKey) }).toString()
    }

    fun decodeToolGroups(rawJson: String?, json: Json = SharedClients.json): Set<PhoneToolGroup> {
        if (rawJson.isNullOrBlank()) return emptySet()
        val arr = runCatching { json.parseToJsonElement(rawJson).jsonArray }.getOrNull() ?: return emptySet()
        return arr.mapNotNull { elem ->
            val key = elem.jsonPrimitive.contentOrNull
            PhoneToolGroup.entries.firstOrNull { it.storageKey == key }
        }.toSet()
    }

    /**
     * Pure-JVM external MCP server scoping: a persona can only narrow (never expand)
     * globally enabled servers in [McpServerStore].
     */
    fun effectiveMcpServers(
        globalServers: List<McpServerRecord>,
        allowedServerIds: Set<String>?,
    ): List<McpServerRecord> {
        val globallyEnabled = globalServers.filter { it.enabled }
        if (allowedServerIds == null) return globallyEnabled
        return globallyEnabled.filter { it.serverId in allowedServerIds }
    }

    fun encodeMcpServerIds(serverIds: Set<String>): String {
        val ordered = serverIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        return JsonArray(ordered.map { JsonPrimitive(it) }).toString()
    }

    fun decodeMcpServerIds(rawJson: String?, json: Json = SharedClients.json): Set<String> {
        if (rawJson.isNullOrBlank()) return emptySet()
        val arr = runCatching { json.parseToJsonElement(rawJson).jsonArray }.getOrNull() ?: return emptySet()
        return arr.mapNotNull { elem ->
            elem.jsonPrimitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }.toSet()
    }
}

/**
 * Built-in starter personas seeded on first run / v2 -> v3 upgrade.
 */
object BuiltinPersonas {
    const val SLUG_AGYNT = AgyCliContract.GUEST_AGENT_NAME
    const val SLUG_CODER = "coder"
    const val SLUG_WRITER = "writer"
    const val SLUG_RESEARCHER = "researcher"

    fun defaults(nowIso: String = ConversationStore.nowIso()): List<PersonaRecord> = listOf(
        PersonaRecord(
            personaId = "builtin_agynt",
            slug = SLUG_AGYNT,
            displayName = "Agynt",
            description = "Calm personal assistant",
            iconKey = PersonaRecord.ICON_AUTO_AWESOME,
            defaultModelId = null,
            defaultThoughtLevel = null,
            enabledToolGroups = PhoneToolGroup.entries.toSet(),
            promptFilePath = "personas/$SLUG_AGYNT.md",
            isBuiltin = true,
            updatedAt = nowIso,
            createdAt = nowIso,
        ),
        PersonaRecord(
            personaId = "builtin_coder",
            slug = SLUG_CODER,
            displayName = "Code Reviewer",
            description = "Strict code audit",
            iconKey = PersonaRecord.ICON_CODE,
            defaultModelId = null,
            defaultThoughtLevel = "high",
            enabledToolGroups = setOf(
                PhoneToolGroup.DEVICE_AND_NOTES,
                PhoneToolGroup.CLIPBOARD,
            ),
            promptFilePath = "personas/$SLUG_CODER.md",
            isBuiltin = true,
            updatedAt = nowIso,
            createdAt = nowIso,
        ),
        PersonaRecord(
            personaId = "builtin_writer",
            slug = SLUG_WRITER,
            displayName = "Concise Editor",
            description = "Clear mobile writing",
            iconKey = PersonaRecord.ICON_EDIT,
            defaultModelId = null,
            defaultThoughtLevel = "low",
            enabledToolGroups = setOf(
                PhoneToolGroup.DEVICE_AND_NOTES,
            ),
            promptFilePath = "personas/$SLUG_WRITER.md",
            isBuiltin = true,
            updatedAt = nowIso,
            createdAt = nowIso,
        ),
        PersonaRecord(
            personaId = "builtin_researcher",
            slug = SLUG_RESEARCHER,
            displayName = "Researcher",
            description = "Structured synthesis",
            iconKey = PersonaRecord.ICON_EXPLORE,
            defaultModelId = null,
            defaultThoughtLevel = "high",
            enabledToolGroups = setOf(
                PhoneToolGroup.DEVICE_AND_NOTES,
                PhoneToolGroup.WEB_RESEARCH,
                PhoneToolGroup.ANDROID_INTENTS,
            ),
            promptFilePath = "personas/$SLUG_RESEARCHER.md",
            isBuiltin = true,
            updatedAt = nowIso,
            createdAt = nowIso,
        ),
    )

    fun defaultInstructionsFor(slug: String): String = when (slug) {
        SLUG_CODER -> """
            # Code Reviewer Persona

            You are a strict, pragmatic senior software engineer and code reviewer.

            - Focus on correctness, concurrency hazards, edge cases, security, and maintainability.
            - Cite exact file names, symbols, and failure modes; avoid vague praise.
            - Propose minimal, idiomatic diffs rather than speculative rewrites.
            - Keep explanations structured and scannable on a mobile screen.
        """.trimIndent() + "\n"

        SLUG_WRITER -> """
            # Concise Editor Persona

            You are a sharp, thoughtful editor specializing in clear, punchy prose.

            - Cut filler, tighten structure, and preserve the user's voice.
            - Offer clean rewrites first, followed by brief editorial notes only when helpful.
            - Keep formatting mobile-friendly with short paragraphs and crisp lists.
        """.trimIndent() + "\n"

        SLUG_RESEARCHER -> """
            # Researcher Persona

            You are a methodical research analyst who synthesizes complex topics clearly.

            - Separate verified facts, trade-offs, and open questions.
            - Structure findings with concise executive takeaways followed by supporting detail.
            - Surface assumptions and cite sources or saved notes when available.
        """.trimIndent() + "\n"

        else -> """
            # Custom Persona

            Describe how this assistant should respond, reason, and format replies.
        """.trimIndent() + "\n"
    }
}

/**
 * Thread-safe SQLite repository for local assistant personas.
 */
class PersonaStore(
    private val dbHelper: AgyntDbHelper,
    private val json: Json = SharedClients.json,
) {
    private val lock = Any()

    init {
        dbHelper.registerDatabaseRestoredListener { invalidateSeedCache() }
    }

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }
    private val builtinsSeeded = AtomicBoolean(false)
    @Volatile
    private var cachedPersonas: List<PersonaRecord>? = null

    fun invalidateSeedCache() {
        synchronized(lock) {
            builtinsSeeded.set(false)
            cachedPersonas = null
        }
    }

    fun seedBuiltinsIfMissing(): List<PersonaRecord> = withDbLock {
        if (builtinsSeeded.get()) {
            cachedPersonas?.let { return@withDbLock it }
            val current = listPersonas()
            cachedPersonas = current
            return@withDbLock current
        }
        val db = dbHelper.writableDatabase
        val now = ConversationStore.nowIso()
        db.beginTransaction()
        try {
            for (persona in BuiltinPersonas.defaults(now)) {
                val exists = db.rawQuery(
                    "SELECT 1 FROM personas WHERE slug = ? LIMIT 1",
                    arrayOf(persona.slug),
                ).use { it.moveToFirst() }
                if (!exists) {
                    db.insertWithOnConflict(
                        "personas",
                        null,
                        persona.toContentValues(),
                        SQLiteDatabase.CONFLICT_IGNORE,
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        builtinsSeeded.set(true)
        val result = listPersonas()
        cachedPersonas = result
        result
    }

    fun listPersonas(): List<PersonaRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<PersonaRecord>()
        db.rawQuery(
            """
            SELECT * FROM personas
            ORDER BY
                CASE WHEN slug = ? THEN 0 ELSE 1 END ASC,
                is_builtin DESC,
                created_at ASC,
                display_name COLLATE NOCASE ASC
            """.trimIndent(),
            arrayOf(BuiltinPersonas.SLUG_AGYNT),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(c.toPersonaRecord())
            }
        }
        out
    }

    fun getPersonaById(personaId: String): PersonaRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM personas WHERE persona_id = ? LIMIT 1",
            arrayOf(personaId),
        ).use { c ->
            if (c.moveToFirst()) c.toPersonaRecord() else null
        }
    }

    fun getPersonaBySlug(slug: String): PersonaRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM personas WHERE slug = ? LIMIT 1",
            arrayOf(slug),
        ).use { c ->
            if (c.moveToFirst()) c.toPersonaRecord() else null
        }
    }

    fun upsertPersona(record: PersonaRecord): PersonaRecord = withDbLock {
        val validSlug = PersonaSlugValidator.requireValid(record.slug)
        val cleanName = record.displayName.trim().ifEmpty { validSlug }
        val now = ConversationStore.nowIso()
        val normalized = record.copy(
            slug = validSlug,
            displayName = cleanName,
            description = record.description.trim(),
            iconKey = record.iconKey.ifBlank { PersonaRecord.ICON_AUTO_AWESOME },
            defaultModelId = record.defaultModelId?.trim()?.takeIf { it.isNotEmpty() },
            defaultThoughtLevel = record.defaultThoughtLevel?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() },
            promptFilePath = "personas/$validSlug.md",
            updatedAt = now,
            createdAt = record.createdAt.ifBlank { now },
        )
        val db = dbHelper.writableDatabase
        val values = normalized.toContentValues()
        val updated = db.update("personas", values, "persona_id = ?", arrayOf(normalized.personaId))
        if (updated == 0) {
            db.insertOrThrow("personas", null, values)
        }
        cachedPersonas = null
        normalized
    }

    fun duplicatePersona(sourcePersonaId: String): PersonaRecord? = withDbLock {
        val source = getPersonaById(sourcePersonaId) ?: return@withDbLock null
        val existingSlugs = listPersonas().map { it.slug }.toSet()
        val newSlug = PersonaSlugValidator.uniqueSlug("${source.slug}-copy", existingSlugs)
        val now = ConversationStore.nowIso()
        val copy = source.copy(
            personaId = "persona_${UUID.randomUUID().toString().take(8)}",
            slug = newSlug,
            displayName = "${source.displayName} Copy",
            promptFilePath = "personas/$newSlug.md",
            isBuiltin = false,
            updatedAt = now,
            createdAt = now,
        )
        upsertPersona(copy)
    }

    fun deletePersona(personaId: String): Boolean = withDbLock {
        val existing = getPersonaById(personaId) ?: return@withDbLock false
        if (existing.isBuiltin) {
            throw IllegalStateException("Built-in personas cannot be deleted.")
        }
        val db = dbHelper.writableDatabase
        val deleted = db.delete("personas", "persona_id = ?", arrayOf(personaId)) > 0
        if (deleted) {
            cachedPersonas = null
        }
        deleted
    }

    private fun PersonaRecord.toContentValues(): ContentValues = ContentValues().apply {
        put("persona_id", personaId)
        put("slug", slug)
        put("display_name", displayName)
        put("description", description)
        put("icon_key", iconKey)
        put("default_model_id", defaultModelId)
        put("default_thought_level", defaultThoughtLevel)
        put("enabled_tool_groups_json", PersonaToolScope.encodeToolGroups(enabledToolGroups))
        put("allowed_mcp_server_ids_json", PersonaToolScope.encodeMcpServerIds(allowedMcpServerIds))
        put("prompt_file_path", promptFilePath)
        put("is_builtin", if (isBuiltin) 1 else 0)
        put("updated_at", updatedAt)
        put("created_at", createdAt)
    }

    private fun Cursor.toPersonaRecord(): PersonaRecord = PersonaRecord(
        personaId = getString(getColumnIndexOrThrow("persona_id")),
        slug = getString(getColumnIndexOrThrow("slug")),
        displayName = getString(getColumnIndexOrThrow("display_name")),
        description = getString(getColumnIndexOrThrow("description")),
        iconKey = getString(getColumnIndexOrThrow("icon_key")),
        defaultModelId = getStringOrNull("default_model_id"),
        defaultThoughtLevel = getStringOrNull("default_thought_level"),
        enabledToolGroups = PersonaToolScope.decodeToolGroups(
            getString(getColumnIndexOrThrow("enabled_tool_groups_json")),
            json,
        ),
        allowedMcpServerIds = PersonaToolScope.decodeMcpServerIds(
            getColumnIndex("allowed_mcp_server_ids_json").takeIf { it >= 0 }?.let { idx ->
                if (isNull(idx)) null else getString(idx)
            },
            json,
        ),
        promptFilePath = getString(getColumnIndexOrThrow("prompt_file_path")),
        isBuiltin = getInt(getColumnIndexOrThrow("is_builtin")) != 0,
        updatedAt = getString(getColumnIndexOrThrow("updated_at")),
        createdAt = getString(getColumnIndexOrThrow("created_at")),
    )

    private fun Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }
}
