package `in`.nishantapps.vesper.data.session

import android.annotation.SuppressLint
import android.graphics.Color as AColor
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.collectAsState
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** First-party page explicitly posts token/state/error messages after normal verification. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SessionChallengeHost(modifier: Modifier = Modifier) {
    val stage by VesperSession.stage.collectAsState()
    if (stage != VesperSession.Stage.Running && stage != VesperSession.Stage.Interactive) return
    fun trusted(uri: Uri) = uri.scheme == "https" && uri.host == Uri.parse(VesperSession.ORIGIN).host &&
        uri.port in listOf(-1,443) && uri.userInfo == null
    Box(modifier) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(AColor.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.mediaPlaybackRequiresUserGesture = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            VesperSession.log("webview_page_started expected_origin=" + trusted(Uri.parse(url)))
                        }
                        override fun onPageFinished(view: WebView, url: String) {
                            VesperSession.log("webview_page_finished expected_origin=" + trusted(Uri.parse(url)) +
                                " page_loaded_only=true")
                        }
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val blocked = request.isForMainFrame && !trusted(request.url)
                            if(blocked) VesperSession.onChallengeError("unexpected_origin")
                            return blocked
                        }
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if(request.isForMainFrame) VesperSession.onChallengeError("webview_" + error.errorCode)
                        }
                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                            if(request.isForMainFrame) VesperSession.onChallengeError("page_http_" + response.statusCode)
                        }
                    }
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                        VesperSession.onChallengeError("webview_bridge_unsupported")
                    } else {
                        VesperSession.log("webview_bridge_ready")
                        // Both names use the same protocol on Vesper's own trusted page.
                        for (bridge in listOf("MonoNative", "VesperNative")) {
                            WebViewCompat.addWebMessageListener(this, bridge, setOf(VesperSession.ORIGIN)) { _, message, origin, isMainFrame, _ ->
                                if (isMainFrame && trusted(origin)) {
                                    VesperSession.log("webview_callback received=true bridge=$bridge")
                                    message.data?.let(VesperSession::onBridgeMessage)
                                } else VesperSession.log("webview_callback_ignored untrusted_or_subframe=true")
                            }
                        }
                        VesperSession.log("webview_load method=GET destination=" + VesperSession.CHALLENGE_URL)
                        loadUrl(VesperSession.CHALLENGE_URL)
                    }
                }
            },
            onRelease = { it.stopLoading(); it.destroy() },
        )
    }
}
