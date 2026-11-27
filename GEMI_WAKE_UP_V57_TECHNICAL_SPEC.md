# Gemi Wake up v57.0 — Comprehensive Technical Specification & Dual-Device Architecture Audit

**Document Version**: 57.0.0  
**Application Name**: Gemi (`app_name` in `app/src/main/res/values/strings.xml` and `metadata.json`)  
**Package / Application ID**: `com.aistudio.geminiwake.vztrkq`  
**Namespace**: `com.example`  
**Play Store Version Code**: `57`  
**Play Store Version Name**: `"57.0"`  
**Target Hardware Optimization Profiles**:
- **Samsung Galaxy Note 20 5G (`SM-N981U`)** — Snapdragon 865+, `w412dp-h915dp-xxhdpi`, single-pane portrait/landscape layout, compact action strips, hardware Haptics/AudioManager tuning.
- **Lenovo IdeaTab Gen 2 ("Bailey")** — MediaTek Dimensity 6300, `w800dp-h1280dp-xhdpi`, 256GB Lexar microSDXC, canonical Material 3 Two-Pane List-Detail & NavigationRail layouts.

---

## 1. Application Identity & Locked Invariants

### 1.1 Gradle, Manifest & AI Studio Platform Alignment
- **File**: `/app/build.gradle.kts`
  - `applicationId = "com.aistudio.geminiwake.vztrkq"`
  - `namespace = "com.example"`
  - `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36 (minorApiLevel = 1)`
  - `versionCode = 57`, `versionName = "57.0"`
- **Platform Metadata** (`/metadata.json`): `"name": "Gemi"`, preserves `"MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API"` in `majorCapabilities`.
- **Android 11+ Intent Queries & FileProvider** (`/app/src/main/AndroidManifest.xml`, `/app/src/main/res/xml/file_paths.xml`):
  - Authority: `${applicationId}.fileprovider`
  - Exposed paths: `<cache-path name="shared_exports" path="exports/" />`, `<cache-path name="cache" path="." />`, `<files-path name="files" path="." />`
  - `<queries>` declarations for Chromium/custom-tabs/browser intents (`ACTION_VIEW` for `http`/`https`) and third-party workspace coupler handoffs.
- **Google Play Creator Compliance**: Zero prohibited broad storage permissions (`READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_*`), zero ad SDKs (`AD_ID`), and `>= 48.dp` accessible minimum touch targets across interactive controls (`minimumInteractiveComponentSize()`).

### 1.2 Room Local Database Invariants (`AppDatabase`)
- **File**: `/database/src/main/java/com/example/data/db/AppDatabase.kt`
- **Database Name**: `DATABASE_NAME = "gemini_wake_database"`
- **Schema Version Lock**: Strictly locked at **`version = 29`** (`exportSchema = false`), zero schema changes or migrations introduced in v57.0.
- **Registered Entities (20)**:
  1. `ChatSession`
  2. `ChatMessage`
  3. `ChatCacheEntity`
  4. `WakeWordSample`
  5. `WakeWord`
  6. `VoiceCommandEntity`
  7. `AdventureGameEntity`
  8. `AdventureQuestHistoryEntity`
  9. `PlayerPresence`
  10. `WorkspaceFileEntity`
  11. `FileVersionEntity`
  12. `ChatThreadMessageEntity`
  13. `TaskAndNoteEntity`
  14. `SyncQueueOperationEntity`
  15. `DiagnosticLogEntity`
  16. `AdventureAssetCacheEntity`
  17. `AdventureWorldDeltaEntity`
  18. `ProjectStudioEntity`
  19. `MediaAssetQueueEntity`
  20. `VideoClipboardSnippetEntity`
- **Exposed DAOs (7)**: `chatDao()`, `messageDao()`, `wakeWordDao()`, `adventureGameDao()`, `nexusWorkspaceDao()`, `adventureWorld3DDao()`, `projectStudioDao()`.
- **Non-Room Persistence Policy**: Voice gesture shortcuts, master toggles, 100-entry reaction logs (`voice_gesture_shortcuts_prefs`), and Firestore voice-pack sync metadata (`voice_pack_cloud_sync_prefs`) persist cleanly in `SharedPreferences` JSON to avoid altering Room `v29`.

---

## 2. Voice Wake, Speech Recognition & Audio Pipeline

### 2.1 `SpeechRecognitionCoordinator` & Silence Re-Anchoring
- **File**: `/app/src/main/java/com/example/voice/SpeechRecognitionCoordinator.kt`
- **Key Timing & Dictation Constants**:
  - `MIN_PARTIAL_SILENCE_FINALIZE_MS = 2500L` (2500ms silence floor preventing premature cutoffs mid-sentence)
  - `MAX_DICTATION_CONTINUATION_BYPASSES = 20` (up to 20 continuous dictation segment rollovers)
  - `DICTATION_POSSIBLY_COMPLETE_SILENCE_LENGTH_MS = 5500L`
  - `DICTATION_COMPLETE_SILENCE_LENGTH_MS = 6500L`
  - `DICTATION_TRUE_SILENCE_TIMEOUT_MS = 5500L`
  - `MIN_RESTART_DEBOUNCE_MS = 1500L`, `DEFAULT_RESTART_DEBOUNCE_MS = 1800L`, `SILENCE_TIMEOUT_ROLLOVER_DELAY_MS = 150L`
- **Diagnostics Ring Buffer (`[SR-Trace]`)**:
  - `MAX_RECENT_TRANSITIONS = 5` fixed `ArrayDeque` ring buffer surfaced on the live HUD overlay.
  - `MAX_DIAGNOSTIC_REPORT_ENTRIES = 100` / `MAX_CLIPBOARD_CHARS = 120_000` bounded diagnostics export protecting against Binder `TransactionTooLargeException`.
- **Single-Recognizer Audio Routing (`AudioRouteTarget`)**: Shares the single `SpeechRecognizer` coordinator across `MAIN_CHAT`, `NEXUS_VAULT_NOTE`, and `NEXUS_FILE_EDITOR` to prevent hardware mic contention, muting `STREAM_SYSTEM` briefly around `startListening()` to suppress repetitive OS start chimes.

### 2.2 Reactive Visual Indicators
- **`SubtleWakeWordRespondingIndicator`** (`/app/src/main/java/com/example/ui/components/VoiceWaveformVisualizer.kt` & `/app/src/main/java/com/example/ui/screens/HomeScreen.kt`):
  - Renders non-persistently (`AnimatedVisibility` fade/scale) only when `isActivelyListening && (audioRmsDb > 1.8f || isWakeWordResponding)`.
  - Animates Emerald (`#10B981`) ↔ Cyan (`#38BDF8`) (`1100ms` color cycle, `750ms` border alpha pulse).
- **`VoiceGestureReactiveIndicator`** (`/app/src/main/java/com/example/ui/components/VoiceGestureReactiveIndicator.kt`):
  - AMOLED Obsidian (`#0A0A0C`) spring-animated pill (`Spring.DampingRatioMediumBouncy`) displaying `"<trigger>" → <Action>` whenever `VoiceGestureManager.visualState` enters `VoiceGestureVisualState.Triggered`, auto-decaying cleanly to `Idle` after `1500L` ms.

### 2.3 `VoiceGestureManager` & `VoiceActionCommandRouter`
- **Files**: `/app/src/main/java/com/example/voice/VoiceGestureManager.kt`, `VoiceActionCommandRouter`
- **Persistence**: `SharedPreferences` (`PREFS_NAME = "voice_gesture_shortcuts_prefs"`, keys `voice_gestures_master_enabled`, `voice_gestures_shortcuts_json`, `voice_gestures_logs_json`).
- **Command Interception & Actions**: Final-transcript-only matching prior to Gemini LLM dispatch across `VoiceGestureActionType` (`CLEAR_DASHBOARD`, `TOGGLE_OFFLINE_ONLINE_AI`, `CUSTOM_ACTION`), paired with `AudioCommandSanitizer.playVoiceCommandHaptic`.
- **Validation & Ring Buffer**: Prevents empty/blank phrases and case-insensitive duplicates; stores up to `MAX_LOGS = 100` `VoiceGestureLogEntry` records formatting both `[Voice-Gesture]` `.txt` and Markdown `.md` outputs.

---

## 3. Native Firestore Multi-Device Cloud Sync for `OfflineVoicePacks`

### 3.1 `VoicePackCloudSyncManager` Architecture
- **File**: `/app/src/main/java/com/example/voice/VoicePackCloudSyncManager.kt`
- **Firestore Target Path**: `users/{syncProfileId}/voice_packs/sync_state` (`DOC_SYNC_STATE = "sync_state"`) on the app's named Firestore database (`R.string.firestore_database_id`).
- **Lightweight Metadata Only (Zero Binary Voice Transfers)**:
  - Model (`VoicePackSyncMetadata`): `userId`, `downloadedPackIds` (capped at `MAX_PACK_IDS = 50`), `activeVoicePersona`, `regionalLanguageTag`, `originatingDeviceLabel`, monotonic `updatedAtMs`, and server timestamp `updatedAt`.
  - Local mirror persisted in `SharedPreferences` (`voice_pack_cloud_sync_prefs`) so offline mutations survive restarts and reconcile automatically upon reconnect via Firestore offline persistence + `SetOptions.merge()`.
- **Device Identification (`resolveDeviceLabel`)**:
  - Maps `SM-N981*` / `Note20` models to `"Galaxy Note 20 5G"` and `Lenovo` / `IdeaTab` / `Bailey` / `TB336*` models to `"Lenovo IdeaTab Gen 2"`.

### 3.2 Conflict Resolution, Echo-Loop Guard & Lifecycle
- **Conflict Resolution**: Deterministic **last-write-wins using monotonic `updatedAtMs`** (`remote.updatedAtMs > local.updatedAtMs || (local.updatedAtMs == 0L && remote.updatedAtMs > 0L)`).
- **Auto-Switch vs. On-Demand `"Sync Available"` Badge**:
  - If the winning remote `activeVoicePersona` is already installed/available locally (`isVoiceOrPackAvailableLocally`), `VoicePackCloudSyncManager.applyRemoteSnapshot` switches the active persona automatically with `syncToCloud = false` (preventing Firestore echo-write loops between devices).
  - If any synced pack IDs in `remoteDownloadedPackIds` or `activeVoicePersona` are missing on the current device, `syncAvailablePackIds` populates a non-intrusive **`"Sync Available"`** download badge & pull action in both:
    - **Neural Voices Screen** (`/app/src/main/java/com/example/ui/screens/NeuralVoicesSettingsScreen.kt` & `/app/src/main/java/com/example/ui/screens/NeuralVoiceItemCards.kt`)
    - **Settings Diagnostics Tab** (`/app/src/main/java/com/example/ui/components/SettingsDiagnosticsTab.kt`)
  - Tapping pull triggers `VoicePackCloudSyncManager.pullMissingSyncedPacks()`, downloading missing packs via `NeuralVoicePackManager` and clearing the badge.
- **Auth-Gated Lifecycle** (`MainViewModel.kt`, `MainViewModelBridgeAndSyncExtensions.kt`, `TextToSpeechManager.kt`, `NeuralVoicePackManager.kt`):
  - `VoicePackCloudSyncManager.onAuthStateChanged(context, uid)` automatically binds the `addSnapshotListener` upon Google Sign-In (`GetSignInWithGoogleOption`), and tears down `ListenerRegistration` cleanly on sign-out and `MainViewModel.onCleared()`.

### 3.3 Firestore Blueprint, Security Rules & Emulator Verification
- **Files**: `/firebase-blueprint.json`, `/firestore.rules`, `/firebase.json`, `/firestore.test.js`
- **Rule Enforcement (`VoicePackSyncStateDoc`)**: Restricts `/users/{userId}/voice_packs/{syncDocId}` strictly to `isOwner(userId)` AND `syncDocId == 'sync_state'`, validating exact keys (`userId`, `downloadedPackIds`, `activeVoicePersona`, `regionalLanguageTag`, `originatingDeviceLabel`, `updatedAtMs`, `updatedAt`) and types/bounds.
- **Verification**: All **8/8** tests in `firestore.test.js` passed against the local Firestore Emulator (`127.0.0.1:8085`), and updated rules were deployed via `fax.DeployRules`.

---

## 4. Multimodal Attachment Ingestion & 3-Way Serialization

### 4.1 `AttachmentSerializer` Pipeline
- **File**: `/app/src/main/java/com/example/media/AttachmentSerializer.kt`
- **MIME & Extension Resolution (`resolveMimeType`)**: Resolves true MIME type from `ContentResolver.getType(uri)` plus file extension fallback so SAF URIs returning `null` or `application/octet-stream` resolve accurately.
- **Pre-Flight Binary Guard**: Rejects archives/executables (`.zip`, `.apk`, `.exe`, `.tar`, `.gz`, `.jar`, `.so`, `.bin`) via `AttachmentSerializationResult.UnsupportedBinary` and `MainViewModel.stageFile()` (`MainViewModelMemoryAndBackupExtensions.kt`) prior to staging or network dispatch.
- **Three Serialization Modes (`AttachmentSerializationResult`)**:
  1. **`PdfInline`**: `application/pdf` → Raw bytes Base64 `inline_data` (20 MB multimodal cap checked against `ChatMemoryBufferManager.MAX_INLINE_MULTIMODAL_BYTES`).
  2. **`ImageInline`**: `image/*` → Decoded on `Dispatchers.IO`, downscaled cleanly if exceeding `MAX_IMAGE_DIMENSION = 2048`, compressed to normalized `image/jpeg` (quality 88) or `image/png`.
  3. **`Utf8TextPart`**: `text/*`, JSON, XML, CSV, Markdown, Kotlin/Python/JS/TS/Java/HTML/CSS/YAML/TOML/SH/LOG → Decoded cleanly as UTF-8 up to `MAX_TEXT_CHARS = 30000` with explicit `[TRUNCATED: Exceeded maximum 30,000 character limit for inline text attachments]` footer and `"--- Attached File: <filename> (<mimeType>) ---\n<content>"` framing.

### 4.2 SAF Picker, Buffer Watermarks & Outbound Turn Sanitizer
- **File Processing Picker** (`/app/src/main/java/com/example/importer/FileProcessingService.kt`): `SUPPORTED_MIME_TYPES = arrayOf("application/pdf", "image/*", "video/*", "text/*", "application/json", "application/xml", "*/*")` (supporting documents, images, and sampled video clips).
- **Buffer & Sanitizer** (`/app/src/main/java/com/example/cache/ChatMemoryBufferManager.kt`, `/app/src/main/java/com/example/ui/MainViewModelChatExtensions.kt`):
  - Active rolling turn buffer capped at `MAX_BUFFER_TURNS = 100` (`HIGH_WATERMARK_TURNS = 80`, `LOW_WATERMARK_TURNS = 50`, `MAX_DOCUMENT_PROMPT_CHARS = 24_000`).
  - `sanitizeAndCoalesceOutboundTurns()` strips blank fragments, error banners (`"⚠️ Error:"`), and consecutive same-role turns; `attachmentFallbackPrompt` preserves clean empty composer text for PDF badges (`[Attached PDF: ...]`) and text document summarization headers (`"Please read and summarize the attached document (<fileName>):"`).

---

## 5. Chat, Browser & Data Safety Subsystems

- **Telegram-Style Markdown & Clickable URLs** (`/app/src/main/java/com/example/ui/components/MarkdownMessageContent.kt`): Parses rich Markdown and URLs into interactive `LinkAnnotation.Url` spans extracted via `WebLinkHistoryManager`.
- **Dual-Layer In-App Browser** (`/app/src/main/java/com/example/util/InAppBrowserLauncher.kt`, `/app/src/main/java/com/example/ui/components/InAppWebViewModalSheet.kt`, `/app/src/main/java/com/example/util/WebLinkHistoryManager.kt`): Launches `CustomTabsIntent` when available with automatic fallback to an in-app Compose `WebView` modal sheet (`InAppWebViewModalSheet`).
- **Destructive Action Safeguards**: Confirmation `AlertDialog` gates protect deleting chat logs, clearing local cache, and purging voice-gesture logs, complemented by a 5-second Undo snackbar.

---

## 6. Settings, Diagnostics & Export Architecture

- **Diagnostics Surface** (`/app/src/main/java/com/example/ui/components/SettingsDiagnosticsTab.kt`): Hosts `VoiceGestureSettingsCard`, searchable `VoiceGestureLogCard`, `QuickCommandReferenceCard`, `VoicePackCloudSyncManager` status/`"Sync Available"` card, `LatencyTelemetryTracker` / Silent HUD toggle, `UiRoutingDiagnosticScanner`, `VoiceCrashlyticsMonitor`, and `SixtyMinuteBridgeAndFirestoreDiagnosticsCard`.
- **Searchable Logs, Share Sheet & Export** (`/app/src/main/java/com/example/ui/components/VoiceGestureSettingsComponents.kt`, `/app/src/main/java/com/example/ui/components/QuickCommandReferenceComponent.kt`):
  - Top header search filter inside `VoiceGestureLogCard` with `clear_search_button`.
  - Accessible `>= 48.dp` action buttons (`Copy`, `TXT`, `MD`, `Share`) with single-line ellipsis padding (`PaddingValues(horizontal = 6.dp, vertical = 8.dp)`) preventing clipping on `412dp` Note 20 portrait widths.
  - Background SAF `.txt`/`.md` export and `FileProvider` Share Sheet (`exports/` cache path), ensuring Compose UI loading state (`isExporting = false`) resets safely inside `withContext(Dispatchers.Main)` on both success and failure branches.
- **Quick Command Reference (`QuickCommandReferenceComponent.kt`)**: Preserves accordion open/closed state across rotations (`rememberSaveable`), filters live, copies invocation phrases (`"Hey Gemi, [trigger]"`) to `ClipboardManager`, and exports formatted reference payloads.
- **WorkManager Background Queues**: `BackupReminderWorker.kt`, `StudioDriveOffloadWorker.kt`, and `LocalTranscriptLogger.kt` manage scheduled reminders and Wi-Fi/battery-guarded Studio cache offloads.

---

## 7. Dual-Device Verification & Test Matrix (v57.0)

| Subsystem / Verification Target | Test Suite(s) | Status |
| :--- | :--- | :--- |
| Play Store `57` / `"57.0"`, Package ID, Room `v29` & Permissions | `BuildConfigVersionValidationTest`, `ExampleUnitTest`, `PlayStoreCompactTabsAndStorageSuiteTest` | **PASS** |
| Multi-Device Firestore Voice Pack Sync & `"Sync Available"` Badges | `VoicePackCloudSyncTest` (5/5), `NeuralVoicesSettingsScreenTest` (4/4) | **PASS** |
| Firestore Security Rules (`VoicePackSyncStateDoc` + Core/Vault/3D) | `firestore.test.js` (8/8 via Firestore Emulator `127.0.0.1:8085`) + `fax.DeployRules` | **PASS** |
| Voice Gestures, `QuickCommandReferenceCard`, `FileProvider` Share & `48dp` Targets | `VoiceGestureFeatureTest` (8/8), `QuickCommandReferenceTest` (3/3) | **PASS** |
| Multimodal Attachments (`AttachmentSerializer`, Video Picker, PDF Badge, 24k Doc Prompt) | `AttachmentSerializationTest` (3/3), `TurnBufferWatermarkAndSanitizerSuiteTest` (7/7), `V44PdfMultimodalClearChannelAndWakeGlowTest` (3/3), `V55StabilityAndCouplerReleaseTest` (6/6) | **PASS** |
| Dual-Device Adaptive Layouts (`w412dp` Note 20 vs `w800dp` IdeaTab Gen 2), Latency HUD, Audio Focus | `V46HistoryMultiWakeLatencyHapticsTest` (6/6), `V45CyberAmoledChatResponseDazzlerTest` (4/4), `V42PostTtsHoldCapAndSoftSpeechTest` (5/5), `ChatOptionsDrawerAndAudioRouteTest` (3/3), `NexusQuickAccessBottomBarTest` (6/6), `LocalDiskVideoSnippetClipboardTest` (4/4), `DuplicateFileConflictSuiteTest` (3/3) | **PASS** |

*Note on Robolectric Multi-Class Runner Isolation*: `androidx.core.content.FileProvider.sCache` statically retains path-strategy roots initialized by earlier test classes in the same JVM worker; `VoiceGestureFeatureTest` should be executed cleanly in an isolated `--tests` filter when verifying `FileProvider.getUriForFile` alongside `BuildConfigVersionValidationTest`.
