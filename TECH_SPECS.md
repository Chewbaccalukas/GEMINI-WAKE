# Gemi Wake Up — v78.0 (`versionCode = 78`) Post-Build Technical Specification

> **Build Gate Status**: `STAGE_4_VERIFIED` — Play Store release `versionCode = 78` / `versionName = "78.0"` adding build-feature pruning and Kotlin backend thread scaling (`database`), non-blocking `Dispatchers.IO` cold-start offloading in `MainViewModel`, a 1-tap **Haptic Feedback Vibration** on/off switch at the top of the Haptic & Light Feedback card in General Settings, and a compact, draggable **Adaptive Sync Auto-Reset / Force-Reset** floating pill (`DraggableAdaptiveSyncResetPill`) on Home and Chat with 1-tap Force Sync, Clear Errors, persistent Close (`X`), and easy restore via Settings and TopBar chips across **Samsung Galaxy Note 20 5G**, **Lenovo IdeaTab Gen 2**, **Amazon Fire HD 10 (11th Gen)**, and **Anbernic RG353V**.

---

## 1. Locked Tier-1 Architecture Invariants

| Invariant | Verified Value | Enforcement Mechanism |
| :--- | :--- | :--- |
| **Application ID** | `com.aistudio.geminiwake.vztrkq` | `app/build.gradle.kts`, `handoff_state.json`, `ArchitectureInvariantsTest` |
| **Namespace** | `com.example` | `app/build.gradle.kts` |
| **Launcher Name (`app_name`)** | `Gemi` | `app/src/main/res/values/strings.xml`, `metadata.json`, `ArchitectureInvariantsTest` |
| **Version Code / Name** | `versionCode = 78` / `versionName = "78.0"` | `app/build.gradle.kts`, `handoff_state.json`, `ArchitectureInvariantsTest` |
| **Room Database Schema** | `AppDatabase` locked at `version = 29` (20 `@Entity` tables, zero migrations/column edits; E2EE uses isolated `e2ee_message_cache.db`) | `ARCHITECTURE_LOCKS.md`, `ArchitectureInvariantsTest` (non-synthetic/non-static field fingerprint) |
| **Acoustic Settle Buffer** | `WakeWordManager.POST_TTS_SETTLE_BUFFER_MS = 300L` | `WakeWordManager.kt`, `ArchitectureInvariantsTest` |
| **Dictation Silence Floor** | `MIN_DICTATION_SILENCE_FLOOR_MS = 1500L` (`0L` = Manual Send / Off, `2500L` runtime clamp) | `AppSettingsManager.kt`, `SpeechRecognitionCoordinator.kt`, `firestore.rules` |
| **Play Console Hygiene** | Zero `AD_ID` (`tools:node="remove"`), zero duplicate `MESH_IPC` `<permission>` ownership, optional `uses-feature` (`required="false"`), zero `QUERY_ALL_PACKAGES`, zero broad storage permissions, `${applicationId}.fileprovider`, `>= 48.dp` touch targets | `AndroidManifest.xml`, `ArchitectureInvariantsTest`, `V76StartupAndTimeoutOptimizationTest` |

---

## 2. Target Hardware Matrix & Separated Device Profiles (`DataStore` + Firestore)

### 2.1 Supported Hardware Targets (`HardwareTargetKey`)
- **`SAMSUNG_SM_N981U`** — **Samsung Galaxy Note 20 5G** (`412 × 915 dp`, compact handheld + S-Pen posture, `enableLandscapeTwoPane = false`, `enableSPenQuickActions = true`, default `rmsNoiseGateDb = -42.5f`, `silenceThresholdMs = 3500L`, `wakeSensitivityThreshold = 0.62f`).
- **`LENOVO_TB336FU`** — **Lenovo IdeaTab Gen 2** (`800 × 1280 dp`, tablet/desk-stand far-field posture, `enableLandscapeTwoPane = true`, `enableSPenQuickActions = false`, default `rmsNoiseGateDb = -45.0f`, `silenceThresholdMs = 3800L`, `wakeSensitivityThreshold = 0.58f`).
- **`GENERAL_ANDROID`** — Fallback Android profile covering **Amazon Fire HD 10 (11th Gen)** (`KFTRWI`, `800 × 1280 dp`), **Anbernic RG353V** (`480 × 640 dp` / compact Android handheld), and general Android devices (`rmsNoiseGateDb = -43.0f`, `silenceThresholdMs = 3500L`, `wakeSensitivityThreshold = 0.60f`).

### 2.2 Storage Separation & Corrupt-JSON Self-Healing
- **Zero Room `v29` Modifications**: Device profiles persist locally in `Preferences DataStore` (`gemi_device_profiles`) with `SerializationException` fallback to `HardwareProfileModels.defaultStoreState()` and finite `Float`/`Double` sanitization (`NaN`/`Infinity` clamped to hardware defaults).
- **Cloud Firestore Collection**: `/users/{userId}/device_profiles/{hardwareKey}` inside named database `R.string.firestore_database_id` (`ai-studio-android-geminiwa-de0f3859-20da-4836-8f54-1ab4d1cca64c`).
- **26-Key 1:1 Code-to-Rules Parity (`FIRESTORE_ALLOWED_KEYS`)**:
  `userId`, `hardwareKey`, `profileSchemaVersion`, `profileRevision`, `lkgEpochMs`, `autonomousTuningEnabled`, `usagePosture`, `primaryInputMode`, `roomAcousticsIntent`, `rmsNoiseGateDb`, `silenceThresholdMs`, `wakeSensitivityThreshold`, `passiveListeningEnabled`, `preferBuiltInMic`, `enableLandscapeTwoPane`, `enableSPenQuickActions`, `floatingPillNormX`, `floatingPillNormY`, `overlayScaleFactor`, `activeAcousticSlot`, `silentAutoSwapEnabled`, `quietSlotConfidence`, `noisySlotConfidence`, `blacklistedDeltaHashes`, `updatedAtMs`, `updatedAt`.

---

## 3. Machine-Logic Edge-Case Guards & Shipped v58.2 Architecture

### 3.1 SpeechRecognition State-Machine & Dictation Isolation (`v58.2`)
1. **Manual Mode State-Machine Lock (`SpeechRecognitionCoordinator.kt`)**:
   - `computeCurrentSpeechLoopUiState()` strictly returns `SpeechLoopUiState.DICTATING` whenever `isInChatDictationMode == true` or `pendingRestartReason == REASON_DICTATION_PHRASE_CONTINUATION`.
   - When Hands-Free Radar is OFF / STANDBY (Manual Mode), completed dictation turns, TTS settles, or barge-in transitions settle strictly to `PAUSED_OR_IDLE` with audio capture cleanly released—never `PASSIVE_LISTENING`.
2. **Terminal Restart Cancellation & Silence Auto-Send Continuity**:
   - In `CB_ON_RESULTS_POST_DISPATCH`: when `handledTerminalAction == true` (spoken "send", Stop Mic, Red X) or `shouldAbortListening() == true`, immediately cancels `restartJob`, `dictationSilenceTimerJob`, and `trailingSilenceDebounceJob`, and increments the session ID to invalidate pending continuation tokens.
   - Spoken send detection via `AudioCommandSanitizer.containsSendTrigger()` auto-finalizes multi-phrase dictation immediately.
   - Preserves elapsed silence anchored to `lastDictationSpeechActivityEpochMs` across 150ms phrase continuation restarts, enforcing the `>= 2500ms` runtime floor when `silenceThreshold > 0L`. (0ms Manual Off accumulates text without auto-dispatching).
   - `shouldDebounceInChatDictation` disabled on partial results so the 8000ms mid-speech stall watchdog and true silence timer operate deterministically.
3. **Mid-Utterance Hands-Free Suspension Protection**:
   - In `MainViewModelVoiceAndWakeExtensions.kt`: `setHandsFreeSuspendedForStopSendOrTts(false)` is guarded against clearing suspension while `isDictating` is active, preventing premature re-arming of background radar listening during active speech.
   - `onBargeInSpeechDetected()` selectively pauses TTS only when `isTtsOrStreamingPlaying()` is true without clearing dictation state.

### 3.2 UI, Multi-Window & Composer Hardening (`v58.2`)
1. **Adaptive IME Chat Viewport & Calibration Banner Hygiene (`ChatDetailScreen.kt`)**:
   - Post-auto-calibration acoustic warning cards now auto-dismiss after 6 seconds and carry a deterministic 1-tap manual dismiss action in `MainViewModel.kt` (`isManuallyDismissedBySession = true`).
   - The banner is strictly gated behind `if (!isImeOpen)` and automatically dismisses whenever the chat input field gains focus, preventing occlusion of the message list while typing.
   - Suppressed redundant `HandsFreeRadarStatusPill` in top bar actions, ensuring a single stationary radar indicator renders.
2. **Turn Lockup & Stalled Thread Reload Recovery (`MainViewModelChatExtensions.kt`)**:
   - Generation and turn dispatch pipelines wrapped in strict `try/finally` blocks with turn timeout guards so `_isGenerating`, `_isProcessing`, and `activeTurnJob` can never remain stuck `true`.
   - `reloadLastResponse(chatId: Long)` explicitly cancels hung jobs, resets locks, and re-dispatches the last user prompt cleanly without clearing thread messages.
   - Diagnostic log voice requests cleanly copy reports to clipboard via `copyDiagnosticReportToClipboard(getApplication())` without wedging the speech or chat pipelines.
3. **Large-Paste (4,000+ Chars) Log Staging & Composer Layout ANR Prevention**:
   - Chat input `OutlinedTextField` bounded by `Modifier.heightIn(min = 48.dp, max = 160.dp)` and `maxLines = 6` across both docked and floating composers (`FloatingMovableChatInput.kt`).
   - Draft persistence debounced asynchronously on `Dispatchers.IO`.
   - Pastes exceeding 4,000 characters automatically stage into a compact attachment chip showing character and line count with a clear action, and merge cleanly onto outgoing messages on `Dispatchers.Default` on Send.
4. **ZUI 17.5 Multi-Window Workspace & Session-Safe Cloud Vault**:
   - Multi-window split layouts supported down to narrow 24dp × 24dp frames without crash.
   - Cloud Backup & Restore Vault preserves authenticated identity non-destructively and gates sign-out behind an explicit confirmation dialog.

---

## 4. Verification Summary (`Stage 2`, `Stage 3`, `Stage 4`)

- **Stage 2 (`ArchitectureInvariantsTest`)**: `4/4 PASSED` (`--max-workers=1`):
  - `tier1Lock_deviceProfileKotlinWriteKeysMatchFirestoreRulesOneToOne`: PASSED
  - `tier1Lock_roomAppDatabaseStrictlyLockedAtVersion29WithUnmodifiedEntityColumns`: PASSED
  - `tier1Lock_handoffStateMatchesBuildConfigAndWakeUpIdentity`: PASSED
  - `tier1Lock_playConsoleManifestHygieneAndAppNamePreserved`: PASSED
- **Stage 3 (`DictationWorkspaceAndCloudVaultHardeningTest`)**: `10/10 PASSED` (`--max-workers=1`):
  - `workstream6_largePastedText_autoStagedAndDispatchedCleanly`: PASSED
  - `workstream5_stalledTurnRecovery_reloadResetsLocksWithoutClearingThread`: PASSED
  - `workstream1_manualMode_neverEntersPassiveListening_afterContinuationOrSettle`: PASSED
  - `workstream2_spokenSendTriggerAndSilenceFloorEnforcement`: PASSED
  - `workstream1_handsFreeSuspendedBeforeSend_blocksSendSelfDictationUntilTtsSettles`: PASSED
  - `workstream1_enforces2500msRuntimeSilenceFloor_8sStallWatchdog_andGboardImeRelease`: PASSED
  - `workstream4_inChatAcousticWarningBanner_deterministicDismissAndAutoDismiss`: PASSED
  - `workstream1_stopMicKeepsDraft_redXDiscardsDraft_andLateSessionCallbacksDropSilently`: PASSED
  - `workstream2_baileyMultiWindowManifest_narrowSplitBounds_andTasksEntryWorkCleanly`: PASSED
  - `workstream3_drawerCloudBackupVaultPreservesAuth_andSignOutRequiresExplicitConfirmation`: PASSED
- **Stage 4 (`compile_applet`)**: Full debug APK build succeeded with zero errors.

---

## 5. Reddit Post Studio & Specific-Post Reply Watcher (`com.example.studio.reddit`)

- **Zero-OAuth Reddit Drafting (`RedditPostStudioManager` & `RedditPostStudioScreen`)**:
  - Drafts (`subreddit`, `title`, `bodyMarkdown`, `flair`) persist locally in `context.filesDir/reddit_studio_drafts.json` (capped at `40` items, zero changes to Room `v29`).
  - Supports voice/prompt brainstorming (with Gemini structured generation and offline deterministic fallback), quick refinement chips (`Tighten`, `Bulletize`, `Casual Tone`, plus 1-step Undo), and 1-tap `Copy Title`, `Copy Markdown`, `Share` (`Intent.ACTION_SEND`), and `Open in Reddit` (`https://www.reddit.com/r/<subreddit>/submit?title=...&text=...`).
- **Specific-Post Reply Watcher (`RedditReplyWatcherManager`, `RedditReplyWatcherWorker`, `RedditWatchedPostsScreen`)**:
  - Normalizes `reddit.com`, `old.reddit.com`, `np.reddit.com`, `m.reddit.com`, and `redd.it/<id>` URLs to canonical `<post_url>.json` endpoints, persisted in `context.filesDir/watched_reddit_posts.json` (capped at `25` items).
  - Polls public `.json` endpoints via OkHttp and periodic WorkManager (`15 min`, `NetworkType.CONNECTED`) using compliant User-Agent `android:com.aistudio.geminiwake.vztrkq:v58.1`.
  - Detects `num_comments` increases and fires local notifications respecting API 33+ `POST_NOTIFICATIONS` and `NotificationDeliveryMode` (`AUDIBLE`, `VIBRATION`, `SILENT`), deep-linking directly to `Screen.RedditWatchedPosts`.
- **Verified Responsive Viewports (`>= 48.dp` touch targets)**:
  - Samsung Galaxy Note 20 5G (`SM-N981U`, `412 × 915 dp`) single-pane layout and Lenovo IdeaTab Gen 2 (`LENOVO_TB336FU`, `800 × 1280 dp`) two-pane layout verified via `RedditStudioAndWatcherTest` (`7/7 PASSED`), `ArchitectureInvariantsTest` (`4/4 PASSED`), and `compile_applet` (`BUILD SUCCEEDED`).

---

## 6. v65.0 Bluetooth SCO Teardown Recovery, Safeguards & Hands-Free Radar UI Resync

### 6.1 `SpeechRecognitionCoordinator.kt` — SCO Disconnect Re-Bind & Guards
1. **Safeguard 1 — Immediate 15s `processingWatchdog` Abort**:
   - On `ACTION_SCO_AUDIO_STATE_UPDATED(state=0)`, immediately calls `cancelProcessingWatchdog(reason = "sco_disconnect_rebind")` and clears orphaned `isProcessing`, `isTurnProcessingLocked`, `SpeechPipelineState.PROCESSING_DISPATCH`, and stale suspension / transient-focus holdovers (`SCO_DISCONNECT_WATCHDOG_ABORTED`) so the new built-in microphone stream is never blocked.
   - Watchdog timeout recovery in `armProcessingWatchdog()` also clears `handsFreeSuspendedForStopSendOrTts` when external guards/TTS are inactive.
2. **Safeguard 2 — 200ms Burst Debounce (`SCO_DISCONNECT_DEBOUNCE_MS = 200L`)**:
   - Coalesces rapid multi-event OS SCO disconnect bursts via `scoDisconnectDebounceJob` (`SCO_DISCONNECT_DEBOUNCE_QUEUED` / `SCO_DISCONNECT_DEBOUNCED`) before scheduling a single `150ms` `REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK` (or PCM spotter fallback), preventing `AudioRecord` / `SpeechRecognizer` allocation thrashing.
3. **Forced Built-In Route Re-Bind & Diagnostic Transparency**:
   - Unconditionally calls `AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(appContext, preferBuiltInMic = true)` and never skips `REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK` because `continuous == true`.
   - Added `diagnoseAbortGuardReason()` so `START_LISTENING_ABORTED` and `SCHEDULE_RESTART_SKIPPED` record exact `guard=` / `abortGuard=` reasons.
   - Deduplicated redundant non-pausing `stopListening(markIntentionallyPaused = false)` calls when `!hadActiveSession`.

### 6.2 `WakeWordVoiceService.kt` — `repromote=true` & Built-In Mic Recovery
- Set `forceBuiltInMicAfterScoDisconnect = true` and locked `TYPE_BUILTIN_MIC` on SCO disconnect (`state=0`).
- Enforced `repromotePassiveNotification = !isIntentionallyPaused && !_isSleepModeGlobal.value` (`true` when active) on route-change, `audioRouteNeedsReinit`, `bytesRead < 0`, `RECORDSTATE_RECORDING` failure, and catch-block nullifications, ensuring `releaseServiceMicrophoneRecord()` emits `repromote=true` and re-promotes microphone foreground even after an earlier `repromote=false` release.

### 6.3 Truthful Hands-Free Radar UI & Diagnostics Resync
- Added `MainViewModel.isPassiveEngineActivelyListening` combining real engine capture states (`wakeWordManager.isListening`, `speechRecognitionCoordinator.isListening`, `WakeWordVoiceService.isServiceSpeechRecognizerListening`, `WakeWordVoiceService.isMicrophoneInitialized`).
- Updated `TopBarHandsFreeRadarPill`, `HandsFreeRadarStatusPill`, `HandsFreeRadarSwitchRow`, `MovableHandsFreePillOverlay`, `HomeScreen`, `ChatDetailScreen`, and `MainActivity` so the user toggle stays ON while the indicator renders warm amber **Reconnecting / Paused** / **Radar Paused** (no emerald ripple) whenever engines are nullified.
- Updated `MainViewModelSettingsAndDiagnosticsExtensions.kt` and `SettingsScreen.kt` to report real live capture state (`Hands-Free Radar Active: <effectiveActive> (Toggle=<bool>, State=ACTIVE|RECONNECTING_OR_PAUSED|OFF)`).

### 6.4 v65.0 Verification Summary
- **`ArchitectureInvariantsTest`**: `4/4 PASSED`
- **Voice & SCO Suite**: `14/14 PASSED` (`WakeWordServiceAcousticStarvationFixTest` 4/4, `CoordinatorDeadlockAndAudioIdempotencyTest` 7/7, `SpeechRecognitionCoordinatorTest` filtered `v65_*`, `v52_*`, `v49_bluetoothScoDisconnect*` 3/3)
- **Version, UI Resync, Play Hygiene & Studio Suite**: `26/26 PASSED` (`BuildConfigVersionValidationTest` 11/11, `ExampleUnitTest` 4/4, `RedditStudioAndWatcherTest` 7/7, `PlayStoreCompactTabsAndStorageSuiteTest` 4/4)
- **Builds**: `compile_applet` (`BUILD SUCCEEDED`) and `gradle :app:packageReleaseBundle --max-workers=1` (`BUILD SUCCESSFUL`; `:app:signReleaseBundle` expects local Play upload keystore `my-upload-key.jks`).

---

## 7. v66.0 Home Screen Wake Radar Panel Routing, Focus-Restore & Landscape Parity (`versionCode = 66`)

### 7.1 Routing & Focus-Restore Fixes (`HomeScreen.kt`, `MainActivity.kt`, `MainViewModelSettingsAndDiagnosticsExtensions.kt`)
1. **Window-Focus Restore Guard**:
   - Removed the stale `_currentChatId.value` fallback inside `restoreActiveChatFromSavedStateIfPresent()` and `resolveFallbackChatOrHomeScreen()` `else` branch so explicitly returning to `Screen.Home` (which clears `KEY_SAVED_ACTIVE_CHAT_ID`) never snaps back into an earlier `Screen.ChatDetail` on `onWindowFocusChanged(true)`.
2. **Explicit Wake Settings & Studio Actions + Back Navigation**:
   - Added `home_wake_radar_settings_button` (`Tune`, `"Wake Settings"`, `>= 48.dp`) alongside `open_wake_word_studio_button` (`Mic`, `"Wake Studio"`, `>= 48.dp`) and `home_sleep_mode_toggle_button` (`>= 48.dp`) inside a responsive `FlowRow` inside `home_wake_radar_panel`.
   - Added `Icons.AutoMirrored.Filled.KeyboardArrowRight` chevron + settings hint to `WakeWordRadarCard` and registered all five Wake Radar controls in `UiRoutingDiagnosticScanner`.
   - Added `BackHandler(enabled = effectiveWakeRadarOpen && !anyGlobalDrawerOpen)` inside `HomeScreen` (below global Left/Right drawer `BackHandler`s) so system Back cleanly closes the expanded Wake Radar drawer without breaking drawer precedence.
   - Tracked `previousScreenBeforeWakeWordStudio` in `MainViewModel` and wired `MainWakeWordStudioSection` `onBack` through `viewModel.navigateBackFromWakeWordStudio()` (preserving `WakeWordSettings` / `Settings` / `Home` / `Chat` origins).
3. **Truthful Reconnecting/Active State Sync & Landscape Viewport Fix (`LENOVO_TB336FU` `w1280dp-h800dp`)**:
   - Synced `HomeScreen` bottom bar status text, `isHomeWakeListening` (`isListening && !isSleepMode && !lowPowerMode`), and `WakeWordRadarCard` (`RADAR ACTIVE` vs `RECONNECTING` vs `RADAR PAUSED`) with v65 `isHandsFreeActive` vs hardware `isListening`.
   - Moved the 5 secondary wake indicator widgets (`WakeWordScreenPulseAnimation`, `WakeWordGlowingStatusWidget`, `MicrophoneWakeWordListeningIndicator`, `SubtleWakeWordRespondingIndicator`, `VoiceGestureReactiveIndicator`) into the first `LazyColumn` item gated by `if (!effectiveWakeRadarOpen)` and bounded `home_wake_radar_panel` with `.heightIn(max = 280.dp).verticalScroll(...)`, eliminating panel clipping on `800dp`-tall landscape viewports.

### 7.2 v66.0 Verification Summary
- **Targeted Stage 2 & Stage 3 Suite (`--max-workers=1`)**: `38/38 PASSED` (`ArchitectureInvariantsTest` 4/4, `BareHomeWakeHandoffLatchAndSensitivityTest` 7/7, `BuildConfigVersionValidationTest` 11/11, `ExampleUnitTest` 4/4, `PlayStoreCompactTabsAndStorageSuiteTest` 4/4, `ChatOptionsDrawerAndAudioRouteTest` 3/3, `SpeechRecognitionCoordinatorTest` 5/5).
- **Builds**: `compile_applet` (`BUILD SUCCEEDED`) and `gradle :app:packageReleaseBundle --max-workers=1` (`BUILD SUCCESSFUL`).

---

## 8. v67.0 Single Service-Hosted `SpeechRecognizer` & Dialog Focus Immunity (`versionCode = 67`)

### 8.1 Root Causes Addressed
1. **Fix C — Single Service-Hosted `SpeechRecognizer` (`WakeWordVoiceService.kt` + `SpeechRecognitionCoordinator.kt` + `MainActivity.kt`)**:
   - Eliminated the duplicate `SpeechRecognizer` field from `SpeechRecognitionCoordinator`; `WakeWordVoiceService` (`foregroundServiceType="microphone"`) is now the sole owner of `hostedSpeechRecognizer`.
   - Added `ServiceRecognitionState` (`StateFlow`) and `ServiceSpeechEvent` (`SharedFlow`) in `WakeWordVoiceService` observed by `SpeechRecognitionCoordinator` via a cancellable `serviceBridgeScope` using globally monotonic session IDs and bridge tokens.
   - Bound `MainActivity` to `WakeWordVoiceService` via `ServiceConnection` (`BIND_AUTO_CREATE` in `onStart()`, unbind in `onStop()`).
2. **Fix A — Resumed-Activity Dialog Focus Immunity (`MainActivity.kt`, `MainViewModel.kt`, `MainViewModelSettingsAndDiagnosticsExtensions.kt`)**:
   - Tracked `isActivityResumed` across `onResume()` / `onPause()` / `onStop()`.
   - Ignored `onWindowFocusChanged(false)` whenever `isActivityResumed == true` (`WINDOW_FOCUS_LOSS_IGNORED_ACTIVITY_RESUMED`), preventing internal Compose `AlertDialog`, `ModalBottomSheet`, summary sheets, and HUD overlays from pausing active dictation or wake listening.
3. **Fix B — Strict Paused-Restart & Error-Client Collision Rejection (`SpeechRecognitionCoordinator.kt`, `WakeWordVoiceService.kt`)**:
   - Added `isPausedOrHaltedForRestart()` and `isServiceRestartBlockedByPause()` checks inside `scheduleRestart()`, `scheduleDebouncedRestart()`, `onReadyForSpeech()`, `onError(ERROR_NO_MATCH / ERROR_SPEECH_TIMEOUT)`, and `onError(ERROR_CLIENT / 11)` (even when `wasDictating == true`), cancelling pending restart runnables and preventing `recreations=32` ping-pong loops.

---

## 9. Phase 1: Centralized `AudioStateMediator` & Voice-State Dispatcher

### 9.1 Global Audio-State Gating (`AudioStateMediator.kt`)
- Monitors the unified 5-state `VoiceActivityState` (`LISTENING`, `DICTATING`, `PROCESSING`, `RECONNECTING`, `IDLE`).
- Whenever `VoiceActivityState != IDLE`:
  - `shouldSuppressAudibleFeedback()` returns `true` and `resolveEffectiveNotificationDeliveryMode()` downgrades `AUDIBLE` delivery to `VIBRATION` (or `SILENT` when configured).
  - System notifications in `ReplyNotificationHelper`, `RedditReplyWatcherManager`, `HeartbeatAlarmReceiver`, `ContextualReminderManager`, `WakeWordVoiceService`, and `AdventureGameState` route to dedicated low-importance silent/visual channels (`*_visual` / `gemini_audio_gated_visual_channel`) with `setSound(null)` / `setSilent(true)` to avoid `AUDIOFOCUS_LOSS_TRANSIENT` interrupts.
  - System cues (`ToneGenerator` chimes via `AdventureEngine.playQuestAddedFeedback` / `playQuestCompletedFeedback`, `dispatchSystemCue`) and Snackbars (`SnackbarHostState.showAudioGatedSnackbar(...)`) are delivered via visual/haptic feedback only, and suppressed audible cues are **never** replayed upon returning to `IDLE`.
- Global in-app overlay (`AudioGatedInAppVisualBanner` in `MainActivity.kt` / `VoiceActivityStatusComponents.kt`) renders a non-blocking M3 status banner (`Visual/Haptic Only • Mic Active` or `Hands-Free Paused • Audio Playing`) with accessible `>= 48.dp` dismiss controls and adaptive `560.dp` width cap for both **Samsung Galaxy Note 20 5G (`SM-N981U`)** and **Lenovo IdeaTab Gen 2**.

### 9.2 User-Initiated Playback Lease & Fail-Safe Mic Resume
- `AudioStateMediator.acquireUserPlaybackSession(...)` pauses active Hands-Free mic capture BEFORE starting playback in `SnippetAudioPlayer` (`AudioTrack`, `MediaPlayer`, `playSequence`) and `MainViewModel` (`ExoPlayer` message playback).
- Guaranteed fail-safe `releaseUserPlaybackSession(...)` resume hooks are wired inside `try/finally`, `MediaPlayer.OnCompletionListener`, `MediaPlayer.OnErrorListener`, AudioTrack coroutine `finally`, `ExoPlayer` `Player.Listener` (`STATE_ENDED` / `STATE_IDLE` / `onPlayerError`), `stop()`, `release()`, and `ViewModel.onCleared()`.

### 9.3 Isolated Modal Input Gating (`CommandUtteranceFilter.kt` & `ProgrammableTrackerManager.kt`)
- Evaluates modal Confirm/Cancel voice commands strictly via `CommandUtteranceFilter.evaluateModalCommand(...)`:
  - Unconditionally blocks modal actions (`BlockedDuringDictation`) whenever `VoiceActivityState == DICTATING`.
  - Requires either a wake-word prefix + exact modal command or an exact standalone command (`Confirm`, `Confirm and save`, `Cancel`, `Discard`, etc.) outside dictation, rejecting conversational phrases (`RejectedConversational`).
  - Syncs active modal IDs (`voice_tracker_confirmation`, `tracker_file_conflict`, `wake_activation_overlay`, `wake_favorites_picker`, `keyword_dictionary_confirmation`) with `AudioStateMediator.setIsolatedModalActive(...)`.

### 9.4 Verification Summary
- **`AudioStateMediatorAndModalGatingTest`**: `5/5 PASSED` (`--max-workers=1`)
- **`ArchitectureInvariantsTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`UniversalDrawerTrackerAndSettingsSuiteTest`**: `8/8 PASSED` (`--max-workers=1`)
- **`ReplyNotificationAndNetworkStatusTest`**: `2/2 PASSED` (`--max-workers=1`)
- **`compile_applet`**: `BUILD SUCCEEDED`

---

## 10. Upgrade #1 (`UtteranceShapeFilter` & `NonAuditoryNavigationGate`) + Nexus Header SAF Export & In-Chat `.txt` Share

### 10.1 `UtteranceShapeFilter` (`com.example.voice.UtteranceShapeFilter`)
- **Stability Check**: Ignores speculative partial speech packets; evaluates only when `isFinal == true` OR `silenceDurationMs >= 250L` (`UtteranceShapeResult.IgnoredSpeculativePartial`).
- **Mathematical Shape Rule (S1 or S2)**: Accepts trigger only when `TotalTokens(T) <= 6` (S1) OR `KeywordIndex in [0, 1, 2]` (S2) (`UtteranceShapeResult.Accepted`).
- **Conversational Bleed Protection**: Long monologues whose keyword occurs mid/late-sentence (`totalTokens > 6 && keywordIndex !in 0..2`, such as 14 words with keyword at index 8) are classified as `UtteranceShapeResult.ConversationalBleed` and rejected without interrupting dictation.

### 10.2 `NonAuditoryNavigationGate` (`com.example.navigation.NonAuditoryNavigationGate`)
- **Non-Blocking 1.5s Silent Gate**: Runs a 1500ms countdown via `StateFlow<GateState>` (`progress: 0.0f..1.0f`, `remainingMs`, `status`, `acousticSilenceEnforced`) wired into `MainViewModel`, `MainViewModelVoiceAndWakeExtensions`, and `DraggableSyncStatusBarPill`.
- **Acoustic Silence Invariant**: Locks `AudioStateMediator.setNonAuditoryNavigationGateActive(true)` + `setIsolatedModalActive("non_auditory_navigation_gate", true)` so zero TTS speech announcements or chimes fire during the countdown.
- **Dual Bail-Out Paths & State Preservation**:
  - **Physical**: Single tap on `DraggableSyncStatusBarPill` calls `cancelByTap()`.
  - **Vocal**: Incoming speech matching `"cancel"`, `"abort"`, or `"back"` calls `onIncomingSpeech()` -> `cancel()`.
  - **Snapshot Restoration**: On cancellation (or destructive timeout without confirmation), preserves/restores prior composer prompt text, `TextRange` selection range, and accumulated dictation segments without wiping user input.

### 10.3 Nexus Workspace Header SAF Export & In-Chat `.txt` Share Sheet
- **Header Format Toggle (`nexus_header_format_toggle`)**: Compact `>= 48.dp` segmented pill in `NexusWorkspaceHeaderBar` (Wide, Collapsed, and Compact layouts) toggling between A4 `PDF` and `.txt`.
- **Animated Direct SAF Export & Failure Snackbar (`nexus_header_direct_saf_export_button`)**: Directly launches Android SAF `CreateDocument` (`application/pdf` or `text/plain`) in the selected format with `AnimatedContent` transitions (`FileDownload` -> `CircularProgressIndicator` -> spring-bounced `CheckCircle` success badge) alongside `nexus_header_export_chat_button` (`NexusChatExportDialog`). The header checkmark fires **only after** `completePendingSafExport` succeeds (or after direct Share finishes); dismissing the SAF picker (`uri == null`) calls `cancelPendingSafExport()` to reset progress and staged buffers silently; and any export/generation/launcher/write failure resets progress flags cleanly and displays an audio-gated M3 Snackbar (`nexus_saf_export_error_snackbar`) with a `>= 48.dp` **Retry** button (`nexus_saf_export_retry_button`) across all overlay postures.
- **In-Chat `.txt` Share Integration**: Added `chat_header_share_txt_button` (`>= 48.dp` in `ChatDetailScreen` TopAppBar) and `chat_drawer_share_txt_button` (`"Share Conversation (.txt)"` in `ChatOptionsDrawerOverlay`), generating temporary UTF-8 transcripts via `ChatSessionTranscriptExporter` + `FileProvider` and launching `Intent.ACTION_SEND` (`text/plain`).

### 10.4 Verification Summary (`Stage 2`, `Stage 3`, `Stage 4`)
- **`ArchitectureInvariantsTest`**: `4/4 PASSED` (`Room v29` schema preserved untouched)
- **`Upgrade1UtteranceAndNavigationGateTest`**: `7/7 PASSED`
- **`NexusHeaderExportAndChatShareTest`**: `7/7 PASSED`
- **`KeywordDictionaryAndVoiceActivitySuiteTest`**: `13/13 PASSED`
- **`NexusChatSessionExportTest`**: `23/23 PASSED`
- **`ChatOptionsDrawerAndAudioRouteTest`**: `3/3 PASSED`
- **`compile_applet`**: `BUILD SUCCEEDED`

---

## 11. v68.0 Play Store Release (`versionCode = 68`, `versionName = "68.0"`)

### 11.1 Play Store Release & Hygiene Invariants
- **Build Configuration**: `versionCode = 68`, `versionName = "68.0"`, `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36.1`, `dependenciesInfo { includeInApk = false; includeInBundle = true }`.
- **Manifest Hygiene**: `com.google.android.gms.permission.AD_ID` stripped (`tools:node="remove"`), zero broad storage/media permissions (`PickVisualMedia` / SAF used instead), explicit `foregroundServiceType="microphone"` and `dataSync`, `${applicationId}.fileprovider`, and `app_name = "Gemi"`.
- **Tier-1 Locks Preserved**: `AppDatabase` remains locked at `version = 29`, `WakeWordManager.POST_TTS_SETTLE_BUFFER_MS = 300L`, `applicationId = "com.aistudio.geminiwake.vztrkq"`, and release/debug signing configs unchanged.

### 11.2 V68 Audio, UI & Diagnostic Hardening
- **Settings Gateway Ordering (`SettingsScreen.kt`)**: Positioned `settings_wake_word_gateway_item` above `settings_analytics_gateway_item` so primary Wake Word & Sensitivity controls remain accessible near the top of General Settings on handheld viewports (`w412dp-h915dp`).
- **Full SR-Trace Ring Buffer Export (`SettingsDiagnosticsTab.kt`)**: Exported the complete bounded `[SR-Trace] Ring Buffer` snapshot (`MAX_DIAGNOSTIC_REPORT_ENTRIES = 100`) instead of truncating at 50 entries, preserving early `SPEECH_LOOP_UI_STATE_TRANSITION` events during long dictation sessions.

### 11.3 Verification Summary (`Stage 2`, `Stage 3`, `Stage 4`)
- **`ArchitectureInvariantsTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`VoiceUpgradeV68UnitTest`**: `8/8 PASSED` (`--max-workers=1`)
- **`BuildConfigVersionValidationTest`**: `11/11 PASSED` (`--max-workers=1`)
- **`PlayStoreCompactTabsAndStorageSuiteTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`ExampleUnitTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`ChatOptionsDrawerAndAudioRouteTest`**: `3/3 PASSED` (`--max-workers=1`)
- **`BareHomeWakeHandoffLatchAndSensitivityTest`**: `7/7 PASSED` (`--max-workers=1`)
- **`SpeechRecognitionCoordinatorTest` (4 targeted v68 version/trace cases)**: `4/4 PASSED` (`--max-workers=1`)
- **`compile_applet`**: `BUILD SUCCEEDED`

---

## 12. v69.0 Persistent Haptic & Audio Confidence HUD, Haptic Rhythm Lab & Adaptive Haptic Calibration (`versionCode = 69`, `versionName = "69.0"`)

### 12.1 Persistent, Toggleable Haptic & Audio Confidence HUD Overlay (`HapticWaveformDiagnosticsCard.kt`, `HapticManager.kt`, `LocalKeywordSpotterEngine.kt`)
- **Draggable, Collapsible Global Overlay (`InAppHapticAudioDiagnosticHud`)**:
  - Persists normalized coordinates (`hudNormX`, `hudNormY`), expanded state (`hudExpanded`), and debug state (`hudDebugModeEnabled`) in `HapticLightPreferenceRepository` DataStore (`gemi_haptic_light_prefs`).
  - Clamps viewport bounds via `computeClampedHapticHudOffsetPx(...)` across **Samsung Galaxy Note 20 5G (`SM-N981U`, `412 × 915 dp`)** and **Lenovo IdeaTab Gen 2 (`TB336FU`, `800 × 1280 dp`)** with double-tap reset and `>= 48.dp` touch targets.
- **Real-Time Meters & Raw Sensor Timestamp Debug Mode**:
  - Visualizes live Haptic Intensity (`HapticManager.liveHapticMagnitude`, `0–100%`) and live Audio Recognition Confidence (`LocalKeywordSpotterEngine.telemetryState` + `SpeechRecognizer` wake dispatches vs active wake threshold).
  - Inline **Debug Mode** switch (`haptic_hud_debug_mode_switch`) reveals raw monotonic `SystemClock.elapsedRealtimeNanos()` timestamps (`audioSensorElapsedNanos`, `hapticSensorElapsedNanos`), epoch milliseconds, and residual synchronization skew (`sensorSyncSkewMs = rawNanosDeltaMs - scheduledSyncOffsetMs`).

### 12.2 Haptic Rhythm Lab (`HapticRhythmLabCard.kt`, `HapticLightModels.kt`, `HapticLightPreferenceRepository.kt`)
- **Inter-Tap Interval Recorder & Multi-Rhythm Library**:
  - Captures exact inter-tap intervals (`tapIntervalsMs`) from `haptic_rhythm_lab_tap_button`, synthesizes `VibrationEffect.createWaveform(timings, amplitudes, -1)` via `HapticManager.buildWaveformFromTapIntervals(...)`, persists named `CustomHapticRhythm` entries in DataStore, and allows selecting any custom rhythm as the primary wake-word notification across `HapticManager` and `HapticFeedbackManager`.

### 12.3 Adaptive Haptic Calibration Wizard + Optional AI Smart Calibration (`AdaptiveHapticCalibrationScreen.kt`, `SmartHapticAiCalibrator.kt`, `AudioStateMediator.kt`)
- **Dedicated Settings Screen (`Screen.AdaptiveHapticCalibration` / `AppRoutes.ADAPTIVE_HAPTIC_CALIBRATION`)**:
  - Plays a 3-pulse test sequence, provides an interactive tap-reaction latency helper plus direct millisecond latency input (`-100..250 ms`, `±5 ms` steppers), and includes built-in optional **Automated AI Smart Calibration** via Firebase AI Logic (`Firebase.ai.generativeModel("gemini-3.8-flash")` structured JSON schema).
  - Saves device-specific `DeviceHapticOffsetProfile` records (`SAMSUNG_SM_N981U`, `LENOVO_TB336FU`, `GENERAL_ANDROID`) in DataStore and applies `resolveEffectiveWakeOffsetMs` across all wake-word notification paths (`AudioStateMediator.dispatchSyncedWakeWordHaptic`, `AudioCommandSanitizer.playWakeWordHaptic`, `HapticFeedbackManager.triggerWakeWordFeedback`).

### 12.4 Verification Summary (`Stage 2`, `Stage 3`, `Stage 4`)
- **`ArchitectureInvariantsTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`V69HapticHudRhythmLabAndAdaptiveCalibrationTest`**: `3/3 PASSED` (`--max-workers=1`, Note 20 5G `w412dp-h915dp-xxhdpi` & IdeaTab Gen 2 `w800dp-h1280dp-xhdpi`)
- **`HapticAndLightManagerTest`**: `6/6 PASSED` (`--max-workers=1`)
- **`BuildConfigVersionValidationTest`**: `11/11 PASSED` (`--max-workers=1`)
- **`ExampleUnitTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`VoiceUpgradeV68UnitTest`**: `8/8 PASSED` (`--max-workers=1`)
- **`PlayStoreCompactTabsAndStorageSuiteTest` / `ChatOptionsDrawerAndAudioRouteTest` / `BareHomeWakeHandoffLatchAndSensitivityTest`**: `14/14 PASSED` (`--max-workers=1`)
- **`compile_applet`**: `BUILD SUCCEEDED`

---

## 13. v74.0 Dual-Device Ergonomics, Audio-Route Haptic Latency Auto-Switch, Idempotent Haptic Cloud Vault & 1-Tap Workbench Health Check (`versionCode = 74`, `versionName = "74.0"`)

### 13.1 Canonical Audio-Route Haptic Latency Auto-Switching (`AudioStateMediator.kt`, `AudioRouteMonitor.kt`)
- **Single Canonical Delta Table (`AudioRouteHapticKind`)**:
  - `BUILTIN_MIC` (`TYPE_BUILTIN_MIC`, `TYPE_BUILTIN_SPEAKER`, `TYPE_BUILTIN_EARPIECE`) -> `0 ms` (`ROUTE_DELTA_BUILTIN_OR_WIRED_MS = 0`).
  - `WIRED_HEADSET` (`TYPE_WIRED_HEADSET`, `TYPE_WIRED_HEADPHONES`, `TYPE_LINE_ANALOG`, `TYPE_LINE_DIGITAL`, `TYPE_AUX_LINE`) -> `0 ms` (`ROUTE_DELTA_BUILTIN_OR_WIRED_MS = 0`).
  - `USB_AUDIO` (`TYPE_USB_HEADSET`, `TYPE_USB_DEVICE`, `TYPE_USB_ACCESSORY`, `TYPE_DOCK`) -> `+25 ms` (`ROUTE_DELTA_USB_AUDIO_MS = 25`).
  - `BLUETOOTH_AUDIO` (`TYPE_BLUETOOTH_SCO`, `TYPE_BLUETOOTH_A2DP`, `TYPE_BLE_HEADSET`, `TYPE_BLE_SPEAKER`, `TYPE_BLE_BROADCAST`, `TYPE_HEARING_AID`) -> `+85 ms` (`ROUTE_DELTA_BLUETOOTH_AUDIO_MS = 85`).
- **Clamping & Telemetry**:
  - `computeEffectiveHapticSyncOffsetMs` clamps `(baseDeviceOffsetMs + routeDeltaMs)` to `-100..300 ms` (`MIN_HAPTIC_TOTAL_OFFSET_MS..MAX_HAPTIC_TOTAL_OFFSET_MS`) and logs `AUDIO_ROUTE_HAPTIC_OFFSET_SWITCH` breadcrumbs into `VoiceCrashlyticsMonitor`.

### 13.2 Idempotent Haptic Cloud Vault Bundle + Local DataStore Sync (`HapticLightModels.kt`, `HapticLightPreferenceRepository.kt`, `CloudBackupVaultScreen.kt`)
- **Defensive Schema Validation & Idempotent Upsert**:
  - Exports `HapticVaultBackupPayload` (`schemaVersion = 74`, `customRhythms`, `deviceOffsetProfiles`, `selectedCustomRhythmId`) and restores via `restoreHapticVaultBackupJson(...)` wrapped in `runCatching`.
  - Deduplicates `CustomHapticRhythm` entries by `id` (upsert in place, zero duplicate accumulation on repeated restores), clamps `tapIntervalsMs` to `<= 32` intervals within `0..5000 ms`, and clamps `DeviceHapticOffsetProfile.latencyOffsetMs` to `-100..300 ms`.
  - Zero edits to `firestore.rules` (leaving `device_profiles` strictly locked at 26 keys).

### 13.3 Collapsible S-Pen Quick Actions Dock Bar (`SM-N981U`) & Desk-Stand Ambient Radar Dock (`LENOVO_TB336FU`) (`DualDeviceErgonomicsDocks.kt`, `ChatDetailScreen.kt`, `NexusWorkspaceOverlay.kt`)
- **Samsung Galaxy Note 20 5G (`412 × 915 dp`) Collapsible S-Pen Quick Actions Dock Bar (`CollapsibleSPenQuickActionsDockBar`)**:
  - Respects `cleanMainScreenModeEnabled` (auto-hides in Clean Mode), `imePadding()`, `36.dp` edge-rail clearance for `UnifiedDockableEdgeRail`, and `FloatingMovableChatInput` clearance.
  - Expands into a horizontally scrollable (`Modifier.horizontalScroll(rememberScrollState())`) pill strip with `>= 48.dp` touch targets for **Stylus Dictate**, **Clip to Nexus**, **Stylus Barge-In**, and **Quick Stamp**.
- **Lenovo IdeaTab Gen 2 (`800 × 1280 dp` / landscape `1280 × 800 dp`) Desk-Stand Ambient Radar Dock (`DeskStandAmbientRadarDock`)**:
  - High-contrast far-field card inside `NexusWorkspaceOverlay` (`>= 600.dp` width or `enableLandscapeTwoPane`) with `>= 56.dp` **Mute/Resume Radar** (`desk_stand_toggle_radar_button`) and **Instant Barge-In** (`desk_stand_instant_barge_in_button`) actions, live RMS dB meter, active acoustic slot badge (`QUIET` / `NOISY`), and active audio route latency badge.

### 13.4 1-Tap Workbench Health Check & Unified Diagnostic Log Header (`SettingsDiagnosticsTab.kt`)
- **In-Memory 5-Subsystem Audit (`WorkbenchHealthCheckRunner.runHealthCheck`)**:
  - Audits **(1) Service-Hosted `SpeechRecognizer` Bridge**, **(2) `MicHardwareMutex` Contention Guard**, **(3) Acoustic Vault & Settle Buffer (`300ms`)**, **(4) Haptic & Audio-Route Latency Sync (`-100..300ms`)**, and **(5) Cloud Profile & Room Schema Parity (`v29`, `26` keys)** in `< 50ms` with zero hardware side effects.
  - Embeds `=== 1B. WORKBENCH 5-SUBSYSTEM HEALTH CHECK MATRIX ===` into `DiagnosticsUnifiedLogExporter.buildUnifiedDiagnosticLog`.

---

## 14. v76.0 Build/Test Anti-Timeout & Non-Blocking Cold-Start Optimization (`versionCode = 76`, `versionName = "76.0"`)

### 14.1 Gradle & Robolectric Test Worker Anti-Timeout Tuning (`app/build.gradle.kts`, `gradle.properties`)
- **Test Worker JVM Sizing & Reuse (`tasks.withType<Test>`)**:
  - Allocated `minHeapSize = "512m"` and `maxHeapSize = "2048m"` with `-XX:+UseParallelGC`, `-Djava.awt.headless=true`, `-Drobolectric.logging=none`, and `forkEvery = 0` to eliminate 512 MB worker heap GC thrashing and redundant Robolectric JVM re-forks during Compose UI tests.
  - Raised task safety timeout to `Duration.ofMinutes(4)` while keeping `--max-workers=1` execution predictable and fast (targeted multi-class Robolectric batches complete in `11–35s`).
- **Warm Daemon & 4-Core Parallel Retention (`gradle.properties`)**:
  - Extended `org.gradle.daemon.idletimeout` from `60000` (`1 min`) to `600000` (`10 min`) and raised `org.gradle.workers.max` from `2` to `4` (matching the 4-core `12 GB` container) alongside `org.gradle.caching=true` and `org.gradle.configuration-cache=true` to avoid cold daemon restarts and keep release bundle packaging well under gateway timeouts.

### 14.2 Non-Blocking Cold-Start Runtime Offload (`MainViewModel.kt`, `MainActivity.kt`)
- **Zero Main-Thread Room Initialization (`MainViewModel.kt`)**:
  - Wrapped Room-backed reactive flows (`allChats`, `allWakeWords`, `chatWakeWords`, `handsFreeWakeWords`, `allWakeWordSamples`) with `flow { emitAll(...) }.flowOn(Dispatchers.IO)` and added `isDatabaseInitializedOnMainThread` telemetry to ensure `AppDatabase.getDatabase(...)` never opens SQLite synchronously on the Main thread during ViewModel construction.
  - Moved non-UI-critical startup work (`KeywordDictionaryLogManager.ensureInitialized`, `MessagePayloadOffloadManager.initialize`, `WakeAndCommandAnalyticsManager.ensureInitialized`, `HardwareShortcutManager.ensureInitialized`, `MeshPreferencesStore.ensureInitialized`, `MeshCommandDispatcher.refreshPeerStatus`, `chatImportWorker.progressState` collection, `voiceSettingsRepository.startBackgroundOrphanSync`, and `PrioritizedMessageTaskListenerService.start`) onto `Dispatchers.IO`, and yielded before starting `systemClipboardMonitor.startListening()`.
- **Non-Blocking First-Frame Auth State (`MainActivity.kt`)**:
  - Replaced synchronous `FirebaseAuth.getInstance().currentUser` lookup inside `setContent` initial composition with non-blocking `GoogleAuthManager.authUiState.value.currentUser`, deferring live Firebase Auth reconciliation until after frame 1 (`isFirstFrameRendered`).
- **Target Hardware Matrix Coverage**:
  - Preserves responsive cold-start, `>= 48.dp` touch targets, and device profile routing across **Samsung Galaxy Note 20 5G (`SM-N981U`)**, **Lenovo IdeaTab Gen 2 (`TB336FU`)**, **Amazon Fire HD 10 (11th Gen)** (`GENERAL_ANDROID`), and **Anbernic RG353V** (`GENERAL_ANDROID`).

### 14.3 v76.0 Verification Summary (`Stage 2`, `Stage 3`, `Stage 4`)
- **Stage 2 (`ArchitectureInvariantsTest`)**: `4/4 PASSED` (`--max-workers=1`)
- **Stage 3 (`V76StartupAndTimeoutOptimizationTest`)**: `2/2 PASSED` (`--max-workers=1`)
- **Stage 3 (`BuildConfigVersionValidationTest`)**: `11/11 PASSED` (`--max-workers=1`)
- **Stage 3 (`V75VoiceStudioE2eeNeuralTtsAndDeepLinkTest`)**: `6/6 PASSED` (`--max-workers=1`)
- **Stage 3 (`V74ErgonomicsHapticVaultAndDiagnosticsTest`)**: `3/3 PASSED` (`--max-workers=1`)
- **Stage 3 (`V69HapticHudRhythmLabAndAdaptiveCalibrationTest`)**: `3/3 PASSED` (`--max-workers=1`)
- **Stage 3 (`PlayStoreCompactTabsAndStorageSuiteTest`)**: `4/4 PASSED` (`--max-workers=1`)
- **Stage 3 (`ChatOptionsDrawerAndAudioRouteTest`)**: `3/3 PASSED` (`--max-workers=1`)
- **Stage 3 (`RedditStudioAndWatcherTest`)**: `7/7 PASSED` (`--max-workers=1`)
- **Stage 3 (`BareHomeWakeHandoffLatchAndSensitivityTest`)**: `7/7 PASSED` (`--max-workers=1`)
- **Stage 3 (`V42PostTtsHoldCapAndSoftSpeechTest`)**: `7/7 PASSED` (`--max-workers=1`)
- **Stage 3 (`HardwareProfileAndBridgeHardeningV581Test`)**: `5/5 PASSED` (`--max-workers=1`)
- **Stage 3 (`compile_applet`)**: `BUILD SUCCEEDED`

---

## 15. v77.0 Tablet Radar Dock Compaction, Gboard Audio Focus Recovery, Custom Tabs + Async Browser Inspection & Note 20 5G Backup Scrollability

### 15.1 Ultra-Slim `38.dp` Radar Dock (`DualDeviceErgonomicsDocks.kt`, `ChatDetailScreen.kt`)
- Refactored `DeskStandAmbientRadarDock` into a compact `38.dp` horizontal status strip (`desk_stand_ambient_radar_dock`) docked cleanly above the chat viewport without obstructing landscape messages (`LENOVO_TB336FU` and compact phones).
- Displays a stationary/RMS-reactive pulse indicator (`desk_stand_radar_pulse_dot`), compact active route & acoustic slot summary (`BUILTIN • AUTO_QUIET` via `desk_stand_wake_and_route_text`), and a compact text toggle (`desk_stand_toggle_radar_button`). Replaced infinite Compose transitions with RMS-driven `animateFloatAsState` for deterministic frame settling.

### 15.2 Gboard Mic Lock & Audio Focus Contention (`SpeechRecognitionCoordinator.kt`, `WakeWordVoiceService.kt`, `VoiceActivityModels.kt`)
- Removed the broad `coordinatorOwnsMic` suppression in `WakeWordVoiceService.isSameProcessAudioFocusBounce` (constraining bounce detection strictly to the `250ms` service AudioFocus request window) so external IME/Gboard focus steals are never ignored.
- On `AUDIOFOCUS_LOSS_TRANSIENT (-2)` or `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK (-3)`, immediately cancels silence/restart timers (`cancelRecognizerOnTransientAudioFocusLoss()`), gracefully releases active `SpeechRecognizer` capture, sets `isDictating = false`, and transitions internal loop state to `SpeechLoopUiState.PAUSED_CONTENTION` (`VoiceActivityPhase.PAUSED`) to stop `ERROR_CLIENT(5)` loops.
- On `AUDIOFOCUS_GAIN`, clears transient loss and schedules a `150L` ms (`AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS`) debounced hands-free radar resume.

### 15.3 Chrome Custom Tabs Pre-Warming & Off-Main Browser Inspection (`InAppBrowserLauncher.kt`, `SafeCustomTabsServiceConnection.java`, `InAppBrowserBridge.kt`, `InAppWebViewModalSheet.kt`, `MainActivity.kt`)
- Added lifecycle-safe `CustomTabsClient` pre-warming (`warmUpCustomTabs` in `MainActivity.onStart()` / unbind in `onStop()`) backed by `SafeCustomTabsServiceConnection.java` to guard nullable OEM/Robolectric `ComponentName` callbacks.
- Routes external web links via `CustomTabsIntent` (`InAppBrowserLaunchMode.CUSTOM_TABS`) by default with embedded `WebView` fallback (`WEBVIEW_FALLBACK`) and internal explicit modal support.
- Enabled hardware acceleration on the embedded `WebView` (`LAYER_TYPE_HARDWARE` / `offscreenPreRaster`), deferred frame attachment (`yield()`), moved bookmark storage I/O to `Dispatchers.IO`, and offloaded DOM extraction, `PixelCopy` snapshot encoding, and Page Vision formatting to `Dispatchers.Default` (`buildPageVisionPrefillAsync`).

### 15.4 Samsung Galaxy Note 20 5G Scrollable Backup & Restore (`CloudBackupVaultScreen.kt`, `FirestoreWakeChatSelectorScreen.kt`, `WakeWordSessionBarChartCard.kt`)
- Unified `CloudBackupVaultScreen` (`cloud_vault_chats_list`) and `FirestoreWakeChatSelectorContent` (`firestore_wake_selector_list`) under full-height `LazyColumn` scroll containers so all account/vault/E2EE cards, empty states, and backup chat lists scroll smoothly on compact phone portrait viewports (`412 × 915 dp`).
- Pinned primary vault actions (**"Create Snapshot"** / `cloud_vault_create_snapshot_button` and **"Restore Backup"** / `cloud_vault_pinned_restore_button`, `>= 48.dp`) inside a persistent `Scaffold` `bottomBar` (`cloud_vault_pinned_action_footer`) with `.navigationBarsPadding().imePadding()` and moved `SnackbarHost` into the footer `Column` above the bar so transient snackbars never overlap or block bottom list items.
- Added `.verticalScroll(rememberScrollState())` to `BackupExportDialog` (`WakeWordSessionBarChartCard.kt`) and `.navigationBarsPadding()` to standalone `FirestoreWakeChatSelectorScreen`.

### 15.5 Verification Summary
- **`ArchitectureInvariantsTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`TabletAndNote20ConsoleFixesTest`**: `4/4 PASSED` (`--max-workers=1`)
- **`DictationWorkspaceAndCloudVaultHardeningTest`**: `10/10 PASSED` (`--max-workers=1`)
- **`PhaseAOverhaulAuditAndErgonomicsTest`**: `7/7 PASSED` (`--max-workers=1`)
- **`ResilientToolsTimelineAndBrowserTest`**: `8/8 PASSED` (`--max-workers=1`)
- **`V74ErgonomicsHapticVaultAndDiagnosticsTest`**: `3/3 PASSED` (`--max-workers=1`)
- **`CoordinatorDeadlockAndAudioIdempotencyTest`**: `8/8 PASSED` (`--max-workers=1`)
- **`HandsFreeVoiceCommandTest`**: `41/41 PASSED` (`--max-workers=1`)
- **`WebLinkHistoryAndBrowserTest`**: `7/7 PASSED` (`--max-workers=1`)
- **`compile_applet`**: `BUILD SUCCEEDED`

---

## 16. v78.0 Build & Cold-Start Speed, Settings Haptic Vibration Toggle & Draggable Adaptive Sync Recovery Pill (`versionCode = 78`, `versionName = "78.0"`)

### 16.1 Build & Runtime Cold-Start Speed Optimizations (`app/build.gradle.kts`, `database/build.gradle.kts`, `MainViewModel.kt`)
- **Gradle Build Pruning & Thread Scaling**:
  - Disabled unused Android build features (`viewBinding = false`, `dataBinding = false`, `mlModelBinding = false`) in `app/build.gradle.kts` while keeping `compose = true` and `buildConfig = true`.
  - Updated `-Xbackend-threads` in `database/build.gradle.kts` to `Runtime.getRuntime().availableProcessors().coerceIn(2, 4)` for faster multi-core Kotlin IR codegen without oversubscription.
- **Cold-Start Offloading (`MainViewModel.kt`)**:
  - Removed redundant synchronous `AppSettingsManager.ensureInitialized` and `VoiceGestureManager.init` from `initialAppTheme`, and moved non-UI initialization work (`KEY_PERSISTED_ACTIVE_CHAT_ID` cleanup, `VoiceGestureManager.init`, initial `AppSettingsManager` preference writes, `KeywordDictionaryLogManager.ensureInitialized`, and `AudioRouteMonitor.registerAudioDeviceCallback`) onto `viewModelScope.launch(Dispatchers.IO)`.

### 16.2 General Settings Haptic Vibration Toggle (`SettingsScreen.kt`, `HapticLightPreferenceRepository.kt`)
- Added `settings_haptic_vibration_switch` at the top of the Haptic & Light Feedback card (`settings_haptic_manager_gateway_card`) in General Settings, hydrating `HapticLightPreferenceRepository.ensureInitialized(context)` inside `SettingsScreen`'s `LaunchedEffect(context)` and delegating directly to `HapticLightPreferenceRepository.setVibrationEnabled(context, enabled)` so physical vibration and view haptic dispatches toggle immediately while preserving Light/HUD feedback.

### 16.3 Draggable Adaptive Sync Recovery Pill & Restore UX (`DraggableSyncAndBridgePills.kt`, `AdaptiveSyncComponents.kt`, `MainActivity.kt`, `HomeScreen.kt`, `ChatDetailScreen.kt`, `AppSettingsManager.kt`)
- **Persistent State & Coordinates (`AppSettingsManager.kt`)**:
  - Added `KEY_ADAPTIVE_SYNC_RESET_PILL_ENABLED` (default `true`), `KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_X` (default `0.88f`), and `KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_Y` (default `0.16f`) backed by `DataStore` and `StateFlow`s with bounded clamping (`0.0f..1.0f`) and inclusion in `resetSettingsToDefaultsPreservingChatsAndPins`.
- **Compact Movable Window Pill (`DraggableAdaptiveSyncResetPill`)**:
  - Hosted globally in `MainActivity` whenever `!cleanMainScreenModeEnabled && adaptiveSyncResetPillEnabled && (currentScreen is Screen.Home || currentScreen is Screen.Chat)`.
  - Features a drag handle (`adaptive_sync_pill_drag_handle`), status badge (`adaptive_sync_pill_status_badge`), 1-tap **Force Sync / Reset** (`adaptive_sync_pill_force_sync_button`), 1-tap **Clear Errors** (`adaptive_sync_pill_clear_errors_button`), and persistent **Dismiss (`X`)** (`adaptive_sync_pill_dismiss_button`), all meeting `>= 48.dp` touch target accessibility.
- **Easy Re-Enable Flows**:
  - Dismissing displays an interactive `AdaptiveSyncPillRestoreChip` in the TopBar of `HomeScreen` (`home_restore_sync_pill_chip`) and `ChatDetailScreen` (`chat_restore_sync_pill_chip`), alongside overflow menu toggles (`home_menu_toggle_sync_pill`, `chat_overflow_toggle_sync_pill`) and `settings_adaptive_sync_pill_switch` in `AdaptiveSyncSettingsCard`.

### 16.4 v78.0 Verification Summary (`Stage 2`, `Stage 3`, `Stage 4`)
- **Stage 2 (`ArchitectureInvariantsTest`)**: `4/4 PASSED` (`--max-workers=1`)
- **Stage 3 (`V78ReleaseHapticToggleAndSyncPillTest`)**: `4/4 PASSED` (`--max-workers=1`)
- **Stage 3 (`BuildConfigVersionValidationTest`)**: `11/11 PASSED` (`--max-workers=1`)
- **Stage 3 (`V76StartupAndTimeoutOptimizationTest`)**: `3/3 PASSED` (`--max-workers=1`)
- **Stage 3 (`ChatOptionsDrawerAndAudioRouteTest`)**: `3/3 PASSED` (`--max-workers=1`)
- **Stage 3 (`PlayStoreCompactTabsAndStorageSuiteTest`)**: `4/4 PASSED` (`--max-workers=1`)
- **Stage 3 (`V75VoiceStudioE2eeNeuralTtsAndDeepLinkTest`)**: `6/6 PASSED` (`--max-workers=1`)
- **Stage 3 (`V74ErgonomicsHapticVaultAndDiagnosticsTest`)**: `3/3 PASSED` (`--max-workers=1`)
- **Stage 3 (`V69HapticHudRhythmLabAndAdaptiveCalibrationTest`)**: `3/3 PASSED` (`--max-workers=1`)
- **Stage 3 (`V42PostTtsHoldCapAndSoftSpeechTest`)**: `7/7 PASSED` (`--max-workers=1`)
- **Stage 3 (`BareHomeWakeHandoffLatchAndSensitivityTest`)**: `7/7 PASSED` (`--max-workers=1`)
- **Stage 3 (`SpeechRecognitionCoordinatorTest` targeted v49/v50/v56/v67)**: `6/6 PASSED` (`--max-workers=1`)
- **Stage 3 (`compile_applet`)**: `BUILD SUCCEEDED`



