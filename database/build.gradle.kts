plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.google.devtools.ksp)
}

android {
  namespace = "com.example.database"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    minSdk = 24
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    buildConfig = false
    resValues = false
    androidResources = false
  }
}

dependencies {
  api(libs.androidx.room.ktx)
  api(libs.androidx.room.runtime)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  compileOnly(platform(libs.firebase.bom))
  compileOnly(libs.firebase.firestore)
  "kspDebug"(libs.androidx.room.compiler)
  "kspRelease"(libs.androidx.room.compiler)
}

ksp {
  arg("room.generateKotlin", "false")
}

object KspAwtSafeExceptionFilter : Thread.UncaughtExceptionHandler, java.io.Serializable {
  @Transient @Volatile private var previousHandler: Thread.UncaughtExceptionHandler? = null

  fun install() {
    val current = Thread.getDefaultUncaughtExceptionHandler()
    if (current !== this) {
      previousHandler = current
      Thread.setDefaultUncaughtExceptionHandler(this)
    }
  }

  override fun uncaughtException(t: Thread, e: Throwable) {
    if (
      t.name.startsWith("AWT-EventQueue") &&
        e is NullPointerException &&
        (e.message?.contains("ApplicationManager.getApplication()") == true ||
          e.stackTrace.any { it.className.startsWith("ksp.com.intellij.") })
    ) {
      return
    }
    previousHandler?.uncaughtException(t, e)
  }
}

KspAwtSafeExceptionFilter.install()

tasks.matching { it.name.startsWith("ksp") }.configureEach {
  if (name.contains("UnitTest") || name.contains("AndroidTest")) {
    enabled = false
  }
  doFirst { KspAwtSafeExceptionFilter.install() }
}

tasks.configureEach {
  if (name.contains("ArtProfile", ignoreCase = true)) {
    enabled = false
  }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
  compilerOptions {
    val backendThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    freeCompilerArgs.add("-Xbackend-threads=$backendThreads")
  }
}
