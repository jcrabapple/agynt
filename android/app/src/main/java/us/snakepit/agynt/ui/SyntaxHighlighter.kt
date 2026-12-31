package us.snakepit.agynt.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import us.snakepit.agynt.theme.AgyntColors

/**
 * Semantic token categories mapped to WCAG-verified [AgyntColors] accents.
 */
enum class SyntaxTokenKind {
    KEYWORD,
    FUNCTION,
    TYPE,
    STRING,
    NUMBER,
    ANNOTATION,
    COMMENT,
    PROPERTY,
    PLAIN,
}

@Immutable
data class SyntaxTokenPalette(
    val keyword: Color,
    val function: Color,
    val type: Color,
    val string: Color,
    val number: Color,
    val annotation: Color,
    val comment: Color,
    val property: Color,
    val plain: Color,
) {
    fun colorFor(kind: SyntaxTokenKind): Color = when (kind) {
        SyntaxTokenKind.KEYWORD -> keyword
        SyntaxTokenKind.FUNCTION -> function
        SyntaxTokenKind.TYPE -> type
        SyntaxTokenKind.STRING -> string
        SyntaxTokenKind.NUMBER -> number
        SyntaxTokenKind.ANNOTATION -> annotation
        SyntaxTokenKind.COMMENT -> comment
        SyntaxTokenKind.PROPERTY -> property
        SyntaxTokenKind.PLAIN -> plain
    }

    fun allForegroundColors(): List<Color> = listOf(
        keyword,
        function,
        type,
        string,
        number,
        annotation,
        comment,
        property,
        plain,
    )

    companion object {
        fun from(colors: AgyntColors): SyntaxTokenPalette = SyntaxTokenPalette(
            keyword = colors.signalViolet,
            function = colors.signalSky,
            type = colors.signalAmber,
            string = colors.signalEmerald,
            number = colors.signalCrimson,
            annotation = colors.signalAmber,
            comment = colors.inkMuted,
            property = colors.signalSky,
            plain = colors.inkPrimary,
        )
    }
}

/**
 * Pure-Kotlin, O(n) single-pass syntax highlighter designed for smooth
 * streaming code rendering inside Compose [LazyColumn] with zero WebView overhead.
 */
object SyntaxHighlighter {

    enum class Language {
        KOTLIN,
        PYTHON,
        JAVASCRIPT,
        TYPESCRIPT,
        JSON,
        BASH,
        SQL,
        GO,
        HTML,
        PLAIN,
    }

    fun resolveLanguage(rawLanguage: String): Language {
        val norm = rawLanguage.trim().lowercase().substringBefore(' ').substringBefore('{')
        return when (norm) {
            "kt", "kts", "kotlin" -> Language.KOTLIN
            "py", "python", "python3", "py3" -> Language.PYTHON
            "js", "javascript", "jsx", "mjs", "cjs" -> Language.JAVASCRIPT
            "ts", "typescript", "tsx", "mts", "cts" -> Language.TYPESCRIPT
            "json", "jsonc", "jsonl" -> Language.JSON
            "sh", "bash", "shell", "zsh", "fish", "console" -> Language.BASH
            "sql", "sqlite", "postgres", "postgresql", "mysql" -> Language.SQL
            "go", "golang" -> Language.GO
            "html", "htm", "svg", "xml" -> Language.HTML
            else -> Language.PLAIN
        }
    }

    fun highlight(
        code: String,
        language: String,
        colors: AgyntColors,
    ): AnnotatedString {
        if (code.isEmpty()) return AnnotatedString("")
        val resolved = resolveLanguage(language)
        if (resolved == Language.PLAIN) return AnnotatedString(code)
        val palette = SyntaxTokenPalette.from(colors)
        return buildAnnotatedString {
            append(code)
            when (resolved) {
                Language.JSON -> tokenizeJson(code, palette, this)
                Language.HTML -> tokenizeHtml(code, palette, this)
                else -> tokenizeCode(code, resolved, palette, this)
            }
        }
    }

    private fun AnnotatedString.Builder.applyToken(
        start: Int,
        end: Int,
        kind: SyntaxTokenKind,
        palette: SyntaxTokenPalette,
    ) {
        if (end <= start || kind == SyntaxTokenKind.PLAIN) return
        val style = when (kind) {
            SyntaxTokenKind.COMMENT -> SpanStyle(
                color = palette.comment,
                fontStyle = FontStyle.Italic,
            )
            SyntaxTokenKind.KEYWORD -> SpanStyle(
                color = palette.keyword,
                fontWeight = FontWeight.Medium,
            )
            else -> SpanStyle(color = palette.colorFor(kind))
        }
        addStyle(style, start, end)
    }

    private fun tokenizeJson(
        code: String,
        palette: SyntaxTokenPalette,
        builder: AnnotatedString.Builder,
    ) {
        val len = code.length
        var i = 0
        while (i < len) {
            val ch = code[i]
            when {
                ch == '"' -> {
                    val start = i
                    i++
                    while (i < len) {
                        val c = code[i]
                        if (c == '\\' && i + 1 < len) {
                            i += 2
                        } else if (c == '"') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                    // Look ahead past whitespace to determine if this string is a property key
                    var j = i
                    while (j < len && code[j].isWhitespace()) j++
                    val kind = if (j < len && code[j] == ':') {
                        SyntaxTokenKind.PROPERTY
                    } else {
                        SyntaxTokenKind.STRING
                    }
                    builder.applyToken(start, i, kind, palette)
                }
                ch == '/' && i + 1 < len && code[i + 1] == '/' -> {
                    val start = i
                    i = advanceToLineEnd(code, i)
                    builder.applyToken(start, i, SyntaxTokenKind.COMMENT, palette)
                }
                ch == '-' && i + 1 < len && code[i + 1].isDigit() || ch.isDigit() -> {
                    val start = i
                    i = advanceNumber(code, i)
                    builder.applyToken(start, i, SyntaxTokenKind.NUMBER, palette)
                }
                ch.isLetter() -> {
                    val start = i
                    while (i < len && code[i].isLetter()) i++
                    val word = code.substring(start, i)
                    if (word == "true" || word == "false" || word == "null") {
                        builder.applyToken(start, i, SyntaxTokenKind.KEYWORD, palette)
                    }
                }
                else -> i++
            }
        }
    }

    private fun tokenizeHtml(
        code: String,
        palette: SyntaxTokenPalette,
        builder: AnnotatedString.Builder,
    ) {
        val len = code.length
        var i = 0
        while (i < len) {
            if (code.startsWith("<!--", i)) {
                val start = i
                val close = code.indexOf("-->", i + 4)
                i = if (close >= 0) close + 3 else len
                builder.applyToken(start, i, SyntaxTokenKind.COMMENT, palette)
                continue
            }
            if (code[i] == '<') {
                val tagStart = i
                i++
                if (i < len && (code[i] == '/' || code[i] == '!')) i++
                val nameStart = i
                while (i < len && (code[i].isLetterOrDigit() || code[i] == '-' || code[i] == ':' || code[i] == '_')) {
                    i++
                }
                if (i > nameStart) {
                    builder.applyToken(nameStart, i, SyntaxTokenKind.KEYWORD, palette)
                }
                // Parse attributes until '>'
                while (i < len && code[i] != '>') {
                    val c = code[i]
                    when {
                        c == '"' || c == '\'' -> {
                            val strStart = i
                            i = advanceQuoted(code, i, c)
                            builder.applyToken(strStart, i, SyntaxTokenKind.STRING, palette)
                        }
                        c.isLetter() || c == '_' || c == ':' -> {
                            val attrStart = i
                            while (i < len && (code[i].isLetterOrDigit() || code[i] == '-' || code[i] == '_' || code[i] == ':')) {
                                i++
                            }
                            builder.applyToken(attrStart, i, SyntaxTokenKind.PROPERTY, palette)
                        }
                        else -> i++
                    }
                }
                if (i < len && code[i] == '>') i++
                if (i == tagStart) i++
            } else {
                i++
            }
        }
    }

    private fun tokenizeCode(
        code: String,
        lang: Language,
        palette: SyntaxTokenPalette,
        builder: AnnotatedString.Builder,
    ) {
        val len = code.length
        val keywords = keywordsFor(lang)
        val builtins = builtinsFor(lang)
        val caseInsensitiveKeywords = lang == Language.SQL
        val supportsHashComment = lang == Language.PYTHON || lang == Language.BASH
        val supportsSlashComment = lang == Language.KOTLIN || lang == Language.JAVASCRIPT ||
            lang == Language.TYPESCRIPT || lang == Language.GO
        val supportsDashComment = lang == Language.SQL
        val supportsBlockComment = supportsSlashComment || lang == Language.SQL
        val supportsTripleQuotes = lang == Language.KOTLIN || lang == Language.PYTHON
        val supportsBacktickString = lang == Language.JAVASCRIPT || lang == Language.TYPESCRIPT ||
            lang == Language.GO || lang == Language.BASH
        val supportsAnnotations = lang == Language.KOTLIN || lang == Language.PYTHON || lang == Language.TYPESCRIPT

        var i = 0
        while (i < len) {
            val ch = code[i]

            // 1. Comments
            if (supportsSlashComment && ch == '/' && i + 1 < len && code[i + 1] == '/') {
                val start = i
                i = advanceToLineEnd(code, i)
                builder.applyToken(start, i, SyntaxTokenKind.COMMENT, palette)
                continue
            }
            if (supportsDashComment && ch == '-' && i + 1 < len && code[i + 1] == '-') {
                val start = i
                i = advanceToLineEnd(code, i)
                builder.applyToken(start, i, SyntaxTokenKind.COMMENT, palette)
                continue
            }
            if (supportsHashComment && ch == '#') {
                val start = i
                i = advanceToLineEnd(code, i)
                builder.applyToken(start, i, SyntaxTokenKind.COMMENT, palette)
                continue
            }
            if (supportsBlockComment && ch == '/' && i + 1 < len && code[i + 1] == '*') {
                val start = i
                val close = code.indexOf("*/", i + 2)
                i = if (close >= 0) close + 2 else len
                builder.applyToken(start, i, SyntaxTokenKind.COMMENT, palette)
                continue
            }

            // 2. Triple-quoted strings (Kotlin """...""", Python """...""" / '''...''')
            if (supportsTripleQuotes && (ch == '"' || (lang == Language.PYTHON && ch == '\''))) {
                if (i + 2 < len && code[i + 1] == ch && code[i + 2] == ch) {
                    val delim = "$ch$ch$ch"
                    val start = i
                    val close = code.indexOf(delim, i + 3)
                    i = if (close >= 0) close + 3 else len
                    builder.applyToken(start, i, SyntaxTokenKind.STRING, palette)
                    continue
                }
            }

            // 3. Single / double / backtick strings
            if (ch == '"' || ch == '\'' || (supportsBacktickString && ch == '`')) {
                val start = i
                i = if (ch == '`' && lang == Language.GO) {
                    val close = code.indexOf('`', i + 1)
                    if (close >= 0) close + 1 else len
                } else {
                    advanceQuoted(code, i, ch)
                }
                builder.applyToken(start, i, SyntaxTokenKind.STRING, palette)
                continue
            }

            // 4. Bash variables ($VAR, ${VAR}, $1)
            if (lang == Language.BASH && ch == '$' && i + 1 < len) {
                val start = i
                i++
                if (code[i] == '{') {
                    val close = code.indexOf('}', i + 1)
                    i = if (close >= 0) close + 1 else len
                } else if (code[i].isLetterOrDigit() || code[i] == '_' || code[i] in "?@#$*!") {
                    i++
                    while (i < len && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                }
                if (i > start + 1) {
                    builder.applyToken(start, i, SyntaxTokenKind.PROPERTY, palette)
                }
                continue
            }

            // 5. Annotations / decorators (@Composable, @dataclass)
            if (supportsAnnotations && ch == '@' && i + 1 < len && (code[i + 1].isLetter() || code[i + 1] == '_')) {
                val start = i
                i++
                while (i < len && (code[i].isLetterOrDigit() || code[i] == '_' || code[i] == '.')) i++
                builder.applyToken(start, i, SyntaxTokenKind.ANNOTATION, palette)
                continue
            }

            // 6. Numbers (decimal, hex, binary, floats, Kotlin/Go suffixes like 1000L, 0.5f)
            if (ch.isDigit() && (i == 0 || !isIdentPart(code[i - 1]))) {
                val start = i
                i = advanceNumber(code, i)
                builder.applyToken(start, i, SyntaxTokenKind.NUMBER, palette)
                continue
            }

            // 7. Identifiers, keywords, types, functions
            if (isIdentStart(ch)) {
                val start = i
                i++
                while (i < len && isIdentPart(code[i])) i++
                val word = code.substring(start, i)
                val lookup = if (caseInsensitiveKeywords) word.uppercase() else word

                val kind = when {
                    lookup in keywords -> SyntaxTokenKind.KEYWORD
                    lookup in builtins -> SyntaxTokenKind.TYPE
                    // Function call or declaration: identifier followed by '('
                    isFollowedByParen(code, i) -> SyntaxTokenKind.FUNCTION
                    // PascalCase type names in typed languages (Kotlin, TS, Go, JS, Python)
                    lang != Language.BASH && lang != Language.SQL &&
                        word.length >= 2 && word[0].isUpperCase() && word.any { it.isLowerCase() } ->
                        SyntaxTokenKind.TYPE
                    else -> SyntaxTokenKind.PLAIN
                }
                builder.applyToken(start, i, kind, palette)
                continue
            }

            // 8. Bash flags (--flag, -f)
            if (lang == Language.BASH && ch == '-' && i + 1 < len &&
                (i == 0 || code[i - 1].isWhitespace()) &&
                (code[i + 1].isLetter() || code[i + 1] == '-')
            ) {
                val start = i
                i++
                while (i < len && (code[i].isLetterOrDigit() || code[i] == '-' || code[i] == '_')) i++
                builder.applyToken(start, i, SyntaxTokenKind.ANNOTATION, palette)
                continue
            }

            i++
        }
    }

    private fun isIdentStart(ch: Char): Boolean = ch.isLetter() || ch == '_'
    private fun isIdentPart(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'

    private fun isFollowedByParen(code: String, index: Int): Boolean {
        var j = index
        val len = code.length
        while (j < len && (code[j] == ' ' || code[j] == '\t')) j++
        return j < len && code[j] == '('
    }

    private fun advanceToLineEnd(code: String, start: Int): Int {
        var i = start
        val len = code.length
        while (i < len && code[i] != '\n' && code[i] != '\r') i++
        return i
    }

    private fun advanceQuoted(code: String, start: Int, quote: Char): Int {
        val len = code.length
        var i = start + 1
        while (i < len) {
            val c = code[i]
            if (c == '\\' && i + 1 < len) {
                i += 2
            } else if (c == quote) {
                i++
                break
            } else if ((c == '\n' || c == '\r') && quote != '`') {
                break
            } else {
                i++
            }
        }
        return i
    }

    private fun advanceNumber(code: String, start: Int): Int {
        val len = code.length
        var i = start
        if (i < len && code[i] == '-') i++
        if (i + 1 < len && code[i] == '0' && (code[i + 1] == 'x' || code[i + 1] == 'X' || code[i + 1] == 'b' || code[i + 1] == 'B')) {
            i += 2
            while (i < len && (code[i].isDigit() || code[i] in 'a'..'f' || code[i] in 'A'..'F' || code[i] == '_')) i++
        } else {
            while (i < len && (code[i].isDigit() || code[i] == '_')) i++
            if (i + 1 < len && code[i] == '.' && code[i + 1].isDigit()) {
                i++
                while (i < len && (code[i].isDigit() || code[i] == '_')) i++
            }
            if (i < len && (code[i] == 'e' || code[i] == 'E')) {
                var exp = i + 1
                if (exp < len && (code[exp] == '+' || code[exp] == '-')) exp++
                if (exp < len && code[exp].isDigit()) {
                    i = exp
                    while (i < len && (code[i].isDigit() || code[i] == '_')) i++
                }
            }
        }
        // Numeric literal suffixes (e.g. 1000L, 0.5f, 42u, 10UL)
        while (i < len && code[i] in "lLfFdDuU") i++
        return i
    }

    private fun keywordsFor(lang: Language): Set<String> = when (lang) {
        Language.KOTLIN -> KOTLIN_KEYWORDS
        Language.PYTHON -> PYTHON_KEYWORDS
        Language.JAVASCRIPT -> JS_KEYWORDS
        Language.TYPESCRIPT -> TS_KEYWORDS
        Language.BASH -> BASH_KEYWORDS
        Language.SQL -> SQL_KEYWORDS
        Language.GO -> GO_KEYWORDS
        else -> emptySet()
    }

    private fun builtinsFor(lang: Language): Set<String> = when (lang) {
        Language.KOTLIN -> KOTLIN_BUILTINS
        Language.PYTHON -> PYTHON_BUILTINS
        Language.JAVASCRIPT -> JS_BUILTINS
        Language.TYPESCRIPT -> TS_BUILTINS
        Language.GO -> GO_BUILTINS
        Language.SQL -> SQL_BUILTINS
        else -> emptySet()
    }

    private val KOTLIN_KEYWORDS = setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var",
        "if", "else", "when", "for", "while", "do", "return", "break", "continue",
        "try", "catch", "finally", "throw", "in", "is", "as", "by", "this", "super",
        "true", "false", "null", "private", "protected", "public", "internal",
        "open", "override", "abstract", "sealed", "data", "enum", "companion",
        "suspend", "inline", "reified", "const", "lateinit", "vararg", "init",
        "typealias", "operator", "infix", "tailrec", "external", "expect", "actual",
    )

    private val KOTLIN_BUILTINS = setOf(
        "Int", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Char",
        "String", "Unit", "Any", "Nothing", "List", "MutableList", "Map",
        "MutableMap", "Set", "MutableSet", "Pair", "Triple", "Result", "Flow",
    )

    private val PYTHON_KEYWORDS = setOf(
        "def", "class", "return", "if", "elif", "else", "for", "while", "break",
        "continue", "pass", "import", "from", "as", "try", "except", "finally",
        "raise", "with", "yield", "lambda", "and", "or", "not", "in", "is",
        "True", "False", "None", "async", "await", "global", "nonlocal", "del",
        "assert", "match", "case", "self",
    )

    private val PYTHON_BUILTINS = setOf(
        "int", "float", "str", "bool", "list", "dict", "set", "tuple", "bytes",
        "object", "type", "Exception", "ValueError", "TypeError", "KeyError",
    )

    private val JS_KEYWORDS = setOf(
        "function", "const", "let", "var", "if", "else", "for", "while", "do",
        "switch", "case", "default", "break", "continue", "return", "try", "catch",
        "finally", "throw", "new", "class", "extends", "super", "this", "import",
        "export", "from", "async", "await", "yield", "typeof", "instanceof", "in",
        "of", "delete", "void", "true", "false", "null", "undefined", "static",
    )

    private val JS_BUILTINS = setOf(
        "Array", "Object", "String", "Number", "Boolean", "Promise", "Map", "Set",
        "Date", "RegExp", "Error", "JSON", "Math", "console", "window", "document",
    )

    private val TS_KEYWORDS = JS_KEYWORDS + setOf(
        "interface", "type", "enum", "implements", "private", "protected", "public",
        "readonly", "abstract", "as", "is", "keyof", "namespace", "declare", "satisfies",
    )

    private val TS_BUILTINS = JS_BUILTINS + setOf(
        "string", "number", "boolean", "any", "unknown", "never", "Record",
        "Partial", "Required", "Readonly", "Pick", "Omit",
    )

    private val BASH_KEYWORDS = setOf(
        "if", "then", "else", "elif", "fi", "for", "in", "do", "done", "while",
        "until", "case", "esac", "function", "return", "exit", "local", "export",
        "readonly", "unset", "set", "shift", "source", "echo", "printf", "cd",
        "pwd", "ls", "cat", "grep", "sed", "awk", "curl", "git", "mkdir", "rm",
        "cp", "mv", "chmod", "chown", "sudo", "true", "false",
    )

    private val SQL_KEYWORDS = setOf(
        "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET",
        "DELETE", "CREATE", "ALTER", "DROP", "TABLE", "INDEX", "VIEW", "JOIN",
        "INNER", "LEFT", "RIGHT", "FULL", "OUTER", "ON", "AS", "AND", "OR", "NOT",
        "IN", "IS", "NULL", "TRUE", "FALSE", "ORDER", "BY", "GROUP", "HAVING",
        "LIMIT", "OFFSET", "DISTINCT", "UNION", "ALL", "CASE", "WHEN", "THEN",
        "ELSE", "END", "PRIMARY", "KEY", "FOREIGN", "REFERENCES", "DEFAULT",
        "UNIQUE", "CHECK", "CONSTRAINT", "ASC", "DESC", "LIKE", "BETWEEN", "EXISTS",
        "WITH", "RETURNING", "BEGIN", "COMMIT", "ROLLBACK",
    )

    private val SQL_BUILTINS = setOf(
        "INT", "INTEGER", "BIGINT", "SMALLINT", "TEXT", "VARCHAR", "CHAR",
        "BOOLEAN", "BOOL", "FLOAT", "DOUBLE", "REAL", "DECIMAL", "NUMERIC",
        "DATE", "TIME", "TIMESTAMP", "BLOB", "JSON", "JSONB", "UUID",
        "COUNT", "SUM", "AVG", "MIN", "MAX", "COALESCE", "NOW",
    )

    private val GO_KEYWORDS = setOf(
        "package", "import", "func", "var", "const", "type", "struct", "interface",
        "map", "chan", "if", "else", "for", "range", "switch", "case", "default",
        "select", "return", "break", "continue", "goto", "fallthrough", "defer",
        "go", "true", "false", "nil", "iota",
    )

    private val GO_BUILTINS = setOf(
        "string", "bool", "int", "int8", "int16", "int32", "int64",
        "uint", "uint8", "uint16", "uint32", "uint64", "uintptr",
        "byte", "rune", "float32", "float64", "complex64", "complex128",
        "error", "any",
    )
}
