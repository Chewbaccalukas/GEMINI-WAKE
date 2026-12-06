package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.InAppBrowserThemeTokens
import com.example.util.InAppBrowserBridge
import com.example.util.InAppBrowserLauncher
import com.example.util.InAppWebViewRequest
import com.example.util.LocalBrowserBookmarksStore
import com.example.util.NetworkConnectionState
import com.example.util.NetworkStatusTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Embedded Material 3 in-app WebView modal sheet styled in AMOLED Obsidian (`#0A0D12`) with
 * Electric Cyan (`#00E5FF`) accents.
 *
 * Pass 4 capabilities:
 * - Strict URL scheme guard (blocks `javascript:`, `file:`, `content:`, `data:`, `intent:`; allows `http`/`https` only)
 * - Cross-domain Internal Link Lock confirmation dialog (`Continue in WebView` vs `Open Externally` vs `Cancel`)
 * - Offline cache fallback (`WebSettings.LOAD_CACHE_ELSE_NETWORK` when disconnected) + live offline chip
 * - One-tap **Page Vision** extraction via [InAppBrowserBridge.inspectCurrentPage] that prefills the chat composer
 * - Contextual bookmarks saved atomically to `context.filesDir/local_state/browser_bookmarks.json`
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppWebViewModalSheet(
    requestOverride: InAppWebViewRequest? = null,
    onDismissOverride: (() -> Unit)? = null,
    activeChatId: Long? = null,
    activeChatTitle: String? = null,
    onAskGemiAboutPage: ((url: String, title: String) -> Unit)? = null,
    onPrefillPageVision: ((formattedPageVisionContext: String) -> Unit)? = null
) {
    val activeRequest by InAppBrowserLauncher.fallbackWebViewRequest.collectAsStateWithLifecycle()
    val request = requestOverride ?: activeRequest ?: return
    val onDismiss = onDismissOverride ?: { InAppBrowserLauncher.dismissFallbackWebView() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val networkTracker = remember(context) { NetworkStatusTracker(context) }
    androidx.compose.runtime.DisposableEffect(networkTracker) {
        onDispose {
            networkTracker.stopTracking()
        }
    }
    val networkState by networkTracker.networkState.collectAsStateWithLifecycle()
    val isOffline = networkState == NetworkConnectionState.OFFLINE

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            LocalBrowserBookmarksStore.ensureLoadedSynchronously(context)
        }
    }
    val allBookmarks by LocalBrowserBookmarksStore.bookmarks.collectAsStateWithLifecycle()

    var isWebViewReady by remember(request.url) { mutableStateOf(false) }
    LaunchedEffect(request.url) {
        // Yield one frame so ModalBottomSheet opens smoothly before WebView cold-init runs
        yield()
        isWebViewReady = true
        withContext(Dispatchers.IO) {
            LocalBrowserBookmarksStore.touchVisited(context, request.url)
        }
    }

    var pageTitle by remember(request.url) {
        mutableStateOf(request.title ?: context.getString(R.string.in_app_browser_title_default))
    }
    var currentUrl by remember(request.url) { mutableStateOf(request.url) }
    var addressInput by remember(request.url) { mutableStateOf(request.url) }
    var showAddressEditor by remember(request.url) { mutableStateOf(false) }
    var allowedOriginDomainRoot by remember(request.url) {
        mutableStateOf(InAppBrowserBridge.extractDomainRoot(request.url))
    }
    var pendingCrossDomainUrl by remember(request.url) { mutableStateOf<String?>(null) }
    var showBookmarksDrawer by remember(request.url, request.initialBookmarksOpen) {
        mutableStateOf(request.initialBookmarksOpen)
    }
    var bookmarkFilterCurrentChatOnly by remember(activeChatId) {
        mutableStateOf(activeChatId != null && activeChatId > 0L)
    }
    var isExtractingPageVision by remember(request.url) { mutableStateOf(false) }

    var loadProgress by remember(request.url) { mutableIntStateOf(0) }
    var canGoBack by remember(request.url) { mutableStateOf(false) }
    var canGoForward by remember(request.url) { mutableStateOf(false) }
    var webViewRef by remember(request.url) { mutableStateOf<WebView?>(null) }

    val isCurrentBookmarked = remember(allBookmarks, currentUrl) {
        LocalBrowserBookmarksStore.isBookmarked(context, currentUrl)
    }

    val obsidianBg = InAppBrowserThemeTokens.AmoledObsidianToolbarBg
    val electricCyan = InAppBrowserThemeTokens.ElectricCyanAccent
    val obsidianFg = InAppBrowserThemeTokens.ToolbarOnObsidian
    val obsidianSecondary = InAppBrowserThemeTokens.ToolbarSecondaryText

    fun loadValidatedUrlInWebView(rawUrl: String) {
        val normalized = InAppBrowserLauncher.normalizeHttpUrlOrNull(rawUrl)
        if (normalized == null) {
            Toast.makeText(context, "Enter a valid http:// or https:// URL.", Toast.LENGTH_SHORT).show()
            return
        }
        allowedOriginDomainRoot = InAppBrowserBridge.extractDomainRoot(normalized)
        currentUrl = normalized
        addressInput = normalized
        InAppBrowserBridge.updatePageMetadata(url = normalized, title = pageTitle)
        scope.launch(Dispatchers.IO) {
            LocalBrowserBookmarksStore.touchVisited(context, normalized)
        }
        webViewRef?.loadUrl(normalized)
    }

    LaunchedEffect(isOffline, webViewRef) {
        webViewRef?.settings?.cacheMode = if (isOffline) {
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        } else {
            WebSettings.LOAD_DEFAULT
        }
    }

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
                .fillMaxHeight(0.93f)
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
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            colors = IconButtonDefaults.iconButtonColors(contentColor = obsidianFg),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("in_app_webview_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.in_app_browser_close_cd)
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    addressInput = currentUrl
                                    showAddressEditor = !showAddressEditor
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .testTag("in_app_webview_address_trigger")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (isOffline) Icons.Default.WifiOff else Icons.Default.Public,
                                    contentDescription = null,
                                    tint = if (isOffline) Color(0xFFF59E0B) else electricCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = pageTitle.ifBlank { stringResource(R.string.in_app_browser_title_default) },
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = obsidianFg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .testTag("in_app_webview_title_text")
                                )
                                if (isOffline) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = Color(0xFFF59E0B).copy(alpha = 0.2f),
                                        modifier = Modifier.testTag("in_app_webview_offline_cache_badge")
                                    ) {
                                        Text(
                                            text = "Offline Cache",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFFBBF24),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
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
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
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
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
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
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("in_app_webview_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.in_app_browser_refresh_cd)
                            )
                        }
                    }

                    AnimatedVisibility(visible = showAddressEditor) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = addressInput,
                                onValueChange = { addressInput = it },
                                placeholder = { Text("Enter https:// URL or domain") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(
                                    onGo = {
                                        showAddressEditor = false
                                        loadValidatedUrlInWebView(addressInput)
                                    }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("in_app_webview_address_input")
                            )
                            Button(
                                onClick = {
                                    showAddressEditor = false
                                    loadValidatedUrlInWebView(addressInput)
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("in_app_webview_address_go_button")
                            ) {
                                Text("Go")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (isExtractingPageVision) return@OutlinedButton
                                val resolvedUrl = currentUrl.ifBlank { request.url }
                                val resolvedTitle = pageTitle.ifBlank {
                                    context.getString(R.string.in_app_browser_title_default)
                                }
                                if (onPrefillPageVision == null) {
                                    onDismiss()
                                    onAskGemiAboutPage?.invoke(resolvedUrl, resolvedTitle)
                                    return@OutlinedButton
                                }
                                isExtractingPageVision = true
                                scope.launch {
                                    val inspected = withContext(Dispatchers.Default) {
                                        runCatching {
                                            InAppBrowserBridge.inspectCurrentPage(includeSnapshot = false)
                                        }.getOrNull()
                                    }
                                    val formatted = InAppBrowserBridge.buildPageVisionPrefillAsync(
                                        inspectionJson = inspected,
                                        fallbackUrl = resolvedUrl,
                                        fallbackTitle = resolvedTitle
                                    )
                                    isExtractingPageVision = false
                                    onDismiss()
                                    onPrefillPageVision(formatted)
                                }
                            },
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.25.dp, electricCyan),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = electricCyan.copy(alpha = 0.12f),
                                contentColor = electricCyan
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("in_app_webview_ask_gemi_button")
                        ) {
                            if (isExtractingPageVision) {
                                CircularProgressIndicator(
                                    color = electricCyan,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = electricCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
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
                                val added = LocalBrowserBookmarksStore.toggleBookmark(
                                    context = context,
                                    rawUrl = currentUrl.ifBlank { request.url },
                                    title = pageTitle,
                                    chatId = activeChatId,
                                    chatTitle = activeChatTitle
                                )
                                Toast.makeText(
                                    context,
                                    if (added) "Saved contextual bookmark" else "Removed bookmark",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = if (isCurrentBookmarked) Color(0xFFFBBF24) else obsidianFg
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("in_app_webview_toggle_bookmark_button")
                        ) {
                            Icon(
                                imageVector = if (isCurrentBookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = stringResource(R.string.in_app_browser_toggle_bookmark_cd)
                            )
                        }

                        IconButton(
                            onClick = { showBookmarksDrawer = !showBookmarksDrawer },
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = if (showBookmarksDrawer) electricCyan else obsidianFg
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("in_app_webview_bookmarks_drawer_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Bookmark,
                                contentDescription = stringResource(R.string.in_app_browser_bookmarks_cd)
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
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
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
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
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

            AnimatedVisibility(visible = showBookmarksDrawer) {
                Surface(
                    color = Color(0xFF101724),
                    contentColor = obsidianFg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .testTag("in_app_webview_bookmarks_panel")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Contextual Bookmarks (${allBookmarks.size})",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = electricCyan
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (activeChatId != null && activeChatId > 0L) {
                                    FilterChip(
                                        selected = bookmarkFilterCurrentChatOnly,
                                        onClick = { bookmarkFilterCurrentChatOnly = true },
                                        label = { Text("This Chat", maxLines = 1) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("browser_bookmarks_scope_current")
                                    )
                                }
                                FilterChip(
                                    selected = !bookmarkFilterCurrentChatOnly,
                                    onClick = { bookmarkFilterCurrentChatOnly = false },
                                    label = { Text("All", maxLines = 1) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("browser_bookmarks_scope_all")
                                )
                            }
                        }

                        val scopedBookmarks = remember(allBookmarks, activeChatId, bookmarkFilterCurrentChatOnly) {
                            LocalBrowserBookmarksStore.filterForScope(
                                allBookmarks = allBookmarks,
                                activeChatId = activeChatId,
                                currentChatOnly = bookmarkFilterCurrentChatOnly
                            )
                        }

                        if (scopedBookmarks.isEmpty()) {
                            Text(
                                text = "No bookmarks saved for this scope yet. Tap ★ to save the active page.",
                                style = MaterialTheme.typography.bodySmall,
                                color = obsidianSecondary,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(scopedBookmarks, key = { it.id }) { bm ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color(0xFF172233),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                showBookmarksDrawer = false
                                                loadValidatedUrlInWebView(bm.url)
                                            }
                                            .testTag("browser_bookmark_item_${bm.id}")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = bm.title,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = obsidianFg,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = buildString {
                                                        append(bm.url)
                                                        if (!bm.chatTitle.isNullOrBlank()) {
                                                            append(" · ")
                                                            append(bm.chatTitle)
                                                        }
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = obsidianSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    LocalBrowserBookmarksStore.removeBookmark(context, bm.id)
                                                },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("browser_bookmark_delete_${bm.id}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = "Delete bookmark",
                                                    tint = Color(0xFFF87171)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                if (!isWebViewReady) {
                    CircularProgressIndicator(
                        color = electricCyan,
                        modifier = Modifier.testTag("in_app_webview_deferred_loader")
                    )
                } else {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                configureSafeInAppWebViewSettings(this, isOffline = isOffline)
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
                                    val target = urlRequest?.url ?: return true
                                    val scheme = target.scheme?.lowercase()
                                    if (scheme != "http" && scheme != "https") {
                                        return true
                                    }
                                    val nextUrl = target.toString()
                                    val targetDomainRoot = InAppBrowserBridge.extractDomainRoot(target.host)
                                    val originRoot = allowedOriginDomainRoot
                                    val isUserNavigation = urlRequest.hasGesture()
                                    if (isUserNavigation &&
                                        originRoot.isNotBlank() &&
                                        targetDomainRoot.isNotBlank() &&
                                        targetDomainRoot != originRoot
                                    ) {
                                        pendingCrossDomainUrl = nextUrl
                                        return true
                                    }
                                    currentUrl = nextUrl
                                    addressInput = nextUrl
                                    InAppBrowserBridge.updatePageMetadata(url = nextUrl, title = pageTitle)
                                    return false
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        addressInput = url
                                        InAppBrowserBridge.updatePageMetadata(url = url, title = pageTitle)
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    val resolvedUrl = url?.takeIf { it.isNotBlank() } ?: currentUrl
                                    currentUrl = resolvedUrl
                                    addressInput = resolvedUrl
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
                        view.settings.cacheMode = if (isOffline) {
                            WebSettings.LOAD_CACHE_ELSE_NETWORK
                        } else {
                            WebSettings.LOAD_DEFAULT
                        }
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

    pendingCrossDomainUrl?.let { blockedExternalUrl ->
        AlertDialog(
            onDismissRequest = { pendingCrossDomainUrl = null },
            modifier = Modifier.testTag("cross_domain_link_dialog"),
            title = { Text("External Domain Link Locked") },
            text = {
                Text(
                    "This link leads outside the current domain:\n$blockedExternalUrl\n\nStay inside Gemi's in-app WebView or open in your external browser?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingCrossDomainUrl = null
                        loadValidatedUrlInWebView(blockedExternalUrl)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("cross_domain_continue_webview_button")
                ) {
                    Text("Continue Here")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { pendingCrossDomainUrl = null },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("cross_domain_cancel_button")
                    ) {
                        Text("Cancel")
                    }
                    OutlinedButton(
                        onClick = {
                            pendingCrossDomainUrl = null
                            InAppBrowserLauncher.openExternally(context, blockedExternalUrl)
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("cross_domain_open_external_button")
                    ) {
                        Text("Open External")
                    }
                }
            }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun configureSafeInAppWebViewSettings(webView: WebView, isOffline: Boolean) {
    // Enable GPU hardware acceleration on the embedded WebView to prevent main-thread rendering jank
    webView.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        loadWithOverviewMode = true
        useWideViewPort = true
        builtInZoomControls = true
        displayZoomControls = false
        allowFileAccess = false
        allowContentAccess = false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            offscreenPreRaster = true
        }
        cacheMode = if (isOffline) {
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        } else {
            WebSettings.LOAD_DEFAULT
        }
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    }
}
