package it.maicol07.mmail.ui.components

import org.jsoup.Jsoup
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import it.maicol07.mmail.data.RenderingOptions

internal data class EmailTheme(
    val dark: Boolean = false,
    val background: String = "#ffffff",
    val foreground: String = "#202124",
    val link: String = "#1a73e8",
)

private val DARK_COLOR_SCHEMES = setOf("dark", "light dark", "dark light")

internal fun emailHtmlDocument(
    html: String,
    options: RenderingOptions = RenderingOptions(),
    theme: EmailTheme = EmailTheme(),
): String {
    val source = Jsoup.parse(html)
    val darkColorScheme = source.head().selectFirst("meta[name=color-scheme]")?.attr("content")
        ?.trim()?.lowercase()?.replace(Regex("\\s+"), " ")?.takeIf { it in DARK_COLOR_SCHEMES }
    source.body().prependChildren(source.head().select("style,link[rel=stylesheet],script"))
    val safelist = Safelist.relaxed()
        .addTags("style", "font", "center")
        .addAttributes(":all", "style", "class", "id", "dir", "lang", "align", "width", "height", "bgcolor")
        .addAttributes("font", "color", "face", "size")
        .addAttributes("table", "cellpadding", "cellspacing", "border")
        .addAttributes("td", "valign")
    if (options.images) safelist.addProtocols("img", "src", "data")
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
