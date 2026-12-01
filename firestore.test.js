const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

function buildValidChatPayload(userId = ALICE_UID, now = new Date()) {
  return {
    userId,
    localChatId: 1,
    title: "Kotlin Assistant",
    wakeWord: "Hey Kotlin",
    systemInstruction: "You are a senior Kotlin engineer.",
    themeColorHex: "#38BDF8",
    iconName: "Sparkles",
    isDefaultWakeChat: true,
    isPersistent: true,
    createdAt: now,
    updatedAt: now,
  };
}

function buildValidMessagePayload(userId = ALICE_UID, now = new Date()) {
  return {
    userId,
    localChatId: 1,
    localMessageId: 10,
    sender: "user",
    content: "Explain coroutines and flows.",
    triggeredByWakeWord: true,
    messageTimestamp: 1700000000000,
    createdAt: now,
    updatedAt: now,
  };
}

function buildValidWakeWordPayload(userId = ALICE_UID, now = new Date()) {
  return {
    userId,
    localWakeWordId: 5,
    phrase: "Hey Kotlin",
    triggerType: "CHAT",
    chatId: 1,
    chatTitle: "Kotlin Assistant",
    isEnabled: true,
    sensitivity: 0.78,
    metadata: "Kotlin Assistant",
    createdAt: now,
    updatedAt: now,
  };
}

test("Unauthenticated user: cannot read or write chats, messages, or wake_words", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("chats").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("messages").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("wake_words").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1").set(buildValidChatPayload())
  );
});

test("Authenticated owner: can create, read, list, update, and delete their own chat, message, and wake_word", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const createdTime = new Date(Date.now() - 5000);
  const updatedTime = new Date(Date.now() - 1000);

  // 1. ChatSessionDoc lifecycle
  const chatRef = aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1");
  await assertSucceeds(chatRef.set(buildValidChatPayload(ALICE_UID, createdTime)));
  await assertSucceeds(chatRef.get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("chats").where("userId", "==", ALICE_UID).get()
  );
  await assertSucceeds(
    chatRef.update({
      title: "Updated Kotlin Chat",
      wakeWord: "Code Master",
      updatedAt: updatedTime,
    })
  );

  // 2. ChatMessageDoc lifecycle
  const msgRef = aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_10");
  await assertSucceeds(msgRef.set(buildValidMessagePayload(ALICE_UID, createdTime)));
  await assertSucceeds(msgRef.get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").where("userId", "==", ALICE_UID).get()
  );

  // 3. WakeWordDoc lifecycle
  const wakeRef = aliceDb.collection("users").doc(ALICE_UID).collection("wake_words").doc("wake_5");
  await assertSucceeds(wakeRef.set(buildValidWakeWordPayload(ALICE_UID, createdTime)));
  await assertSucceeds(wakeRef.get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("wake_words").where("userId", "==", ALICE_UID).get()
  );
  await assertSucceeds(
    wakeRef.update({
      phrase: "Captain Kotlin",
      sensitivity: 0.9,
      isEnabled: false,
      updatedAt: updatedTime,
    })
  );

  await assertSucceeds(wakeRef.delete());
  await assertSucceeds(msgRef.delete());
  await assertSucceeds(chatRef.delete());
});

test("Cross-user isolation: Bob cannot read, list, update, or delete Alice's documents", async () => {
  const createdTime = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    await adminDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1").set(buildValidChatPayload(ALICE_UID, createdTime));
    await adminDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_10").set(buildValidMessagePayload(ALICE_UID, createdTime));
    await adminDb.collection("users").doc(ALICE_UID).collection("wake_words").doc("wake_5").set(buildValidWakeWordPayload(ALICE_UID, createdTime));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("chats").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_10").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("wake_words").doc("wake_5").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("wake_words").doc("wake_5").delete());
});

test("Red Team Audit: rejects shadow fields, identity spoofing, and immutable field tampering", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const createdTime = new Date(Date.now() - 5000);

  // 1. Shadow field injection on create
  const chatRef = aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_shadow");
  await assertFails(
    chatRef.set({
      ...buildValidChatPayload(ALICE_UID, createdTime),
      isAdmin: true,
    })
  );

  // 2. Identity spoofing (setting userId to BOB_UID inside Alice's path)
  await assertFails(
    chatRef.set({
      ...buildValidChatPayload(BOB_UID, createdTime),
    })
  );

  // 3. Immutable createdAt tampering on update
  const validRef = aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_valid");
  await assertSucceeds(validRef.set(buildValidChatPayload(ALICE_UID, createdTime)));
  await assertFails(
    validRef.update({
      createdAt: new Date(),
      updatedAt: new Date(),
    })
  );
});

function buildValidSyncedThreadPayload(authorUid = ALICE_UID, threadId = "multi_gemini_sync", now = new Date()) {
  return {
    threadId,
    authorUid,
    lastMessageId: "msg_1_42",
    channel: "#multi-gemini-sync",
    role: "user",
    content: "Sync Note 20 5G workspace metrics.",
    updatedAt: now,
  };
}

test("Nexus SyncedThreadDoc: enforces owner isolation on /users/{uid}/threads and authenticated schema on note20_5g_user fallback", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 1000);

  // 1. Unauthenticated access denied on both owner path and fallback path
  await assertFails(
    unauthDb.collection("users").doc("note20_5g_user").collection("threads").doc("multi_gemini_sync")
      .set(buildValidSyncedThreadPayload(ALICE_UID, "multi_gemini_sync", now))
  );
  await assertFails(
    unauthDb.collection("users").doc("note20_5g_user").collection("threads").doc("multi_gemini_sync").get()
  );

  // 2. Owner thread lifecycle + cross-user isolation
  const aliceThreadRef = aliceDb.collection("users").doc(ALICE_UID).collection("threads").doc("multi_gemini_sync");
  await assertSucceeds(aliceThreadRef.set(buildValidSyncedThreadPayload(ALICE_UID, "multi_gemini_sync", now)));
  await assertSucceeds(aliceThreadRef.get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("threads").doc("multi_gemini_sync").get());

  // 3. Authenticated Note 20 fallback path succeeds with matching authorUid, rejects spoofed authorUid or delete
  const fallbackAliceRef = aliceDb.collection("users").doc("note20_5g_user").collection("threads").doc("multi_gemini_sync");
  await assertSucceeds(fallbackAliceRef.set(buildValidSyncedThreadPayload(ALICE_UID, "multi_gemini_sync", now)));
  await assertSucceeds(fallbackAliceRef.get());
  await assertFails(
    fallbackAliceRef.set(buildValidSyncedThreadPayload(BOB_UID, "multi_gemini_sync", now))
  );
  await assertFails(fallbackAliceRef.delete());
});

test("3D Adventure World Deltas & Co-Op Party Realms: enforces solo owner isolation and memberUids access control", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const outsiderDb = testEnv.authenticatedContext("mallory_999").firestore();
  const now = new Date(Date.now() - 1000);

  const soloDeltaPayload = {
    deltaId: "delta_solo_1",
    userId: ALICE_UID,
    chatId: 1,
    authorUid: ALICE_UID,
    deltaType: "TERRAIN_SCULPT",
    x: 4.5,
    y: 1.8,
    z: -3.2,
    biomeSeed: 20260520,
    payloadJson: "{\"cellX\":2,\"cellZ\":-2,\"heightDelta\":1.5}",
    createdAt: now,
    updatedAt: now,
  };

  // 1. Solo world_deltas: Alice succeeds, Bob & unauthenticated rejected
  const aliceSoloRef = aliceDb
    .collection("users").doc(ALICE_UID)
    .collection("chats").doc("chat_1")
    .collection("world_deltas").doc("delta_solo_1");
  await assertSucceeds(aliceSoloRef.set(soloDeltaPayload));
  await assertSucceeds(aliceSoloRef.get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1").collection("world_deltas").doc("delta_solo_1").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1").collection("world_deltas").doc("delta_solo_1").get()
  );

  // 2. Shared Co-Op Party Realm: Alice creates realm, Bob joins with realm code, both sync deltas; Mallory blocked
  const realmId = "realm_astral_01";
  await assertSucceeds(
    aliceDb.collection("adventure_realms").doc(realmId).set({
      realmId,
      hostUid: ALICE_UID,
      title: "Co-Op Realm Astral 01",
      biomeSeed: 20260520,
      memberUids: [ALICE_UID],
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob joins by appending only his own UID
  await assertSucceeds(
    bobDb.collection("adventure_realms").doc(realmId).update({
      memberUids: [ALICE_UID, BOB_UID],
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Bob publishes a co-op bridge placement delta
  const bobRealmDeltaRef = bobDb
    .collection("adventure_realms").doc(realmId)
    .collection("world_deltas").doc("delta_coop_bridge_1");
  await assertSucceeds(
    bobRealmDeltaRef.set({
      deltaId: "delta_coop_bridge_1",
      realmId,
      chatId: 1,
      authorUid: BOB_UID,
      memberUids: [ALICE_UID, BOB_UID],
      deltaType: "PLACE_OBJECT",
      x: 2.0,
      y: 1.5,
      z: -4.0,
      biomeSeed: 20260520,
      payloadJson: "{\"archetype\":\"BRIDGE\"}",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Alice (party member) can read & query co-op deltas
  await assertSucceeds(
    aliceDb.collection("adventure_realms").doc(realmId).collection("world_deltas")
      .where("memberUids", "array-contains", ALICE_UID).get()
  );

  // Mallory (non-member) cannot read Bob's realm delta or spoof authorUid
  await assertFails(
    outsiderDb.collection("adventure_realms").doc(realmId).collection("world_deltas").doc("delta_coop_bridge_1").get()
  );
  await assertFails(
    outsiderDb.collection("adventure_realms").doc(realmId).collection("world_deltas").doc("delta_spoof").set({
      deltaId: "delta_spoof",
      realmId,
      chatId: 1,
      authorUid: ALICE_UID,
      memberUids: [ALICE_UID, "mallory_999"],
      deltaType: "CLAIM_LOOT",
      x: 0,
      y: 0,
      z: 0,
      biomeSeed: 1,
      payloadJson: "{}",
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("VoxBridge v1.3: enforces owner-only CRUD and schema limits on VXB_E2EE_V1 messages, voxbridge_vault, voxbridge_channels, and chunks", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const createdTime = new Date(Date.now() - 4000);
  const updatedTime = new Date(Date.now() - 500);

  // 1. 65,536-char VXB_E2EE_V1 envelope succeeds on ChatMessageDoc; >65,536 rejected
  const maxEnvelope = "VXB_E2EE_V1|aXYxMjM0NTY3ODkw|" + "A".repeat(65536 - 29);
  const msgE2eeRef = aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_e2ee_99");
  await assertSucceeds(
    msgE2eeRef.set({
      ...buildValidMessagePayload(ALICE_UID, createdTime),
      localMessageId: 99,
      content: maxEnvelope,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_e2ee_oversized").set({
      ...buildValidMessagePayload(ALICE_UID, createdTime),
      localMessageId: 100,
      content: maxEnvelope + "X",
    })
  );

  // 2. VoxBridgeVaultDoc lifecycle + cross-user / unauth / shadow-field denial
  const vaultRef = aliceDb.collection("users").doc(ALICE_UID).collection("voxbridge_vault").doc("master_dek_wrap");
  const validVault = {
    userId: ALICE_UID,
    docId: "master_dek_wrap",
    saltB64: "c2FsdDEyMzQ1Njc4OTA=",
    ivB64: "aXYxMjM0NTY3ODkw",
    wrappedDekB64: "d3JhcHBlZERlazI1NkJpdA==",
    dekFingerprintHex: "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
    iterations: 210000,
    chatId: 0,
    createdAt: createdTime,
    updatedAt: createdTime,
  };
  await assertSucceeds(vaultRef.set(validVault));
  await assertSucceeds(vaultRef.get());
  await assertSucceeds(vaultRef.update({ updatedAt: updatedTime, iterations: 210000 }));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("voxbridge_vault").doc("master_dek_wrap").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("voxbridge_vault").doc("master_dek_wrap").get());
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("voxbridge_vault").doc("shadow_vault").set({
      ...validVault,
      docId: "shadow_vault",
      extraShadowKey: true,
    })
  );

  // 3. VoxBridgeChannelDoc + VoxBridgeChunkDoc lifecycle
  const channelId = "chan_en_us_01";
  const channelRef = aliceDb.collection("users").doc(ALICE_UID).collection("voxbridge_channels").doc(channelId);
  await assertSucceeds(
    channelRef.set({
      userId: ALICE_UID,
      channelId,
      title: "Primary Ops Channel",
      languageTag: "en-US",
      pitch: 1.05,
      speechRate: 1.15,
      isEncrypted: true,
      chunkCount: 1,
      createdAt: createdTime,
      updatedAt: createdTime,
    })
  );
  await assertSucceeds(channelRef.update({ speechRate: 1.25, updatedAt: updatedTime }));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("voxbridge_channels").doc(channelId).get());

  const chunkId = "chunk_0001";
  const chunkRef = channelRef.collection("chunks").doc(chunkId);
  await assertSucceeds(
    chunkRef.set({
      userId: ALICE_UID,
      channelId,
      chunkId,
      sequenceIndex: 0,
      ivB64: "Y2h1bmtJdjEyMzQ1Ng==",
      compressedCipherB64: "H4sIAAAAAAAA_encrypted_gzip_payload==",
      rawByteCount: 1024,
      compressedByteCount: 412,
      languageTag: "en-US",
      createdAt: createdTime,
      updatedAt: createdTime,
    })
  );
  await assertSucceeds(chunkRef.get());
  await assertSucceeds(channelRef.collection("chunks").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("voxbridge_channels").doc(channelId).collection("chunks").doc(chunkId).get()
  );
  await assertSucceeds(chunkRef.delete());
  await assertSucceeds(channelRef.delete());
  await assertSucceeds(vaultRef.delete());
});

test("VoicePackSyncStateDoc: enforces owner isolation, sync_state docId, and metadata schema", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  const syncRef = aliceDb.collection("users").doc(ALICE_UID).collection("voice_packs").doc("sync_state");
  const validPayload = {
    userId: ALICE_UID,
    downloadedPackIds: ["en-us-x-iom-local", "en-gb-x-gba-local"],
    activeVoicePersona: "en-us-x-iom-local",
    regionalLanguageTag: "en-US",
    originatingDeviceLabel: "Galaxy Note 20 5G",
    updatedAtMs: 1700000005000,
    updatedAt: now,
  };

  await assertSucceeds(syncRef.set(validPayload, { merge: true }));
  await assertSucceeds(syncRef.get());
  await assertSucceeds(
    syncRef.set({ ...validPayload, originatingDeviceLabel: "Lenovo IdeaTab Gen 2", updatedAtMs: 1700000010000 }, { merge: true })
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("voice_packs").doc("sync_state").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("voice_packs").doc("sync_state").get());
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("voice_packs").doc("invalid_doc").set(validPayload)
  );
  await assertSucceeds(syncRef.delete());
});

function buildValidDeviceProfilePayload(userId = ALICE_UID, hardwareKey = "SAMSUNG_SM_N981U", now = new Date(Date.now() - 1000)) {
  return {
    userId,
    hardwareKey,
    profileSchemaVersion: 1,
    profileRevision: 3,
    lkgEpochMs: 1700000100000,
    autonomousTuningEnabled: true,
    usagePosture: "HANDHELD_COMPACT",
    primaryInputMode: "VOICE_AND_SPEN",
    roomAcousticsIntent: "QUIET_HOME_OFFICE",
    rmsNoiseGateDb: -42.5,
    silenceThresholdMs: 3500,
    wakeSensitivityThreshold: 0.62,
    passiveListeningEnabled: true,
    preferBuiltInMic: true,
    enableLandscapeTwoPane: false,
    enableSPenQuickActions: true,
    floatingPillNormX: 0.5,
    floatingPillNormY: 0.25,
    overlayScaleFactor: 1.0,
    activeAcousticSlot: "AUTO_QUIET",
    silentAutoSwapEnabled: true,
    quietSlotConfidence: 0.85,
    noisySlotConfidence: 0.80,
    blacklistedDeltaHashes: ["delta_a1b2c3"],
    updatedAtMs: 1700000100000,
    updatedAt: now,
  };
}

test("DeviceProfileDoc v58.1: enforces owner isolation, 1:1 Kotlin key parity, >=1500ms silence floor, acoustic slot/confidence bounds, and shadow-field rejection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const createdTime = new Date(Date.now() - 2000);
  const updatedTime = new Date(Date.now() - 500);

  const note20Ref = aliceDb.collection("users").doc(ALICE_UID).collection("device_profiles").doc("SAMSUNG_SM_N981U");
  const lenovoRef = aliceDb.collection("users").doc(ALICE_UID).collection("device_profiles").doc("LENOVO_TB336FU");

  // 1. Owner create, get, list, full .set() update, and partial .update() succeed
  await assertSucceeds(note20Ref.set(buildValidDeviceProfilePayload(ALICE_UID, "SAMSUNG_SM_N981U", createdTime)));
  await assertSucceeds(lenovoRef.set({
    ...buildValidDeviceProfilePayload(ALICE_UID, "LENOVO_TB336FU", createdTime),
    enableLandscapeTwoPane: true,
    enableSPenQuickActions: false,
    activeAcousticSlot: "AUTO_NOISY",
  }));
  await assertSucceeds(note20Ref.get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("device_profiles").get());

  // Partial update and full idempotent set with monotonic lkgEpochMs + acoustic slot summary health
  await assertSucceeds(
    note20Ref.update({
      profileRevision: 4,
      lkgEpochMs: 1700000200000,
      rmsNoiseGateDb: -39.0,
      silenceThresholdMs: 3200,
      activeAcousticSlot: "DEVELOPER",
      quietSlotConfidence: 0.90,
      noisySlotConfidence: 0.88,
      updatedAtMs: 1700000200000,
      updatedAt: updatedTime,
    })
  );
  await assertSucceeds(
    note20Ref.set({
      ...buildValidDeviceProfilePayload(ALICE_UID, "SAMSUNG_SM_N981U", updatedTime),
      profileRevision: 5,
      lkgEpochMs: 1700000300000,
      silenceThresholdMs: 0, // 0 = manual send / off is valid
    })
  );

  // 2. Cross-user & unauthenticated reads/writes rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("device_profiles").doc("SAMSUNG_SM_N981U").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("device_profiles").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("device_profiles").doc("SAMSUNG_SM_N981U").get());

  // 3. Positive silenceThresholdMs below 1500ms floor (e.g. 900ms) or invalid acoustic slot/confidence rejected
  await assertFails(
    note20Ref.update({
      silenceThresholdMs: 900,
      updatedAt: updatedTime,
    })
  );
  await assertFails(
    note20Ref.update({
      activeAcousticSlot: "INVALID_SLOT",
      updatedAt: updatedTime,
    })
  );
  await assertFails(
    note20Ref.update({
      quietSlotConfidence: 1.5,
      updatedAt: updatedTime,
    })
  );

  // 4. Shadow field injection & unknown hardwareKey rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("device_profiles").doc("GENERAL_ANDROID").set({
      ...buildValidDeviceProfilePayload(ALICE_UID, "GENERAL_ANDROID", createdTime),
      shadowAdminFlag: true,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("device_profiles").doc("UNKNOWN_PHONE").set(
      buildValidDeviceProfilePayload(ALICE_UID, "UNKNOWN_PHONE", createdTime)
    )
  );

  // 5. Future tampered timestamp rejected
  await assertFails(
    note20Ref.update({
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  await assertSucceeds(lenovoRef.delete());
  await assertSucceeds(note20Ref.delete());
});

function buildValidKeywordRulePayload(
  userId = ALICE_UID,
  ruleId = "preset_open_settings",
  createdTime = new Date(Date.now() - 2000),
  updatedTime = new Date(Date.now() - 1000)
) {
  return {
    ruleId,
    userId,
    keyword: "open settings",
    aliases: ["app settings", "preferences"],
    matchMode: "WHOLE_WORD",
    targetType: "APP_FUNCTION",
    targetChatId: 0,
    targetChatTitle: "",
    targetTurnId: 0,
    functionType: "OPEN_SETTINGS",
    starterPrompt: "",
    requiresConfirmation: false,
    isEnabled: true,
    hitCount: 3,
    lastTriggeredAtMs: 1700000100000,
    createdAtMs: 1700000000000,
    updatedAtMs: 1700000100000,
    isDeleted: false,
    createdAt: createdTime,
    updatedAt: updatedTime,
  };
}

test("KeywordDictionaryRuleDoc: enforces owner isolation, enum checks, immutable ownership/createdAt, shadow-field rejection, and tombstone updates", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const createdTime = new Date(Date.now() - 3000);
  const updatedTime = new Date(Date.now() - 500);

  const ruleRef = aliceDb.collection("users").doc(ALICE_UID).collection("keyword_dictionary").doc("preset_open_settings");

  // 1. Owner create, get, list, update (incl. tombstone isDeleted)
  await assertSucceeds(ruleRef.set(buildValidKeywordRulePayload(ALICE_UID, "preset_open_settings", createdTime, updatedTime)));
  await assertSucceeds(ruleRef.get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("keyword_dictionary").get());

  await assertSucceeds(
    ruleRef.update({
      keyword: "launch settings",
      hitCount: 4,
      isDeleted: true,
      updatedAtMs: 1700000200000,
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // 2. Cross-user & unauthenticated access denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("keyword_dictionary").doc("preset_open_settings").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("keyword_dictionary").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("keyword_dictionary").doc("preset_open_settings").get());

  // 3. Invalid enum & immutable createdAt/userId & shadow field denied
  await assertFails(
    ruleRef.update({
      matchMode: "REGEX_WILDCARD",
      updatedAt: new Date(Date.now() - 50),
    })
  );
  await assertFails(
    ruleRef.update({
      createdAtMs: 1700000000999,
      updatedAt: new Date(Date.now() - 50),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("keyword_dictionary").doc("shadow_rule").set({
      ...buildValidKeywordRulePayload(ALICE_UID, "shadow_rule", createdTime, updatedTime),
      isAdmin: true,
    })
  );

  await assertSucceeds(ruleRef.delete());
});

function buildValidVoiceSessionSnapshotPayload(
  userId = ALICE_UID,
  hardwareKey = "SAMSUNG_SM_N981U",
  updatedTime = new Date(Date.now() - 1000)
) {
  return {
    userId,
    hardwareKey,
    deviceLabel: "Samsung Galaxy Note 20 5G",
    voiceSessionState: "IDLE",
    voiceActivityState: "IDLE",
    recoveryPhase: "HEALTHY",
    totalAutoResets: 1,
    activeWakeTargetChatId: 42,
    activeWakePhrase: "Hey Gemi",
    activeAcousticSlot: "AUTO_QUIET",
    batteryPercent: 88,
    charging: true,
    capturedAtMs: 1730000000000,
    updatedAt: updatedTime,
  };
}

test("VoiceSessionSnapshotDoc: enforces owner isolation, hardwareKey/enum validation, shadow-field & future timestamp rejection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const updatedTime = new Date(Date.now() - 1500);

  const noteRef = aliceDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("SAMSUNG_SM_N981U");
  const tabRef = aliceDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("LENOVO_TB336FU");

  // 1. Owner create, get, list, and update for both Note 20 5G and IdeaTab Gen 2
  await assertSucceeds(noteRef.set(buildValidVoiceSessionSnapshotPayload(ALICE_UID, "SAMSUNG_SM_N981U", updatedTime)));
  await assertSucceeds(tabRef.set({
    ...buildValidVoiceSessionSnapshotPayload(ALICE_UID, "LENOVO_TB336FU", updatedTime),
    deviceLabel: "Lenovo IdeaTab Gen 2",
    voiceSessionState: "LISTENING",
    voiceActivityState: "LISTENING",
    activeAcousticSlot: "AUTO_NOISY",
  }));
  await assertSucceeds(noteRef.get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").get());

  await assertSucceeds(
    noteRef.update({
      voiceSessionState: "PROCESSING_TTS",
      voiceActivityState: "PROCESSING",
      recoveryPhase: "SETTLED_IDLE",
      batteryPercent: 95,
      charging: true,
      capturedAtMs: 1730000050000,
      updatedAt: new Date(Date.now() - 250),
    })
  );

  // 2. Unauthenticated & cross-user isolation
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("SAMSUNG_SM_N981U").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("SAMSUNG_SM_N981U").set(buildValidVoiceSessionSnapshotPayload()));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("SAMSUNG_SM_N981U").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("SAMSUNG_SM_N981U").delete());

  // 3. Invalid hardwareKey, invalid enum, shadow field, spoofed userId, and future timestamp rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("UNKNOWN_DEVICE").set(
      buildValidVoiceSessionSnapshotPayload(ALICE_UID, "UNKNOWN_DEVICE", updatedTime)
    )
  );
  await assertFails(
    noteRef.update({
      voiceSessionState: "SPEAKING_INVALID",
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("GENERAL_ANDROID").set({
      ...buildValidVoiceSessionSnapshotPayload(ALICE_UID, "GENERAL_ANDROID", updatedTime),
      isAdmin: true,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("voice_session_snapshots").doc("GENERAL_ANDROID").set(
      buildValidVoiceSessionSnapshotPayload(BOB_UID, "GENERAL_ANDROID", updatedTime)
    )
  );
  await assertFails(
    noteRef.update({
      batteryPercent: 100,
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  await assertSucceeds(noteRef.delete());
  await assertSucceeds(tabRef.delete());
});

function buildValidHandoffPayload(
  userId = ALICE_UID,
  hardwareKey = "SAMSUNG_SM_N981U",
  updatedTime = new Date(Date.now() - 1000)
) {
  return {
    userId,
    hardwareKey,
    deviceLabel: "Samsung Galaxy Note 20 5G",
    activeChatId: 42,
    activeChatTitle: "Workbench Architecture",
    scrollMessageIndex: 14,
    activeAcousticSlot: "AUTO_QUIET",
    encryptedDraftB64: "ZGVjcnlwdGVkRHJhZnRDaXBoZXJUZXh0",
    draftIvB64: "YWVzR2NtSXYxMkI=",
    stagedChipCount: 2,
    capturedAtMs: 1730000100000,
    updatedAt: updatedTime,
  };
}

function buildValidClipboardPayload(
  userId = ALICE_UID,
  clipId = "clip_note20_01",
  createdTime = new Date(Date.now() - 2000),
  updatedTime = new Date(Date.now() - 1000)
) {
  return {
    userId,
    clipId,
    sourceHardwareKey: "SAMSUNG_SM_N981U",
    clipKind: "STAGED_CHIP",
    previewLabel: "Staged Snippet • 184 chars",
    ivB64: "Y2xpcEl2MTJCeXRl",
    cipherB64: "ZW5jcnlwdGVkQ2xpcGJvYXJkUGF5bG9hZEI2NA==",
    createdAtMs: 1730000090000,
    createdAt: createdTime,
    updatedAt: updatedTime,
  };
}

test("HandoffSessionDoc & E2eeClipboardDoc: enforces Note 20 5G <-> IdeaTab Gen 2 owner CRUD, query parity, immutable fields, and Red Team rejections", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const createdTime = new Date(Date.now() - 2500);
  const updatedTime = new Date(Date.now() - 1000);

  // 1. HandoffSessionDoc lifecycle (Note 20 5G + Lenovo IdeaTab Gen 2)
  const noteHandoffRef = aliceDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").doc("SAMSUNG_SM_N981U");
  const tabHandoffRef = aliceDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").doc("LENOVO_TB336FU");

  await assertSucceeds(noteHandoffRef.set(buildValidHandoffPayload(ALICE_UID, "SAMSUNG_SM_N981U", updatedTime)));
  await assertSucceeds(tabHandoffRef.set({
    ...buildValidHandoffPayload(ALICE_UID, "LENOVO_TB336FU", updatedTime),
    deviceLabel: "Lenovo IdeaTab Gen 2",
    activeAcousticSlot: "AUTO_NOISY",
    encryptedDraftB64: "",
    draftIvB64: "",
    stagedChipCount: 0,
  }));
  await assertSucceeds(noteHandoffRef.get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").orderBy("updatedAt", "desc").get()
  );
  await assertSucceeds(
    noteHandoffRef.update({
      scrollMessageIndex: 18,
      stagedChipCount: 3,
      capturedAtMs: 1730000120000,
      updatedAt: new Date(Date.now() - 300),
    })
  );

  // Cross-user, unauthenticated, shadow field, invalid hardwareKey, future timestamp rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").doc("SAMSUNG_SM_N981U").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").doc("SAMSUNG_SM_N981U").get());
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").doc("GENERAL_ANDROID").set({
      ...buildValidHandoffPayload(ALICE_UID, "GENERAL_ANDROID", updatedTime),
      isAdmin: true,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("handoff_sessions").doc("ROGUE_HW").set(
      buildValidHandoffPayload(ALICE_UID, "ROGUE_HW", updatedTime)
    )
  );
  await assertFails(
    noteHandoffRef.update({
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // 2. E2eeClipboardDoc lifecycle
  const clipRef = aliceDb.collection("users").doc(ALICE_UID).collection("e2ee_clipboard").doc("clip_note20_01");
  await assertSucceeds(clipRef.set(buildValidClipboardPayload(ALICE_UID, "clip_note20_01", createdTime, updatedTime)));
  await assertSucceeds(clipRef.get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("e2ee_clipboard").orderBy("createdAtMs", "desc").limit(25).get()
  );
  await assertSucceeds(
    clipRef.update({
      previewLabel: "Pinned Code • 184 chars",
      clipKind: "CODE_SNIPPET",
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Reject immutable createdAt/createdAtMs mutation, shadow keys, invalid enum, cross-user & unauth access
  await assertFails(
    clipRef.update({
      createdAtMs: 999999,
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    clipRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    clipRef.update({
      clipKind: "EXECUTABLE_BIN",
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("e2ee_clipboard").doc("clip_shadow").set({
      ...buildValidClipboardPayload(ALICE_UID, "clip_shadow", createdTime, updatedTime),
      id: "clip_shadow",
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("e2ee_clipboard").doc("clip_note20_01").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("e2ee_clipboard").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("e2ee_clipboard").doc("clip_note20_01").get());

  await assertSucceeds(clipRef.delete());
  await assertSucceeds(tabHandoffRef.delete());
  await assertSucceeds(noteHandoffRef.delete());
});





