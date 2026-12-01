package com.example.util

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

private const val DEBUG_APP_CHECK_TAG = "AppCheckInit"
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"

internal fun installDebugAppCheckProvider(
    context: Context,
    intent: Intent?,
    alreadyInstalled: Boolean
): Boolean {
    val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
    if (!debugToken.isNullOrEmpty()) {
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val prefs = context.getSharedPreferences(
            "$DEBUG_STORE_PREFIX$persistenceKey",
            Context.MODE_PRIVATE
        )
        val existingSecret = prefs.getString(DEBUG_SECRET_KEY, null)
        if (existingSecret != debugToken) {
            // Synchronous .commit() is required before DebugAppCheckProviderFactory reads a new secret
            prefs.edit()
                .putString(DEBUG_SECRET_KEY, debugToken)
                .commit()
        }
        Log.d(DEBUG_APP_CHECK_TAG, "App Check debug secret configured successfully.")
    } else if (!alreadyInstalled) {
        Log.w(DEBUG_APP_CHECK_TAG, "No debug token found in Intent extra.")
    }

    if (!alreadyInstalled) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            DebugAppCheckProviderFactory.getInstance()
        )
        Log.d(DEBUG_APP_CHECK_TAG, "DebugAppCheckProviderFactory installed.")
        return true
    }
    return true
}
