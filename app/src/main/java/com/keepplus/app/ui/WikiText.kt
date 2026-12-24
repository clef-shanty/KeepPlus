package com.keepplus.app.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import com.keepplus.app.text.RenderedText
import com.keepplus.app.text.WikiLinks

/** Links to notes that do not exist yet are fainter and not underlined. */
private fun linkStyle(exists: Boolean, color: Color) = SpanStyle(
    color = if (exists) color else color.copy(alpha = 0.72f),
    textDecoration = if (exists) TextDecoration.Underline else null,
)

private fun RenderedText.annotate(
    titles: Set<String>,
    color: Color,
    onOpenLink: ((String) -> Unit)?,
): AnnotatedString = buildAnnotatedString {
    append(text)
    for ((start, end, link) in links) {
        val style = linkStyle(WikiLinks.key(link.target) in titles, color)
        if (onOpenLink == null) addStyle(style, start, end)
        else addLink(
            LinkAnnotation.Clickable(link.target, TextLinkStyles(style)) { onOpenLink(link.target) },
            start, end,
        )
    }
}

/** Note text with brackets hidden and links coloured, but not tappable. For previews. */
@Composable
fun wikiPreview(source: String, titles: Set<String>): AnnotatedString {
    val color = linkColor
    return remember(source, titles, color) { WikiLinks.render(source).annotate(titles, color, null) }
}

private data class LinkHighlighter(val titles: Set<String>, val color: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(
        buildAnnotatedString {
            append(text)
            WikiLinks.find(text.text).forEach {
                addStyle(linkStyle(WikiLinks.key(it.target) in titles, color), it.start, it.end)
            }
        },
        OffsetMapping.Identity,
    )
}

/**
 * Reading mode hides the brackets and makes links tappable; a tap anywhere else reports the
 * matching source position through [onEdit]. Editing mode shows the raw text.
 */
@Composable
fun WikiField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    editing: Boolean,
    onEdit: (Int) -> Unit,
    onOpenLink: (String) -> Unit,
    titles: Set<String>,
    description: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    val links = linkColor
    val textStyle = style.copy(color = color)
    if (editing) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.semantics { contentDescription = description },
            textStyle = textStyle,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            visualTransformation = LinkHighlighter(titles, links),
            decorationBox = { field ->
                Box {
                    if (value.text.isEmpty()) Placeholder(placeholder, style)
                    field()
                }
            },
        )
    } else {
        val rendered = remember(value.text) { WikiLinks.render(value.text) }
        val open by rememberUpdatedState(onOpenLink)
        val edit by rememberUpdatedState(onEdit)
        val shown = remember(rendered, titles, links) { rendered.annotate(titles, links) { open(it) } }
        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
        Box(
            modifier.pointerInput(rendered) {
                detectTapGestures { tap ->
                    edit(layout?.let { rendered.toSource(it.getOffsetForPosition(tap)) } ?: value.text.length)
                }
            }
        ) {
            if (value.text.isEmpty()) Placeholder(placeholder, style)
            Text(shown, style = textStyle, onTextLayout = { layout = it })
        }
    }
}

@Composable
fun Placeholder(text: String, style: TextStyle) {
    Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

fun TextFieldValue.replace(start: Int, end: Int, with: String): TextFieldValue =
    TextFieldValue(text.replaceRange(start, end, with), TextRange(start + with.length))
