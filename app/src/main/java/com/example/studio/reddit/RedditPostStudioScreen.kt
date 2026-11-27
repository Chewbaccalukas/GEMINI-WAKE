package com.example.studio.reddit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ai.GeminiService
import com.example.ui.components.showAudioGatedSnackbar
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RedditPostStudioScreen(
    onNavigateBack: () -> Unit,
    onOpenReplyWatcher: () -> Unit,
    geminiService: GeminiService? = null,
    onRequestVoiceIdea: ((onTranscript: (String) -> Unit) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(onBack = onNavigateBack)

    val drafts by RedditPostStudioManager.drafts.collectAsStateWithLifecycle()
    val watchedPosts by RedditReplyWatcherManager.watchedPosts.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        RedditPostStudioManager.loadDrafts(context)
        RedditReplyWatcherManager.loadWatchedPosts(context)
    }

    var activeDraftId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var ideaPrompt by rememberSaveable { mutableStateOf("") }
    var subredditInput by rememberSaveable { mutableStateOf("") }
    var flairInput by rememberSaveable { mutableStateOf("") }
    var titleInput by rememberSaveable { mutableStateOf("") }
    var bodyMarkdownInput by rememberSaveable { mutableStateOf("") }
    var undoPreviousPair by remember { mutableStateOf<Pair<String, String>?>(null) }
    var isBrainstorming by remember { mutableStateOf(false) }
    var showSavedDraftsTabOnCompact by rememberSaveable { mutableStateOf(false) }

    val activeWatchCount = watchedPosts.count { it.isActive }

    val copyToClipboard: (label: String, text: String, feedback: String) -> Unit = { label, text, feedback ->
        val copied = com.example.util.ClipboardHelper.copyPlainText(
            context = context,
            label = label,
            text = text
        )
        scope.launch {
            snackbarHostState.showAudioGatedSnackbar(
                context = context,
                message = if (copied) feedback else "Nothing to copy to clipboard",
                category = "REDDIT_STUDIO_CLIPBOARD"
            )
        }
    }

    val currentDraftSnapshot = {
        RedditPostDraft(
            id = activeDraftId,
            subreddit = RedditPostStudioManager.normalizeSubreddit(subredditInput),
            title = titleInput.trim(),
            bodyMarkdown = bodyMarkdownInput,
            flair = flairInput.trim()
        )
    }

    val loadDraftIntoEditor: (RedditPostDraft) -> Unit = { draft ->
        activeDraftId = draft.id
        subredditInput = draft.subreddit
        flairInput = draft.flair
        titleInput = draft.title
        bodyMarkdownInput = draft.bodyMarkdown
        undoPreviousPair = null
        showSavedDraftsTabOnCompact = false
    }

    val resetForNewDraft: () -> Unit = {
        activeDraftId = UUID.randomUUID().toString()
        ideaPrompt = ""
        subredditInput = ""
        flairInput = ""
        titleInput = ""
        bodyMarkdownInput = ""
        undoPreviousPair = null
    }

    val triggerBrainstorm: () -> Unit = {
        if (!isBrainstorming) {
            isBrainstorming = true
            scope.launch {
                try {
                    val generated = if (geminiService != null) {
                        RedditPostStudioManager.brainstormDraftWithGemini(
                            context = context,
                            geminiService = geminiService,
                            idea = ideaPrompt,
                            preferredSubreddit = subredditInput,
                            preferredFlair = flairInput
                        )
                    } else {
                        RedditPostStudioManager.brainstormDraftLocally(
                            idea = ideaPrompt,
                            preferredSubreddit = subredditInput,
                            preferredFlair = flairInput
                        )
                    }
                    undoPreviousPair = titleInput to bodyMarkdownInput
                    subredditInput = generated.subreddit
                    flairInput = generated.flair
                    titleInput = generated.title
                    bodyMarkdownInput = generated.bodyMarkdown
                    snackbarHostState.showAudioGatedSnackbar(
                        context = context,
                        message = "Draft generated for r/${generated.subreddit}",
                        category = "REDDIT_STUDIO_DRAFT"
                    )
                } finally {
                    isBrainstorming = false
                }
            }
        }
    }

    val applyRefinement: (RedditRefinementStyle) -> Unit = { style ->
        undoPreviousPair = titleInput to bodyMarkdownInput
        val (refinedTitle, refinedBody) = RedditPostStudioManager.refineDraft(
            title = titleInput,
            bodyMarkdown = bodyMarkdownInput,
            style = style
        )
        titleInput = refinedTitle
        bodyMarkdownInput = refinedBody
        scope.launch {
            snackbarHostState.showAudioGatedSnackbar(
                context = context,
                message = "Applied ${style.label} refinement",
                category = "REDDIT_STUDIO_REFINE"
            )
        }
    }

    val saveCurrentDraft: () -> Unit = {
        val draft = currentDraftSnapshot()
        if (draft.title.isBlank() && draft.bodyMarkdown.isBlank()) {
            scope.launch {
                snackbarHostState.showAudioGatedSnackbar(
                    context = context,
                    message = "Add a title or body before saving",
                    category = "REDDIT_STUDIO_SAVE"
                )
            }
        } else {
            RedditPostStudioManager.saveDraft(context, draft)
            scope.launch {
                snackbarHostState.showAudioGatedSnackbar(
                    context = context,
                    message = "Saved draft locally",
                    category = "REDDIT_STUDIO_SAVE"
                )
            }
        }
    }

    val openInReddit: () -> Unit = {
        val url = RedditPostStudioManager.buildRedditSubmitUrl(
            subreddit = subredditInput,
            title = titleInput,
            bodyMarkdown = bodyMarkdownInput
        )
        val launched = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!launched) {
            scope.launch {
                snackbarHostState.showAudioGatedSnackbar(
                    context = context,
                    message = "No browser app found to open Reddit",
                    category = "REDDIT_STUDIO_BROWSER"
                )
            }
        }
    }

    val shareDraft: () -> Unit = {
        val shareText = RedditPostStudioManager.buildSharePlainText(currentDraftSnapshot())
        val launched = runCatching {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, titleInput.trim())
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            context.startActivity(Intent.createChooser(sendIntent, "Share Reddit Draft"))
        }.isSuccess
        if (!launched) {
            scope.launch {
                snackbarHostState.showAudioGatedSnackbar(
                    context = context,
                    message = "Unable to launch share sheet",
                    category = "REDDIT_STUDIO_SHARE"
                )
            }
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("reddit_post_studio_screen"),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.reddit_studio_title),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.reddit_studio_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("reddit_studio_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.reddit_studio_back_cd)
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = onOpenReplyWatcher,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("reddit_studio_open_watcher_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Notifications,
                            contentDescription = stringResource(R.string.reddit_studio_open_watcher_cd, activeWatchCount),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (activeWatchCount > 0) {
                                "${stringResource(R.string.reddit_studio_watcher_button)} ($activeWatchCount)"
                            } else {
                                stringResource(R.string.reddit_studio_watcher_button)
                            }
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isExpandedTwoPane = maxWidth >= 600.dp

            val editorPaneContent: @Composable (Modifier) -> Unit = { paneModifier ->
                Column(
                    modifier = paneModifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Brainstorm / Voice Idea Card
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = ideaPrompt,
                                onValueChange = { ideaPrompt = it },
                                label = { Text(stringResource(R.string.reddit_studio_brainstorm_label)) },
                                placeholder = { Text(stringResource(R.string.reddit_studio_brainstorm_placeholder)) },
                                maxLines = 3,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reddit_studio_idea_input"),
                                trailingIcon = if (onRequestVoiceIdea != null) {
                                    {
                                        IconButton(
                                            onClick = {
                                                onRequestVoiceIdea { spoken ->
                                                    if (spoken.isNotBlank()) {
                                                        ideaPrompt = if (ideaPrompt.isBlank()) {
                                                            spoken
                                                        } else {
                                                            "$ideaPrompt $spoken"
                                                        }
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("reddit_studio_dictate_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Mic,
                                                contentDescription = stringResource(R.string.reddit_studio_dictate_cd)
                                            )
                                        }
                                    }
                                } else null
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilledTonalButton(
                                    onClick = triggerBrainstorm,
                                    enabled = !isBrainstorming,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("reddit_studio_generate_button")
                                ) {
                                    if (isBrainstorming) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(stringResource(R.string.reddit_studio_generating))
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Create,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.reddit_studio_generate_button))
                                    }
                                }

                                OutlinedButton(
                                    onClick = resetForNewDraft,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("reddit_studio_new_draft_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.reddit_studio_new_draft))
                                }
                            }
                        }
                    }

                    // Subreddit + Flair Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = subredditInput,
                            onValueChange = { subredditInput = it },
                            label = { Text(stringResource(R.string.reddit_studio_subreddit_label)) },
                            placeholder = { Text(stringResource(R.string.reddit_studio_subreddit_placeholder)) },
                            prefix = { Text("r/") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1.2f)
                                .testTag("reddit_studio_subreddit_input")
                        )
                        OutlinedTextField(
                            value = flairInput,
                            onValueChange = { flairInput = it },
                            label = { Text(stringResource(R.string.reddit_studio_flair_label)) },
                            placeholder = { Text(stringResource(R.string.reddit_studio_flair_placeholder)) },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("reddit_studio_flair_input")
                        )
                    }

                    // Title Field
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text(stringResource(R.string.reddit_studio_title_label)) },
                        placeholder = { Text(stringResource(R.string.reddit_studio_title_placeholder)) },
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reddit_studio_title_input")
                    )

                    // Quick Refinement Chips
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.reddit_studio_refinements_label),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            RedditRefinementStyle.entries.forEach { style ->
                                FilterChip(
                                    selected = false,
                                    onClick = { applyRefinement(style) },
                                    label = { Text(style.label) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag(style.chipTestTag)
                                )
                            }
                            if (undoPreviousPair != null) {
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        val prev = undoPreviousPair
                                        if (prev != null) {
                                            titleInput = prev.first
                                            bodyMarkdownInput = prev.second
                                            undoPreviousPair = null
                                        }
                                    },
                                    label = { Text(stringResource(R.string.reddit_studio_undo_refine)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("reddit_refine_undo_chip")
                                )
                            }
                        }
                    }

                    // Markdown Body Field
                    OutlinedTextField(
                        value = bodyMarkdownInput,
                        onValueChange = { bodyMarkdownInput = it },
                        label = { Text(stringResource(R.string.reddit_studio_body_label)) },
                        placeholder = { Text(stringResource(R.string.reddit_studio_body_placeholder)) },
                        minLines = if (isExpandedTwoPane) 8 else 6,
                        maxLines = 16,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reddit_studio_body_input")
                    )

                    // 1-Tap Copy / Share / Open / Save Actions (>= 48dp touch targets)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = saveCurrentDraft,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("reddit_save_draft_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.reddit_studio_save_draft))
                        }

                        FilledTonalButton(
                            onClick = {
                                copyToClipboard("Reddit Title", titleInput.trim(), "Title copied")
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("reddit_copy_title_button")
                        ) {
                            Text(stringResource(R.string.reddit_studio_copy_title))
                        }

                        FilledTonalButton(
                            onClick = {
                                copyToClipboard("Reddit Markdown", bodyMarkdownInput.trim(), "Markdown body copied")
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("reddit_copy_markdown_button")
                        ) {
                            Text(stringResource(R.string.reddit_studio_copy_markdown))
                        }

                        OutlinedButton(
                            onClick = shareDraft,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("reddit_share_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.reddit_studio_share))
                        }

                        Button(
                            onClick = openInReddit,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("reddit_open_submit_button")
                        ) {
                            Text(stringResource(R.string.reddit_studio_open_reddit))
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            val savedDraftsPaneContent: @Composable (Modifier) -> Unit = { paneModifier ->
                LazyColumn(
                    modifier = paneModifier,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "drafts_header") {
                        Text(
                            text = stringResource(R.string.reddit_studio_saved_drafts_header, drafts.size),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    if (drafts.isEmpty()) {
                        item(key = "drafts_empty") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reddit_studio_empty_drafts")
                            ) {
                                Text(
                                    text = stringResource(R.string.reddit_studio_saved_drafts_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                    } else {
                        items(items = drafts, key = { it.id }) { draft ->
                            RedditPostDraftCard(
                                draft = draft,
                                isSelected = draft.id == activeDraftId,
                                onLoadDraft = { loadDraftIntoEditor(draft) },
                                onCopyMarkdown = {
                                    copyToClipboard(
                                        "Reddit Draft Markdown",
                                        RedditPostStudioManager.buildSharePlainText(draft),
                                        "Copied draft for r/${draft.subreddit.ifBlank { "reddit" }}"
                                    )
                                },
                                onDeleteDraft = {
                                    RedditPostStudioManager.deleteDraft(context, draft.id)
                                }
                            )
                        }
                    }
                }
            }

            if (isExpandedTwoPane) {
                // Lenovo IdeaTab Gen 2 (800x1280dp+) Two-Pane Workbench
                Row(modifier = Modifier.fillMaxSize()) {
                    editorPaneContent(
                        Modifier
                            .weight(1.15f)
                            .fillMaxHeight()
                    )
                    HorizontalDivider(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(1.dp)
                    )
                    savedDraftsPaneContent(
                        Modifier
                            .weight(0.85f)
                            .fillMaxHeight()
                    )
                }
            } else {
                // Samsung Galaxy Note 20 5G (412x915dp) Single-Pane Toggleable View
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = !showSavedDraftsTabOnCompact,
                            onClick = { showSavedDraftsTabOnCompact = false },
                            label = { Text("Compose Draft") },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("reddit_studio_tab_compose")
                        )
                        FilterChip(
                            selected = showSavedDraftsTabOnCompact,
                            onClick = { showSavedDraftsTabOnCompact = true },
                            label = { Text("Saved (${drafts.size})") },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("reddit_studio_tab_saved")
                        )
                    }

                    if (showSavedDraftsTabOnCompact) {
                        savedDraftsPaneContent(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    } else {
                        editorPaneContent(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}
