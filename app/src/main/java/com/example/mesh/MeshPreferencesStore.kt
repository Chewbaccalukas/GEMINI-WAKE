package com.example.mesh

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight preference holder for Hardware Mesh workspace configuration so settings
 * persist immediately without modifying Room schema (locked at AppDatabase v29).
 */
object MeshPreferencesStore {
    private const val PREFS_NAME = "gemi_hardware_mesh_prefs"
    private const val KEY_ACTIVE_WORKSPACE_ID = "active_mesh_workspace_id"
    private const val KEY_WORKSPACE_TITLE = "active_mesh_workspace_title"
    private const val KEY_CLOUD_FALLBACK_ENABLED = "mesh_cloud_fallback_enabled"

    private val _activeWorkspaceId = MutableStateFlow("")
    val activeWorkspaceId: StateFlow<String> = _activeWorkspaceId.asStateFlow()

    private val _activeWorkspaceTitle = MutableStateFlow("Three-App Hardware Mesh")
    val activeWorkspaceTitle: StateFlow<String> = _activeWorkspaceTitle.asStateFlow()

    private val _cloudFallbackEnabled = MutableStateFlow(true)
    val cloudFallbackEnabled: StateFlow<Boolean> = _cloudFallbackEnabled.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _activeWorkspaceId.value = sanitizeWorkspaceId(prefs.getString(KEY_ACTIVE_WORKSPACE_ID, "").orEmpty())
            _activeWorkspaceTitle.value = prefs.getString(KEY_WORKSPACE_TITLE, "Three-App Hardware Mesh")
                ?.trim()
                ?.ifBlank { "Three-App Hardware Mesh" }
                ?: "Three-App Hardware Mesh"
            _cloudFallbackEnabled.value = prefs.getBoolean(KEY_CLOUD_FALLBACK_ENABLED, true)
            initialized = true
        }
    }

    fun getActiveWorkspaceId(context: Context): String {
        ensureInitialized(context)
        return _activeWorkspaceId.value
    }

    fun setActiveWorkspaceId(context: Context, workspaceId: String): String {
        ensureInitialized(context)
        val clean = sanitizeWorkspaceId(workspaceId)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACTIVE_WORKSPACE_ID, clean)
            .apply()
        _activeWorkspaceId.value = clean
        return clean
    }

    fun getWorkspaceTitle(context: Context): String {
        ensureInitialized(context)
        return _activeWorkspaceTitle.value
    }

    fun setWorkspaceTitle(context: Context, title: String) {
        ensureInitialized(context)
        val clean = title.trim().ifBlank { "Three-App Hardware Mesh" }.take(160)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_WORKSPACE_TITLE, clean)
            .apply()
        _activeWorkspaceTitle.value = clean
    }

    fun isCloudFallbackEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _cloudFallbackEnabled.value
    }

    fun setCloudFallbackEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CLOUD_FALLBACK_ENABLED, enabled)
            .apply()
        _cloudFallbackEnabled.value = enabled
    }

    fun sanitizeWorkspaceId(raw: String): String {
        return raw.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(128)
    }
}
