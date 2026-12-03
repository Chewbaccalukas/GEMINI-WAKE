package com.example.ui.auth

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import com.example.R
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class ReauthBannerState(
    val isVisible: Boolean = false,
    val message: String = "",
    val isRefreshingToken: Boolean = false
)

/**
 * Unified Auth & Session Repository consolidating Google/Firebase logout, token lifecycle monitoring,
 * and non-blocking silent `IdToken` refresh on Firestore `PERMISSION_DENIED`.
 *
 * Standing invariants:
 * - Never blocks local offline features (chats, `pinned_turns.json`, `local_settings_and_voice.json`,
 *   or imports/exports) when an auth token expires or Firestore returns `PERMISSION_DENIED`.
 * - Attaches an [FirebaseAuth.IdTokenListener] once per process to observe token changes cleanly.
 * - On `PERMISSION_DENIED`, silently attempts `user.getIdToken(true)` in the background and only
 *   surfaces a non-blocking `[Re-auth]` banner if silent token renewal fails.
 */
object AuthRepository {
    private const val TAG = "AuthRepository"
    private const val SILENT_REFRESH_COOLDOWN_MS = 30_000L

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var lastSilentRefreshAttemptMs = 0L

    private val _currentUser = MutableStateFlow(
        runCatching { Firebase.auth.currentUser }.getOrNull()
    )
    val currentUser: StateFlow<FirebaseUser?> = _currentUser.asStateFlow()

    private val _reauthBannerState = MutableStateFlow(ReauthBannerState())
    val reauthBannerState: StateFlow<ReauthBannerState> = _reauthBannerState.asStateFlow()

    private val idTokenListener = FirebaseAuth.IdTokenListener { firebaseAuth ->
        val user = firebaseAuth.currentUser
        _currentUser.value = user
        GoogleAuthManager.notifyFirebaseUserAuthenticated(user)
        if (user == null) {
            // If user explicitly signed out, clear any stale re-auth banner
            _reauthBannerState.value = ReauthBannerState(isVisible = false)
        }
    }

    fun initialize(context: Context? = null) {
        if (!initialized.compareAndSet(false, true)) return
        runCatching {
            val auth = FirebaseAuth.getInstance()
            _currentUser.value = auth.currentUser
            auth.addIdTokenListener(idTokenListener)
        }.onFailure { err ->
            Log.w(TAG, "IdTokenListener attach skipped: ${err.message}")
        }
    }

    /**
     * Checks if [throwable] represents a Firestore auth/permission failure (`PERMISSION_DENIED` or
     * `UNAUTHENTICATED`).
     */
    fun isPermissionDeniedOrUnauthenticated(throwable: Throwable?): Boolean {
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth < 6) {
            if (current is FirebaseFirestoreException) {
                if (current.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    current.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
                ) {
                    return true
                }
            }
            val msg = current.message.orEmpty().uppercase()
            if (msg.contains("PERMISSION_DENIED") ||
                msg.contains("INSUFFICIENT PERMISSIONS") ||
                msg.contains("UNAUTHENTICATED")
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    /**
     * Non-blocking hook called when Firestore sync hits `PERMISSION_DENIED`.
     * Silently triggers `user.getIdToken(true)` without blocking local offline UI; surfaces a
     * non-blocking `[Re-auth]` banner only if silent renewal fails.
     */
    fun onFirestorePermissionDenied(
        context: Context? = null,
        exception: Throwable? = null
    ) {
        initialize(context)
        val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        if (user == null) {
            return
        }
        if (exception != null && !isPermissionDeniedOrUnauthenticated(exception)) {
            return
        }
        repoScope.launch {
            refreshIdTokenSilently(user)
        }
    }

    suspend fun refreshIdTokenSilently(user: FirebaseUser? = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()): Boolean {
        if (user == null) return false
        return refreshMutex.withLock {
            val now = System.currentTimeMillis()
            if (now - lastSilentRefreshAttemptMs < SILENT_REFRESH_COOLDOWN_MS && _reauthBannerState.value.isVisible) {
                return@withLock false
            }
            lastSilentRefreshAttemptMs = now
            _reauthBannerState.value = _reauthBannerState.value.copy(isRefreshingToken = true)
            val refreshed = try {
                val result = withContext(Dispatchers.IO) {
                    user.getIdToken(true).await()
                }
                !result?.token.isNullOrBlank()
            } catch (e: Exception) {
                Log.w(TAG, "Silent getIdToken(true) failed: ${e.message}")
                false
            }
            if (refreshed) {
                _reauthBannerState.value = ReauthBannerState(isVisible = false, isRefreshingToken = false)
            } else {
                _reauthBannerState.value = ReauthBannerState(
                    isVisible = true,
                    message = "Cloud sync auth expired. Local chats, pins & settings stay active.",
                    isRefreshingToken = false
                )
            }
            refreshed
        }
    }

    fun dismissReauthBanner() {
        _reauthBannerState.value = ReauthBannerState(isVisible = false, message = "", isRefreshingToken = false)
    }

    /**
     * Non-blocking interactive `[Re-auth]` recovery triggered from the subtle top banner.
     */
    suspend fun reauthenticateInteractive(activityContext: Context): AuthResult {
        _reauthBannerState.value = _reauthBannerState.value.copy(isRefreshingToken = true)
        val result = GoogleAuthManager.onGoogleSignInClicked(activityContext)
        when (result) {
            is AuthResult.Success -> {
                _currentUser.value = result.user
                _reauthBannerState.value = ReauthBannerState(isVisible = false, message = "", isRefreshingToken = false)
            }
            is AuthResult.Cancelled -> {
                _reauthBannerState.value = _reauthBannerState.value.copy(isRefreshingToken = false)
            }
            is AuthResult.Error -> {
                _reauthBannerState.value = ReauthBannerState(
                    isVisible = true,
                    message = result.message.take(120),
                    isRefreshingToken = false
                )
            }
        }
        return result
    }

    /**
     * Single consolidated Logout / Token Clear method used across Home, Vault, Drawer, and
     * Factory Settings Reset (`Reset Settings to Defaults`).
     * Clears `FirebaseAuth`, `GoogleSignInClient`, Credential Manager session state, and
     * in-memory Workspace OAuth tokens inside [NonCancellable], while preserving local Room
     * SQLite chats, `pinned_turns.json`, and `filesDir` workspace files.
     */
    @Suppress("DEPRECATION")
    suspend fun signOut(
        context: Context,
        clearCredentialState: Boolean = true
    ) = withContext(NonCancellable) {
        val appCtx = context.applicationContext ?: context
        try {
            FirebaseAuth.getInstance().signOut()
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseAuth.signOut failed: ${e.message}")
        }
        _currentUser.value = null
        _reauthBannerState.value = ReauthBannerState(isVisible = false)
        GoogleAuthManager.resetInMemorySessionState()

        if (clearCredentialState) {
            try {
                CredentialManager.create(appCtx).clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(TAG, "CredentialManager.clearCredentialState fallback: ${e.message}")
            }
        }

        try {
            val webClientId = appCtx.getString(R.string.default_web_client_id)
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(webClientId)
                .requestEmail()
                .requestScopes(Scope(GoogleAuthManager.SCOPE_DRIVE_FILE))
                .build()
            GoogleSignIn.getClient(appCtx, gso).signOut().await()
        } catch (e: Exception) {
            Log.w(TAG, "GoogleSignInClient.signOut fallback: ${e.message}")
        }
    }

    fun signOutAsync(
        context: Context,
        clearCredentialState: Boolean = true,
        onSignedOut: () -> Unit = {}
    ) {
        repoScope.launch {
            signOut(context = context, clearCredentialState = clearCredentialState)
            withContext(Dispatchers.Main) {
                onSignedOut()
            }
        }
    }
}
