# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# ==============================================================================
# 0. Fast Single-Pass Dead-Code Tree-Shaking (Shrink Only — No Slow Optimization)
# ==============================================================================
# Strip unused library classes (e.g., ~40,000+ unused Material Extended icons and
# unused Google Workspace API endpoints) rapidly in a single reachability pass
# without multi-pass bytecode optimization stalls or symbol obfuscation.
-dontoptimize
-dontobfuscate

# ==============================================================================
# 1. Core Attributes & Crash Stack Trace Preservation
# ==============================================================================
# Preserve source file names, line numbers, generic signatures, annotations,
# and enclosing method metadata for accurate stack traces and reflection.
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*

# ==============================================================================
# 2. Application Data Models, Room Entities, DAOs & Firestore POJOs
# ==============================================================================
# Keep all application data models, Room entities, and enums
-keep class com.example.data.** { *; }
-keep class com.example.data.model.** { *; }
-keep class com.example.data.firebase.** { *; }

# Keep Adventure Game & Presence models, entities, and DAOs
-keep class com.example.game.** { *; }

# Keep Hardware Mesh IPC contracts, envelopes, ACK receivers, and Cloud Sync models
-keep class com.example.mesh.** { *; }

# Keep AI, Bridge, Cache, Coupler, Heartbeat, Importer, Media, Reminder, Voice & Workspace data structures
-keep class com.example.ai.** { *; }
-keep class com.example.bridge.** { *; }
-keep class com.example.briefing.** { *; }
-keep class com.example.cache.** { *; }
-keep class com.example.continuity.** { *; }
-keep class com.example.coupler.** { *; }
-keep class com.example.heartbeat.** { *; }
-keep class com.example.importer.** { *; }
-keep class com.example.live.** { *; }
-keep class com.example.media.** { *; }
-keep class com.example.navigation.** { *; }
-keep class com.example.reminder.** { *; }
-keep class com.example.screenshot.** { *; }
-keep class com.example.stylus.** { *; }
-keep class com.example.sync.** { *; }
-keep class com.example.voice.** { *; }
-keep class com.example.widget.** { *; }
-keep class com.example.workbench.** { *; }
-keep class com.example.ui.workbench.** { *; }
-keep class com.example.workspace.** { *; }
-keep class com.example.analytics.** { *; }
-keep class com.example.haptics.** { *; }
-keep class com.example.profile.** { *; }
-keep class com.example.studio.** { *; }
-keep class com.example.tasks.** { *; }
-keep class com.example.tracker.** { *; }
-keep class com.example.nexus.** { *; }
-keep class com.example.security.** { *; }
-keep class com.example.ui.theme.** { *; }
-keep class com.example.util.** { *; }

# Keep Android Services, BroadcastReceivers, and WorkManager Workers
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ==============================================================================
# 3. Room SQLite Database Rules
# ==============================================================================
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep @androidx.room.Database class * { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# ==============================================================================
# 4. Firebase Firestore, Auth, App Check & Firebase AI Logic Rules
# ==============================================================================
# Firestore CustomClassMapper uses reflection to serialize/deserialize POJOs
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
-keep @com.google.firebase.firestore.IgnoreExtraProperties class * { *; }
-keepclassmembers class * {
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.PropertyName <methods>;
    @com.google.firebase.firestore.DocumentId <fields>;
    @com.google.firebase.firestore.DocumentId <methods>;
    @com.google.firebase.firestore.ServerTimestamp <fields>;
    @com.google.firebase.firestore.ServerTimestamp <methods>;
}
-keep class com.google.firebase.** { *; }
-keep class com.google.firebase.ai.** { *; }
-keep class com.google.ai.** { *; }
-dontwarn com.google.firebase.**
-dontwarn com.google.ai.**

# ==============================================================================
# 5. Google API Client & Google Workspace (Drive v3 / Docs v1) Rules
# ==============================================================================
# Needed by google-http-client and google-api-client when deserializing JSON
# payloads via @Key reflection
-keepclassmembers class * {
    @com.google.api.client.util.Key <fields>;
}
-keep class com.google.api.client.** { *; }
-keep class com.google.api.services.drive.** { *; }
-keep class com.google.api.services.docs.** { *; }
-keep class com.google.gson.** { *; }
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Suppress harmless warnings for optional transitive dependencies in Google API Client
-dontwarn com.google.api.client.**
-dontwarn com.google.api.services.**
-dontwarn com.google.common.**
-dontwarn com.google.appengine.**
-dontwarn org.apache.http.**
-dontwarn org.apache.commons.logging.**
-dontwarn io.grpc.**
-dontwarn java.awt.**
-dontwarn javax.annotation.**

# ==============================================================================
# 6. Kotlinx Serialization, Coroutines & Reflection Rules
# ==============================================================================
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault

-keep class kotlinx.serialization.** { *; }
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class * { *; }
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class com.example.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# ==============================================================================
# 7. OkHttp3, Okio & Credential Manager Rules
# ==============================================================================
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Credential Manager & Google Identity / Google Sign-In
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class com.google.android.gms.auth.** { *; }
-keep class com.google.android.gms.common.api.** { *; }
-keep class com.example.ui.auth.** { *; }
-dontwarn com.google.android.gms.**

# ==============================================================================
# 8. Enum Preservation (Required for Reflective & Room TypeConverter Lookup)
# ==============================================================================
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ==============================================================================
# 9. Media3 ExoPlayer, Hardware Biometrics, Coil & Logging Rules (Note 20 5G)
# ==============================================================================
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**
-dontwarn coil.**
-dontwarn timber.log.**

