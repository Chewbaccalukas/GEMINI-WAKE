# Gemi Wake Up v58.0 — Technical Specification & Architecture Manual

## 1. Release Metadata & Core Invariants
- **Application Name**: Gemi (`app_name`)
- **Package Namespace**: `com.example`
- **Application ID**: `com.aistudio.geminiwake.vztrkq`
- **Play Console Version Code**: `58`
- **Play Console Version Name**: `"58.0"`
- **Room Database Schema**: Locked strictly at `version = 29` (Zero schema modifications, zero migrations; all auxiliary preferences, task sync states, voice pack queues, and telemetry logs reside in Jetpack DataStore / SharedPreferences).
- **Compliance**: Zero broad storage permissions (`READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_*`), zero `AD_ID` advertising tracking, FileProvider `${applicationId}.fileprovider`, and strict adherence to `>= 48.dp` minimum touch targets across all interactive controls.

---

## 2. Dual-Device Architecture & Layout Optimization

### A. Samsung Galaxy Note 20 5G (`SM-N981U`, `412×915dp` Compact Portrait)
- **Form Factor**: 120Hz AMOLED smartphone portrait layout.
- **Insets & Padding**: Full edge-to-edge rendering with `enableEdgeToEdge()` and explicit `statusBarsPadding()`, `navigationBarsPadding()`, and `imePadding()` handling to clear camera punch-holes and gesture navigation bars.
- **Composers & Controls**: Single-line `"Ask Gemini..."` input field in `ChatInputBar` and `ChatBottomInputBar` guaranteeing zero vertical wrapping on compact widths (`w412dp`), paired with 48dp minimum touch targets for all action buttons (Attachment `+`, Mic, Send, Voice Studio).
- **Movable Hands-Free Pill**: Draggable and clampable overlay resting cleanly below the memory banner (7 / 100 turns), supporting touch drag persistence and double-tap reset.

### B. Lenovo IdeaTab Gen 2 ("Bailey", `800×1280dp` / `w800dp-h1280dp-xhdpi` Split-Pane Landscape)
- **Form Factor**: Tablet landscape multi-window workspace.
- **Material 3 Canonical Layout**: Adaptive two-pane split layout activated at the `w800dp` breakpoint. Left pane renders a compact `NavigationRail` and primary navigation destinations; right pane renders expanded side-by-side split views for Tasks, Settings, and Chat.
- **Window Size Responsiveness**: Dynamic layout measurements using `BoxWithConstraints` ensuring robust multi-window focus safety, balanced pane weights, and no layout clipping during orientation changes or split-screen docking.

---

## 3. Navigation Routing & State Restoration Map
- **Routing Engine**: Navigation Compose with `@Serializable` type-safe route keys and custom state stack management backed by `BackHandler`.
- **Destinations**:
  - `ROUTE_HOME`: Active chat thread & streaming response console.
  - `ROUTE_TASKS_WINDOW`: Google Workspace Tasks manager & voice task parser queue.
  - `ROUTE_SETTINGS`: General preferences, color palettes (Hunter Green & Midnight Teal), and voice settings gateway.
  - `ROUTE_VOICE_STUDIO`: Offline voice synthesis packs and Neural Voice manager.
  - `ROUTE_DIAGNOSTICS`: Unified build, session, and SpeechRecognizer trace log exporter (`SettingsDiagnosticsTabContent`).
  - `ROUTE_BROWSER`: In-app web viewer and history manager.
- **Routing Safety**: All routes enforce `launchSingleTop = true` and safe back-stack restoration (`popUpTo` / `restoreState`) to prevent duplicate stack entries or dead-end modals.

---

## 4. Cloud & Local Data Architecture
- **Cloud Persistence (Firestore)**: User-authored notes, multi-device cloud sync, and `OfflineVoicePacks` synchronization gated securely behind Google Sign-In via Jetpack Credential Manager (`GetSignInWithGoogleOption`).
- **Local Persistence (Room v29)**: Locked local cache tables for offline responsiveness.
- **Task Management**: `TasksDataStoreManager` and `VoiceTaskParser` process natural language voice commands into structured Google Workspace Tasks without altering the locked Room schema.

---

## 5. Verified v58.0 Test Suites
- **`BuildConfigVersionValidationTest`**: Validates `BuildConfig.VERSION_CODE == 58`, `BuildConfig.VERSION_NAME == "58.0"`, `BuildConfig.APPLICATION_ID == "com.aistudio.geminiwake.vztrkq"`, Room database schema version `29` lock, unified log export (Clipboard, cache save, and FileProvider share intent), compact single-line composers, IdeaTab Gen 2 two-pane window widths, and haptic sentiment scaling.
- **Execution Target**: Executed successfully with `gradle :app:testDebugUnitTest --tests "com.example.BuildConfigVersionValidationTest" --max-workers=1` yielding 100% passing test results.
