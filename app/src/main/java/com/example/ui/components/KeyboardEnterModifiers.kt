package com.example.ui.components

import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * Returns true if [keyEvent] represents a plain (unmodified) Enter or NumPad Enter key press.
 * `Shift+Enter`, `Ctrl+Enter`, `Alt+Enter`, and `Meta+Enter` return false so multiline editing
 * and system shortcuts keep working as expected.
 */
fun isPlainEnterKey(keyEvent: KeyEvent): Boolean {
    val isEnter = keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter
    return isEnter &&
        !keyEvent.isShiftPressed &&
        !keyEvent.isAltPressed &&
        !keyEvent.isCtrlPressed &&
        !keyEvent.isMetaPressed
}

/**
 * Normalizes [EditorInfo.imeOptions] on multiline Compose text fields so touch keyboards
 * (Samsung Keyboard on Galaxy Note 20 5G and Gboard on Lenovo IdeaTab Gen 2) display a genuine
 * Send key (`IME_ACTION_SEND`) and fire `performEditorAction(IME_ACTION_SEND)` instead of
 * defaulting to Return (`IME_FLAG_NO_ENTER_ACTION`).
 */
fun applyForcedSendImeAction(outAttributes: EditorInfo) {
    outAttributes.imeOptions =
        (outAttributes.imeOptions and
            EditorInfo.IME_MASK_ACTION.inv() and
            EditorInfo.IME_FLAG_NO_ENTER_ACTION.inv()) or
        EditorInfo.IME_ACTION_SEND
}

/**
 * Wraps a multiline composer `OutlinedTextField` so the platform IME connection advertises
 * `EditorInfo.IME_ACTION_SEND` without `IME_FLAG_NO_ENTER_ACTION`, while still preserving
 * visual multi-line wrapping and `Shift+Enter` newline insertion.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ForceImeSendActionScope(
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    if (!enabled) {
        content()
        return
    }
    val interceptor = remember {
        PlatformTextInputInterceptor { request, nextHandler ->
            val wrappedRequest = PlatformTextInputMethodRequest { outAttributes ->
                val connection = request.createInputConnection(outAttributes)
                applyForcedSendImeAction(outAttributes)
                connection
            }
            nextHandler.startInputMethod(wrappedRequest)
        }
    }
    InterceptPlatformTextInput(
        interceptor = interceptor,
        content = content
    )
}

/**
 * Intercepts hardware/keyboard Enter inside multiline chat `OutlinedTextField` composers so
 * pressing plain Enter sends immediately without inserting a trailing newline, while
 * `Shift+Enter` still inserts a newline.
 */
fun Modifier.handleEnterToSend(
    canSend: () -> Boolean,
    onSend: () -> Unit
): Modifier = onPreviewKeyEvent { keyEvent ->
    if (!isPlainEnterKey(keyEvent)) {
        return@onPreviewKeyEvent false
    }
    when (keyEvent.type) {
        KeyEventType.KeyDown -> {
            if (keyEvent.nativeKeyEvent.repeatCount == 0 && canSend()) {
                onSend()
            }
            true
        }
        KeyEventType.KeyUp -> true
        else -> false
    }
}

