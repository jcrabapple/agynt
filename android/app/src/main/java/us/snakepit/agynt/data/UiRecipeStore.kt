package us.snakepit.agynt.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeParameter
import us.snakepit.agynt.accessibility.UiRecipeSanitizer
import us.snakepit.agynt.accessibility.UiRecipeStep
import java.util.UUID

class UiRecipeStore(private val dbHelper: AgyntDbHelper) {
    private val lock = Any()

    private inline fun <T> withDbLock(block: () -> T): T = dbHelper.withSharedLock { synchronized(lock, block) }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun listRecipes(): List<UiRecipe> = withDbLock {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<UiRecipe>()
        db.rawQuery(
            """
            SELECT recipe_id, name, target_package, target_app_label, steps_json, parameters_json, created_at, updated_at
            FROM ui_recipes
            ORDER BY updated_at DESC, name COLLATE NOCASE ASC
            """.trimIndent(),
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readRow(c))
            }
        }
        out
    }

    fun getRecipe(recipeId: String): UiRecipe? = withDbLock {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT recipe_id, name, target_package, target_app_label, steps_json, parameters_json, created_at, updated_at
            FROM ui_recipes
            WHERE recipe_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(recipeId.trim()),
        ).use { c ->
            if (!c.moveToFirst()) null else readRow(c)
        }
    }

    fun findRecipeByIdOrName(idOrName: String): UiRecipe? = withDbLock {
        val query = idOrName.trim()
        if (query.isEmpty()) return@withDbLock null
        val byId = getRecipe(query)
        if (byId != null) return@withDbLock byId
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT recipe_id, name, target_package, target_app_label, steps_json, parameters_json, created_at, updated_at
            FROM ui_recipes
            WHERE LOWER(name) = LOWER(?)
            LIMIT 1
            """.trimIndent(),
            arrayOf(query),
        ).use { c ->
            if (!c.moveToFirst()) null else readRow(c)
        }
    }

    fun upsertRecipe(recipe: UiRecipe): UiRecipe = withDbLock {
        val now = ConversationStore.nowIso()
        val withId = recipe.copy(
            recipeId = recipe.recipeId.trim().ifBlank { "rcp_${UUID.randomUUID().toString().take(8)}" },
            createdAt = recipe.createdAt.ifBlank { now },
            updatedAt = now,
        )
        // Defense-in-depth: always sanitize secrets & passwords before SQLite write.
        val sanitized = UiRecipeSanitizer.sanitize(withId)
        val stepsJson = json.encodeToString(ListSerializer(UiRecipeStep.serializer()), sanitized.steps)
        val paramsJson = json.encodeToString(ListSerializer(UiRecipeParameter.serializer()), sanitized.parameters)

        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("recipe_id", sanitized.recipeId)
            put("name", sanitized.name)
            put("target_package", sanitized.targetPackage)
            put("target_app_label", sanitized.targetAppLabel)
            put("steps_json", stepsJson)
            put("parameters_json", paramsJson)
            put("created_at", sanitized.createdAt)
            put("updated_at", sanitized.updatedAt)
        }
        db.insertWithOnConflict("ui_recipes", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        sanitized
    }

    fun deleteRecipe(recipeId: String): Boolean = withDbLock {
        val db = dbHelper.writableDatabase
        db.delete("ui_recipes", "recipe_id = ?", arrayOf(recipeId.trim())) > 0
    }

    private fun readRow(c: android.database.Cursor): UiRecipe {
        val steps = runCatching {
            json.decodeFromString(ListSerializer(UiRecipeStep.serializer()), c.getString(4))
        }.getOrDefault(emptyList())
        val params = runCatching {
            json.decodeFromString(ListSerializer(UiRecipeParameter.serializer()), c.getString(5))
        }.getOrDefault(emptyList())
        return UiRecipe(
            recipeId = c.getString(0),
            name = c.getString(1),
            targetPackage = c.getString(2),
            targetAppLabel = c.getString(3),
            steps = steps,
            parameters = params,
            createdAt = c.getString(6),
            updatedAt = c.getString(7),
        )
    }
}
