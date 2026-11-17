package com.example.ui.auth

import android.app.PendingIntent
import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel managing Firebase Authentication state, Google Sign-In options scoped to
 * `https://www.googleapis.com/auth/drive.file`, Credential Manager UI bridging, Workspace
 * OAuth access token synchronization, and clean `FirebaseAuth` + `GoogleSignInClient` sign-out
 * for Samsung Galaxy Note 20 5G (`SM-N981U`).
 */
class AuthViewModel(
    firebaseAuthProvider: () -> FirebaseAuth? = {
        try {
            FirebaseAuth.getInstance()
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseAuth instance unavailable during initialization: ${e.message}")
            null
        }
    },
    private val credentialExchanger: (
        idToken: String,
        onSuccess: (FirebaseUser?) -> Unit,
        onError: (Exception) -> Unit
    ) -> Unit = { idToken, onSuccess, onError ->
        val authInstance = try {
            FirebaseAuth.getInstance()
        } catch (e: Exception) {
            onError(e)
            null
        }
        if (authInstance != null) {
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            authInstance.signInWithCredential(credential).addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    onSuccess(task.result?.user ?: authInstance.currentUser)
                } else {
                    onError(task.exception ?: Exception("Auth failed"))
                }
            }
        }
    }
) : ViewModel() {

    companion object {
        private const val TAG = "AuthViewModel"
        const val DRIVE_FILE_SCOPE = GoogleAuthManager.SCOPE_DRIVE_FILE
    }

    private val auth: FirebaseAuth? = firebaseAuthProvider()

    private val _currentUser = MutableStateFlow<FirebaseUser?>(auth?.currentUser)
    val currentUser: StateFlow<FirebaseUser?> = _currentUser.asStateFlow()

    private val _googleAccountName = MutableStateFlow<String?>(auth?.currentUser?.displayName)
    val googleAccountName: StateFlow<String?> = _googleAccountName.asStateFlow()

    private val _googleAccountEmail = MutableStateFlow<String?>(auth?.currentUser?.email)
    val googleAccountEmail: StateFlow<String?> = _googleAccountEmail.asStateFlow()

    val workspaceAccessToken: StateFlow<String?> = GoogleAuthManager.workspaceAccessToken

    val isDriveScopeAuthorized: StateFlow<Boolean> = GoogleAuthManager.workspaceAccessToken
        .map { !it.isNullOrBlank() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = !GoogleAuthManager.workspaceAccessToken.value.isNullOrBlank()
        )

    private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        val user = firebaseAuth.currentUser
        _currentUser.value = user
        _googleAccountName.value = if (user != null) {
            user.displayName?.takeIf { it.isNotBlank() } ?: _googleAccountName.value
        } else {
            null
        }
        _googleAccountEmail.value = if (user != null) {
            user.email?.takeIf { it.isNotBlank() } ?: _googleAccountEmail.value
        } else {
            null
        }
        GoogleAuthManager.notifyFirebaseUserAuthenticated(user)
    }

    init {
        auth?.addAuthStateListener(authStateListener)
    }

    /**
     * Builds [GoogleSignInOptions] configured with `DEFAULT_SIGN_IN`, the project's
     * `default_web_client_id`, email profile access, and the `drive.file` OAuth scope.
     */
    @Suppress("DEPRECATION")
    fun getGoogleSignInOptions(context: Context): GoogleSignInOptions {
        return GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(context.getString(R.string.default_web_client_id))
            .requestEmail()
            .requestScopes(Scope(DRIVE_FILE_SCOPE))
            .build()
    }

    /**
     * Convenience factory returning a [GoogleSignInClient] configured via [getGoogleSignInOptions].
     */
    @Suppress("DEPRECATION")
    fun getGoogleSignInClient(context: Context): GoogleSignInClient {
        return GoogleSignIn.getClient(context, getGoogleSignInOptions(context))
    }

    /**
     * Handles the completed [GoogleSignInAccount] task from a Google Sign-In intent result
     * and exchanges its ID token for a Firebase Authentication session.
     */
    @Suppress("DEPRECATION")
    fun handleGoogleSignInResult(
        completedTask: Task<GoogleSignInAccount>,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        handleGoogleSignInResult(
            context = null,
            completedTask = completedTask,
            onSuccess = onSuccess,
            onError = onError
        )
    }

    /**
     * Context-aware overload of [handleGoogleSignInResult] that also synchronizes the
     * `drive.file` Workspace OAuth access token upon successful Firebase authentication.
     */
    @Suppress("DEPRECATION")
    fun handleGoogleSignInResult(
        context: Context?,
        completedTask: Task<GoogleSignInAccount>,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        try {
            val account = completedTask.getResult(ApiException::class.java)
            val idToken = account?.idToken
            if (!idToken.isNullOrBlank()) {
                if (!account.displayName.isNullOrBlank()) {
                    _googleAccountName.value = account.displayName
                }
                if (!account.email.isNullOrBlank()) {
                    _googleAccountEmail.value = account.email
                }
                credentialExchanger(
                    idToken,
                    { firebaseUser ->
                        if (firebaseUser != null) {
                            _currentUser.value = firebaseUser
                            _googleAccountName.value = firebaseUser.displayName?.takeIf { it.isNotBlank() }
                                ?: account.displayName
                            _googleAccountEmail.value = firebaseUser.email?.takeIf { it.isNotBlank() }
                                ?: account.email
                            GoogleAuthManager.notifyFirebaseUserAuthenticated(firebaseUser)
                        }
                        if (context != null) {
                            syncDriveFileAccessToken(context.applicationContext)
                        }
                        onSuccess()
                    },
                    { error ->
                        onError(error)
                    }
                )
            } else {
                onError(Exception("Google ID token was null"))
            }
        } catch (e: ApiException) {
            onError(e)
        } catch (e: Exception) {
            onError(e)
        }
    }

    /**
     * Bridges interactive Jetpack [CredentialManager] Google Sign-In (`GetSignInWithGoogleOption`)
     * with [AuthViewModel] state and automatic `drive.file` Workspace token synchronization.
     */
    fun signInWithCredentialManager(
        context: Context,
        credentialManager: CredentialManager = CredentialManager.create(context),
        syncDriveToken: Boolean = true,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {},
        onCancelled: () -> Unit = {}
    ) {
        viewModelScope.launch {
            when (val result = GoogleAuthManager.onGoogleSignInClicked(context, credentialManager)) {
                is AuthResult.Success -> {
                    val user = result.user
                    _currentUser.value = user
                    _googleAccountName.value = user.displayName
                    _googleAccountEmail.value = user.email
                    if (syncDriveToken) {
                        syncDriveFileAccessToken(context.applicationContext)
                    }
                    onSuccess()
                }
                is AuthResult.Cancelled -> onCancelled()
                is AuthResult.Error -> onError(result.message)
            }
        }
    }

    /**
     * Synchronizes the `https://www.googleapis.com/auth/drive.file` OAuth 2.0 Bearer access token
     * into [GoogleAuthManager.workspaceAccessToken] so Google Drive v3 multipart uploads work
     * immediately after sign-in. If interactive user consent is needed, invokes [onResolutionRequired].
     */
    fun syncDriveFileAccessToken(
        context: Context,
        onResolutionRequired: ((PendingIntent) -> Unit)? = null,
        onTokenSynced: ((String?) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val authResult = GoogleAuthManager.requestDriveFileAuthorization(context)
            if (authResult != null) {
                if (authResult.hasResolution()) {
                    authResult.pendingIntent?.let { pendingIntent ->
                        onResolutionRequired?.invoke(pendingIntent)
                    }
                    onTokenSynced?.invoke(null)
                } else {
                    val token = authResult.accessToken?.takeIf { it.isNotBlank() }
                    if (token != null) {
                        GoogleAuthManager.setWorkspaceAccessToken(token)
                    }
                    onTokenSynced?.invoke(token)
                }
            } else {
                onTokenSynced?.invoke(null)
            }
        }
    }

    /**
     * Signs out of [FirebaseAuth] and resets cached account & Workspace token state.
     */
    fun signOut(onSignedOut: () -> Unit) {
        try {
            auth?.signOut()
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseAuth.signOut failed: ${e.message}")
        }
        _currentUser.value = null
        _googleAccountName.value = null
        _googleAccountEmail.value = null
        GoogleAuthManager.resetInMemorySessionState()
        onSignedOut()
    }

    /**
     * Signs out of [FirebaseAuth] and clears the cached [GoogleSignInClient] account session
     * (without clearing Credential Manager storage) so Google account switching works cleanly
     * on the Samsung Galaxy Note 20 5G (`SM-N981U`).
     */
    @Suppress("DEPRECATION")
    fun signOut(
        context: Context,
        onSignedOut: () -> Unit = {}
    ) {
        try {
            auth?.signOut()
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseAuth.signOut failed: ${e.message}")
        }
        _currentUser.value = null
        _googleAccountName.value = null
        _googleAccountEmail.value = null
        GoogleAuthManager.resetInMemorySessionState()

        try {
            getGoogleSignInClient(context.applicationContext)
                .signOut()
                .addOnCompleteListener {
                    onSignedOut()
                }
        } catch (e: Exception) {
            Log.w(TAG, "GoogleSignInClient.signOut completed with fallback: ${e.message}")
            onSignedOut()
        }
    }

    override fun onCleared() {
        super.onCleared()
        auth?.removeAuthStateListener(authStateListener)
    }
}
