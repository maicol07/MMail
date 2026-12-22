package it.maicol07.mmail.ui.components

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import it.maicol07.mmail.data.RenderingOptions

internal data class EmailTheme(
    val dark: Boolean = false,
    val background: String = "#ffffff",
    val foreground: String = "#202124",
    val link: String = "#1a73e8",
)

internal const val EMAIL_BASE_URL = "https://email.invalid/"
/** Path under [EMAIL_BASE_URL] that stands for `cid:` URLs, which the WebView would treat as mixed content. */
internal const val INLINE_IMAGE_PATH = "/cid/"

private val DARK_COLOR_SCHEMES = setOf("dark", "light dark", "dark light")

private fun emailSafelist(): Safelist = Safelist.relaxed()
    .addTags("style", "font", "center")
    .addAttributes(":all", "style", "class", "id", "dir", "lang", "align", "width", "height", "bgcolor")
    .addAttributes("font", "color", "face", "size")
    .addAttributes("table", "cellpadding", "cellspacing", "border")
    .addAttributes("td", "valign")

/** Removes active content from [html] without changing its layout; images stay referenced even when they are not shown. */
internal fun cleanEmail(html: String): Document {
    val source = Jsoup.parse(html)
    source.body().prependChildren(source.head().select("style"))
    val document = Cleaner(emailSafelist().addProtocols("img", "src", "data", "cid").addProtocols("a", "href", "tel")).clean(source)
    source.body().attributes().filter { it.key in setOf("style", "class", "dir", "lang", "bgcolor") }
        .forEach { document.body().attr(it.key, it.value) }
    document.outputSettings().prettyPrint(false)
    return document
}

/**
 * The page behind [HtmlEditor]. Only the script carrying [nonce] runs, so edited content stays inert.
 * Colors are left to the WebView: Chromium can copy computed styles into the message while editing.
 */
internal fun emailEditorDocument(html: String, placeholder: String, images: Boolean, nonce: String): String = """
<!DOCTYPE html><html><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$nonce'; img-src ${if (images) "https: data:" else "'none'"}; form-action 'none'; base-uri 'none'">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{margin:0;font-family:sans-serif;overflow-wrap:anywhere}#editor{min-height:200px;padding:16px;outline:none}#editor:empty::before{content:attr(data-placeholder);opacity:.6}img{max-width:100%}</style>
</head><body><div id="editor" contenteditable="true" role="textbox" aria-multiline="true" aria-label="${Entities.escape(placeholder)}" data-placeholder="${Entities.escape(placeholder)}">${cleanEmail(html).body().html()}</div>
<script nonce="$nonce">$EDITOR_SCRIPT</script></body></html>
""".trim()

private const val EDITOR_SCRIPT = """
const mmail = (() => {
  const editor = document.getElementById('editor');
  let range = null;
  document.execCommand('defaultParagraphSeparator', false, 'div');
  // ponytail: sends the whole document on every edit; send changes only if very long quotes make typing slow.
  const changed = () => {
    if (editor.innerHTML === '<br>') editor.innerHTML = '';
    bridge.change(editor.innerHTML, editor.innerText);
  };
  const caretBox = () => {
    const box = range.getBoundingClientRect();
    if (box.height) return box;
    // An empty line has no text to measure.
    const node = range.startContainer;
    const target = node.nodeType === 1 ? node.childNodes[range.startOffset] || node : node;
    return (target.nodeType === 1 ? target : target.parentElement).getBoundingClientRect();
  };
  const selected = () => {
    const selection = getSelection();
    if (!selection.rangeCount || !editor.contains(selection.anchorNode)) return;
    range = selection.getRangeAt(0).cloneRange();
    const node = selection.anchorNode, end = selection.anchorOffset;
    const before = selection.isCollapsed && node.nodeType === 3 ? node.data.slice(Math.max(0, end - 100), end) : '';
    const formats = ['bold', 'italic', 'underline', 'insertUnorderedList', 'insertOrderedList'].filter(it => document.queryCommandState(it));
    const box = caretBox();
    bridge.select(before, formats.join(' '), box.top, box.bottom);
  };
  const restore = () => { const selection = getSelection(); selection.removeAllRanges(); selection.addRange(range); };
  const run = (command, value) => {
    // Changing the selection resets the formats toggled for the next typed text, so an editor in use keeps its own.
    if (document.activeElement !== editor) { editor.focus(); if (range) restore(); }
    document.execCommand(command, false, value);
    selected();
  };
  editor.addEventListener('input', () => { changed(); selected(); });
  editor.addEventListener('focus', () => bridge.focus());
  document.addEventListener('selectionchange', selected);
  return {
    format: command => run(command),
    link: url => {
      if (range && !range.collapsed) return run('createLink', url);
      const link = document.createElement('a');
      link.href = url;
      link.textContent = url;
      run('insertHTML', link.outerHTML + '&nbsp;');
    },
    mention: name => {
      if (!range || range.startContainer.nodeType !== 3) return;
      const token = /\S*$/.exec(range.startContainer.data.slice(0, range.startOffset))[0].replace(/^\(+/, '');
      range.setStart(range.startContainer, range.startOffset - token.length);
      restore();
      run('insertText', '@' + name + ' ');
    },
    enable: value => { editor.contentEditable = value; },
  };
})();
"""

internal fun emailHtmlDocument(
    html: String,
    options: RenderingOptions = RenderingOptions(),
    theme: EmailTheme = EmailTheme(),
): String {
    val source = Jsoup.parse(html)
    val darkColorScheme = source.head().selectFirst("meta[name=color-scheme]")?.attr("content")
        ?.trim()?.lowercase()?.replace(Regex("\\s+"), " ")?.takeIf { it in DARK_COLOR_SCHEMES }
    source.body().prependChildren(source.head().select("style,link[rel=stylesheet],script"))
    val safelist = emailSafelist()
    if (options.images) {
        safelist.addProtocols("img", "src", "data")
        source.select("img[src^=cid:]").forEach { it.attr("src", EMAIL_BASE_URL.dropLast(1) + INLINE_IMAGE_PATH + it.attr("src").trim().drop("cid:".length)) }
    }
    if (options.externalStyles) {
        safelist.addTags("link").addAttributes("link", "rel", "href", "type", "media")
            .addProtocols("link", "href", "https")
    }
    if (options.javaScript) {
        safelist.addTags("script").addAttributes("script", "src", "type", "defer", "async")
            .addProtocols("script", "src", "https")
        val events = source.allElements.flatMap { it.attributes().asList() }.map { it.key }
            .filter { it.startsWith("on", ignoreCase = true) }.distinct()
        if (events.isNotEmpty()) safelist.addAttributes(":all", *events.toTypedArray())
    }
    val document = Cleaner(safelist).clean(source)
    // Cleaner drops root attributes, which email templates can need for contrast and layout.
    for (tag in listOf("html", "body")) {
        for (attribute in source.selectFirst(tag)!!.attributes()) {
            if (attribute.key in listOf("style", "class", "id", "dir", "lang", "bgcolor") ||
                (options.javaScript && attribute.key.startsWith("on", ignoreCase = true))) {
                document.selectFirst(tag)!!.attr(attribute.key, attribute.value)
            }
        }
    }
    val styles = if (options.externalStyles) "'unsafe-inline' https:" else "'unsafe-inline'"
    val scripts = if (options.javaScript) "'unsafe-inline' https:" else "'none'"
    val images = if (options.images) "https: data:" else "'none'"
    val fonts = if (options.externalStyles) "https: data:" else "'none'"
    val connections = if (options.javaScript) "https:" else "'none'"
    document.head().appendElement("meta").attr("http-equiv", "Content-Security-Policy")
        .attr("content", "default-src 'none'; style-src $styles; script-src $scripts; img-src $images; font-src $fonts; connect-src $connections; form-action 'none'; base-uri 'none'")
    document.head().appendElement("meta").attr("name", "viewport").attr("content", "width=device-width, initial-scale=1")
    if (theme.dark && darkColorScheme != null) {
        document.head().appendElement("meta").attr("name", "color-scheme").attr("content", darkColorScheme)
    }
    // Omit color-scheme in dark mode unless the email declares dark support, so WebView algorithmic darkening can adapt light-only templates.
    val schemeRule = if (theme.dark) "" else "color-scheme:light;"
    document.head().appendElement("style").text(
        "html{${schemeRule}background:${theme.background};color:${theme.foreground}}body{margin:0;padding:8px;font:16px sans-serif;overflow-wrap:anywhere}a{color:${theme.link}}img{max-width:100%;height:auto}",
    )
    return document.outerHtml()
}
