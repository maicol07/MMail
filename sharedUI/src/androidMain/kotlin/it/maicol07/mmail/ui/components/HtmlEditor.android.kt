package it.maicol07.mmail.ui.components

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.ViewGroup.LayoutParams
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

// Compose cannot measure views taller than about 262,000 px; longer messages scroll inside the editor.
private val MAX_HEIGHT = 20_000.dp

/** Receives editor events on a WebView thread and forwards them, in order, to the main thread. */
private class EditorBridge(
    private val view: WebView,
    private val onChange: (html: String, text: String) -> Unit,
    private val onSelect: (textBefore: String, formats: List<String>, top: Float, bottom: Float) -> Unit,
    private val onFocus: () -> Unit,
) {
    @JavascriptInterface
    fun change(html: String, text: String) { view.post { onChange(html, text.replace('\u00a0', ' ').trim()) } }

    @JavascriptInterface
    fun select(textBefore: String, formats: String, top: Float, bottom: Float) {
        view.post { onSelect(textBefore, formats.split(' '), top, bottom) }
    }

    @JavascriptInterface
    fun focus() { view.post { onFocus() } }
}

// The page's policy only runs the editor's own script; the edited content is also sanitized.
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun HtmlEditor(
    html: String, onChange: (html: String, text: String) -> Unit, state: HtmlEditorState,
    placeholder: String, images: Boolean, enabled: Boolean, onFocus: () -> Unit, modifier: Modifier,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val caret = remember { BringIntoViewRequester() }
    val changed by rememberUpdatedState(onChange)
    val focused by rememberUpdatedState(onFocus)
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(loaded, enabled) { if (loaded) state.execute("enable", enabled.toString()) }
    AndroidView(
        factory = { context ->
            // Darkening follows the native theme, which must match the surface behind the transparent page.
            val theme = if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light
            WebView(ContextThemeWrapper(context, theme)).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                    setGeolocationEnabled(false)
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    blockNetworkLoads = !images
                    textZoom = (density.fontScale * 100).roundToInt()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    settings.isAlgorithmicDarkeningAllowed = dark
                    setBackgroundColor(Color.TRANSPARENT)
                } else {
                    // Without darkening the message keeps its default dark text, which needs a light page.
                    setBackgroundColor(if (dark) Color.WHITE else Color.TRANSPARENT)
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) { loaded = true }
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                }
                addJavascriptInterface(EditorBridge(
                    this,
                    onChange = { html, text -> changed(html, text) },
                    onSelect = { before, formats, top, bottom ->
                        state.select(before, formats)
                        // The native view is as tall as its content, so the surrounding page has to follow the caret.
                        val area = with(density) { Rect(0f, top.dp.toPx(), 1f, (bottom + 16).dp.toPx()) }
                        scope.launch { caret.bringIntoView(area) }
                    },
                    onFocus = { focused() },
                ), "bridge")
                state.execute = { function, argument ->
                    // A word the keyboard is still composing would be committed later with the format it started with.
                    context.getSystemService(InputMethodManager::class.java).restartInput(this)
                    evaluateJavascript("mmail.$function(${JSONObject.quote(argument)})", null)
                }
                val document = emailEditorDocument(html, placeholder, images, UUID.randomUUID().toString())
                loadDataWithBaseURL("https://email.invalid/", document, "text/html", "utf-8", null)
            }
        },
        modifier = modifier.testTag("html-editor").heightIn(min = 200.dp, max = MAX_HEIGHT).clipToBounds().bringIntoViewRequester(caret),
        onRelease = { view ->
            state.execute = { _, _ -> }
            view.destroy()
        },
    )
}
