package au.howesthat.whirl

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import au.howesthat.whirl.core.data.CloudflareChallengeCoordinator
import au.howesthat.whirl.core.network.CF_CLEARANCE_COOKIE

/**
 * Full-screen in-app WebView dialog shown when Cloudflare challenges a request.
 * Closes automatically once a valid `cf_clearance` cookie is issued by Cloudflare.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudflareChallengeDialog(request: CloudflareChallengeCoordinator.ChallengeRequest) {
    var loading by remember(request) { mutableStateOf(true) }
    var webViewRef by remember(request) { mutableStateOf<WebView?>(null) }

    DisposableEffect(request) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = { request.onResult(false) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.challenge_title)) },
                    navigationIcon = {
                        IconButton(onClick = { request.onResult(false) }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.challenge_cancel))
                        }
                    },
                )
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        createChallengeWebView(
                            context = context,
                            targetUrl = request.url,
                            onLoadingChanged = { loading = it },
                            onSolved = { request.onResult(true) },
                        ).also { webViewRef = it }
                    },
                )
                if (loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createChallengeWebView(
    context: android.content.Context,
    targetUrl: String,
    onLoadingChanged: (Boolean) -> Unit,
    onSolved: () -> Unit,
): WebView {
    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    val initialClearance = extractCfClearance(cookieManager, targetUrl)
    var solved = false

    return WebView(context).apply {
        cookieManager.setAcceptThirdPartyCookies(this, true)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                return !isAllowedChallengeNavigation(uri)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                onLoadingChanged(true)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                onLoadingChanged(false)
                if (solved) return
                cookieManager.flush()
                val clearance = url?.let { extractCfClearance(cookieManager, it) }
                    ?: extractCfClearance(cookieManager, targetUrl)
                val isWhirlpool = url?.let { isWhirlpoolHost(Uri.parse(it).host) } == true
                val title = view.title.orEmpty()
                if (clearance != null && !isChallengeTitle(title) && (clearance != initialClearance || isWhirlpool)) {
                    solved = true
                    onSolved()
                }
            }
        }
        loadUrl(targetUrl)
    }
}

private fun extractCfClearance(cookieManager: CookieManager, url: String): String? {
    val raw = runCatching { cookieManager.getCookie(url) }.getOrNull() ?: return null
    return raw.split(';').firstNotNullOfOrNull { part ->
        val eq = part.indexOf('=')
        if (eq <= 0) return@firstNotNullOfOrNull null
        val name = part.substring(0, eq).trim()
        val value = part.substring(eq + 1).trim()
        if (name == CF_CLEARANCE_COOKIE && value.isNotEmpty()) value else null
    }
}

private fun isAllowedChallengeNavigation(uri: Uri): Boolean {
    if (uri.scheme != "https") return false
    val host = uri.host?.lowercase() ?: return false
    return isWhirlpoolHost(host) || host == "cloudflare.com" || host.endsWith(".cloudflare.com")
}

private fun isWhirlpoolHost(host: String?): Boolean {
    val h = host?.lowercase() ?: return false
    return h == "whirlpool.net.au" || h.endsWith(".whirlpool.net.au")
}

private fun isChallengeTitle(title: String): Boolean {
    val t = title.trim().lowercase()
    return t.startsWith("just a moment") ||
        t.startsWith("checking your browser") ||
        t.startsWith("attention required")
}
