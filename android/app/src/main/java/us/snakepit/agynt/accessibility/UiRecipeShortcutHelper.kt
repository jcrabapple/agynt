package us.snakepit.agynt.accessibility

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import us.snakepit.agynt.R
import us.snakepit.agynt.RecipeShortcutActivity

/**
 * Creates Android launcher pinned shortcuts for saved UI recipes via
 * [ShortcutManagerCompat], launching [RecipeShortcutActivity] directly
 * without starting an LLM turn.
 */
object UiRecipeShortcutHelper {
    const val ACTION_RUN_UI_RECIPE = "us.snakepit.agynt.action.RUN_UI_RECIPE"
    const val EXTRA_RECIPE_ID = "agynt_ui_recipe_id"

    fun shortcutIdFor(recipeId: String): String {
        val clean = recipeId.trim().replace(Regex("""[^a-zA-Z0-9_-]"""), "_")
        require(clean.isNotBlank()) { "Recipe ID must not be blank." }
        return "ui_recipe_$clean"
    }

    fun buildLaunchIntent(context: Context, recipeId: String): Intent {
        val clean = recipeId.trim()
        require(clean.isNotBlank()) { "Recipe ID must not be blank." }
        return Intent(context, RecipeShortcutActivity::class.java).apply {
            action = ACTION_RUN_UI_RECIPE
            putExtra(EXTRA_RECIPE_ID, clean)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    fun buildShortcutInfo(context: Context, recipe: UiRecipe): ShortcutInfoCompat {
        val shortLabel = recipe.name.trim().ifBlank { "UI Recipe" }.take(25)
        val longLabel = recipe.name.trim().ifBlank { "UI Recipe" }.take(50)
        return ShortcutInfoCompat.Builder(context, shortcutIdFor(recipe.recipeId))
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(buildLaunchIntent(context, recipe.recipeId))
            .build()
    }

    fun isPinningSupported(context: Context): Boolean =
        runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }.getOrDefault(false)

    fun requestPinShortcut(context: Context, recipe: UiRecipe): Boolean {
        if (!isPinningSupported(context)) return false
        return runCatching {
            val info = buildShortcutInfo(context, recipe)
            ShortcutManagerCompat.requestPinShortcut(context, info, null)
        }.getOrDefault(false)
    }
}
