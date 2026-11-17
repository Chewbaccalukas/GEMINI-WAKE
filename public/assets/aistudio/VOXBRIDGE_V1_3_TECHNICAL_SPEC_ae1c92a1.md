# VoxBridge v1.3 Technical Specification & Main-App Upgrade Blueprint

> **Purpose:** High-level architectural and module specification for builders integrating with **VoxBridge v1.3** or upgrading an original Main Application / companion client.  
> **Release Baseline:** `applicationId = "com.aistudio.voxbridge.nqxrvk"` · `versionCode = 4` · `versionName = "1.3"` · `minSdk = 24` · `targetSdk = 36` · Room DB `version = 2`  
> **Target Devices:** Samsung Galaxy Note 20 5G (`SM-N981U`, compact handheld + DeX/Pop-Up View) and Lenovo Idea Tab Gen 2 (expanded tablet + desktop freeform multi-window)

---

## 1. Executive System Architecture

VoxBridge v1.3 is an offline-first, E2EE-capable neural voice, hybrid Gemini AI, and Google Workspace bridge. It operates either standalone or paired as a modular coprocessor to a host **Main Application** and a **Chrome/LAN WebSocket console**.

```text
+-----------------------------------------------------------------------------------+
|                        VOXBRIDGE v1.3 UI & ADAPTIVE SHELL                         |
|  MainActivity (NavigationBar <600dp / NavigationRail >=600dp)                     |
|  ChatWindowActivity (Freeform Pop-Out Window, singleTop, resizeableActivity=true) |
|  Views: Live | Chat | Voice | Tasks | Stats | Bridge                              |
|  v1.3 Controls: LiveGeminiModeBadge | ChatSpeechInput | WorkspaceCanvas | E2EE    |
+-------------------+-----------------------------------+---------------------------+
                    |                                   |
                    v                                   v
+---------------------------------------+   +---------------------------------------+
|       VOICE, STT & HYBRID AI          |   |      SECURITY & LOCAL PERSISTENCE     |
| - ChatSpeechInputController (STT,     |   | - CryptoVaultManager (AndroidKeyStore |
|   auto-send, 300ms post-TTS settle,   |   |   DEK, AES-256-GCM, PBKDF2 210k wrap) |
|   focus & tab-switch auto-pause)      |   | - ChunkCompressionPipeline (GZIP)     |
| - HandsFreeCommandEngine (voice cmds) |   | - ChatHistoryRepository (VXB_E2EE_V1) |
| - NeuralVoiceController + DiskCache   |   | - VoxDatabase (Room v2, 5 tables)     |
| - LocalGeminiRepository (Cloud 3.8    |   | - DedicatedDiskCache (WAV + chunks)   |
|   Flash <-> On-Device Nano <-> Local) |   +-------------------+-------------------+
+-------------------+-------------------+                       |
                    |                                           |
                    +---------------------+---------------------+
                                          |
          +-------------------------------+-------------------------------+
          |                               |                               |
          v                               v                               v
+-----------------------+   +---------------------------+   +---------------------------+
|   MAIN-APP & TTS IPC  |   | CLOUD & WORKSPACE SYNC    |   | CHROME WEBSOCKET BRIDGE   |
| - BoundMessengerSvc   |   | - MainAppFirebaseBridge   |   | - VoxWebSocketBridgeSvc   |
|   (creds, voice pipe, |   |   (named Firestore DB,    |   |   (remoteMessaging FGS)   |
|   Gemini key rotation)|   |   AppCheck, bidirectional)|   | - ChromeLoopbackBridge    |
| - ContentProvider     |   | - GoogleAuthManager       |   |   (HTTP console + RFC6455 |
|   (token-gated SQLite |   |   (CredentialMgr + OAuth) |   |   127.0.0.1 / tokened LAN)|
|   & cred handoff)     |   | - GoogleWorkspaceClient   |   | - Dual-Stream Relay       |
| - VoxNeuralTtsService |   |   (Tasks, Cal, Drive E2EE)|   |   (#hybrid-chat & chnls)  |
+-----------------------+   +---------------------------+   +---------------------------+
```

---

## 2. Core Platform Stack

| Layer | Technology / Baseline | Architectural Role |
| :--- | :--- | :--- |
| **UI & Navigation** | Jetpack Compose BOM `2024.09.00`, Material 3, Edge-to-Edge | Responsive 6-tab shell (`Compact` bottom bar vs. `Medium`/`Expanded` side rail) plus pop-out `ChatWindowActivity` |
| **AI & On-Device ML** | Firebase AI Logic (`firebase-ai`), `firebase-ai-ondevice` `16.0.0-beta03` | Hybrid `PREFER_IN_CLOUD` (`gemini-3.8-flash`) with automatic mid-stream/offline failover to `ONLY_ON_DEVICE` (Gemini Nano via AICore) and deterministic local assist |
| **Cloud Backend** | Firebase BOM `34.17.0` (Auth, Firestore named DB, App Check) | Owner-isolated bidirectional sync under `users/{uid}` and delegated Main-App Firebase project binding |
| **Identity & Workspace** | Jetpack Credential Manager (`1.5.0`), Play Services Auth (`21.3.0`), OkHttp (`4.10.0`) | Google Sign-In + incremental OAuth2 scopes for Tasks, Calendar Events, and Drive `appDataFolder` |
| **Local Storage** | Room `2.7.0` (SQLite `version = 2`), KSP `2.3.5`, DataStore `1.1.7` | Offline-first SQLite outbox (`channels`, `message_chunks`, `voice_pipeline`, `tasks`, `hybrid_messages`) and WAV/chunk disk cache |
| **Voice & Audio** | Android `TextToSpeech` + `SpeechRecognizer` + Custom `Canvas` | Locale-aware neural synthesis (`0.5x–2.0x` pitch/rate), hands-free commands, and composer dictation |
| **Security** | Android Keystore (`AES/GCM/NoPadding`), `PBKDF2WithHmacSHA256` | Per-device 256-bit DEK, 210,000-iteration multi-device passphrase sealing, and per-session chat encryption |

---

## 3. VoxBridge v1.3 Module Overview

### 3.1 UI & Adaptive Presentation Shell (`MainActivity`, `ChatWindowActivity`, `ui/screens/*`)
- **Primary Tabs (6 Destinations):**
  - `Live` (`LiveChatScreen`): Encrypted, GZIP-chunked multi-channel messaging with inline locale switching and one-tap TTS playback.
  - `Chat` (`ChatScreen` / `ChatViewModel` / `HybridChatSessionStore`): Shared application-scoped hybrid Gemini chat with streaming updates, turn-completion visual dazzler, one-tap `+ Task` export, hands-free mic composer, and per-session E2EE controls.
  - `Voice` (`VoiceStudioScreen`): Neural voice profile selector filtered by active locale, pitch/rate controls, missing voice-pack installer, and acoustic waveform visualizer.
  - `Tasks` (`TasksDashboard`): Live `@default` Google Tasks checklist synced with SQLite plus the native **Workspace Productivity** Compose Canvas chart.
  - `Stats` (`DashboardScreen`): Vault telemetry, compression savings, disk cache stats, and voice pipeline status.
  - `Bridge` (`MainBridgeScreen`): Main-App credential handoff status, pairing token management, Chrome/LAN WebSocket bridge controls, and E2EE passphrase sealing.
- **v1.3 User-Facing Enhancements:**
  1. **Hands-Free Chat Dictation (`ChatSpeechInputController`):** Toggleable single-shot mic or continuous hands-free auto-send mode in `ChatScreen` and `LiveChatScreen`. Enforces a **300ms post-TTS acoustic settle buffer** (`POST_TTS_SETTLE_BUFFER_MS`) after AI generation and TTS playback finish before re-arming, and auto-pauses when the user focuses the text field or switches tabs.
  2. **Native Compose Productivity Visualization (`WorkspaceProductivityCard`):** Renders a completion percentage donut ring and an interactive 7-day stacked activity bar chart directly on Jetpack Compose `Canvas` inside `TasksDashboard`. Explicitly guards zero-task division (`totalTasks == 0 -> completionRate = 0f`).
  3. **Real-Time Intelligence Mode Indicator (`LiveGeminiModeBadge` & `GeminiRouteDiagnosticsDialog`):** Persistent top-bar badge and chat header chip driven by `LocalGeminiRepository.status`, shifting live between **CLOUD GEMINI**, **ON-DEVICE NANO**, and **LOCAL ASSIST** on connectivity transitions, with a tap-to-inspect diagnostics modal.
  4. **Per-Session E2EE Toggle & Live Probe (`SessionE2eeVerificationDialog`):** Allows users to enable/disable AES-256-GCM session encryption and execute an in-place cryptographic round-trip probe displaying cipher spec, AndroidKeyStore hardware backing status, passphrase wrap status, and SHA-256 key fingerprint.

### 3.2 Hybrid AI Engine (`LocalGeminiRepository`, `GeminiSyncGateway`)
- **Hybrid Chat Routing (`LocalGeminiRepository`):**
  - Monitors live `ConnectivityManager` state via `AppServiceLocator.isOnline`.
  - Streams `gemini-3.8-flash` (`InferenceMode.PREFER_IN_CLOUD`) when online; cancels and seamlessly continues via `ONLY_ON_DEVICE` (Gemini Nano via `FirebaseAIOnDevice`) or localized offline phrasing (`LOCAL_OFFLINE_FALLBACK`) if connectivity drops offline or mid-stream, preserving partial cloud output.
- **Channel AI Tiers (`GeminiSyncGateway`):** Supports selectable execution tiers (`LOW_LATENCY`, `GENERAL`, `INTERACTIVE`, `HIGH_THINKING`, `OFFLINE_LOCAL`) with swappable API key slot support protected by `CryptoVaultManager`.

### 3.3 Voice & Speech Pipeline (`NeuralVoiceController`, `HandsFreeCommandEngine`, `SupportedLocaleCatalog`)
- **Voice Synthesis & Caching:** Manages `TextToSpeech` lifecycle, `synthesizeToFile` WAV caching into `DedicatedDiskCache`, live `UtteranceProgressListener` energy telemetry, and outbound companion TTS broadcasts.
- **Hands-Free Voice Commands:** Supports multilingual voice triggers (pitch/rate adjustments, channel switching, AI tier selection, task creation, Chrome bridge launch, Firestore sync) while coordinating exclusive microphone ownership with `ChatSpeechInputController`.

### 3.4 Security & Local Persistence (`CryptoVaultManager`, `ChunkCompressionPipeline`, `VoxDatabase`, `ChatHistoryRepository`)
- **Key Hierarchy:** Hardware-backed (with JVM software fallback for tests) 256-bit AES-GCM master key protects a device Data Encryption Key (DEK), swappable Gemini key, Main-App delegation config, and companion pairing token (`vxb_...`).
- **Multi-Device Sealing:** `wrapDekWithPassphrase()` derives a 256-bit wrapping key via **PBKDF2WithHmacSHA256 (210,000 iterations, 128-bit salt)** and seals the DEK into an envelope stored on `users/{uid}` for cross-device recovery.
- **Channel Chunking & Chat Envelope:**
  - `ChunkCompressionPipeline` GZIP-compresses channel messages, splits payloads, and encrypts each chunk via AES-256-GCM.
  - `ChatHistoryRepository` wraps E2EE hybrid chat turns in `VXB_E2EE_V1|<ivB64>|<cipherB64>` bound with `sessionId` AAD, capped at `<= 65,536` characters to satisfy `firestore.rules`.

---

## 4. Main-App Upgrade & Integration Contracts

Builders upgrading an original **Main Application** or **Companion TTS / Browser Client** to interoperate with VoxBridge v1.3 should implement the following five integration contracts.

### 4.1 Token-Guarded ContentProvider (`VoxBridgeContentProvider`)
- **Authority:** `com.aistudio.voxbridge.nqxrvk.provider` (`${applicationId}.provider`, `exported="true"`).
- **Authorization:** External UIDs must pass the device's `vxb_...` pairing token via query parameter `?token=<pairing_token>` (for `query`) or `extras` bundle key `"pairing_token"` / `arg` (for `call`).
- **Upgraded Host Capabilities:**
  - `call("inject_main_app_credentials")`: Push Firebase project config (`project_id`, `application_id`, `firebase_api_key`, `firestore_db_id`, `web_client_id`), delegated auth (`id_token`, `google_access_token`, `user_email`), and an optional `gemini_api_key` into VoxBridge's encrypted vault.
  - `call("get_bridge_status")`: Query readiness flags (`firebase_ready`, `workspace_oauth_ready`, `gemini_key_ready`, `project_id`).
  - `query(...)`: Read synchronized SQLite cursors at `/channels`, `/voice_pipeline`, `/chunks`, and `/bridge_status`.

### 4.2 Bidirectional Bound Messenger Service (`VoxVoiceSyncBoundService`)
- **Intent Action:** `com.aistudio.voxbridge.ACTION_BIND_VOICE_PIPELINE` (`exported="true"`).
- **Authorization:** Every `Message.data` bundle from an external package must include `"pairing_token"`. Replies return via `msg.replyTo` with `MSG_ACK_RESULT` (`202`).
- **Message Contract:**
  - `101` (`MSG_REGISTER_COMPANION_CLIENT`): Subscribe to receive real-time `201` (`MSG_VOICE_PIPELINE_BROADCAST`) utterance events and current voice telemetry.
  - `102` (`MSG_PUSH_MAIN_APP_CREDENTIALS`): Push Firebase/OAuth/Gemini credentials and immediately trigger dynamic `FirebaseApp` binding + delegated Google Sign-In.
  - `103` (`MSG_UPDATE_VOICE_PARAMS`): Synchronize `voice_id`, `pitch`, and `speech_rate`.
  - `104` (`MSG_SPEAK_AND_SYNC_TEXT`): Enqueue `text` onto `channel_id` for neural TTS playback, WAV caching, and pipeline tracking.
  - `105` (`MSG_ROTATE_GEMINI_KEY`): Hot-swap the vaulted `gemini_api_key` without restarting either app.

### 4.3 System TTS & Deep-Link Launch Contracts
- **Android TTS Engine (`VoxNeuralTtsService`):** Registered for `android.intent.action.TTS_SERVICE` (`BIND_TEXT_TO_SPEECH_SERVICE`), enabling the Main App or Android system to route speech through VoxBridge's pipeline.
- **Configuration Deep-Link (`MainActivity`):** Main App can launch VoxBridge's configuration screen via `com.aistudio.voxbridge.ACTION_CONFIGURE_BRIDGE`.

### 4.4 Firebase / Firestore & Google Workspace Sync Contracts
- **Named Database Binding (`MainAppFirebaseSyncBridge`):** Main Apps injecting custom Firebase options **must** provide a non-default named `firestore_db_id` alongside `project_id`, `application_id`, and `firebase_api_key`. App Check is initialized at Activity launch (`configureAppCheck(activity, intent)`).
- **Zero-Trust Firestore Schema (`users/{uid}`):**
  - Root `users/{uid}`: Holds PBKDF2-wrapped DEK envelope and voice sync metadata.
  - `voxbridge_channels/{channelId}` & nested `chunks/{chunkId}`: Stores GZIP + AES-256-GCM ciphertext (`<= 262,144` chars).
  - `voxbridge_tasks/{taskId}`: Synchronized task items with optional `googleTaskId` and `googleCalendarEventId`.
  - `hybrid_messages/{messageId}`: Bidirectional Hybrid Chat history enforcing strict key allowlisting and `text.size() <= 65536` (accommodating `VXB_E2EE_V1|...` envelopes or `[Encrypted Session]` fallback).
- **Delegated Google Workspace OAuth (`GoogleAuthManager` & `GoogleWorkspaceSyncClient`):**
  - Requires scopes: `tasks`, `calendar.events`, and `drive.appdata`.
  - Tasks sync bidirectionally using latest-timestamp conflict resolution (`> 1000ms` delta); scheduled tasks create/patch Google Calendar events; full encrypted SQLite + chunk snapshots back up to `voxbridge_e2ee_backup.json` inside Drive `appDataFolder`.

### 4.5 Chrome & LAN WebSocket Bridge (`ChromeLoopbackBridgeServer` & `VoxWebSocketBridgeService`)
- **Hosting & Security:** Managed by a `remoteMessaging` foreground service (`VoxWebSocketBridgeService`). Binds `127.0.0.1:8765` by default (zero-token local Chrome Custom Tab console) and optionally exposes `0.0.0.0:8765` for LAN browsers guarded by constant-time `?token=<pairing_token>` query verification (`HTTP 401` on mismatch).
- **Dual-Stream Protocol:**
  - Outbound frames (`bridge_ready`, `locale_sync`, `history_sync`, `hybrid_chat_message`, `channel_chunk`) segregate streams via `streamType` (`"hybrid"` on `#hybrid-chat` vs. `"channel"` on live channels).
  - **v1.3 E2EE Relay Handling:** Stored `VXB_E2EE_V1|...` envelopes are decrypted locally before broadcasting to authorized WebSocket clients, or masked as `[Encrypted Session]` when locked.
  - Inbound browser JSON frames (`{ streamType, channelId, text, speak }`) feed directly back into Hybrid Gemini Chat or E2EE channel storage and optional TTS playback.

---

## 5. Hardware & Multi-Form-Factor Optimization Matrix

| Requirement | Samsung Galaxy Note 20 5G (`SM-N981U`) | Lenovo Idea Tab Gen 2 |
| :--- | :--- | :--- |
| **Navigation Chrome** | Bottom `NavigationBar` for `< 600dp` width; single-hand reachability with `48dp` minimum touch targets | Left `NavigationRail` for `>= 600dp` width; expanded tablet density with `widthIn(max)` constraints |
| **Multi-Window & DeX** | `resizeableActivity="true"`, `adjustResize`, and `ChatWindowActivity` Pop-Up / Samsung DeX floating window (`420x680dp` default, `300x360dp` min) | Split-screen & Desktop Freeform windowing via `ChatWindowActivity` shared with `HybridChatSessionStore` |
| **System Insets** | Full `enableEdgeToEdge()` with `WindowInsets.safeDrawing` + `imePadding()` | Full `enableEdgeToEdge()` across landscape/portrait rotation without clipped composers or top badges |
| **AI & Hardware Resilience** | Automatic fallback from Cloud Gemini (`gemini-3.8-flash`) -> Gemini Nano (if AICore available) -> `LOCAL_OFFLINE_FALLBACK` without crashing | Identical zero-crash hybrid AI chain plus offline `SpeechRecognizer` (`EXTRA_PREFER_OFFLINE`) and local WAV TTS cache |
