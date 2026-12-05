package com.pebblepile.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import org.commonmark.node.*
import org.commonmark.parser.Parser
import java.net.URI

private val markdownParser = Parser.builder().build()
/** Only deliberate taps on web links open another application. HTML, images and math stay local. */
internal fun noteMarkdown(source: String, palette: PebblePalette = dayPalette): AnnotatedString {
    val emphasis = SpanStyle(color = palette.Moss, fontWeight = FontWeight.Medium)
    val codeStyle = SpanStyle(background = palette.SurfaceMuted)
    val linkStyle = TextLinkStyles(style = SpanStyle(color = palette.Focus, textDecoration = TextDecoration.Underline))
    val output = AnnotatedString.Builder()
    val numbering = mutableMapOf<OrderedList, Int>()
    var breaks = 0

    fun startContent() {
        if (output.length > 0 && breaks > 0) output.append("\n".repeat(breaks))
        breaks = 0
    }

    var deepNesting = false
    fun render(node: Node, depth: Int) {
        if (depth > 64) {
            deepNesting = true
            return
        }
        when (node) {
            is Text -> { startContent(); output.append(node.literal) }
            is Code -> { startContent(); output.pushStyle(codeStyle); output.append(node.literal); output.pop() }
            is SoftLineBreak, is HardLineBreak -> { startContent(); output.append('\n') }
            is HtmlInline -> { startContent(); output.append(node.literal) }
            is HtmlBlock -> { startContent(); output.append(node.literal.trimEnd('\n')); breaks = 2 }
            is FencedCodeBlock, is IndentedCodeBlock -> {
                startContent()
                output.pushStyle(codeStyle)
                val text = if (node is FencedCodeBlock) node.literal else (node as IndentedCodeBlock).literal
                output.append(text.removeSuffix("\n"))
                output.pop()
                breaks = 2
            }
            is ThematicBreak -> { startContent(); output.append("────"); breaks = 2 }
            else -> {
                when (node) {
                    is BlockQuote -> { startContent(); output.append("│ ") }
                    is ListItem -> {
                        startContent()
                        var ancestor = node.parent?.parent
                        while (ancestor != null) {
                            if (ancestor is ListItem) output.append("  ")
                            ancestor = ancestor.parent
                        }
                        val list = node.parent
                        if (list is OrderedList) {
                            val number = numbering[list] ?: list.markerStartNumber
                            output.append("$number. ")
                            numbering[list] = number + 1
                        } else output.append("• ")
                    }
                    is Heading, is Paragraph -> startContent()
                }
                val contentStart = output.length
                var child = node.firstChild
                while (child != null) {
                    render(child, depth + 1)
                    child = child.next
                }
                if (output.length > contentStart) {
                    when (node) {
                        is StrongEmphasis, is Emphasis -> output.addStyle(emphasis, contentStart, output.length)
                        is Heading -> output.addStyle(SpanStyle(fontWeight = FontWeight.Medium,
                            fontSize = when (node.level) { 1 -> 1.4.em; 2 -> 1.25.em; else -> 1.1.em }), contentStart, output.length)
                        is Link -> {
                            val url = runCatching { URI(node.destination) }.getOrNull()
                            if (url?.scheme?.lowercase() in setOf("http", "https") && !url?.host.isNullOrEmpty()) {
                                output.addLink(LinkAnnotation.Url(node.destination, linkStyle), contentStart, output.length)
                            }
                        }
                    }
                }
                when (node) {
                    is Paragraph, is Heading, is BlockQuote, is ListBlock -> breaks = 2
                    is ListItem -> breaks = 1
                }
            }
        }
    }
    render(markdownParser.parse(source), 0)
    return if (deepNesting || output.length == 0) AnnotatedString(source) else output.toAnnotatedString()
}

@Composable
internal fun NoteMarkdown(source: String, onLinkUnavailable: () -> Unit) {
    val palette = PebbleVisuals
    val rendered = remember(source, palette) { noteMarkdown(source, palette) }
    val handler = LocalUriHandler.current
    val external = LocalExternalLaunch.current
    val linkHandler = remember(handler, external, onLinkUnavailable) {
        object : UriHandler {
            override fun openUri(uri: String) {
                try {
                    external.launch { handler.openUri(uri) }
                } catch (_: IllegalArgumentException) {
                    onLinkUnavailable()
                }
            }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides linkHandler) {
        PebbleText(rendered, style = MaterialTheme.typography.bodyLarge)
    }
}
