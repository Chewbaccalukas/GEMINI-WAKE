# Gemi Wake Up v58.1 (`versionCode = 59`) — Technical Specification

> **Canonical Reference**: See `/TECH_SPECS.md` and `/ARCHITECTURE_LOCKS.md`. Generated in **Stage 4** strictly after Stage 2 (`ArchitectureInvariantsTest`) and Stage 3 (`HardwareProfileAndBridgeHardeningV581Test`, `BuildConfigVersionValidationTest`, `firestore.test.js`, `fax.DeployRules`, and `compile_applet`) passed 100% green.

## 1. Release Identity & Locked Constants
- **`applicationId`**: `com.aistudio.geminiwake.vztrkq` (`namespace = "com.example"`, `app_name = "Gemi"`)
- **Version**: `versionCode = 59`, `versionName = "58.1"`
- **Room `AppDatabase`**: Strictly locked at `version = 29` (20 `@Entity` tables untouched; zero schema changes or migrations)
- **`WakeWordManager.POST_TTS_SETTLE_BUFFER_MS`**: `300L`
- **`AppSettingsManager.MIN_DICTATION_SILENCE_FLOOR_MS`**: `1500L` (`0L` = Off / Manual Send)

## 2. Key Architectural Modules Added / Upgraded in `v58.1`
- **`com.example.profile.HardwareProfileModels`**:
  - Hardware auto-detection & manual override for `SAMSUNG_SM_N981U` (Galaxy Note 20 5G), `LENOVO_TB336FU` (Lenovo IdeaTab Gen 2), and `GENERAL_ANDROID`.
  - Corrupt-JSON `SerializationException` fallback to hardware defaults + finite `Float`/`Double` sanitizer + 22-key `FIRESTORE_ALLOWED_KEYS` 1:1 parity with `firestore.rules`.
- **`com.example.profile.AcousticRoomNoiseCalibrator`**:
  - Shared `MicHardwareMutex` coexistence (`AudioManager.MODE_NORMAL` + idle coordinator), `30 × 50ms` (`16 kHz` PCM-16) `Short.toDouble()` RMS capture, silenced-mic abort (`isClientSilenced` / `>50%` zero samples), 25th-percentile floor + `+12 dB` impulse/bark rejection, and `±4 dB` / `±300ms` single-pass clamping.
- **`com.example.profile.HardwareProfileOptimizerAndSyncManager`**:
  - `3s` 3-stage Install/Login Sync Checkup (`getIdToken(forceRefresh)` + live `Source.SERVER` probe + monotonic `lkgEpochMs` LKG reconciliation) with distinct `AUTH_SESSION_STALE` (1-tap **Refresh Sign-In**) vs. `SYNC_DEGRADED`.
  - `2.5s` pre-apply Firestore reachability guard (`PendingLocalOnlyConfirmation` in manual mode; offline deferral in autonomous mode).
  - `PROBATION -> STABLE_LKG` promotion (3 clean turns or 15m foreground), active-window wake deafness rollback (`>= 20m` foreground with `0` wakes when historical cadence `>= 2`), graceful teardown `clearActiveTurnInFlightGracefully()`, and 20-entry / 14-day delta blacklist.
- **`com.example.voice.WakeWordVoiceService`**:
  - Synchronous `promoteToMicrophoneForeground()` at `onStartCommand()` entry, Android 14+ background `SecurityException` graceful pause (`MIC_PAUSED_REQUIRES_FOREGROUND`), and `onTaskRemoved()` / `onDestroy()` crash-sentinel clearing.
- **`com.example.coupler.ChromeBridgeSocketManager` & `com.example.bridge.LocalSyncRelayServer`**:
  - Monotonic `SystemClock.elapsedRealtime()` `5s` `PING (0x9)` / `10s` `PONG (0xA)` WebSocket liveness watchdog, `evictDisconnectedWebSocketClientGracefully()` (`activeWebSocketClientsCount = 0`, `CLIENT_DISCONNECTED`, `BRIDGE_CLIENT_DISCONNECTED_GRACEFULLY`), and `CoroutineExceptionHandler` socket loop isolation.
- **UI & Accessibility (`>= 48.dp` Touch Targets)**:
  - Dedicated **Device Profile** tab in `SettingsScreen` (`DeviceProfileSettingsTab.kt`), first-launch upgrade opt-in card, and non-intrusive probation/sync banner in `MainActivity.kt` with `>= 48.dp` **Roll Back** and **Refresh Sign-In** actions across Note 20 5G (`412dp`) and Lenovo IdeaTab Gen 2 (`800dp`).
