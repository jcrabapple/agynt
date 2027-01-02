package us.snakepit.agynt

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.theme.AgyntShapes
import java.io.File

/**
 * Pure JVM static guard preventing ad-hoc `RoundedCornerShape(...)` literals outside `Shape.kt`
 * and locking `AgyntShapes.materialShapes` to Material 3 Expressive baseline corner radii.
 */
class MaterialShapesStaticGuardTest {

    private fun resolveMainKotlinRoot(): File {
        val candidates = listOf(
            File("src/main/java/us/snakepit/agynt"),
            File("app/src/main/java/us/snakepit/agynt"),
            File("android/app/src/main/java/us/snakepit/agynt"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate main Kotlin source root from working dir: ${File(".").absolutePath}")
    }

    private fun collectTargetFiles(): List<File> {
        val root = resolveMainKotlinRoot()
        val shapeFile = File(root, "theme/Shape.kt").canonicalFile
        val files = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.canonicalFile != shapeFile }
            .sortedBy { it.relativeTo(root).path }
            .toList()
        assertTrue(
            "Expected theme/Shape.kt to exist",
            shapeFile.isFile,
        )
        assertTrue(
            "Expected at least 40 Kotlin files outside Shape.kt to scan, found ${files.size}",
            files.size >= 40,
        )
        return files
    }

    /**
     * Strips Kotlin line and block comments while preserving newlines
     * so reported line numbers match the original source file.
     */
    private fun stripCommentsPreservingLines(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inString = false
        var inTripleString = false
        var inChar = false
        while (i < source.length) {
            val c = source[i]
            val next = if (i + 1 < source.length) source[i + 1] else '\u0000'
            if (inTripleString) {
                if (c == '"' && i + 2 < source.length && source[i + 1] == '"' && source[i + 2] == '"') {
                    out.append("\"\"\"")
                    i += 3
                    inTripleString = false
                } else {
                    out.append(c)
                    i++
                }
            } else if (inString) {
                out.append(c)
                if (c == '\\' && i + 1 < source.length) {
                    out.append(next)
                    i += 2
                } else {
                    if (c == '"') inString = false
                    i++
                }
            } else if (inChar) {
                out.append(c)
                if (c == '\\' && i + 1 < source.length) {
                    out.append(next)
                    i += 2
                } else {
                    if (c == '\'') inChar = false
                    i++
                }
            } else if (c == '/' && next == '/') {
                i += 2
                while (i < source.length && source[i] != '\n') {
                    i++
                }
            } else if (c == '/' && next == '*') {
                i += 2
                var depth = 1
                while (i < source.length && depth > 0) {
                    val cur = source[i]
                    val nxt = if (i + 1 < source.length) source[i + 1] else '\u0000'
                    if (cur == '/' && nxt == '*') {
                        depth++
                        i += 2
                    } else if (cur == '*' && nxt == '/') {
                        depth--
                        i += 2
                    } else {
                        if (cur == '\n') out.append('\n')
                        i++
                    }
                }
            } else if (c == '"' && i + 2 < source.length && source[i + 1] == '"' && source[i + 2] == '"') {
                inTripleString = true
                out.append("\"\"\"")
                i += 3
            } else if (c == '"') {
                inString = true
                out.append(c)
                i++
            } else if (c == '\'') {
                inChar = true
                out.append(c)
                i++
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun lineNumberAt(source: String, index: Int): Int =
        source.substring(0, index).count { it == '\n' } + 1

    @Test
    fun noAdHocRoundedCornerShapeLiteralsOutsideShapeKt() {
        val root = resolveMainKotlinRoot()
        val roundedCornerShapeRegex = Regex("""\bRoundedCornerShape\s*\(""")
        val violations = mutableListOf<String>()

        for (file in collectTargetFiles()) {
            val stripped = stripCommentsPreservingLines(file.readText())
            for (match in roundedCornerShapeRegex.findAll(stripped)) {
                val line = lineNumberAt(stripped, match.range.first)
                val relPath = file.relativeTo(root).path
                violations += "$relPath:$line: Use MaterialTheme.shapes or a centralized token in AgyntShapes instead of RoundedCornerShape(...)"
            }
        }

        assertTrue(
            "Found ad-hoc RoundedCornerShape(...) calls outside theme/Shape.kt:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test
    fun materialShapesAlignWithMaterial3ExpressiveBaselineRadii() {
        val shapes = AgyntShapes.materialShapes
        assertEquals(RoundedCornerShape(4.dp), shapes.extraSmall)
        assertEquals(RoundedCornerShape(8.dp), shapes.small)
        assertEquals(RoundedCornerShape(12.dp), shapes.medium)
        assertEquals(RoundedCornerShape(16.dp), shapes.large)
        assertEquals(RoundedCornerShape(20.dp), shapes.largeIncreased)
        assertEquals(RoundedCornerShape(28.dp), shapes.extraLarge)
    }

    @Test
    fun semanticTokensAndDerivedSplitShapesRemainConsistent() {
        assertEquals(RoundedCornerShape(28.dp), AgyntShapes.dock)
        assertEquals(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), AgyntShapes.sheetTop)
        assertEquals(RoundedCornerShape(24.dp), AgyntShapes.cardExpressive)
        assertEquals(
            RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 0.dp, bottomEnd = 0.dp),
            AgyntShapes.cardExpressiveTop,
        )
        assertEquals(
            RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 8.dp),
            AgyntShapes.userBubble,
        )
        assertEquals(RoundedCornerShape(20.dp), AgyntShapes.cardRow)
        assertEquals(RoundedCornerShape(14.dp), AgyntShapes.compactRow)
        assertEquals(
            RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 0.dp, bottomEnd = 0.dp),
            AgyntShapes.compactRowTop,
        )
        assertEquals(
            RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 14.dp, bottomEnd = 14.dp),
            AgyntShapes.compactRowBottom,
        )
        assertEquals(RoundedCornerShape(12.dp), AgyntShapes.iconBox)
        assertEquals(RoundedCornerShape(999.dp), AgyntShapes.pill)
    }
}
