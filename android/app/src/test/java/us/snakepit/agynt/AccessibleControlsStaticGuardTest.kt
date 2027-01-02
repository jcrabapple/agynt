package us.snakepit.agynt

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure JVM static guard preventing WCAG 2.2 SC 4.1.2 regressions in Compose UI code.
 *
 * Enforces:
 * 1. Every `.clickable` modifier in the `ui` package and `ShareOverlayActivity.kt` must declare an
 *    explicit `role =` argument (or use a shared primitive from `AgyntAccessibleControls.kt`).
 * 2. Every Material `Switch(` outside `AgyntAccessibleControls.kt` must pass
 *    `onCheckedChange = null` so toggle rows expose a single merged TalkBack focus stop.
 */
class AccessibleControlsStaticGuardTest {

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
        val uiDir = File(root, "ui")
        val uiFiles = uiDir.listFiles { file -> file.isFile && file.extension == "kt" }
            ?.sortedBy { it.name }
            ?: emptyList()
        val shareOverlay = File(root, "ShareOverlayActivity.kt")
        val files = buildList {
            addAll(uiFiles)
            if (shareOverlay.isFile) add(shareOverlay)
        }
        assertTrue(
            "Expected at least 15 UI Kotlin files to scan, found ${files.size}",
            files.size >= 15,
        )
        assertTrue(
            "Expected AgyntAccessibleControls.kt to be present in ui/",
            files.any { it.name == "AgyntAccessibleControls.kt" },
        )
        assertTrue(
            "Expected ShareOverlayActivity.kt to be present",
            files.any { it.name == "ShareOverlayActivity.kt" },
        )
        return files
    }

    /**
     * Strips Kotlin line and block comments while preserving
     * newlines so reported line numbers match the original source file.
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

    private fun extractBalancedParenContent(source: String, openParenIndex: Int): String? {
        if (openParenIndex >= source.length || source[openParenIndex] != '(') return null
        var depth = 0
        var i = openParenIndex
        var inString = false
        var inChar = false
        while (i < source.length) {
            val c = source[i]
            if (inString) {
                if (c == '\\' && i + 1 < source.length) {
                    i += 2
                    continue
                }
                if (c == '"') inString = false
            } else if (inChar) {
                if (c == '\\' && i + 1 < source.length) {
                    i += 2
                    continue
                }
                if (c == '\'') inChar = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '\'' -> inChar = true
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0) {
                            return source.substring(openParenIndex + 1, i)
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    private fun lineNumberAt(source: String, index: Int): Int =
        source.substring(0, index).count { it == '\n' } + 1

    @Test
    fun allClickableModifiersSpecifyExplicitRole() {
        val clickableRegex = Regex("""\.clickable\b""")
        val roleArgRegex = Regex("""\brole\s*=""")
        val violations = mutableListOf<String>()

        for (file in collectTargetFiles()) {
            val stripped = stripCommentsPreservingLines(file.readText())
            for (match in clickableRegex.findAll(stripped)) {
                val lineStart = stripped.lastIndexOf('\n', match.range.first).let { if (it < 0) 0 else it + 1 }
                if (stripped.substring(lineStart, match.range.first).trimStart().startsWith("import ")) {
                    continue
                }
                var idx = match.range.last + 1
                while (idx < stripped.length && stripped[idx].isWhitespace()) idx++
                val line = lineNumberAt(stripped, match.range.first)
                if (idx >= stripped.length || stripped[idx] != '(') {
                    violations += "${file.name}:$line: .clickable used without parameter list / explicit `role =`"
                    continue
                }
                val args = extractBalancedParenContent(stripped, idx)
                if (args == null || !roleArgRegex.containsMatchIn(args)) {
                    violations += "${file.name}:$line: .clickable(...) missing explicit `role =`"
                }
            }
        }

        assertTrue(
            "Found unannotated .clickable modifiers (WCAG 2.2 SC 4.1.2):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun allSwitchesOutsideSharedPrimitivesUseMergedToggleableSemantics() {
        val switchRegex = Regex("""(?<![A-Za-z0-9_.])Switch\s*\(""")
        val nullOnCheckedRegex = Regex("""\bonCheckedChange\s*=\s*null\b""")
        val violations = mutableListOf<String>()

        for (file in collectTargetFiles()) {
            if (file.name == "AgyntAccessibleControls.kt") continue
            val stripped = stripCommentsPreservingLines(file.readText())
            for (match in switchRegex.findAll(stripped)) {
                val openParenIndex = stripped.indexOf('(', match.range.first)
                val line = lineNumberAt(stripped, match.range.first)
                val args = extractBalancedParenContent(stripped, openParenIndex)
                if (args == null || !nullOnCheckedRegex.containsMatchIn(args)) {
                    violations += "${file.name}:$line: Switch(...) outside AgyntAccessibleControls.kt must pass `onCheckedChange = null` (use AgyntToggleRow or AgyntSplitToggleRow)"
                }
            }
        }

        assertTrue(
            "Found unmerged Switch controls outside AgyntAccessibleControls.kt (WCAG 2.2 SC 4.1.2):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun findTouchTargetViolations(fileName: String, source: String): List<String> {
        val stripped = stripCommentsPreservingLines(source)
        val violations = mutableListOf<String>()

        // 1. Disallow minHeight/minWidth/minSize/chipMinTouchHeight = Dp.Unspecified or < 48.dp
        //    on shared accessible primitives.
        val primitiveCallRegex = Regex(
            """(?<![A-Za-z0-9_.])(Agynt(?:ToggleRow|CheckboxRow|SplitToggleRow|SelectableTab|ActionRow|ActionChip|RadioRow|SelectableChipRow)|Accessible(?:PillTarget|IconButton|RowTarget))\s*\(""",
        )
        val touchParamRegex = Regex(
            """\b(minHeight|minWidth|minSize|chipMinTouchHeight)\s*=\s*([^,\)\n]+)""",
        )
        val dpLiteralRegex = Regex("""(\d+(?:\.\d+)?)\s*\.dp\b""")

        for (match in primitiveCallRegex.findAll(stripped)) {
            val lineStart = stripped.lastIndexOf('\n', match.range.first).let { if (it < 0) 0 else it + 1 }
            val linePrefix = stripped.substring(lineStart, match.range.first).trimStart()
            if (linePrefix.startsWith("fun ") || linePrefix.startsWith("import ")) continue

            val openParenIndex = stripped.indexOf('(', match.range.first)
            val args = extractBalancedParenContent(stripped, openParenIndex) ?: continue
            val primitiveName = match.groupValues[1]

            for (paramMatch in touchParamRegex.findAll(args)) {
                val paramName = paramMatch.groupValues[1]
                val rawValue = paramMatch.groupValues[2].trim()
                val violationLine = lineNumberAt(stripped, openParenIndex + 1 + paramMatch.range.first)
                if (rawValue.contains("Dp.Unspecified")) {
                    violations += "$fileName:$violationLine: $primitiveName passes `$paramName = $rawValue` (must be >= 48.dp)"
                } else {
                    val dpMatch = dpLiteralRegex.find(rawValue)
                    val dpValue = dpMatch?.groupValues?.get(1)?.toDoubleOrNull()
                    if (dpValue != null && dpValue < 48.0) {
                        violations += "$fileName:$violationLine: $primitiveName passes `$paramName = $rawValue` (must be >= 48.dp)"
                    }
                }
            }
        }

        // 2. Disallow IconButton modifiers shrinking below 48.dp via .size/.width/.height/.requiredSize/.defaultMinSize.
        val iconButtonRegex = Regex("""(?<![A-Za-z0-9_.])IconButton\s*\(""")
        val sizeModifierRegex = Regex(
            """\.(size|width|height|requiredSize|requiredWidth|requiredHeight|defaultMinSize)\s*\(([^)]+)\)""",
        )
        for (match in iconButtonRegex.findAll(stripped)) {
            val lineStart = stripped.lastIndexOf('\n', match.range.first).let { if (it < 0) 0 else it + 1 }
            val linePrefix = stripped.substring(lineStart, match.range.first).trimStart()
            if (linePrefix.startsWith("fun ") || linePrefix.startsWith("import ")) continue

            val openParenIndex = stripped.indexOf('(', match.range.first)
            val args = extractBalancedParenContent(stripped, openParenIndex) ?: continue
            for (sizeMatch in sizeModifierRegex.findAll(args)) {
                val dpValues = dpLiteralRegex.findAll(sizeMatch.groupValues[2])
                    .mapNotNull { it.groupValues[1].toDoubleOrNull() }
                    .toList()
                if (dpValues.any { it < 48.0 }) {
                    val violationLine = lineNumberAt(stripped, openParenIndex + 1 + sizeMatch.range.first)
                    violations += "$fileName:$violationLine: IconButton shrinks touch target via `${sizeMatch.value}` (must be >= 48.dp)"
                }
            }
        }

        // 3. Disallow Material Button/TextButton/OutlinedButton shrinking height below 48.dp.
        val materialButtonRegex = Regex("""(?<![A-Za-z0-9_.])(TextButton|OutlinedButton|Button)\s*\(""")
        val buttonHeightModifierRegex = Regex(
            """\.(size|height|requiredSize|requiredHeight|defaultMinSize)\s*\(([^)]+)\)""",
        )
        for (match in materialButtonRegex.findAll(stripped)) {
            val lineStart = stripped.lastIndexOf('\n', match.range.first).let { if (it < 0) 0 else it + 1 }
            val linePrefix = stripped.substring(lineStart, match.range.first).trimStart()
            if (linePrefix.startsWith("fun ") || linePrefix.startsWith("import ")) continue

            val openParenIndex = stripped.indexOf('(', match.range.first)
            val args = extractBalancedParenContent(stripped, openParenIndex) ?: continue
            val buttonName = match.groupValues[1]
            for (sizeMatch in buttonHeightModifierRegex.findAll(args)) {
                val dpValues = dpLiteralRegex.findAll(sizeMatch.groupValues[2])
                    .mapNotNull { it.groupValues[1].toDoubleOrNull() }
                    .toList()
                if (dpValues.any { it < 48.0 }) {
                    val violationLine = lineNumberAt(stripped, openParenIndex + 1 + sizeMatch.range.first)
                    violations += "$fileName:$violationLine: $buttonName shrinks touch target via `${sizeMatch.value}` (must be >= 48.dp)"
                }
            }
        }

        return violations
    }

    @Test
    fun noUiControlsShrinkTouchTargetsBelow48Dp() {
        val violations = mutableListOf<String>()
        for (file in collectTargetFiles()) {
            violations += findTouchTargetViolations(file.name, file.readText())
        }

        assertTrue(
            "Found touch target overrides below 48.dp (DESIGN.md / WCAG 2.2 SC 2.5.8):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun touchTargetStaticGuardRejectsReintroducedOverrides() {
        val badSample = """
            @Composable
            fun Sample() {
                AgyntActionChip(
                    onClick = {},
                    minHeight = Dp.Unspecified,
                ) {}
                AgyntActionRow(
                    onClick = {},
                    minHeight = 38.dp,
                ) {}
                AgyntSelectableTab(
                    selected = true,
                    onClick = {},
                    minHeight = androidx.compose.ui.unit.Dp.Unspecified,
                ) {}
                IconButton(
                    onClick = {},
                    modifier = Modifier.size(36.dp),
                ) {}
                TextButton(
                    onClick = {},
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 36.dp),
                ) {}
            }
        """.trimIndent()

        val violations = findTouchTargetViolations("Sample.kt", badSample)
        assertTrue(
            "Expected 5 touch target violations in synthetic sample, found ${violations.size}: $violations",
            violations.size == 5,
        )
    }
}
