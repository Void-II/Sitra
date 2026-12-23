package com.gnet.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Rich Markdown rendering for AI replies (bot parity, in-app):
 *  headings, bold/italic/strike/code, quotes, lists, tables and
 *  code blocks as monospace, math shown as plain LaTeX text. */
@Composable
fun AiMarkdown(text: String, color: Color) {
    val lines = text.replace("\r\n", "\n").split("\n")
    Column {
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("```") -> {
                    val body = mutableListOf<String>(); i++
                    while (i < lines.size && !lines[i].startsWith("```")) {
                        body += lines[i]; i++
                    }
                    i++
                    Surface(
                        shape = CardShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp,
                            MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        SelectionContainer {
                            Text(body.joinToString("\n"),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp, color = color,
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp))
                        }
                    }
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
                        Text(inlineMd(body.joinToString("\n")),
                            style = MaterialTheme.typography.bodyMedium,
                            color = color.copy(alpha = 0.85f))
                    }
                }
                line.startsWith("#") -> {
                    val level = line.takeWhile { it == '#' }.length
                    Text(inlineMd(line.drop(level).trim()),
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
                    Text(inlineMd(prefix + content),
                        style = MaterialTheme.typography.bodyMedium,
                        color = color,
                        modifier = Modifier.padding(vertical = 2.dp))
                    i++
                }
            }
        }
    }
}

private fun inlineMd(s: String): AnnotatedString = buildAnnotatedString {
    var rest = s
    val pattern = Regex(
        "`([^`]+)`|\\*\\*([^*]+)\\*\\*|__([^_]+)__|~~([^~]+)~~|" +
            "\\*([^*]+)\\*|_([^_]+)_|\\[([^]]+)]\\((https?://[^)\\s]+)\\)")
    while (true) {
        val m = pattern.find(rest) ?: break
        append(rest.substring(0, m.range.first))
        when {
            m.groupValues[1].isNotEmpty() -> withStyle(SpanStyle(
                fontFamily = FontFamily.Monospace, fontSize = 13.sp)) {
                append(m.groupValues[1]) }
            m.groupValues[2].isNotEmpty() -> withStyle(
                SpanStyle(fontWeight = FontWeight.Bold)) {
                append(m.groupValues[2]) }
            m.groupValues[3].isNotEmpty() -> withStyle(
                SpanStyle(fontWeight = FontWeight.Bold)) {
                append(m.groupValues[3]) }
            m.groupValues[4].isNotEmpty() -> withStyle(SpanStyle(
                textDecoration = TextDecoration.LineThrough)) {
                append(m.groupValues[4]) }
            m.groupValues[5].isNotEmpty() -> withStyle(
                SpanStyle(fontStyle = FontStyle.Italic)) {
                append(m.groupValues[5]) }
            m.groupValues[6].isNotEmpty() -> withStyle(
                SpanStyle(fontStyle = FontStyle.Italic)) {
                append(m.groupValues[6]) }
            else -> withStyle(SpanStyle(
                textDecoration = TextDecoration.Underline)) {
                append(m.groupValues[7]) }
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
