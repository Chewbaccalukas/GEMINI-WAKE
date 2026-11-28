package com.example.ui.theme

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.util.studioSettingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Asynchronous Jetpack DataStore Preferences repository (`gemi_studio_settings`) managing
 * [ThemeCustomizationState] (`themeId`, `paletteId`, `backgroundId`, `scrimOpacity`).
 *
 * Strictly preserves locked Room `AppDatabase` (`version = 29`) with zero entity or DAO modifications.
 */
object ThemePreferenceRepository {

    const val KEY_THEME_ID = "theme_customization_theme_id_v2"
    const val KEY_PALETTE_ID = "theme_customization_palette_id_v2"
    const val KEY_BACKGROUND_ID = "theme_customization_background_id_v2"
    const val KEY_SCRIM_OPACITY = "theme_customization_scrim_opacity_v2"

    private val THEME_ID_PREF = stringPreferencesKey(KEY_THEME_ID)
    private val PALETTE_ID_PREF = stringPreferencesKey(KEY_PALETTE_ID)
    private val BACKGROUND_ID_PREF = stringPreferencesKey(KEY_BACKGROUND_ID)
    private val SCRIM_OPACITY_PREF = floatPreferencesKey(KEY_SCRIM_OPACITY)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _themeState = MutableStateFlow(ThemeCustomizationState())
    val themeState: StateFlow<ThemeCustomizationState> = _themeState.asStateFlow()

    @Volatile
    private var isInitialized = false

    fun ensureInitialized(context: Context) {
        if (isInitialized) return
        isInitialized = true
        val appContext = context.applicationContext ?: context
        ioScope.launch {
            initialize(appContext)
        }
    }

    suspend fun initialize(context: Context): ThemeCustomizationState {
        val appContext = context.applicationContext ?: context
        val loaded = observeFromDataStore(appContext).first()
        _themeState.value = loaded
        isInitialized = true
        return loaded
    }

    fun observeFromDataStore(context: Context): Flow<ThemeCustomizationState> {
        val appContext = context.applicationContext ?: context
        return appContext.studioSettingsDataStore.data
            .catch { emit(emptyPreferences()) }
            .map { prefs ->
                ThemeCustomizationState(
                    themeId = prefs[THEME_ID_PREF] ?: ThemeCustomizationState.DEFAULT_THEME_ID,
                    paletteId = GemiThemePalette.fromId(prefs[PALETTE_ID_PREF]).id,
                    backgroundId = ChatWallpaperPreset.fromId(prefs[BACKGROUND_ID_PREF]).id,
                    scrimOpacity = (prefs[SCRIM_OPACITY_PREF] ?: ThemeCustomizationState.DEFAULT_SCRIM_OPACITY)
                        .coerceIn(
                            ThemeCustomizationState.MIN_SCRIM_OPACITY,
                            ThemeCustomizationState.MAX_SCRIM_OPACITY
                        )
                ).normalized()
            }
            .distinctUntilChanged()
    }

    suspend fun saveThemeCustomization(
        context: Context,
        state: ThemeCustomizationState
    ): ThemeCustomizationState {
        val normalized = state.normalized()
        _themeState.value = normalized
        isInitialized = true
        val appContext = context.applicationContext ?: context
        appContext.studioSettingsDataStore.edit { prefs ->
            prefs[THEME_ID_PREF] = normalized.themeId
            prefs[PALETTE_ID_PREF] = normalized.paletteId
            prefs[BACKGROUND_ID_PREF] = normalized.backgroundId
            prefs[SCRIM_OPACITY_PREF] = normalized.clampedScrimOpacity
        }
        return normalized
    }

    fun saveThemeCustomizationAsync(
        context: Context,
        state: ThemeCustomizationState
    ) {
        val normalized = state.normalized()
        _themeState.value = normalized
        isInitialized = true
        val appContext = context.applicationContext ?: context
        ioScope.launch {
            runCatching {
                saveThemeCustomization(appContext, normalized)
            }
        }
    }

    suspend fun updateThemeId(context: Context, themeId: String): ThemeCustomizationState {
        return saveThemeCustomization(context, _themeState.value.copy(themeId = themeId))
    }

    suspend fun updatePalette(context: Context, paletteId: String): ThemeCustomizationState {
        val resolved = GemiThemePalette.fromId(paletteId)
        return saveThemeCustomization(context, _themeState.value.copy(paletteId = resolved.id))
    }

    suspend fun updateWallpaper(context: Context, backgroundId: String): ThemeCustomizationState {
        val resolved = ChatWallpaperPreset.fromId(backgroundId)
        return saveThemeCustomization(context, _themeState.value.copy(backgroundId = resolved.id))
    }

    suspend fun updateScrimOpacity(context: Context, opacity: Float): ThemeCustomizationState {
        return saveThemeCustomization(
            context,
            _themeState.value.copy(
                scrimOpacity = opacity.coerceIn(
                    ThemeCustomizationState.MIN_SCRIM_OPACITY,
                    ThemeCustomizationState.MAX_SCRIM_OPACITY
                )
            )
        )
    }

    suspend fun resetToDefaults(context: Context): ThemeCustomizationState {
        return saveThemeCustomization(context, ThemeCustomizationState())
    }

    fun resetForTest() {
        isInitialized = false
        _themeState.value = ThemeCustomizationState()
    }
}
