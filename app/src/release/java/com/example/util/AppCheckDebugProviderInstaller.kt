package com.example.util

import android.content.Context
import android.content.Intent

internal fun installDebugAppCheckProvider(
    context: Context,
    intent: Intent?,
    alreadyInstalled: Boolean
): Boolean = alreadyInstalled
