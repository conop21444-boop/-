const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE = "alice_uid_1";
const BOB = "bob_uid_2";
const [host, portStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: { rules, host, port: parseInt(portStr, 10) },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("Unauthenticated users are denied all access", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  await assertFails(db.collection("users").doc(ALICE).get());
  await assertFails(db.collection("referralCodes").doc("SYD12345").get());
  await assertFails(db.collection("referralRedemptions").where("ownerId", "==", ALICE).get());
});

test("User can create free profile, cannot spoof pro_paid or read another user", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const bobDb = testEnv.authenticatedContext(BOB).firestore();
  const now = new Date(Date.now() - 1000);

  await assertSucceeds(aliceDb.collection("users").doc(ALICE).set({
    userId: ALICE,
    displayName: "Ali",
    email: "ali@example.com",
    referralCode: "SYD12345",
    planStatus: "free",
    createdAt: now,
    updatedAt: now,
  }));

  await assertFails(aliceDb.collection("users").doc(ALICE).update({
    planStatus: "pro_paid",
    updatedAt: new Date(Date.now() - 500),
  }));

  await assertFails(bobDb.collection("users").doc(ALICE).get());
});

test("Referral redemption blocks self-referral and duplicates, allows valid friend", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const bobDb = testEnv.authenticatedContext(BOB).firestore();
  const now = new Date(Date.now() - 1000);

  await assertSucceeds(aliceDb.collection("referralCodes").doc("SYD12345").set({
    ownerId: ALICE,
    createdAt: now,
  }));

  // No listing of referral codes allowed
  await assertFails(bobDb.collection("referralCodes").get());

  // Self-referral blocked
  await assertFails(aliceDb.collection("referralRedemptions").doc(ALICE).set({
    redeemerUid: ALICE,
    ownerId: ALICE,
    code: "SYD12345",
    createdAt: now,
  }));

  // Valid friend redemption succeeds
  await assertSucceeds(bobDb.collection("referralRedemptions").doc(BOB).set({
    redeemerUid: BOB,
    ownerId: ALICE,
    code: "SYD12345",
    createdAt: now,
  }));

  // Owner filtered query succeeds; unfiltered query fails
  await assertSucceeds(aliceDb.collection("referralRedemptions").where("ownerId", "==", ALICE).get());
  await assertFails(aliceDb.collection("referralRedemptions").get());
  await assertFails(bobDb.collection("referralRedemptions").where("ownerId", "==", ALICE).get());
});

test("User command history is strictly owner-isolated", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const bobDb = testEnv.authenticatedContext(BOB).firestore();
  const now = new Date(Date.now() - 1000);

  await assertSucceeds(aliceDb.collection("users").doc(ALICE).collection("commands").doc("cmd_1").set({
    command: "افتح يوتيوب",
    summary: "فتحت يوتيوب.",
    succeeded: true,
    usedAi: false,
    durationMs: 120,
    createdAt: now,
  }));

  await assertSucceeds(aliceDb.collection("users").doc(ALICE).collection("commands").get());
  await assertFails(bobDb.collection("users").doc(ALICE).collection("commands").get());
});
