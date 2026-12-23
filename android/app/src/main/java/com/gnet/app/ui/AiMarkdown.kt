package com.gnet.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Rich Markdown rendering for AI replies (bot parity, in-app):
 *  headings, bold/italic/strike/code, quotes, lists, tables,
 *  code blocks (monospace, with a copy button) and math
 *  ($$..$$ / $..$ / \(..\) / \[..\]) rendered as styled Unicode. */
@Composable
fun AiMarkdown(text: String, color: Color) {
    val mathBg = MaterialTheme.colorScheme.surfaceVariant
    val lines = text.replace("\r\n", "\n").split("\n")
    Column {
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                line.startsWith("```") -> {
                    val lang = line.removePrefix("```").trim()
                        .removePrefix("file:").substringBefore(' ')
                    val body = mutableListOf<String>(); i++
                    while (i < lines.size && !lines[i].startsWith("```")) {
                        body += lines[i]; i++
                    }
                    i++
                    CodeBlock(body.joinToString("\n"), lang, color)
                }
                trimmed.startsWith("$$") || trimmed.startsWith("\\[") -> {
                    val close = if (trimmed.startsWith("$$")) "$$" else "\\]"
                    val openLen = 2
                    val rest = trimmed.drop(openLen)
                    val body = mutableListOf<String>()
                    if (rest.contains(close) &&
                        rest.substringBefore(close).isNotBlank()) {
                        body += rest.substringBefore(close); i++
                    } else {
                        if (rest.isNotBlank()) body += rest
                        i++
                        while (i < lines.size &&
                            !lines[i].contains(close)) {
                            body += lines[i]; i++
                        }
                        if (i < lines.size) {
                            val before = lines[i].substringBefore(close)
                            if (before.isNotBlank()) body += before
                            i++
                        }
                    }
                    MathBlock(body.joinToString("\n"), color)
                }
                line.trimStart().startsWith("|") -> {
                    val rows = mutableListOf<String>()
                    while (i < lines.size &&
                        lines[i].trimStart().startsWith("|")) {
                        val cells = lines[i].trim().trim('|')
                            .split("|").map { it.trim() }
                        if (!cells.all { it.matches(Regex(":?-{2,}:?")) }) {
                            rows += cells.joinToString(" | ")
                        }
                        i++
                    }
                    Surface(
                        shape = CardShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        SelectionContainer {
                            Text(rows.joinToString("\n"),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp, color = color,
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp))
                        }
                    }
                }
                line.trimStart().startsWith(">") -> {
                    val body = mutableListOf<String>()
                    while (i < lines.size &&
                        lines[i].trimStart().startsWith(">")) {
                        body += lines[i].trimStart().removePrefix(">")
                            .trim(); i++
                    }
                    Row(Modifier.padding(vertical = 4.dp)) {
                        Surface(color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 10.dp)) {
                            Text(" ", fontSize = 1.sp)
                        }
                        Text(inlineMd(body.joinToString("\n"), mathBg),
                            style = MaterialTheme.typography.bodyMedium,
                            color = color.copy(alpha = 0.85f))
                    }
                }
                line.startsWith("#") -> {
                    val level = line.takeWhile { it == '#' }.length
                    Text(inlineMd(line.drop(level).trim(), mathBg),
                        style = if (level <= 2)
                            MaterialTheme.typography.titleMedium
                        else MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold, color = color,
                        modifier = Modifier.padding(vertical = 4.dp))
                    i++
                }
                line.isBlank() -> i++
                else -> {
                    val bullet = Regex("^\\s*[-*+]\\s+(.*)").find(line)
                    val numbered = Regex("^\\s*(\\d+)[.)]\\s+(.*)").find(line)
                    val task = Regex("^\\s*[-*]\\s+\\[( |x|X)]\\s+(.*)")
                        .find(line)
                    val prefix: String
                    val content: String
                    when {
                        task != null -> {
                            prefix = if (task.groupValues[1]
                                    .equals("x", true)) "[x] " else "[ ] "
                            content = task.groupValues[2]
                        }
                        bullet != null -> {
                            prefix = "• "; content = bullet.groupValues[1]
                        }
                        numbered != null -> {
                            prefix = "${numbered.groupValues[1]}. "
                            content = numbered.groupValues[2]
                        }
                        else -> { prefix = ""; content = line }
                    }
                    Text(inlineMd(prefix + content, mathBg),
                        style = MaterialTheme.typography.bodyMedium,
                        color = color,
                        modifier = Modifier.padding(vertical = 2.dp))
                    i++
                }
            }
        }
    }
}

/** Fenced code block: language tag + Copy button in a header row. */
@Composable
private fun CodeBlock(code: String, lang: String, color: Color) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(1600); copied = false }
    }
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp,
            MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(lang.ifBlank { "code" },
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1)
                Row(
                    Modifier.clickable {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    }.padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        if (copied) Icons.Outlined.Check
                        else Icons.Outlined.ContentCopy,
                        contentDescription = "Copy code",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (copied) "Copied" else "Copy",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant)
            SelectionContainer {
                Text(code,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp, color = color,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp))
            }
        }
    }
}

/** Display math: centered serif/italic Unicode in a card. */
@Composable
private fun MathBlock(latex: String, color: Color) {
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp,
            MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        SelectionContainer {
            Text(latexToUnicode(latex.trim()),
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontSize = 17.sp, color = color,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp))
        }
    }
}

/** Currency guard: "$5 and $10" is prose, not math. Math content
 *  must hug its delimiters and contain something math-ish. */
internal fun isMathContent(s: String): Boolean {
    if (s.isEmpty() || s.length > 300) return false
    if (s.first().isWhitespace() || s.last().isWhitespace()) return false
    if (s.contains('\n')) return false
    // Pure number / amount: 5, 5.00, 1,000
    if (s.matches(Regex("[\\d,.]+"))) return false
    val hasCommand = s.contains('\\')
    val hasOperator = s.any { it in "^_=<>{}+*/()|±≤≥≠∞√" } ||
        s.contains(" - ") || s.contains(" + ")
    val hasLetter = s.any { it.isLetter() }
    val hasDigit = s.any { it.isDigit() }
    if (!hasCommand && !hasOperator) {
        // Bare variable(s) like $x$ / $xy$ count; prose words don't.
        return s.matches(Regex("[A-Za-z]{1,3}"))
    }
    // "$5 and $10" style: digits + connective words, no real operator
    // beyond what the closing delimiter search swallowed.
    if (!hasCommand && !s.any { it in "^_=<>{}*/()|" } &&
        s.matches(Regex("(?i)[\\d,.]+\\s+(and|to|or|for|per)\\b.*"))) {
        return false
    }
    return hasLetter || hasDigit || hasCommand
}

private val greekAndSymbols = mapOf(
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
    "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
    "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
    "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
    "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ",
    "upsilon" to "υ", "phi" to "φ", "varphi" to "φ", "chi" to "χ",
    "psi" to "ψ", "omega" to "ω",
    "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
    "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
    "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±",
    "mp" to "∓", "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥",
    "neq" to "≠", "ne" to "≠", "approx" to "≈", "equiv" to "≡",
    "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝",
    "infty" to "∞", "sum" to "∑", "prod" to "∏", "int" to "∫",
    "oint" to "∮", "partial" to "∂", "nabla" to "∇",
    "forall" to "∀", "exists" to "∃", "nexists" to "∄",
    "in" to "∈", "notin" to "∉", "subset" to "⊂", "supset" to "⊃",
    "subseteq" to "⊆", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩",
    "emptyset" to "∅", "varnothing" to "∅",
    "rightarrow" to "→", "to" to "→", "leftarrow" to "←",
    "Rightarrow" to "⇒", "Leftarrow" to "⇐",
    "Leftrightarrow" to "⇔", "leftrightarrow" to "↔",
    "mapsto" to "↦", "uparrow" to "↑", "downarrow" to "↓",
    "angle" to "∠", "perp" to "⊥", "parallel" to "∥",
    "degree" to "°", "circ" to "°", "prime" to "′",
    "ldots" to "…", "cdots" to "⋯", "dots" to "…",
    "land" to "∧", "wedge" to "∧", "lor" to "∨", "vee" to "∨",
    "neg" to "¬", "oplus" to "⊕", "otimes" to "⊗",
    "lesssim" to "≲", "gtrsim" to "≳", "ll" to "≪", "gg" to "≫",
    "ast" to "∗", "star" to "⋆", "dagger" to "†",
    "checkmark" to "✓", "infty" to "∞",
)

private val mathFunctions = setOf(
    "sin", "cos", "tan", "sec", "csc", "cot", "sinh", "cosh", "tanh",
    "arcsin", "arccos", "arctan", "log", "ln", "exp", "lim", "max",
    "min", "sup", "inf", "det", "gcd", "lcm", "mod", "arg", "deg",
)

private val superMap: Map<Char, Char> = buildMap {
    "0123456789+-=()".zip("⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾").forEach { (a, b) -> put(a, b) }
    // No superscript q exists; map explicitly so letters don't shift.
    mapOf('a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ',
        'f' to 'ᶠ', 'g' to 'ᵍ', 'h' to 'ʰ', 'i' to 'ⁱ', 'j' to 'ʲ',
        'k' to 'ᵏ', 'l' to 'ˡ', 'm' to 'ᵐ', 'n' to 'ⁿ', 'o' to 'ᵒ',
        'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ', 't' to 'ᵗ', 'u' to 'ᵘ',
        'v' to 'ᵛ', 'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ')
        .forEach { (a, b) -> put(a, b) }
    "ABCDEFGHIJKLMNOPQRSTUVWXYZ".zip("ᴬᴮᶜᴰᴱᶠᴳᴴᴵᴶᴷᴸᴹᴺᴼᴾQᴿˢᵀᵁⱽᵂˣʸᶻ")
        .forEach { (a, b) -> if (a != b) put(a, b) }
    put('*', '*'); put('/', 'ᐟ'); put(' ', ' ')
    put('°', '°'); put('′', '′')
}
private val subMap: Map<Char, Char> = buildMap {
    "0123456789+-=()".zip("₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎").forEach { (a, b) -> put(a, b) }
    mapOf('a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ',
        'k' to 'ₖ', 'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ',
        'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ',
        'v' to 'ᵥ', 'x' to 'ₓ', ' ' to ' ').forEach { (a, b) -> put(a, b) }
}

private fun scripted(content: String, map: Map<Char, Char>,
                     marker: Char): String {
    val t = content.trim()
    if (t.isNotEmpty() && t.all { it in map }) {
        return t.map { map[it] }.joinToString("")
    }
    // Placeholder for the marker: restored by latexToUnicode() so a
    // fallback ^(..) / _(..) is not itself re-scripted by later passes.
    val ph = if (marker == '^') '\uE000' else '\uE001'
    return if (t.length == 1) "$marker$t" else "$ph($t)"
}

/** Convert common LaTeX to readable Unicode. No dependency; unknown
 *  commands degrade to their name, grouping braces are dropped. */
internal fun latexToUnicode(src: String): String =
    convertLatex(src).replace('\uE000', '^').replace('\uE001', '_')

private fun convertLatex(src: String): String {
    var s = src
    // Environments: keep the body, rows separated by newlines.
    s = s.replace(Regex("\\\\begin\\{[^}]+}"), "")
        .replace(Regex("\\\\end\\{[^}]+}"), "")
        .replace("\\\\", "\n")
    // \frac{a}{b} / \dfrac / \tfrac / \binom — innermost first.
    val frac = Regex("\\\\[dt]?frac\\{([^{}]+)}\\{([^{}]+)}")
    repeat(12) {
        val next = frac.replace(s) { m ->
            val a = convertLatex(m.groupValues[1].trim())
            val b = convertLatex(m.groupValues[2].trim())
            val pa = if (a.length > 1 && a.any { it in "+- " }) "($a)" else a
            val pb = if (b.length > 1 && b.any { it in "+- " }) "($b)" else b
            "$pa/$pb"
        }
        if (next == s) return@repeat; s = next
    }
    s = Regex("\\\\binom\\{([^{}]+)}\\{([^{}]+)}").replace(s) { m ->
        "C(${convertLatex(m.groupValues[1].trim())}, " +
            "${convertLatex(m.groupValues[2].trim())})"
    }
    // \sqrt[n]{x} and \sqrt{x}
    s = Regex("\\\\sqrt\\[([^\\]]+)]\\{([^{}]+)}").replace(s) { m ->
        val n = scripted(convertLatex(m.groupValues[1].trim()),
            superMap, '^')
        val x = convertLatex(m.groupValues[2].trim())
        if (x.length == 1) "$n√$x" else "$n√($x)"
    }
    repeat(8) {
        val next = Regex("\\\\sqrt\\{([^{}]+)}").replace(s) { m ->
            val x = convertLatex(m.groupValues[1].trim())
            if (x.length == 1) "√$x" else "√($x)"
        }
        if (next == s) return@repeat; s = next
    }
    // Text-ish wrappers unwrap.
    repeat(8) {
        val next = Regex(
            "\\\\(?:text|mathrm|mathbf|mathit|mathbb|mathcal|operatorname" +
                "|textbf|textit|hat|bar|vec|tilde|dot|overline|underline)" +
                "\\{([^{}]+)}").replace(s) { m ->
            convertLatex(m.groupValues[1])
        }
        if (next == s) return@repeat; s = next
    }
    // Spacing / sizing commands.
    s = s.replace(Regex("\\\\(?:left|right|big|Big|bigg|Bigg)\\b"), "")
        .replace(Regex("\\\\(?:quad|qquad|enspace)"), "  ")
        .replace(Regex("\\\\[,;: ]"), " ")
        .replace("\\!", "")
        .replace("\\{", "{").replace("\\}", "}")
        .replace("\\%", "%").replace("\\$", "$").replace("\\&", "&")
        .replace("\\#", "#").replace("\\_", "_")
    // Named symbols, Greek letters, functions; unknown -> bare name.
    s = Regex("\\\\([A-Za-z]+)").replace(s) { m ->
        val name = m.groupValues[1]
        greekAndSymbols[name] ?: if (name in mathFunctions) name else name
    }
    // Superscripts / subscripts: ^{..}, ^x, _{..}, _x.
    s = Regex("\\^\\{([^{}]+)}").replace(s) { m ->
        scripted(convertLatex(m.groupValues[1]), superMap, '^') }
    s = Regex("_\\{([^{}]+)}").replace(s) { m ->
        scripted(convertLatex(m.groupValues[1]), subMap, '_') }
    s = Regex("\\^([A-Za-z0-9+\\-=()*/°′])").replace(s) { m ->
        scripted(m.groupValues[1], superMap, '^') }
    s = Regex("_([A-Za-z0-9+\\-=()])").replace(s) { m ->
        scripted(m.groupValues[1], subMap, '_') }
    // Remaining grouping braces and alignment markers.
    s = s.replace("{", "").replace("}", "").replace("&", " ")
    return s.replace(Regex("[ \\t]{2,}"), " ").trim()
}

private fun inlineMd(s: String, mathBg: Color): AnnotatedString =
    buildAnnotatedString {
        var rest = s
        val pattern = Regex(
            "`([^`]+)`" +
                "|\\$\\$([^$]+)\\$\\$" +
                "|\\\\\\[([\\s\\S]+?)\\\\]" +
                "|\\\\\\((.+?)\\\\\\)" +
                "|\\$([^$\\n]+)\\$" +
                "|\\*\\*([^*]+)\\*\\*|__([^_]+)__|~~([^~]+)~~" +
                "|\\*([^*]+)\\*|_([^_]+)_" +
                "|\\[([^]]+)]\\((https?://[^)\\s]+)\\)")
        while (true) {
            val m = pattern.find(rest) ?: break
            append(rest.substring(0, m.range.first))
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> withStyle(SpanStyle(
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)) {
                    append(g[1]) }
                // $$..$$ and \[..\] inline in a paragraph: styled math.
                g[2].isNotEmpty() || g[3].isNotEmpty() -> withStyle(
                    SpanStyle(fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic, fontSize = 15.sp,
                        background = mathBg)) {
                    append(convertLatex(g[2].ifEmpty { g[3] }.trim())) }
                g[4].isNotEmpty() -> withStyle(
                    SpanStyle(fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic, fontSize = 15.sp,
                        background = mathBg)) {
                    append(convertLatex(g[4].trim())) }
                g[5].isNotEmpty() -> {
                    if (isMathContent(g[5])) {
                        withStyle(SpanStyle(fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic, fontSize = 15.sp,
                            background = mathBg)) {
                            append(convertLatex(g[5].trim())) }
                    } else {
                        append(m.value) // currency / prose: literal
                    }
                }
                g[6].isNotEmpty() -> withStyle(
                    SpanStyle(fontWeight = FontWeight.Bold)) { append(g[6]) }
                g[7].isNotEmpty() -> withStyle(
                    SpanStyle(fontWeight = FontWeight.Bold)) { append(g[7]) }
                g[8].isNotEmpty() -> withStyle(SpanStyle(
                    textDecoration = TextDecoration.LineThrough)) {
                    append(g[8]) }
                g[9].isNotEmpty() -> withStyle(
                    SpanStyle(fontStyle = FontStyle.Italic)) { append(g[9]) }
                g[10].isNotEmpty() -> withStyle(
                    SpanStyle(fontStyle = FontStyle.Italic)) { append(g[10]) }
                else -> withStyle(SpanStyle(
                    textDecoration = TextDecoration.Underline)) {
                    append(g[11]) }
            }
            rest = rest.substring(m.range.last + 1)
        }
        append(rest)
    }

/** Extract ```file:name blocks (bot parity). */
fun extractAiFileBlocks(md: String): Pair<String, List<Pair<String, String>>> {
    val files = mutableListOf<Pair<String, String>>()
    val text = Regex("```file:([^\\n`]+)\\n([\\s\\S]*?)```").replace(md) { m ->
        if (files.size >= 3) m.value else {
            val name = m.groupValues[1].trim()
            files += name to m.groupValues[2].take(900_000)
            "\n> File attached: `$name`\n"
        }
    }
    return text.trim() to files
}
