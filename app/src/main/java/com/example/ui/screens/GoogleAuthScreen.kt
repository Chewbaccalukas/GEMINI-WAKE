package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.credentials.CredentialManager
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.auth.AuthResult
import com.example.ui.auth.AuthViewModel
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.components.GemiObsidianChromeTokens
import com.example.ui.components.isCompactPhoneLandscape
import com.google.android.gms.auth.api.signin.GoogleSignIn

@Suppress("DEPRECATION")
@Composable
fun GoogleAuthScreen(
    onSignedIn: () -> Unit = {},
    authViewModel: AuthViewModel = viewModel()
) {
    val context = LocalContext.current
    var isAutoSigningIn by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val driveGoogleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { activityResult ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(activityResult.data)
        authViewModel.handleGoogleSignInResult(
            context = context,
            completedTask = task,
            onSuccess = {
                errorMessage = null
                onSignedIn()
            },
            onError = { e ->
                errorMessage = e.localizedMessage ?: "Google Sign-In with Drive scope failed."
            }
        )
    }

    // Phase 1 confirmed behavior: Try silent auto sign-in first via GetGoogleIdOption,
    // then fall back to the interactive "Sign in with Google" button.
    LaunchedEffect(Unit) {
        isAutoSigningIn = true
        val autoResult = GoogleAuthManager.attemptAutoSignIn(context)
        isAutoSigningIn = false
        if (autoResult is AuthResult.Success) {
            authViewModel.syncDriveFileAccessToken(context.applicationContext)
            onSignedIn()
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("google_auth_screen"),
        color = MaterialTheme.colorScheme.background
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
        ) {
            val isCompactLandscape = isCompactPhoneLandscape(maxWidth = maxWidth, maxHeight = maxHeight)
            val scrollState = rememberScrollState()

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(
                        horizontal = if (isCompactLandscape) 16.dp else 24.dp,
                        vertical = if (isCompactLandscape) 12.dp else 28.dp
                    )
                    .testTag("google_auth_scroll_container"),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = if (isCompactLandscape) 760.dp else 480.dp),
                    shape = RoundedCornerShape(if (isCompactLandscape) 20.dp else 28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    border = BorderStroke(
                        width = 1.dp,
                        color = GemiObsidianChromeTokens.ElectricCyan.copy(alpha = 0.28f)
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
                ) {
                    val signInControls: @Composable () -> Unit = {
                        AnimatedVisibility(visible = errorMessage != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer)
                                    .border(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = errorMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.testTag("google_sign_in_error_text")
                                )
                            }
                        }

                        GoogleSignInButton(
                            authViewModel = authViewModel,
                            isAutoSigningIn = isAutoSigningIn,
                            onAuthSuccess = {
                                errorMessage = null
                                onSignedIn()
                            },
                            onAuthError = { msg ->
                                errorMessage = msg
                            },
                            onAuthStarted = {
                                errorMessage = null
                            }
                        )

                        if (errorMessage != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    errorMessage = null
                                    runCatching {
                                        driveGoogleSignInLauncher.launch(
                                            authViewModel.getGoogleSignInClient(context).signInIntent
                                        )
                                    }.onFailure { err ->
                                        errorMessage = err.localizedMessage ?: "Unable to launch Google Sign-In."
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("google_drive_fallback_sign_in_button")
                            ) {
                                Text(
                                    text = "Use Google Play Services Sign-In (Drive Scope)",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }

                    val featureRows: @Composable () -> Unit = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(if (isCompactLandscape) 8.dp else 12.dp)
                        ) {
                            FeatureRow(
                                icon = Icons.Default.CloudSync,
                                title = "Hybrid Room + Firestore Sync",
                                subtitle = "Instant offline microphone wake-word detection backed by real-time cloud sync"
                            )
                            FeatureRow(
                                icon = Icons.Default.GraphicEq,
                                title = "Multi-Chat Custom Wake Words",
                                subtitle = "Preserve custom wake phrases, sensitivities, and linked chat conversations"
                            )
                            FeatureRow(
                                icon = Icons.Default.Lock,
                                title = "Private Per-Account Security",
                                subtitle = "Zero-trust Firestore rules isolate your chats, messages, and wake words"
                            )
                        }
                    }

                    if (isCompactLandscape) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.linearGradient(
                                                colors = listOf(
                                                    GemiObsidianChromeTokens.ElectricCyan,
                                                    GemiObsidianChromeTokens.SignalEmerald
                                                )
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = "Gemini Wake Word Studio",
                                        tint = GemiObsidianChromeTokens.ObsidianSurface,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "Gemini Wake Cloud Sync",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Sign in with Google to sync wake words, chats, and voice history across devices.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                signInControls()
                            }
                            Box(modifier = Modifier.weight(1.05f)) {
                                featureRows()
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            colors = listOf(
                                                GemiObsidianChromeTokens.ElectricCyan,
                                                GemiObsidianChromeTokens.SignalEmerald
                                            )
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = "Gemini Wake Word Studio",
                                    tint = GemiObsidianChromeTokens.ObsidianSurface,
                                    modifier = Modifier.size(36.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(20.dp))

                            Text(
                                text = "Gemini Wake Cloud Sync",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            Text(
                                text = "Sign in with your Google Account to sync your custom wake words, multi-chat sessions, and voice history across devices with Cloud Firestore.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(24.dp))

                            featureRows()

                            Spacer(modifier = Modifier.height(28.dp))

                            signInControls()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GoogleSignInButton(
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    modifier: Modifier = Modifier,
    isAutoSigningIn: Boolean = false,
    onAuthStarted: () -> Unit = {},
    authViewModel: AuthViewModel = viewModel()
) {
    val context = LocalContext.current
    val credentialManager = remember(context) { CredentialManager.create(context) }
    var isInteractiveLoading by remember { mutableStateOf(false) }
    val isBusy = isAutoSigningIn || isInteractiveLoading

    Button(
        onClick = {
            if (!isBusy) {
                onAuthStarted()
                isInteractiveLoading = true
                authViewModel.signInWithCredentialManager(
                    context = context,
                    credentialManager = credentialManager,
                    syncDriveToken = true,
                    onSuccess = {
                        isInteractiveLoading = false
                        onAuthSuccess()
                    },
                    onError = { errorMsg ->
                        isInteractiveLoading = false
                        onAuthError(errorMsg)
                    },
                    onCancelled = {
                        isInteractiveLoading = false
                    }
                )
            }
        },
        enabled = !isBusy,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary
        ),
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .testTag("google_sign_in_button")
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.onPrimary
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = if (isAutoSigningIn) "Checking saved Google account..." else "Connecting to Google...",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        } else {
            Icon(
                imageVector = Icons.Default.AccountCircle,
                contentDescription = "Sign in with Google",
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Sign in with Google",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun FeatureRow(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
