package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiRepository
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.util.AppSettingsManager
import com.example.util.GeminiModelTier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiModelTierConfigurationTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppSettingsManager.setGeminiModelTier(app, GeminiModelTier.STANDARD)
        GeminiRepository.generativeModelFactoryOverrideForTest = null
    }

    @After
    fun tearDown() {
        GeminiRepository.generativeModelFactoryOverrideForTest = null
        AppSettingsManager.setGeminiModelTier(app, GeminiModelTier.STANDARD)
    }

    @Test
    fun modelTierSelection_updatesAppSettingsManagerMainViewModelAndGeminiRepositoryDynamically() {
        val viewModel = MainViewModel(app)
        val repository = viewModel.geminiRepository

        // Default is STANDARD (Gemini 3.8 Flash -> gemini-3.8-flash)
        assertEquals(GeminiModelTier.STANDARD, viewModel.geminiModelTier.value)
        assertEquals("Gemini 3.8 Flash (Default)", viewModel.geminiModelTier.value.displayLabel)
        assertEquals("gemini-3.8-flash", repository.getActiveModelName(app))

        // Select "Gemini 4 Argon" -> configures gemini-4-argon
        viewModel.setGeminiModelTier(GeminiModelTier.HIGH_THINKING)
        assertEquals(GeminiModelTier.HIGH_THINKING, viewModel.geminiModelTier.value)
        assertEquals(GeminiModelTier.HIGH_THINKING, AppSettingsManager.getGeminiModelTier(app))
        assertEquals("Gemini 4 Argon", viewModel.geminiModelTier.value.displayLabel)
        assertEquals("gemini-4-argon", viewModel.activeGeminiModelName.value)
        assertEquals("gemini-4-argon", repository.getActiveModelName(app))
        assertEquals("gemini-4-argon", GeminiRepository.activeModelName.value)
        assertEquals("gemini-4-argon", repository.currentConfiguredModelName)

        // Select "Gemini 3.5 Flash-Lite" -> configures gemini-3.5-flash-lite
        viewModel.setGeminiModelTier(GeminiModelTier.LOW_LATENCY)
        assertEquals(GeminiModelTier.LOW_LATENCY, viewModel.geminiModelTier.value)
        assertEquals(GeminiModelTier.LOW_LATENCY, AppSettingsManager.getGeminiModelTier(app))
        assertEquals("Gemini 3.5 Flash-Lite", viewModel.geminiModelTier.value.displayLabel)
        assertEquals("gemini-3.5-flash-lite", viewModel.activeGeminiModelName.value)
        assertEquals("gemini-3.5-flash-lite", repository.getActiveModelName(app))
        assertEquals("gemini-3.5-flash-lite", GeminiRepository.activeModelName.value)
        assertEquals("gemini-3.5-flash-lite", repository.currentConfiguredModelName)
    }

    @Test
    fun setGeminiModelTierByLabel_parsesDisplayLabelsAndUpdatesModelWithoutRestart() {
        val viewModel = MainViewModel(app)
        val repository = GeminiRepository.getInstance()

        viewModel.setGeminiModelTierByLabel("Gemini 4 Argon")
        assertEquals(GeminiModelTier.HIGH_THINKING, viewModel.geminiModelTier.value)
        assertEquals("gemini-4-argon", repository.getActiveModelName(app))

        viewModel.setGeminiModelTierByLabel("Gemini 3.5 Flash-Lite")
        assertEquals(GeminiModelTier.LOW_LATENCY, viewModel.geminiModelTier.value)
        assertEquals("gemini-3.5-flash-lite", repository.getActiveModelName(app))

        viewModel.setGeminiModelTierByLabel("Gemini 3.8 Flash (Default)")
        assertEquals(GeminiModelTier.STANDARD, viewModel.geminiModelTier.value)
        assertEquals("gemini-3.8-flash", repository.getActiveModelName(app))
    }

    @Test
    fun legacyRetiredModels_automaticallyMigratedToGemini38FlashOnStartup() {
        val sp = app.getSharedPreferences(AppSettingsManager.PREFS_NAME, android.content.Context.MODE_PRIVATE)

        // Simulate legacy gemini-1.5-flash
        sp.edit().putString(AppSettingsManager.KEY_GEMINI_MODEL_TIER, "gemini-1.5-flash").commit()
        val migrated1 = GeminiModelTier.fromNameOrLabel(sp.getString(AppSettingsManager.KEY_GEMINI_MODEL_TIER, null))
        assertEquals(GeminiModelTier.STANDARD, migrated1)
        assertEquals("gemini-3.8-flash", migrated1.modelName)

        // Simulate legacy gemini-1.5-pro
        sp.edit().putString(AppSettingsManager.KEY_GEMINI_MODEL_TIER, "gemini-1.5-pro").commit()
        val migrated2 = GeminiModelTier.fromNameOrLabel(sp.getString(AppSettingsManager.KEY_GEMINI_MODEL_TIER, null))
        assertEquals(GeminiModelTier.STANDARD, migrated2)

        // Simulate legacy gemini-2.5-flash
        sp.edit().putString(AppSettingsManager.KEY_GEMINI_MODEL_TIER, "gemini-2.5-flash").commit()
        val migrated3 = GeminiModelTier.fromNameOrLabel(sp.getString(AppSettingsManager.KEY_GEMINI_MODEL_TIER, null))
        assertEquals(GeminiModelTier.STANDARD, migrated3)
    }
}
