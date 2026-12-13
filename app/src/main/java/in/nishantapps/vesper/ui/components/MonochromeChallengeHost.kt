package `in`.nishantapps.vesper.ui.components

import `in`.nishantapps.vesper.data.monochrome.MONOCHROME_CHALLENGE_URL
import `in`.nishantapps.vesper.data.monochrome.MONOCHROME_ORIGIN
import `in`.nishantapps.vesper.data.monochrome.MonochromeBridgeEvent
import `in`.nishantapps.vesper.data.monochrome.MonochromeChallenge
import `in`.nishantapps.vesper.data.monochrome.MonochromeSession
import `in`.nishantapps.vesper.data.monochrome.parseMonochromeBridgeMessage

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.collectAsState
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.launch
import java.util.Locale

private const val BRIDGE_NAME = "VesperNative"

/** Hosts the challenge page may talk to; everything else is dropped. */
private val allowedChallengeHosts = setOf("monochrome.st", "www.monochrome.st", "challenges.cloudflare.com")

/**
 * Runs before the page's own scripts so Turnstile's callbacks can be observed without touching
 * `monochrome.st`. Ported from Monochrome's Android `ChallengeHost.HOOK`: the page assigns
 * `window.onTurnstile`, which Cloudflare calls once `turnstile` exists, so wrapping that setter
 * lets us intercept `render()` and mirror every callback into [BRIDGE_NAME].
 */
private val CHALLENGE_HOOK = """
(function () {
  var notify = function (fn, arg) { try { """ + BRIDGE_NAME + """.postMessage(fn + ':' + (arg == null ? '' : String(arg))); } catch (e) {} };
  var wrap = function (ts) {
    if (!ts || ts.__vesper || typeof ts.render !== 'function') return ts;
    var render = ts.render;
    ts.render = function (el, opts) {
      var o = Object.assign({}, opts || {});
      var cb = o.callback, bi = o['before-interactive-callback'], ai = o['after-interactive-callback'], ec = o['error-callback'];
      o.callback = function (t) { notify('token', t); if (cb) return cb(t); };
      o['before-interactive-callback'] = function () { notify('state', 'interactive'); if (bi) return bi(); };
      o['after-interactive-callback'] = function () { notify('state', 'idle'); if (ai) return ai(); };
      o['error-callback'] = function (c) { notify('error', c); if (ec) return ec(c); };
      return render.call(this, el, o);
    };
    ts.__vesper = true;
    return ts;
  };
  var onload;
  try {
    Object.defineProperty(window, 'onTurnstile', {
      configurable: true,
      get: function () { return onload; },
      set: function (fn) { onload = function () { wrap(window.turnstile); return fn.apply(this, arguments); }; }
    });
  } catch (e) {}
})();
"""

/** WebView-side bridge; both the message listener and the legacy JS interface land here. */
internal class MonochromeBridge(private val session: MonochromeSession) {
    @JavascriptInterface
    fun postMessage(raw: String?) {
        deliver(raw.orEmpty())
    }

    fun deliver(raw: String) {
        when (val event = parseMonochromeBridgeMessage(raw)) {
            is MonochromeBridgeEvent.Solved -> session.onToken(event.token)
            is MonochromeBridgeEvent.Interaction -> session.onChallengeState(event.interactive)
            MonochromeBridgeEvent.Failed -> session.onChallengeError()
            null -> Unit
        }
    }
}

/**
 * The only UI the Monochrome session needs: a 300×65 challenge widget that stays off-screen while
 * Turnstile solves itself and slides in when a tap is required. Mount it once near the root of the
 * UI — it renders nothing until [MonochromeSession.challenge] leaves `IDLE`.
 */
@Composable
internal fun MonochromeChallengeHost(
    session: MonochromeSession,
    modifier: Modifier = Modifier
) {
    val state by session.challenge.collectAsState()
    val scope = rememberCoroutineScope()
    val mounted = state != MonochromeChallenge.IDLE
    val visible = state == MonochromeChallenge.INTERACTIVE || state == MonochromeChallenge.FAILED

    Box(modifier) {
        if (visible) {
            Column(
                Modifier.fillMaxWidth().frostedChrome(22, backdropBlurred = false).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    if (state == MonochromeChallenge.FAILED) "Couldn't verify playback"
                    else "Quick check before playback",
                    style = MaterialTheme.typography.titleSmall,
                    color = Ink
                )
                if (state == MonochromeChallenge.FAILED) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "The check didn't complete. Try again in a moment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted
                    )
                    Spacer(Modifier.height(10.dp))
                    GlassActionButton(onClick = {
                        session.retry()
                        scope.launch { session.ensure() }
                    }) { Text("Try again") }
                } else {
                    // Reserve the widget's own footprint so the card never covers it.
                    Spacer(Modifier.height(75.dp))
                }
            }
        }
        if (mounted) {
            AndroidView(
                factory = { context -> challengeWebView(context, session) },
                onRelease = { webView ->
                    runCatching {
                        webView.stopLoading()
                        webView.destroy()
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
                    .offset {
                        if (state == MonochromeChallenge.INTERACTIVE) IntOffset.Zero else IntOffset(0, 100_000)
                    }
                    .size(300.dp, 65.dp)
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun challengeWebView(context: Context, session: MonochromeSession): WebView {
    val bridge = MonochromeBridge(session)
    val origins = setOf(MONOCHROME_ORIGIN)
    // The modern path injects the hook before any page script runs, which is what the challenge
    // needs. Older WebView builds fall back to a JS interface plus an early injection.
    val modern = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    return WebView(context).apply {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setSupportMultipleWindows(false)
        if (modern) {
            WebViewCompat.addWebMessageListener(this, BRIDGE_NAME, origins) { _, message, _, isMainFrame, _ ->
                if (isMainFrame) message.data?.let(bridge::deliver)
            }
            WebViewCompat.addDocumentStartJavaScript(this, CHALLENGE_HOOK, origins)
        } else {
            @Suppress("DEPRECATION")
            addJavascriptInterface(bridge, BRIDGE_NAME)
        }
        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!modern) view?.evaluateJavascript(CHALLENGE_HOOK, null)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val host = request?.url?.host?.lowercase(Locale.ROOT) ?: return true
                return host !in allowedChallengeHosts
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                // Only a failed document is a failed challenge; a blocked subresource is not.
                if (request?.isForMainFrame == true) session.onChallengeError()
            }
        }
        loadUrl(MONOCHROME_CHALLENGE_URL)
    }
}
