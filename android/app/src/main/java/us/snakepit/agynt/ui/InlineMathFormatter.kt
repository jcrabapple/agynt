package us.snakepit.agynt.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import us.snakepit.agynt.theme.AgyntColors

/**
 * Pure-Kotlin offline inline LaTeX math formatter for `$...$` expressions inside
 * Compose [AnnotatedString] text blocks. Keeps inline math fast during streaming
 * with zero WebView overhead while formatting Greek symbols, operators, fractions,
 * roots, superscripts, and subscripts.
 */
internal object InlineMathFormatter {

    private val GREEK_AND_SYMBOLS: Map<String, String> = mapOf(
        // Lowercase Greek
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "sigma" to "σ",
        "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "ϕ",
        "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        // Uppercase Greek
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        // Operators & relations
        "cdot" to "·", "times" to "×", "div" to "÷", "pm" to "±", "mp" to "∓",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥",
        "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡", "sim" to "∼",
        "propto" to "∝", "infty" to "∞", "partial" to "∂", "nabla" to "∇",
        "sum" to "∑", "prod" to "∏", "int" to "∫", "oint" to "∮",
        "forall" to "∀", "exists" to "∃", "in" to "∈", "notin" to "∉",
        "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃", "supseteq" to "⊇",
        "cup" to "∪", "cap" to "∩", "emptyset" to "∅", "varnothing" to "∅",
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←",
        "Rightarrow" to "⇒", "Leftarrow" to "⇐", "leftrightarrow" to "↔",
        "Leftrightarrow" to "⇔", "mapsto" to "↦",
        "ldots" to "…", "cdots" to "⋯", "dots" to "…",
        "degree" to "°", "angle" to "∠", "perp" to "⊥", "parallel" to "∥",
        "neg" to "¬", "land" to "∧", "lor" to "∨",
        "lfloor" to "⌊", "rfloor" to "⌋", "lceil" to "⌈", "rceil" to "⌉",
        "quad" to "  ", "qquad" to "    ",
    )

    private val NAMED_FUNCTIONS: Set<String> = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc", "arcsin", "arccos", "arctan",
        "sinh", "cosh", "tanh", "log", "ln", "exp", "min", "max", "arg",
        "lim", "sup", "inf", "det", "gcd", "mod", "Pr",
    )

    fun AnnotatedString.Builder.appendFormattedInlineMath(
        latex: String,
        colors: AgyntColors,
    ) {
        val baseStyle = SpanStyle(
            fontFamily = FontFamily.Serif,
            color = colors.inlineCodeInk,
            background = colors.inlineCodeBg,
        )
        withStyle(baseStyle) {
            append(" ")
            appendExpression(latex.trim(), colors)
            append(" ")
        }
    }

    private fun AnnotatedString.Builder.appendExpression(
        expr: String,
        colors: AgyntColors,
    ) {
        val len = expr.length
        var i = 0
        while (i < len) {
            val ch = expr[i]
            when {
                ch == '\\' -> {
                    if (i + 1 < len && !expr[i + 1].isLetter()) {
                        val next = expr[i + 1]
                        when (next) {
                            ',', ';', ':' -> append(" ")
                            '!' -> Unit
                            else -> append(next)
                        }
                        i += 2
                    } else {
                        val cmdStart = i + 1
                        var cmdEnd = cmdStart
                        while (cmdEnd < len && expr[cmdEnd].isLetter()) cmdEnd++
                        val cmd = expr.substring(cmdStart, cmdEnd)
                        i = cmdEnd
                        when (cmd) {
                            "frac", "dfrac", "tfrac" -> {
                                val (num, afterNum) = readGroup(expr, i)
                                val (den, afterDen) = readGroup(expr, afterNum)
                                i = afterDen
                                append("(")
                                appendExpression(num, colors)
                                append(" / ")
                                appendExpression(den, colors)
                                append(")")
                            }
                            "sqrt" -> {
                                val (arg, afterArg) = readGroup(expr, i)
                                i = afterArg
                                append("√(")
                                appendExpression(arg, colors)
                                append(")")
                            }
                            "text", "mathrm", "operatorname", "mathbf", "mathsf" -> {
                                val (arg, afterArg) = readGroup(expr, i)
                                i = afterArg
                                withStyle(SpanStyle(fontStyle = FontStyle.Normal)) {
                                    append(arg)
                                }
                            }
                            "left", "right" -> {
                                // Skip sizing command; next delimiter renders directly
                            }
                            in NAMED_FUNCTIONS -> {
                                withStyle(SpanStyle(fontStyle = FontStyle.Normal, color = colors.inkPrimary)) {
                                    append(cmd)
                                }
                            }
                            else -> {
                                val mapped = GREEK_AND_SYMBOLS[cmd]
                                if (mapped != null) {
                                    append(mapped)
                                } else if (cmd.isNotEmpty()) {
                                    append(cmd)
                                }
                            }
                        }
                    }
                }
                ch == '^' -> {
                    val (arg, nextIdx) = readGroup(expr, i + 1)
                    i = nextIdx
                    withStyle(
                        SpanStyle(
                            fontSize = 11.sp,
                            baselineShift = BaselineShift.Superscript,
                            color = colors.signalViolet,
                        ),
                    ) {
                        appendExpression(arg, colors)
                    }
                }
                ch == '_' -> {
                    val (arg, nextIdx) = readGroup(expr, i + 1)
                    i = nextIdx
                    withStyle(
                        SpanStyle(
                            fontSize = 11.sp,
                            baselineShift = BaselineShift.Subscript,
                            color = colors.inkSecondary,
                        ),
                    ) {
                        appendExpression(arg, colors)
                    }
                }
                ch == '{' || ch == '}' -> {
                    i++
                }
                ch.isLetter() -> {
                    val start = i
                    while (i < len && expr[i].isLetter()) i++
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(expr.substring(start, i))
                    }
                }
                else -> {
                    append(ch)
                    i++
                }
            }
        }
    }

    private fun readGroup(expr: String, startIndex: Int): Pair<String, Int> {
        val len = expr.length
        var i = startIndex
        while (i < len && expr[i] == ' ') i++
        if (i >= len) return "" to len
        if (expr[i] == '{') {
            var depth = 0
            val contentStart = i + 1
            while (i < len) {
                when (expr[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return expr.substring(contentStart, i) to (i + 1)
                        }
                    }
                }
                i++
            }
            return expr.substring(contentStart, len) to len
        }
        // Single token (either a backslash command or a single character)
        if (expr[i] == '\\') {
            var end = i + 1
            while (end < len && expr[end].isLetter()) end++
            if (end == i + 1 && end < len) end++
            return expr.substring(i, end) to end
        }
        return expr.substring(i, i + 1) to (i + 1)
    }
}
