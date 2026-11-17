package com.example.ui.auth

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.api.Status
import com.google.android.gms.tasks.Tasks
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthViewModelTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        GoogleAuthManager.resetInMemorySessionState()
    }

    @After
    fun tearDown() {
        GoogleAuthManager.resetInMemorySessionState()
    }

    @Test
    fun `zero-arg constructor instantiates cleanly for ViewModelProvider reflection`() {
        val instance = AuthViewModel::class.java.getDeclaredConstructor().newInstance()
        assertNotNull(instance)
        assertNull(instance.currentUser.value)
    }

    @Test
    fun `getGoogleSignInOptions configures default_web_client_id email and drive file scope`() {
        val viewModel = AuthViewModel(firebaseAuthProvider = { null })
        val gso = viewModel.getGoogleSignInOptions(context)

        val expectedClientId = context.getString(R.string.default_web_client_id)
        assertEquals(expectedClientId, gso.serverClientId)
        assertTrue("GoogleSignInOptions must request ID token", gso.isIdTokenRequested)
        assertTrue(
            "GoogleSignInOptions must include email scope",
            gso.scopeArray.any { it.scopeUri == "email" }
        )
        assertTrue(
            "GoogleSignInOptions must include https://www.googleapis.com/auth/drive.file scope",
            gso.scopeArray.contains(Scope("https://www.googleapis.com/auth/drive.file"))
        )
    }

    @Test
    fun `handleGoogleSignInResult propagates ApiException and null ID token errors`() {
        val viewModel = AuthViewModel(firebaseAuthProvider = { null })

        // 1. Failed task with ApiException
        var capturedError: Exception? = null
        var successCalled = false
        val failedTask = Tasks.forException<GoogleSignInAccount>(
            ApiException(Status.RESULT_CANCELED)
        )
        viewModel.handleGoogleSignInResult(
            completedTask = failedTask,
            onSuccess = { successCalled = true },
            onError = { err -> capturedError = err }
        )
        assertFalse(successCalled)
        assertTrue(capturedError is ApiException)

        // 2. Account with null idToken
        capturedError = null
        val nullTokenAccount = GoogleSignInAccount.createDefault()
        val nullTokenTask = Tasks.forResult(nullTokenAccount)
        viewModel.handleGoogleSignInResult(
            completedTask = nullTokenTask,
            onSuccess = { successCalled = true },
            onError = { err -> capturedError = err }
        )
        assertFalse(successCalled)
        assertNotNull(capturedError)
        assertEquals("Google ID token was null", capturedError?.message)
    }

    @Test
    fun `handleGoogleSignInResult exchanges valid ID token updates account flows and signOut clears state`() {
        var exchangedToken: String? = null
        val viewModel = AuthViewModel(
            firebaseAuthProvider = { null },
            credentialExchanger = { idToken, onSuccess, _ ->
                exchangedToken = idToken
                onSuccess(null)
            }
        )

        val validAccount = createTestGoogleSignInAccount(
            idToken = "mock-valid-id-token",
            email = "gemi.note20@example.com",
            displayName = "Gemi Note20 User"
        )

        var successInvoked = false
        var errorInvoked: Exception? = null
        viewModel.handleGoogleSignInResult(
            completedTask = Tasks.forResult(validAccount),
            onSuccess = { successInvoked = true },
            onError = { err -> errorInvoked = err }
        )

        assertNull(errorInvoked)
        assertTrue(successInvoked)
        assertEquals("mock-valid-id-token", exchangedToken)
        assertEquals("Gemi Note20 User", viewModel.googleAccountName.value)
        assertEquals("gemi.note20@example.com", viewModel.googleAccountEmail.value)

        // Simulate Workspace drive.file token sync
        GoogleAuthManager.setWorkspaceAccessToken("ya29.mock_drive_file_token")
        assertEquals("ya29.mock_drive_file_token", viewModel.workspaceAccessToken.value)
        assertTrue(viewModel.isDriveScopeAuthorized.value)

        // Verify zero-context signOut clears account metadata and Workspace token
        var signOutCompleted = false
        viewModel.signOut {
            signOutCompleted = true
        }

        assertTrue(signOutCompleted)
        assertNull(viewModel.currentUser.value)
        assertNull(viewModel.googleAccountName.value)
        assertNull(viewModel.googleAccountEmail.value)
        assertNull(viewModel.workspaceAccessToken.value)
        assertFalse(viewModel.isDriveScopeAuthorized.value)

        // Re-populate token & account and verify context-aware signOut(context) clears state cleanly
        GoogleAuthManager.setWorkspaceAccessToken("ya29.second_drive_token")
        viewModel.handleGoogleSignInResult(
            completedTask = Tasks.forResult(validAccount),
            onSuccess = {},
            onError = {}
        )
        assertEquals("gemi.note20@example.com", viewModel.googleAccountEmail.value)
        assertTrue(viewModel.isDriveScopeAuthorized.value)

        viewModel.signOut(context) {}
        assertNull(viewModel.currentUser.value)
        assertNull(viewModel.googleAccountName.value)
        assertNull(viewModel.googleAccountEmail.value)
        assertNull(viewModel.workspaceAccessToken.value)
        assertFalse(viewModel.isDriveScopeAuthorized.value)
    }

    private fun createTestGoogleSignInAccount(
        idToken: String?,
        email: String?,
        displayName: String?
    ): GoogleSignInAccount {
        val account = GoogleSignInAccount.createDefault()
        val stringFields = GoogleSignInAccount::class.java.declaredFields.filter {
            it.type == String::class.java && !java.lang.reflect.Modifier.isStatic(it.modifiers)
        }
        for (field in stringFields) {
            field.isAccessible = true
            val original = field.get(account)
            val probe = "__probe_${field.name}__"
            field.set(account, probe)
            when {
                account.idToken == probe -> field.set(account, idToken)
                account.email == probe -> field.set(account, email)
                account.displayName == probe -> field.set(account, displayName)
                else -> field.set(account, original)
            }
        }
        return account
    }
}
