package com.example

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material.icons.outlined.MicNone
import org.junit.Assert.*
import org.junit.Test

/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
class ExampleUnitTest {
  @Test
  fun addition_isCorrect() {
    assertEquals(4, 2 + 2)
  }

  @Test
  fun matchesCategoryFilter_handlesPresetsAndCustomCategories() {
    val assistantChat = com.example.data.model.ChatSession(
      id = 1L,
      title = "General Gemini Assistant",
      wakeWord = "hey gemini",
      isDefaultWakeChat = true
    )
    val codeChat = com.example.data.model.ChatSession(
      id = 2L,
      title = "Kotlin Code Debugger",
      wakeWord = "code mode",
      iconName = "Code"
    )
    val personaChat = com.example.data.model.ChatSession(
      id = 3L,
      title = "Socratic Tutor",
      wakeWord = "tutor mode",
      greetingMessage = "Welcome! What question shall we explore today?",
      systemInstruction = "You are a Socratic philosopher."
    )

    assertTrue(com.example.ui.components.STICKY_PRESET_CATEGORIES.containsAll(listOf("All", "Assistant", "Code", "Custom Personas")))
    assertTrue(com.example.ui.components.matchesCategoryFilter(assistantChat, "All", null))
    assertTrue(com.example.ui.components.matchesCategoryFilter(assistantChat, "Assistant", null))
    assertTrue(com.example.ui.components.matchesCategoryFilter(codeChat, "Code", "Projects"))
    assertTrue(com.example.ui.components.matchesCategoryFilter(personaChat, "Custom Personas", "Personal"))
    assertTrue(com.example.ui.components.matchesCategoryFilter(codeChat, "Projects", "Projects"))
    assertFalse(com.example.ui.components.matchesCategoryFilter(codeChat, "Research", "Projects"))
  }

  @Test
  fun releaseVersionAndProguardRules_areConfiguredCorrectly() {
    assertEquals(71, BuildConfig.VERSION_CODE)
    assertEquals("71.0", BuildConfig.VERSION_NAME)

    val proguardFile = java.io.File("proguard-rules.pro").let {
      if (it.exists()) it else java.io.File("app/proguard-rules.pro")
    }
    assertTrue("proguard-rules.pro must exist", proguardFile.exists())
    val rulesContent = proguardFile.readText()
    assertTrue(rulesContent.contains("-dontoptimize"))
    assertTrue(rulesContent.contains("-dontobfuscate"))
    assertTrue(rulesContent.contains("-keepattributes SourceFile,LineNumberTable"))
    assertTrue(rulesContent.contains("Exceptions"))
    assertTrue(rulesContent.contains("-keep class com.example.data.model.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.data.firebase.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.importer.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.profile.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.haptics.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.analytics.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.studio.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.tasks.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.tracker.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.nexus.** { *; }"))
    assertTrue(rulesContent.contains("-keep class com.example.security.** { *; }"))
    assertTrue(rulesContent.contains("-keep @androidx.annotation.Keep class * { *; }"))
    assertTrue(rulesContent.contains("-keep @kotlinx.serialization.Serializable class * { *; }"))
    assertTrue(rulesContent.contains("@kotlinx.serialization.SerialName <fields>;"))
    assertTrue(rulesContent.contains("@com.google.gson.annotations.SerializedName <fields>;"))
    assertTrue(rulesContent.contains("@com.google.api.client.util.Key <fields>;"))
    assertTrue(rulesContent.contains("-keep @androidx.room.Entity class * { *; }"))
    assertTrue(rulesContent.contains("-keep @androidx.room.Dao class * { *; }"))

    val manifestFile = java.io.File("src/main/AndroidManifest.xml").let {
      if (it.exists()) it else java.io.File("app/src/main/AndroidManifest.xml")
    }
    assertTrue("AndroidManifest.xml must exist", manifestFile.exists())
    val manifestXml = manifestFile.readText()
    assertTrue(
      "AD_ID must be explicitly removed with tools:node=\"remove\"",
      manifestXml.contains("com.google.android.gms.permission.AD_ID") &&
        manifestXml.contains("tools:node=\"remove\"")
    )
    val prohibitedStoragePermissions = listOf(
      "android.permission.READ_EXTERNAL_STORAGE",
      "android.permission.WRITE_EXTERNAL_STORAGE",
      "android.permission.MANAGE_EXTERNAL_STORAGE",
      "android.permission.READ_MEDIA_IMAGES",
      "android.permission.READ_MEDIA_VIDEO"
    )
    prohibitedStoragePermissions.forEach { perm ->
      assertFalse("Manifest must not declare broad storage permission $perm", manifestXml.contains(perm))
    }
    assertTrue(manifestXml.contains("android:foregroundServiceType=\"microphone\""))
    assertTrue(manifestXml.contains("android:foregroundServiceType=\"dataSync\""))
  }

  @Test
  fun extendedIconsSubset_rendersValidVectorsAndCachesInstances() {
    val autoMirrored = Icons.AutoMirrored.Filled.OpenInNew
    val outlined = Icons.Outlined.MicNone
    val filledPart1 = Icons.Filled.AccessTime
    val filledPart2 = Icons.Filled.Workspaces

    assertTrue(autoMirrored.autoMirror)
    assertEquals(24f, autoMirrored.viewportWidth, 0.01f)
    assertTrue(autoMirrored.root.iterator().hasNext())
    assertTrue(outlined.root.iterator().hasNext())
    assertTrue(filledPart1.root.iterator().hasNext())
    assertTrue(filledPart2.root.iterator().hasNext())

    // Verify thread-safe ConcurrentHashMap singleton identity caching
    assertSame(filledPart1, Icons.Filled.AccessTime)
    assertSame(filledPart2, Icons.Filled.Workspaces)
  }
}
