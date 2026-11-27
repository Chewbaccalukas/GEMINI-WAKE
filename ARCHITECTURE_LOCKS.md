# Gemi Wake Up — Multi-Model Architecture Locks

## 1. Tier-1 Hard Locks (NEVER VIOLATE WITHOUT UNLOCK TOKEN)
- **Identity Lock**: `applicationId = "com.aistudio.geminiwake.vztrkq"`, `namespace = "com.example"`, `app_name = "Gemi"`.
- **Room Schema Lock (`v29`)**: `com.example.data.db.AppDatabase` MUST remain strictly at `version = 29` with zero migrations added, zero schema changes, and zero column/field edits across all 20 `@Entity` tables (`chat_sessions`, `chat_messages`, `chat_cache_messages`, `wake_word_samples`, `wake_words`, `voice_command_history`, `adventure_game_states`, `adventure_quest_history`, `player_presence_cache`, `workspace_files`, `file_versions`, `chat_thread_messages`, `tasks_and_notes`, `sync_queue_operations`, `diagnostic_logs`, `adventure_asset_cache`, `adventure_world_deltas`, `project_studios`, `media_asset_queues`, `video_clipboard_snippets`).
- **Acoustic Settle Lock**: `WakeWordManager.POST_TTS_SETTLE_BUFFER_MS = 300L` MUST remain `300L`.
- **Play Console Hygiene**:
  - Zero `com.google.android.gms.permission.AD_ID` (must retain `tools:node="remove"`).
  - Zero broad storage permissions (`READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_*`).
  - `FileProvider` authority MUST remain `${applicationId}.fileprovider`.
  - All interactive Compose controls MUST enforce `>= 48.dp` minimum touch targets.
- **Shared Mic Coexistence**: Acquire `MicHardwareMutex.tryLock()` only in `AudioManager.MODE_NORMAL` when `SpeechRecognitionCoordinator` is idle; abort calibration if `isClientSilenced` or `> 50%` zero PCM samples.

## 2. Intent vs. Mechanism Rule (Multi-Model Auto-Reroute)
- Always separate the user's **GOAL** from any suggested **MECHANISM**.
- If a prompt suggests storing new state in Room or altering a Tier-1 Lock without an explicit `[KARA_UNLOCK: <LOCK_NAME>]` token:
  1. **Auto-Reroute**: Implement the goal cleanly via `DataStore` JSON (`gemi_device_profiles`) and/or Cloud Firestore (`users/{uid}/device_profiles/{hardwareKey}`) without halting, and note `"Rerouted to preserve Tier-1 lock"` at the top of the plan.
  2. **Halt Only When Impossible**: Request `[KARA_UNLOCK: <LOCK_NAME>]` ONLY if the user's goal is genuinely impossible without modifying the locked invariant.

## 3. Immutable Tripwire Test Rule
- Models MUST NEVER edit, weaken, or delete assertions in `app/src/test/java/com/example/ArchitectureInvariantsTest.kt` to force a passing test.
- Expected `versionCode` and `versionName` are read dynamically from `handoff_state.json`.
- If `ArchitectureInvariantsTest` fails, fix the offending production code or `firestore.rules` immediately.

## 4. Strict 4-Stage Fail-Fast & Post-Build Spec Gate
1. **Stage 1**: Implement code changes + update `handoff_state.json` `active_version` (do NOT write final `TECH_SPECS.md` yet).
2. **Stage 2 (Fail-Fast First)**: Run `gradle :app:testDebugUnitTest --tests "com.example.ArchitectureInvariantsTest" --max-workers=1` BEFORE any other test or build.
3. **Stage 3**: Run targeted unit/DSP tests (`--max-workers=1`), Firestore rules tests, and `compile_applet`.
4. **Stage 4 (Post-Build Last)**: Write `TECH_SPECS.md` and final `handoff_state.json` (`touched_files` + verified metrics) ONLY after Stages 2 and 3 pass 100% green.
