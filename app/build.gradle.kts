import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.time.Duration

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
  alias(libs.plugins.firebase.crashlytics)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.geminiwake.vztrkq"
    minSdk = 24
    targetSdk = 36
    versionCode = 47
    versionName = "47.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
      vcsInfo.include = false
      configure<CrashlyticsExtension> {
        mappingFileUploadEnabled = false
      }
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  lint {
    val explicitLintRequested =
      gradle.startParameter.taskNames.any { it.contains("lint", ignoreCase = true) }
    checkReleaseBuilds = false
    abortOnError = false
    checkDependencies = false
    checkGeneratedSources = false
    checkTestSources = false
    ignoreTestSources = true
    explainIssues = explicitLintRequested
    htmlReport = false
    xmlReport = explicitLintRequested
    sarifReport = false
    textReport = explicitLintRequested
  }
  experimentalProperties["android.experimental.art-profile-r8-rewriting"] = false
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  packaging {
    resources {
      excludes += setOf(
        "DebugProbesKt.bin",
        "META-INF/DEPENDENCIES",
        "META-INF/INDEX.LIST",
        "META-INF/LICENSE",
        "META-INF/LICENSE.txt",
        "META-INF/LICENSE.md",
        "META-INF/LICENSE-notice.md",
        "META-INF/NOTICE",
        "META-INF/NOTICE.txt",
        "META-INF/NOTICE.md",
        "META-INF/AL2.0",
        "META-INF/LGPL2.1",
        "META-INF/*.kotlin_module",
        "META-INF/*.version",
        "META-INF/proguard/*"
      )
    }
  }
}

composeCompiler {
  includeSourceInformation.set(false)
  includeTraceMarkers.set(false)
}

tasks.withType<Test> {
  failFast = true
  timeout.set(Duration.ofMinutes(2))
  systemProperty(
    "robolectric.dependency.repo.url",
    "https://maven-central.storage-download.googleapis.com/maven2/",
  )
  testLogging { events("passed", "failed", "skipped") }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  // implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.common)
  // implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.biometric)
  implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  implementation(libs.firebase.auth)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.play.services.auth)
  implementation(libs.google.api.client.android) {
    exclude(group = "org.apache.httpcomponents")
    exclude(group = "com.google.guava", module = "listenablefuture")
    exclude(group = "io.grpc")
  }
  implementation(libs.google.api.services.drive) {
    exclude(group = "org.apache.httpcomponents")
    exclude(group = "com.google.guava", module = "listenablefuture")
    exclude(group = "io.grpc")
  }
  implementation(libs.google.api.services.docs) {
    exclude(group = "org.apache.httpcomponents")
    exclude(group = "com.google.guava", module = "listenablefuture")
    exclude(group = "io.grpc")
  }
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.firebase.appcheck.debug)
  implementation(libs.firebase.crashlytics)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.timber)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.work.testing)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "kspDebug"(libs.androidx.room.compiler)
  "kspRelease"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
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

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
  compilerOptions {
    freeCompilerArgs.add("-Xbackend-threads=0")
  }
}

val requestedGradleTasks = gradle.startParameter.taskNames
val skipAllLintForPackaging =
  requestedGradleTasks.any { taskName ->
    taskName.contains("bundle", ignoreCase = true) ||
      taskName.contains("Release", ignoreCase = false) ||
      taskName.contains("publish", ignoreCase = true)
  } &&
    requestedGradleTasks.none { taskName ->
      taskName.contains("lint", ignoreCase = true)
    }

fun shouldDisableUnnecessaryBuildTask(taskName: String, skipAllLint: Boolean): Boolean {
  if (
    taskName.contains("ArtProfile", ignoreCase = true) ||
      taskName.contains("BaselineProfile", ignoreCase = true) ||
      taskName.contains("StartupProfile", ignoreCase = true) ||
      taskName.contains("Profgen", ignoreCase = true)
  ) {
    return true
  }
  if (
    taskName.startsWith("lintVital", ignoreCase = true) ||
      taskName.contains("LintVital", ignoreCase = true)
  ) {
    return true
  }
  if (skipAllLint && taskName.startsWith("lint", ignoreCase = true)) {
    return true
  }
  if (
    taskName.contains("uploadCrashlyticsMappingFile", ignoreCase = true) ||
      taskName.contains("VersionControlInfo", ignoreCase = true) ||
      taskName.equals("buildKotlinToolingMetadata", ignoreCase = true)
  ) {
    return true
  }
  return false
}

tasks.configureEach {
  if (shouldDisableUnnecessaryBuildTask(name, skipAllLintForPackaging)) {
    enabled = false
  }
}

afterEvaluate {
  tasks.configureEach {
    if (shouldDisableUnnecessaryBuildTask(name, skipAllLintForPackaging)) {
      enabled = false
    }
  }
}
