package com.example.studio.conflict

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.ui.theme.ConflictAiCombineViolet
import com.example.ui.theme.ConflictAmoledScrim
import com.example.ui.theme.ConflictCardObsidian
import com.example.ui.theme.ConflictDialogSlate
import com.example.ui.theme.ConflictOverwriteRed
import com.example.ui.theme.ConflictRenameAutoGreen
import com.example.ui.theme.ConflictRenameManualBlue
import com.example.ui.theme.ConflictSlateBorder
import com.example.ui.theme.ConflictTextPrimary
import com.example.ui.theme.ConflictTextSecondary

/**
 * Phase 1.6 Duplicate File Conflict Dialog rendered in True-Black AMOLED / deep slate (`#141B26`)
 * Material 3 styling for the Samsung Galaxy Note 20 5G (`SM-N981U`).
 *
 * Displays an Existing-vs-Incoming byte-size comparison card and provides `>= 48.dp` accessible
 * actions for:
 * - Save Over (Overwrite) (`#EF4444`)
 * - Rename Auto showing [ConflictAutoRenamer.nextAvailableName] (`#10B981`)
 * - Rename Manually expanding an inline [OutlinedTextField] validating non-blank & non-colliding names (`#38BDF8`)
 * - Combine & Edit with AI Studio (`#8B5CF6`, shown when [FileConflictState.isTextDocument] is `true`)
 * - Cancel
 */
@Composable
fun DuplicateFileConflictDialog(
    conflict: FileConflictState,
    existingFileNames: Collection<String> = emptyList(),
    onResolve: (ConflictResolutionAction) -> Unit,
    useDialogWindow: Boolean = true,
    modifier: Modifier = Modifier
) {
    val effectiveExistingNames = remember(conflict.existingFileName, existingFileNames) {
        buildList {
            addAll(existingFileNames)
            if (conflict.existingFileName.isNotBlank()) {
                add(conflict.existingFileName)
            }
        }
    }

    val autoSuggestedName = remember(conflict.incomingFileName, effectiveExistingNames) {
        ConflictAutoRenamer.nextAvailableName(
            originalName = conflict.incomingFileName.ifBlank { conflict.existingFileName },
            existingNames = effectiveExistingNames
        )
    }

    var isManualRenameExpanded by rememberSaveable(conflict.existingFileName, conflict.incomingFileName) {
        mutableStateOf(false)
    }
    var manualFileNameInput by rememberSaveable(conflict.existingFileName, conflict.incomingFileName) {
        mutableStateOf("")
    }

    val validationResult = remember(manualFileNameInput, effectiveExistingNames) {
        ConflictAutoRenamer.validateManualName(
            customName = manualFileNameInput,
            existingNames = effectiveExistingNames
        )
    }

    val contentBody: @Composable () -> Unit = {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(ConflictAmoledScrim)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp)
                    .testTag("duplicate_file_conflict_dialog"),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = ConflictDialogSlate,
                    contentColor = ConflictTextPrimary
                ),
                border = BorderStroke(1.dp, ConflictSlateBorder),
                elevation = CardDefaults.cardElevation(defaultElevation = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ConflictOverwriteRed.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, ConflictOverwriteRed.copy(alpha = 0.45f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = stringResource(R.string.conflict_dialog_title),
                                tint = ConflictOverwriteRed,
                                modifier = Modifier
                                    .padding(8.dp)
                                    .size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.conflict_dialog_title),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = ConflictTextPrimary
                            )
                            Text(
                                text = stringResource(
                                    R.string.conflict_dialog_subtitle,
                                    conflict.existingFileName
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = ConflictTextSecondary
                            )
                        }
                    }

                    // Side-by-side Byte Size Comparison Card
                    ConflictByteComparisonCard(conflict = conflict)

                    HorizontalDivider(color = ConflictSlateBorder)

                    // 1. Save Over (Overwrite) (#EF4444)
                    Button(
                        onClick = { onResolve(ConflictResolutionAction.Overwrite) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ConflictOverwriteRed,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("conflict_overwrite_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.conflict_action_overwrite),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // 2. Rename Auto (#10B981) showing nextAvailableName suggestion
                    Button(
                        onClick = {
                            onResolve(ConflictResolutionAction.RenameAutomatically(autoSuggestedName))
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ConflictRenameAutoGreen,
                            contentColor = Color.Black
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("conflict_rename_auto_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.conflict_action_rename_auto, autoSuggestedName),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // 3. Rename Manually (#38BDF8) + expandable inline OutlinedTextField
                    OutlinedButton(
                        onClick = { isManualRenameExpanded = !isManualRenameExpanded },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.5.dp, ConflictRenameManualBlue),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = ConflictRenameManualBlue.copy(alpha = 0.10f),
                            contentColor = ConflictRenameManualBlue
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("conflict_rename_manual_toggle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.conflict_action_rename_manual),
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    AnimatedVisibility(
                        visible = isManualRenameExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        ManualRenameInlineSection(
                            manualFileNameInput = manualFileNameInput,
                            autoSuggestedPlaceholder = autoSuggestedName,
                            validationResult = validationResult,
                            onValueChange = { manualFileNameInput = it },
                            onConfirmValidName = { validName ->
                                onResolve(ConflictResolutionAction.RenameManually(validName))
                            }
                        )
                    }

                    // 4. Combine & Edit with AI Studio (#8B5CF6, visible when isTextDocument == true)
                    if (conflict.isTextDocument) {
                        Button(
                            onClick = { onResolve(ConflictResolutionAction.OpenAiCombineEditor) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ConflictAiCombineViolet,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("conflict_combine_ai_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.conflict_action_combine_ai),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // 5. Cancel
                    TextButton(
                        onClick = { onResolve(ConflictResolutionAction.Cancel) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = ConflictTextSecondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("conflict_cancel_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.conflict_action_cancel),
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }

    if (useDialogWindow) {
        Dialog(
            onDismissRequest = { onResolve(ConflictResolutionAction.Cancel) },
            properties = DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false
            )
        ) {
            contentBody()
        }
    } else {
        contentBody()
    }
}

@Composable
private fun ConflictByteComparisonCard(conflict: FileConflictState) {
    val existingSizeLabel = remember(conflict.existingByteSize) {
        ConflictAutoRenamer.formatByteSize(conflict.existingByteSize)
    }
    val incomingSizeLabel = remember(conflict.incomingByteSize) {
        ConflictAutoRenamer.formatByteSize(conflict.incomingByteSize)
    }
    val modifiedLabel = remember(conflict.existingLastModifiedMs) {
        ConflictAutoRenamer.formatLastModified(conflict.existingLastModifiedMs)
    }
    val deltaBytes = conflict.incomingByteSize - conflict.existingByteSize
    val deltaLabel = when {
        deltaBytes == 0L -> stringResource(R.string.conflict_delta_same_size)
        deltaBytes > 0L -> stringResource(
            R.string.conflict_delta_larger,
            ConflictAutoRenamer.formatByteDeltaAbs(conflict.existingByteSize, conflict.incomingByteSize)
        )
        else -> stringResource(
            R.string.conflict_delta_smaller,
            ConflictAutoRenamer.formatByteDeltaAbs(conflict.existingByteSize, conflict.incomingByteSize)
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("conflict_byte_comparison_card"),
        shape = RoundedCornerShape(14.dp),
        color = ConflictCardObsidian,
        border = BorderStroke(1.dp, ConflictSlateBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Existing File Column
            Column(
                modifier = Modifier
                    .weight(1f)
                    .testTag("conflict_existing_file_card"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.conflict_existing_file_header),
                    style = MaterialTheme.typography.labelSmall,
                    color = ConflictTextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = conflict.existingFileName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = ConflictTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = existingSizeLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = ConflictOverwriteRed,
                    modifier = Modifier.testTag("conflict_existing_size_text")
                )
                Text(
                    text = stringResource(R.string.conflict_last_modified_format, modifiedLabel),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = ConflictTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Incoming File Column
            Column(
                modifier = Modifier
                    .weight(1f)
                    .testTag("conflict_incoming_file_card"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.conflict_incoming_file_header),
                    style = MaterialTheme.typography.labelSmall,
                    color = ConflictTextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = conflict.incomingFileName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = ConflictTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = incomingSizeLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = ConflictRenameAutoGreen,
                    modifier = Modifier.testTag("conflict_incoming_size_text")
                )
                Text(
                    text = deltaLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = ConflictRenameManualBlue,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("conflict_byte_delta_text")
                )
            }
        }
    }
}

@Composable
private fun ManualRenameInlineSection(
    manualFileNameInput: String,
    autoSuggestedPlaceholder: String,
    validationResult: ManualRenameValidationResult,
    onValueChange: (String) -> Unit,
    onConfirmValidName: (String) -> Unit
) {
    val isInvalid = validationResult !is ManualRenameValidationResult.Valid
    val validationMessage = when (validationResult) {
        is ManualRenameValidationResult.BlankName ->
            stringResource(R.string.conflict_manual_error_blank)
        is ManualRenameValidationResult.CollidesWithExisting ->
            stringResource(R.string.conflict_manual_error_collision, validationResult.collidingName)
        is ManualRenameValidationResult.Valid ->
            stringResource(R.string.conflict_manual_valid_helper, validationResult.sanitizedFileName)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("conflict_manual_rename_section"),
        shape = RoundedCornerShape(14.dp),
        color = ConflictCardObsidian,
        border = BorderStroke(1.dp, ConflictRenameManualBlue.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = manualFileNameInput,
                onValueChange = onValueChange,
                singleLine = true,
                isError = isInvalid,
                label = {
                    Text(
                        text = stringResource(R.string.conflict_manual_input_label),
                        color = ConflictRenameManualBlue
                    )
                },
                placeholder = {
                    Text(
                        text = autoSuggestedPlaceholder,
                        color = ConflictTextSecondary.copy(alpha = 0.7f),
                        fontFamily = FontFamily.Monospace
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    color = ConflictTextPrimary
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ConflictRenameManualBlue,
                    unfocusedBorderColor = ConflictSlateBorder,
                    errorBorderColor = ConflictOverwriteRed,
                    cursorColor = ConflictRenameManualBlue
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (validationResult is ManualRenameValidationResult.Valid) {
                            onConfirmValidName(validationResult.sanitizedFileName)
                        }
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("conflict_manual_rename_input")
            )

            Text(
                text = validationMessage,
                style = MaterialTheme.typography.labelSmall,
                color = if (isInvalid) ConflictOverwriteRed else ConflictRenameAutoGreen,
                modifier = Modifier.testTag("conflict_manual_rename_validation_text")
            )

            Button(
                onClick = {
                    if (validationResult is ManualRenameValidationResult.Valid) {
                        onConfirmValidName(validationResult.sanitizedFileName)
                    }
                },
                enabled = validationResult is ManualRenameValidationResult.Valid,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ConflictRenameManualBlue,
                    contentColor = Color.Black,
                    disabledContainerColor = ConflictSlateBorder,
                    disabledContentColor = ConflictTextSecondary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("conflict_manual_rename_confirm_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.conflict_manual_confirm_button),
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
