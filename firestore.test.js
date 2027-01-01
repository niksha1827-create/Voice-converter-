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

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validGenerationPayload(userId, overrides = {}) {
  const ts = new Date(Date.now() - 5000);
  return {
    userId,
    title: "The Forgotten Lantern",
    scriptText: "Ek ghani kaali raat mein, ek rahasymayi kahaani shuru hui...",
    voiceId: "mysterious_rahasya",
    voiceName: "Rahasya",
    voiceStyle: "MYSTERIOUS",
    languageCode: "hi-IN",
    bgmTrackId: "mystery_shadow",
    bgmVolume: 0.28,
    durationMs: 14500,
    charCount: 62,
    mixedFileName: "gen_001_mix.wav",
    voiceFileName: "gen_001_voice.wav",
    favorite: false,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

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

test("Unauthenticated user cannot read or write generations", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const ref = unauthDb.collection("users").doc(ALICE_UID).collection("generations");
  await assertFails(ref.get());
  await assertFails(ref.doc("gen_1").set(validGenerationPayload(ALICE_UID)));
});

test("Owner can create, read, list, update allowed fields, and delete", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("generations");
  const docRef = col.doc("gen_1");

  await assertSucceeds(docRef.set(validGenerationPayload(ALICE_UID)));
  await assertSucceeds(docRef.get());
  await assertSucceeds(col.orderBy("createdAt", "desc").get());

  // Allowed partial updates
  await assertSucceeds(
    docRef.update({
      title: "Lantern in the Mist",
      favorite: true,
      bgmTrackId: "fantasy_realm",
      bgmVolume: 0.42,
      mixedFileName: "gen_1_remix.wav",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Disallowed: mutating scriptText on update
  await assertFails(
    docRef.update({
      scriptText: "Tampered script",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Disallowed: mutating createdAt
  await assertFails(
    docRef.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(docRef.delete());
});

test("Cross-user isolation blocks reading, listing, writing, and deleting", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("generations")
      .doc("bob_gen")
      .set(validGenerationPayload(BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobCol = aliceDb.collection("users").doc(BOB_UID).collection("generations");

  await assertFails(bobCol.get());
  await assertFails(bobCol.doc("bob_gen").get());
  await assertFails(bobCol.doc("bob_gen").update({ favorite: true, updatedAt: new Date(Date.now() - 1000) }));
  await assertFails(bobCol.doc("bob_gen").delete());
  await assertFails(bobCol.doc("alice_inject").set(validGenerationPayload(ALICE_UID)));
});

test("Schema validation rejects extra id field, oversized script, bad enum, future timestamp, and out-of-range volume", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("generations");

  // Extra @DocumentId 'id' field
  await assertFails(
    col.doc("gen_extra_id").set(validGenerationPayload(ALICE_UID, { id: "gen_extra_id" }))
  );

  // Script over 5000 chars
  await assertFails(
    col.doc("gen_huge").set(validGenerationPayload(ALICE_UID, { scriptText: "a".repeat(5001) }))
  );

  // Exact 5000 chars succeeds
  await assertSucceeds(
    col.doc("gen_5000").set(
      validGenerationPayload(ALICE_UID, {
        scriptText: "a".repeat(5000),
        charCount: 5000,
      })
    )
  );

  // Invalid voiceStyle enum
  await assertFails(
    col.doc("gen_bad_style").set(validGenerationPayload(ALICE_UID, { voiceStyle: "ROBOTIC" }))
  );

  // Future timestamp
  await assertFails(
    col.doc("gen_future").set(
      validGenerationPayload(ALICE_UID, { createdAt: new Date(Date.now() + 60000) })
    )
  );

  // BGM volume > 1
  await assertFails(
    col.doc("gen_loud").set(validGenerationPayload(ALICE_UID, { bgmVolume: 1.5 }))
  );

  // Spoofed userId
  await assertFails(
    col.doc("gen_spoof").set(validGenerationPayload(BOB_UID))
  );
});
