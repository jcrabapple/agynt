package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.Cursor
import java.util.Locale
import java.util.UUID

enum class PromptSnippetKind(val storageKey: String, val label: String) {
    QUICK_PHRASE("quick_phrase", "Quick phrase"),
    INSTRUCTION_CARD("instruction_card", "Instruction card"),
    ;

    companion object {
        fun fromStorage(raw: String?): PromptSnippetKind =
            entries.firstOrNull { it.storageKey.equals(raw?.trim(), ignoreCase = true) }
                ?: QUICK_PHRASE
    }
}

/**
 * Persistent reusable prompt snippet:
 * - [PromptSnippetKind.QUICK_PHRASE]: slash-invoked text expanded into the chat composer draft.
 * - [PromptSnippetKind.INSTRUCTION_CARD]: toggleable guidance card prepended to outgoing prompts.
 *
 * When [personaSlug] is null, the snippet is globally available across all personas;
 * otherwise it is scoped to that specific persona.
 */
data class PromptSnippetRecord(
    val snippetId: String,
    val kind: PromptSnippetKind,
    val title: String,
    val triggerSlug: String,
    val content: String,
    val personaSlug: String? = null,
    val enabled: Boolean = true,
    val updatedAt: String = "",
    val createdAt: String = "",
) {
    val isGlobal: Boolean
        get() = personaSlug.isNullOrBlank()
}

object PromptSnippetSlugValidator {
    private val SLUG_REGEX = Regex("""^[a-z0-9][a-z0-9_-]{0,47}$""")

    fun isValid(slug: String): Boolean = SLUG_REGEX.matches(slug)

    fun normalize(input: String, fallbackTitle: String): String {
        val candidate = input.trim().removePrefix("/").lowercase(Locale.US)
        if (isValid(candidate)) return candidate
        val fromTitle = fallbackTitle.trim()
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9_-]+"""), "-")
            .replace(Regex("""-{2,}"""), "-")
            .trim('-', '_')
            .take(48)
        return if (isValid(fromTitle)) fromTitle else "snippet"
    }
}

/**
 * Thread-safe SQLite repository for Quick Phrases and Instruction Cards.
 */
class PromptSnippetStore(
    private val dbHelper: AgyntDbHelper,
) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }

    fun listSnippets(): List<PromptSnippetRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<PromptSnippetRecord>()
        db.rawQuery(
            """
            SELECT * FROM prompt_snippets
            ORDER BY
                CASE WHEN persona_slug IS NULL THEN 1 ELSE 0 END ASC,
                kind ASC,
                updated_at DESC,
                title COLLATE NOCASE ASC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out.add(c.toSnippetRecord())
            }
        }
        out
    }

    fun listSnippetsForPersona(personaSlug: String): List<PromptSnippetRecord> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<PromptSnippetRecord>()
        db.rawQuery(
            """
            SELECT * FROM prompt_snippets
            WHERE persona_slug IS NULL OR persona_slug = ?
            ORDER BY
                CASE WHEN persona_slug = ? THEN 0 ELSE 1 END ASC,
                kind ASC,
                updated_at DESC,
                title COLLATE NOCASE ASC
            """.trimIndent(),
            arrayOf(personaSlug, personaSlug),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(c.toSnippetRecord())
            }
        }
        out
    }

    fun getSnippetById(snippetId: String): PromptSnippetRecord? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT * FROM prompt_snippets WHERE snippet_id = ? LIMIT 1",
            arrayOf(snippetId),
        ).use { c ->
            if (c.moveToFirst()) c.toSnippetRecord() else null
        }
    }

    fun upsertSnippet(record: PromptSnippetRecord): PromptSnippetRecord = withDbLock {
        val cleanTitle = record.title.trim()
        if (cleanTitle.isEmpty()) {
            throw IllegalArgumentException("Snippet title cannot be blank.")
        }
        val cleanContent = record.content.trim()
        if (cleanContent.isEmpty()) {
            throw IllegalArgumentException("Snippet content cannot be blank.")
        }
        val cleanTrigger = PromptSnippetSlugValidator.normalize(record.triggerSlug, cleanTitle)
        val cleanPersonaSlug = record.personaSlug?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { PersonaSlugValidator.requireValid(it) }
        val now = ConversationStore.nowIso()
        val normalized = record.copy(
            snippetId = record.snippetId.ifBlank { "snip_${UUID.randomUUID().toString().take(8)}" },
            title = cleanTitle,
            triggerSlug = cleanTrigger,
            content = cleanContent,
            personaSlug = cleanPersonaSlug,
            updatedAt = now,
            createdAt = record.createdAt.ifBlank { now },
        )
        val db = dbHelper.writableDatabase
        val values = normalized.toContentValues()
        val updated = db.update("prompt_snippets", values, "snippet_id = ?", arrayOf(normalized.snippetId))
        if (updated == 0) {
            db.insertOrThrow("prompt_snippets", null, values)
        }
        normalized
    }

    fun setSnippetEnabled(snippetId: String, enabled: Boolean): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
            put("updated_at", ConversationStore.nowIso())
        }
        db.update("prompt_snippets", values, "snippet_id = ?", arrayOf(snippetId)) > 0
    }

    fun deleteSnippet(snippetId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("prompt_snippets", "snippet_id = ?", arrayOf(snippetId)) > 0
    }

    private fun PromptSnippetRecord.toContentValues(): ContentValues = ContentValues().apply {
        put("snippet_id", snippetId)
        put("kind", kind.storageKey)
        put("title", title)
        put("trigger_slug", triggerSlug)
        put("content", content)
        put("persona_slug", personaSlug)
        put("enabled", if (enabled) 1 else 0)
        put("updated_at", updatedAt)
        put("created_at", createdAt)
    }

    private fun Cursor.toSnippetRecord(): PromptSnippetRecord = PromptSnippetRecord(
        snippetId = getString(getColumnIndexOrThrow("snippet_id")),
        kind = PromptSnippetKind.fromStorage(getString(getColumnIndexOrThrow("kind"))),
        title = getString(getColumnIndexOrThrow("title")),
        triggerSlug = getString(getColumnIndexOrThrow("trigger_slug")),
        content = getString(getColumnIndexOrThrow("content")),
        personaSlug = getStringOrNull("persona_slug"),
        enabled = getInt(getColumnIndexOrThrow("enabled")) != 0,
        updatedAt = getString(getColumnIndexOrThrow("updated_at")),
        createdAt = getString(getColumnIndexOrThrow("created_at")),
    )

    private fun Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }
}
