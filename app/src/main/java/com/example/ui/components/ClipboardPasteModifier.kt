package com.example.ui.components

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import com.example.media.CachedCopyResult
import com.example.media.MediaAttachmentManager
import com.example.ui.MainViewModel
import com.example.ui.stageClipboardImageUri
import com.example.util.ClipboardHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Shared offline-ready Android 12–16 input paste handler (contentReceiver + Ctrl+V)
// that inspects image MIME types, copies content:// URI streams via
// ContentResolver.openInputStream into filesDir/offline_attachments/, and stages the
// attachment into the preview tray without duplicate clipboard listeners.
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberOfflineClipboardImagePasteModifier(
    viewModel: MainViewModel?,
    onFallbackLocalImageStaged: ((Uri) -> Unit)? = null,
    showFeedbackToast: Boolean = true
): Modifier {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentViewModel by rememberUpdatedState(viewModel)
    val currentFallback by rememberUpdatedState(onFallbackLocalImageStaged)

    val stagePastedImage: (Uri, String?) -> Unit = remember(context, scope, showFeedbackToast) {
        { uri, mimeHint ->
            val vm = currentViewModel
            if (vm != null) {
                val staged = vm.stageClipboardImageUri(
                    uri = uri,
                    context = context,
                    mimeTypeHint = mimeHint,
                    forceFromUserAction = true
                )
                if (staged && showFeedbackToast) {
                    Toast.makeText(context, "Image pasted from clipboard", Toast.LENGTH_SHORT).show()
                }
            } else {
                scope.launch(Dispatchers.IO) {
                    val copied = MediaAttachmentManager.copyClipboardImageToOfflineAttachments(
                        context = context,
                        uri = uri,
                        mimeTypeHint = mimeHint
                    )
                    if (copied is CachedCopyResult.Success) {
                        withContext(Dispatchers.Main) {
                            currentFallback?.invoke(copied.uri)
                            if (showFeedbackToast) {
                                Toast.makeText(context, "Image pasted from clipboard", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
    }

    val receiveContentListener = remember(stagePastedImage) {
        ReceiveContentListener { transferableContent ->
            if (!transferableContent.hasMediaType(MediaType.Image)) {
                return@ReceiveContentListener transferableContent
            }
            val clipDesc = runCatching { transferableContent.clipEntry.clipData.description }.getOrNull()
            val clipMime = clipDesc?.let { desc ->
                (0 until desc.mimeTypeCount)
                    .mapNotNull { idx -> runCatching { desc.getMimeType(idx) }.getOrNull() }
                    .firstOrNull { it.startsWith("image/", ignoreCase = true) }
            }
            transferableContent.consume { item ->
                val itemUri = item.uri
                if (itemUri != null) {
                    stagePastedImage(itemUri, clipMime)
                    true
                } else {
                    false
                }
            }
        }
    }

    return Modifier
        .contentReceiver(receiveContentListener)
        .onPreviewKeyEvent { keyEvent ->
            if (keyEvent.type == KeyEventType.KeyDown &&
                keyEvent.key == Key.V &&
                (keyEvent.isCtrlPressed || keyEvent.isMetaPressed)
            ) {
                val cm = ClipboardHelper.resolveClipboardManager(context)
                val hasImageMime = cm?.primaryClipDescription?.hasMimeType("image/*") == true ||
                    ClipboardHelper.hasClipboardImage(context)
                if (hasImageMime) {
                    val uriWithMime = ClipboardHelper.findReadableImageWithMime(context)
                    if (uriWithMime != null) {
                        stagePastedImage(uriWithMime.first, uriWithMime.second)
                        return@onPreviewKeyEvent true
                    }
                }
            }
            false
        }
}
