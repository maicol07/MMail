package it.maicol07.mmail.ui.components

import android.net.Uri
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import com.kevinnzou.web.AccompanistWebViewClient
import com.kevinnzou.web.WebContent
import com.kevinnzou.web.WebViewState
import com.kevinnzou.web.WebView as ComposeWebView
import it.maicol07.mmail.data.InlineImage
import it.maicol07.mmail.data.RenderingOptions
import it.maicol07.mmail.resources.Res
import it.maicol07.mmail.resources.error_open_link
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.stringResource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

@Composable
actual fun HtmlMessageBody(
    html: String, modifier: Modifier, options: RenderingOptions, loadInlineImage: suspend (contentId: String) -> InlineImage?, onReady: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val backgroundArgb = colors.surfaceContainerLowest.toArgb()
    val dark = colors.surfaceContainerLowest.luminance() < 0.5f
    val theme = remember(dark, backgroundArgb, colors.onSurface, colors.primary) {
        EmailTheme(
            dark = dark,
            background = colors.surfaceContainerLowest.toCssHex(),
            foreground = colors.onSurface.toCssHex(),
            link = colors.primary.toCssHex(),
        )
    }
    val document = remember(html, options, theme) { emailHtmlDocument(html, options, theme) }
    val uriHandler = LocalUriHandler.current
    val linkError = stringResource(Res.string.error_open_link)
    val textZoom = (LocalDensity.current.fontScale * 100).roundToInt()
    key(html) {
        val contentReady by rememberUpdatedState(onReady)
        val inlineImage by rememberUpdatedState(loadInlineImage)
        val scope = rememberCoroutineScope()
        val content = remember(document) { WebContent.Data(document, baseUrl = EMAIL_BASE_URL, mimeType = "text/html") }
        val state = remember { WebViewState(content) }
        var webView by remember { mutableStateOf<WebView?>(null) }
        SideEffect {
            webView?.let { view ->
                view.setBackgroundColor(backgroundArgb)
                view.applyRenderingOptions(options, textZoom, dark)
                if (state.content != content) {
                    // Navigating replaces the script context without collapsing the native view's layout.
                    view.stopLoading()
                    state.content = content
                }
            }
        }
        val client = remember {
            object : AccompanistWebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            view.requestLayout()
                            contentReady()
                        }
                    })
                }

                // Runs on a WebView background thread, so it can wait for the download.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url
                    if (url.host != Uri.parse(EMAIL_BASE_URL).host || url.path?.startsWith(INLINE_IMAGE_PATH) != true) return null
                    val contentId = url.path.orEmpty().removePrefix(INLINE_IMAGE_PATH)
                    return try {
                        val image = runBlocking { scope.async { inlineImage(contentId) }.await() }
                        image?.let { WebResourceResponse(it.contentType, null, File(it.path).inputStream()) } ?: notFound()
                    } catch (_: CancellationException) {
                        notFound() // The message was closed.
                    } catch (_: IOException) {
                        notFound() // The cache was pruned.
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame && request.hasGesture() && request.url.scheme in listOf("https", "http", "mailto")) {
                        try {
                            uriHandler.openUri(request.url.toString())
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(view.context, linkError, Toast.LENGTH_SHORT).show()
                        }
                    }
                    return true
                }
            }
        }
        // The first native frames can otherwise paint over the message header.
        ComposeWebView(
            state = state, modifier = modifier.clipToBounds(), captureBackPresses = false, client = client,
            onCreated = { view ->
                view.setBackgroundColor(backgroundArgb)
                CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
                view.settings.apply {
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                    setGeolocationEnabled(false)
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                view.applyRenderingOptions(options, textZoom, dark)
                webView = view
            },
            onDispose = { view -> view.stopLoading(); view.destroy() },
        )
    }
}

private fun notFound(): WebResourceResponse =
    WebResourceResponse("text/plain", null, 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

private fun Color.toCssHex(): String = "#%06x".format(Locale.US, toArgb() and 0xFFFFFF)

private fun WebView.applyRenderingOptions(options: RenderingOptions, textZoom: Int, dark: Boolean) {
    settings.apply {
        javaScriptEnabled = options.javaScript
        blockNetworkLoads = !options.images && !options.javaScript && !options.externalStyles
        blockNetworkImage = !options.images
        loadsImagesAutomatically = options.images
        this.textZoom = textZoom
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isAlgorithmicDarkeningAllowed = dark
        }
    }
}
