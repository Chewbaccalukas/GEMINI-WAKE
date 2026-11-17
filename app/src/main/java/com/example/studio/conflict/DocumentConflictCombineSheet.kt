package com.example.studio.conflict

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
 * Phase 1.6 Document Conflict & AI Combine Sheet for Samsung Galaxy Note 20 5G (`SM-N981U`).
 *
 * Features:
 * - Side-by-side scrollable preview cards for Existing Version and Incoming Version.
 * - "AI Smart Merge Both Drafts" action invoking [onRequestAiMerge] with a non-blocking
 *   inline [CircularProgressIndicator] while synthesizing.
 * - Editable target Output Filename field defaulting to [FileConflictState.existingFileName]
 *   plus a quick one-tap chip to switch to [ConflictAutoRenamer.nextAvailableName].
 * - Editable [OutlinedTextField] pre-populated with a structured merge draft and updated live
 *   when AI synthesis returns.
 * - Cancel and Save Combined File (`#10B981`) buttons with `>= 48.dp` accessible touch targets.
 */
@Composable
fun DocumentConflictCombineSheet(
    conflict: FileConflictState,
    existingFileNames: Collection<String> = emptyList(),
    onRequestAiMerge: (
        existingText: String,
        incomingText: String,
        onResult: (String) -> Unit
    ) -> Unit,
    onSaveCombinedFile: (targetFileName: String, combinedContent: String) -> Unit,
    onCancel: () -> Unit,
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

    val autoSuggestedName = remember(conflict.existingFileName, effectiveExistingNames) {
        ConflictAutoRenamer.nextAvailableName(
            originalName = conflict.existingFileName.ifBlank { conflict.incomingFileName },
            existingNames = effectiveExistingNames
        )
    }

    val initialStructuredDraft = remember(conflict.existingTextPreview, conflict.incomingTextContent) {
        ConflictAutoRenamer.buildStructuredCombinedDraft(
            existingText = conflict.existingTextPreview,
            incomingText = conflict.incomingTextContent
        )
    }

    var targetFileName by rememberSaveable(conflict.existingFileName) {
        mutableStateOf(conflict.existingFileName.ifBlank { conflict.incomingFileName })
    }
    var combinedOutputText by rememberSaveable(conflict.existingFileName, conflict.incomingFileName) {
        mutableStateOf(initialStructuredDraft)
    }
    var isSynthesizingAi by remember { mutableStateOf(false) }

    val canSaveCombined = targetFileName.trim().isNotEmpty() && combinedOutputText.trim().isNotEmpty()

    val sheetBody: @Composable () -> Unit = {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(ConflictAmoledScrim)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.BottomCenter
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .testTag("document_conflict_combine_sheet"),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = ConflictDialogSlate,
                    contentColor = ConflictTextPrimary
                ),
                border = BorderStroke(1.dp, ConflictSlateBorder),
                elevation = CardDefaults.cardElevation(defaultElevation = 20.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Sheet Drag Handle Pill
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(40.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(ConflictSlateBorder)
                    )

                    // Header Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.combine_sheet_title),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = ConflictTextPrimary
                            )
                            Text(
                                text = stringResource(R.string.combine_sheet_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = ConflictTextSecondary
                            )
                        }
                        IconButton(
                            onClick = onCancel,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("combine_header_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.combine_cancel_button),
                                tint = ConflictTextSecondary
                            )
                        }
                    }

                    // Side-by-Side Preview Cards: Existing Version vs Incoming Version
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("combine_side_by_side_previews_row"),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        VersionPreviewCard(
                            header = stringResource(R.string.combine_existing_card_title),
                            fileName = conflict.existingFileName,
                            byteSize = conflict.existingByteSize,
                            previewContent = conflict.existingTextPreview,
                            accentColor = ConflictOverwriteRed,
                            cardTestTag = "combine_existing_preview_card",
                            textTestTag = "combine_existing_preview_text",
                            modifier = Modifier.weight(1f)
                        )
                        VersionPreviewCard(
                            header = stringResource(R.string.combine_incoming_card_title),
                            fileName = conflict.incomingFileName,
                            byteSize = conflict.incomingByteSize,
                            previewContent = conflict.incomingTextContent,
                            accentColor = ConflictRenameAutoGreen,
                            cardTestTag = "combine_incoming_preview_card",
                            textTestTag = "combine_incoming_preview_text",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // AI Smart Merge Both Drafts Button + Non-Blocking CircularProgressIndicator
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (!isSynthesizingAi) {
                                    isSynthesizingAi = true
                                    onRequestAiMerge(
                                        conflict.existingTextPreview,
                                        conflict.incomingTextContent
                                    ) { mergedText ->
                                        if (mergedText.isNotBlank()) {
                                            combinedOutputText = mergedText
                                        }
                                        isSynthesizingAi = false
                                    }
                                }
                            },
                            enabled = !isSynthesizingAi,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ConflictAiCombineViolet,
                                contentColor = Color.White,
                                disabledContainerColor = ConflictAiCombineViolet.copy(alpha = 0.50f),
                                disabledContentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("combine_ai_smart_merge_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.combine_ai_smart_merge_button),
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (isSynthesizingAi) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp)
                                    .testTag("combine_ai_progress_row"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.5.dp,
                                    color = ConflictAiCombineViolet,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .testTag("combine_ai_progress_indicator")
                                )
                                Text(
                                    text = stringResource(R.string.combine_ai_merging_status),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ConflictAiCombineViolet,
                                    modifier = Modifier.testTag("combine_ai_merging_status_text")
                                )
                            }
                        }
                    }

                    // Editable Target Output Filename (defaults to existing filename + quick auto-name chip)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = targetFileName,
                            onValueChange = { targetFileName = it },
                            singleLine = true,
                            isError = targetFileName.trim().isEmpty(),
                            label = {
                                Text(
                                    text = stringResource(R.string.combine_target_filename_label),
                                    color = ConflictRenameManualBlue
                                )
                            },
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                color = ConflictTextPrimary
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = ConflictRenameManualBlue,
                                unfocusedBorderColor = ConflictSlateBorder,
                                errorBorderColor = ConflictOverwriteRed,
                                cursorColor = ConflictRenameManualBlue
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("combine_output_filename_input")
                        )

                        AssistChip(
                            onClick = { targetFileName = autoSuggestedName },
                            label = {
                                Text(
                                    text = stringResource(R.string.combine_use_auto_name_chip, autoSuggestedName),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = ConflictCardObsidian,
                                labelColor = ConflictRenameAutoGreen
                            ),
                            border = BorderStroke(1.dp, ConflictRenameAutoGreen.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("combine_use_auto_filename_chip")
                        )
                    }

                    // Editable Combined Output OutlinedTextField
                    OutlinedTextField(
                        value = combinedOutputText,
                        onValueChange = { combinedOutputText = it },
                        minLines = 6,
                        maxLines = 12,
                        label = {
                            Text(
                                text = stringResource(R.string.combine_output_editor_label),
                                color = ConflictRenameAutoGreen
                            )
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            color = ConflictTextPrimary
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ConflictRenameAutoGreen,
                            unfocusedBorderColor = ConflictSlateBorder,
                            cursorColor = ConflictRenameAutoGreen,
                            focusedContainerColor = ConflictCardObsidian,
                            unfocusedContainerColor = ConflictCardObsidian
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 148.dp)
                            .testTag("combine_merged_output_input")
                    )

                    // Footer Action Row: Cancel & Save Combined File (#10B981)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onCancel,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, ConflictSlateBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = ConflictTextPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("combine_cancel_button")
                        ) {
                            Text(
                                text = stringResource(R.string.combine_cancel_button),
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Button(
                            onClick = {
                                if (canSaveCombined) {
                                    onSaveCombinedFile(targetFileName.trim(), combinedOutputText)
                                }
                            },
                            enabled = canSaveCombined,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ConflictRenameAutoGreen,
                                contentColor = Color.Black,
                                disabledContainerColor = ConflictSlateBorder,
                                disabledContentColor = ConflictTextSecondary
                            ),
                            modifier = Modifier
                                .weight(1.4f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("combine_save_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Save,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.combine_save_button),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    if (useDialogWindow) {
        Dialog(
            onDismissRequest = onCancel,
            properties = DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false
            )
        ) {
            sheetBody()
        }
    } else {
        sheetBody()
    }
}

@Composable
private fun VersionPreviewCard(
    header: String,
    fileName: String,
    byteSize: Long,
    previewContent: String,
    accentColor: Color,
    cardTestTag: String,
    textTestTag: String,
    modifier: Modifier = Modifier
) {
    val formattedSize = remember(byteSize) {
        ConflictAutoRenamer.formatByteSize(byteSize)
    }
    val displayBody = previewContent.ifBlank {
        stringResource(R.string.combine_empty_preview_placeholder)
    }

    Surface(
        modifier = modifier
            .height(144.dp)
            .testTag(cardTestTag),
        shape = RoundedCornerShape(14.dp),
        color = ConflictCardObsidian,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = header,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$fileName • $formattedSize",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                ),
                color = ConflictTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = displayBody,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    color = ConflictTextPrimary,
                    modifier = Modifier.testTag(textTestTag)
                )
            }
        }
    }
}
