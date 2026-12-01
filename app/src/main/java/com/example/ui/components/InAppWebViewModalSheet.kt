package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.InAppBrowserThemeTokens
import com.example.util.InAppBrowserBridge
import com.example.util.InAppBrowserLauncher
import com.example.util.InAppWebViewRequest

/**
 * Embedded Material 3 in-app WebView modal sheet styled in AMOLED Obsidian (`#0A0D12`) with
 * Electric Cyan (`#00E5FF`) quick-action accents. Registers the live [WebView] with
 * [InAppBrowserBridge] via [java.lang.ref.WeakReference], keeps clicked links inside the embedded
 * WebView, exposes an explicit "Open externally" action, and provides a `>= 48.dp`
 * "Ask Gemi about page" action button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppWebViewModalSheet(
    requestOverride: InAppWebViewRequest? = null,
    onDismissOverride: (() -> Unit)? = null,
    onAskGemiAboutPage: ((url: String, title: String) -> Unit)? = null
) {
    val activeRequest by InAppBrowserLauncher.fallbackWebViewRequest.collectAsStateWithLifecycle()
    val request = requestOverride ?: activeRequest ?: return
    val onDismiss = onDismissOverride ?: { InAppBrowserLauncher.dismissFallbackWebView() }

    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var pageTitle by remember(request.url) {
        mutableStateOf(request.title ?: context.getString(R.string.in_app_browser_title_default))
    }
    var currentUrl by remember(request.url) { mutableStateOf(request.url) }
    var loadProgress by remember(request.url) { mutableIntStateOf(0) }
    var canGoBack by remember(request.url) { mutableStateOf(false) }
    var canGoForward by remember(request.url) { mutableStateOf(false) }
    var webViewRef by remember(request.url) { mutableStateOf<WebView?>(null) }

    val obsidianBg = InAppBrowserThemeTokens.AmoledObsidianToolbarBg
    val electricCyan = InAppBrowserThemeTokens.ElectricCyanAccent
    val obsidianFg = InAppBrowserThemeTokens.ToolbarOnObsidian
    val obsidianSecondary = InAppBrowserThemeTokens.ToolbarSecondaryText

    DisposableEffect(request.url) {
        InAppBrowserBridge.updatePageMetadata(url = request.url, title = pageTitle)
        onDispose {
            InAppBrowserBridge.detachWebView(webViewRef)
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        containerColor = obsidianBg,
        contentColor = obsidianFg,
        dragHandle = null,
        modifier = Modifier.testTag("in_app_webview_modal_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
        ) {
            Surface(
                color = obsidianBg,
                contentColor = obsidianFg,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("in_app_webview_toolbar")
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            colors = IconButtonDefaults.iconButtonColors(contentColor = obsidianFg),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .testTag("in_app_webview_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.in_app_browser_close_cd)
                            )
                        }

                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = null,
                            tint = electricCyan,
                            modifier = Modifier.size(18.dp)
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 6.dp)
                        ) {
                            Text(
                                text = pageTitle.ifBlank { stringResource(R.string.in_app_browser_title_default) },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = obsidianFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("in_app_webview_title_text")
                            )
                            Text(
                                text = currentUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = obsidianSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("in_app_webview_url_text")
                            )
                        }

                        IconButton(
                            onClick = { webViewRef?.goBack() },
                            enabled = canGoBack,
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = obsidianFg,
                                disabledContentColor = obsidianSecondary.copy(alpha = 0.4f)
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .testTag("in_app_webview_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.in_app_browser_back_cd)
                            )
                        }

                        IconButton(
                            onClick = { webViewRef?.goForward() },
                            enabled = canGoForward,
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = obsidianFg,
                                disabledContentColor = obsidianSecondary.copy(alpha = 0.4f)
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .testTag("in_app_webview_forward_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.in_app_browser_forward_cd)
                            )
                        }

                        IconButton(
                            onClick = { webViewRef?.reload() },
                            colors = IconButtonDefaults.iconButtonColors(contentColor = obsidianFg),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .testTag("in_app_webview_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.in_app_browser_refresh_cd)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val resolvedUrl = currentUrl.ifBlank { request.url }
                                val resolvedTitle = pageTitle.ifBlank {
                                    context.getString(R.string.in_app_browser_title_default)
                                }
                                onDismiss()
                                onAskGemiAboutPage?.invoke(resolvedUrl, resolvedTitle)
                            },
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.25.dp, electricCyan),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = electricCyan.copy(alpha = 0.12f),
                                contentColor = electricCyan
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 48.dp)
                                .testTag("in_app_webview_ask_gemi_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = electricCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.in_app_browser_ask_gemi_label),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = electricCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(
                            onClick = {
                                InAppBrowserLauncher.openExternally(
                                    context = context,
                                    rawUrl = currentUrl.ifBlank { request.url }
                                )
                            },
                            colors = IconButtonDefaults.iconButtonColors(contentColor = electricCyan),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .testTag("in_app_webview_open_external_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = stringResource(R.string.in_app_browser_open_external_cd)
                            )
                        }

                        IconButton(
                            onClick = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, pageTitle)
                                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(shareIntent, pageTitle))
                                }
                            },
                            colors = IconButtonDefaults.iconButtonColors(contentColor = obsidianFg),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                                .testTag("in_app_webview_share_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = stringResource(R.string.in_app_browser_share_cd)
                            )
                        }
                    }
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("in_app_webview_progress"),
                    color = electricCyan,
                    trackColor = obsidianBg
                )
            } else {
                HorizontalDivider(color = electricCyan.copy(alpha = 0.28f))
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            configureSafeInAppWebViewSettings(this)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress.coerceIn(0, 100)
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    if (!title.isNullOrBlank()) {
                                        pageTitle = title
                                        InAppBrowserBridge.updatePageMetadata(url = currentUrl, title = title)
                                    }
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    urlRequest: WebResourceRequest?
                                ): Boolean {
                                    val target = urlRequest?.url ?: return false
                                    val scheme = target.scheme?.lowercase()
                                    if (scheme == "http" || scheme == "https") {
                                        val nextUrl = target.toString()
                                        currentUrl = nextUrl
                                        InAppBrowserBridge.updatePageMetadata(url = nextUrl, title = pageTitle)
                                        return false
                                    }
                                    return true
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        InAppBrowserBridge.updatePageMetadata(url = url, title = pageTitle)
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    val resolvedUrl = url?.takeIf { it.isNotBlank() } ?: currentUrl
                                    currentUrl = resolvedUrl
                                    val resolvedTitle = view?.title?.takeIf { it.isNotBlank() } ?: pageTitle
                                    pageTitle = resolvedTitle
                                    InAppBrowserBridge.updatePageMetadata(url = resolvedUrl, title = resolvedTitle)
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                }
                            }
                            InAppBrowserBridge.attachWebView(
                                webView = this,
                                initialUrl = request.url,
                                initialTitle = pageTitle
                            )
                            loadUrl(request.url)
                            webViewRef = this
                        }
                    },
                    update = { view ->
                        InAppBrowserBridge.attachWebView(
                            webView = view,
                            initialUrl = currentUrl,
                            initialTitle = pageTitle
                        )
                        canGoBack = view.canGoBack()
                        canGoForward = view.canGoForward()
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("in_app_webview_container")
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun configureSafeInAppWebViewSettings(webView: WebView) {
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        loadWithOverviewMode = true
        useWideViewPort = true
        builtInZoomControls = true
        displayZoomControls = false
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    }
}
