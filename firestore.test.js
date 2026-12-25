import { describe, it, before, after, beforeEach } from 'node:test';
import fs from 'node:fs';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails,
} = require('@firebase/rules-unit-testing');

const PROJECT_ID = 'demo-no-project';
const DATABASE_ID = 'ai-studio-android-14-e35f2b26-0800-4ce8-b1f5-732aa8ccc3fc';

let testEnv;

function validProfile(uid) {
  const now = new Date(Date.now() - 5000);
  return {
    userId: uid,
    displayName: 'Operator Zuhri',
    lastSyncMs: Date.now() - 5000,
    createdAt: now,
    updatedAt: now,
  };
}

function validSignal(uid, overrides = {}) {
  const now = new Date(Date.now() - 5000);
  return {
    userId: uid,
    idempotencyKey: 'SIG-20261224-A-BUY',
    timestampMs: 1735000000000,
    playbookCode: 'A',
    direction: 'BUY',
    status: 'ACTIVE',
    entryPrice: 2650.5,
    stopLoss: 2642.0,
    tp1Price: 2665.0,
    tp2Price: 2678.0,
    netRr: 1.71,
    suggestedLots: 0.06,
    rationale: 'HTF bullish pullback VWAP + konfluensi 4/10 mesin.',
    regime: 'TREND_CLEAN',
    session: 'LONDON_KILLZONE',
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validSettings(uid, overrides = {}) {
  const now = new Date(Date.now() - 5000);
  return {
    userId: uid,
    equityUsd: 1000.0,
    baseRiskPct: 0.5,
    brokerPreset: 'ECN_RAW',
    commissionRtPerLot: 7.0,
    slippageBufferUsd: 0.2,
    brokerSpreadOffsetUsd: 0.0,
    brokerPriceOffsetUsd: 0.0,
    minConfluenceAlerts: 3,
    minStopFloorPct: 0.27,
    swapFree: true,
    dailySwapUsdPerOz: 0.0,
    blockNyOpenWhipsaw: true,
    onlyPrimeSessionsAlert: false,
    pollingIntervalSec: 3,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validInsight(uid, overrides = {}) {
  const now = new Date(Date.now() - 5000);
  return {
    userId: uid,
    kind: 'JOURNAL_REVIEW',
    title: 'Evaluasi Jurnal 30H',
    body: 'Profit Factor sehat. Pertahankan disiplin SL & BE +1.0R.',
    groundingStamp: 'BUKTI JURNAL · 30H · 12 trade',
    modelUsed: 'gemini-4-hydrogen',
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

describe('Zuhri XAU V3 Firestore Rules', () => {
  before(async () => {
    const [host, portStr] = (process.env.FIRESTORE_EMULATOR_HOST || '127.0.0.1:8085').split(':');
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        host,
        port: Number(portStr),
        rules: fs.readFileSync('firestore.rules', 'utf8'),
      },
    });
  });

  after(async () => {
    if (testEnv) await testEnv.cleanup();
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
  });

  it('denies unauthenticated access to all user paths', async () => {
    const unauth = testEnv.unauthenticatedContext().firestore();
    await assertFails(unauth.doc('users/alice').get());
    await assertFails(unauth.doc('users/alice').set(validProfile('alice')));
    await assertFails(unauth.collection('users/alice/signals').get());
    await assertFails(unauth.doc('users/alice/settings/engine').get());
    await assertFails(unauth.collection('users/alice/ai_insights').get());
  });

  it('denies cross-user reads and writes', async () => {
    const alice = testEnv.authenticatedContext('alice').firestore();
    const bob = testEnv.authenticatedContext('bob').firestore();
    await assertSucceeds(alice.doc('users/alice').set(validProfile('alice')));
    await assertSucceeds(alice.doc('users/alice/signals/sig_1').set(validSignal('alice')));

    await assertFails(bob.doc('users/alice').get());
    await assertFails(bob.doc('users/alice/signals/sig_1').get());
    await assertFails(bob.collection('users/alice/signals').get());
    await assertFails(bob.doc('users/alice/signals/sig_2').set(validSignal('alice')));
    await assertFails(bob.doc('users/alice/signals/sig_1').delete());
  });

  it('allows owner profile create, partial update, and rejects immutable mutation or listing', async () => {
    const alice = testEnv.authenticatedContext('alice').firestore();
    await assertSucceeds(alice.doc('users/alice').set(validProfile('alice')));
    await assertSucceeds(alice.doc('users/alice').get());
    await assertFails(alice.collection('users').get());

    const later = new Date(Date.now() - 1000);
    await assertSucceeds(alice.doc('users/alice').update({
      displayName: 'Operator Pro',
      lastSyncMs: Date.now() - 1000,
      updatedAt: later,
    }));

    // Immutable createdAt mutation rejected
    await assertFails(alice.doc('users/alice').update({
      createdAt: new Date(Date.now() - 60000),
      updatedAt: later,
    }));
  });

  it('allows owner signal CRUD, partial update, list query, and rejects invalid payloads', async () => {
    const alice = testEnv.authenticatedContext('alice').firestore();
    await assertSucceeds(alice.doc('users/alice/signals/sig_1').set(validSignal('alice')));
    await assertSucceeds(alice.doc('users/alice/signals/sig_2').set(validSignal('alice', {
      idempotencyKey: 'SIG-2',
      direction: 'SELL',
      playbookCode: 'B',
      realizedR: 1.5,
      status: 'WIN',
    })));
    await assertSucceeds(alice.collection('users/alice/signals').get());

    // Valid partial update
    await assertSucceeds(alice.doc('users/alice/signals/sig_1').update({
      status: 'WIN',
      realizedR: 1.71,
      updatedAt: new Date(Date.now() - 1000),
    }));

    // Reject extra ghost field
    await assertFails(alice.doc('users/alice/signals/sig_ghost').set(validSignal('alice', {
      id: 'sig_ghost',
    })));

    // Reject future timestamp
    await assertFails(alice.doc('users/alice/signals/sig_future').set(validSignal('alice', {
      createdAt: new Date(Date.now() + 3600000),
      updatedAt: new Date(Date.now() + 3600000),
    })));

    // Reject invalid playbook / oversized rationale / bad doc id
    await assertFails(alice.doc('users/alice/signals/sig_badpb').set(validSignal('alice', {
      playbookCode: 'Z',
    })));
    await assertFails(alice.doc('users/alice/signals/sig_big').set(validSignal('alice', {
      rationale: 'x'.repeat(1201),
    })));
    await assertFails(alice.doc('users/alice/signals/sig.bad').set(validSignal('alice')));

    // Reject immutable field edit on update
    await assertFails(alice.doc('users/alice/signals/sig_1').update({
      entryPrice: 3000.0,
      updatedAt: new Date(Date.now() - 1000),
    }));

    await assertSucceeds(alice.doc('users/alice/signals/sig_1').delete());
  });

  it('validates settings and AI insight documents cleanly', async () => {
    const alice = testEnv.authenticatedContext('alice').firestore();
    await assertSucceeds(alice.doc('users/alice/settings/engine').set(validSettings('alice')));
    await assertSucceeds(alice.doc('users/alice/settings/engine').update({
      equityUsd: 2500.0,
      baseRiskPct: 0.75,
      updatedAt: new Date(Date.now() - 1000),
    }));
    await assertFails(alice.doc('users/alice/settings/engine').set(validSettings('alice', {
      baseRiskPct: 50.0,
    })));
    await assertFails(alice.doc('users/alice/settings/engine').set(validSettings('alice', {
      minConfluenceAlerts: 1,
    })));

    await assertSucceeds(alice.doc('users/alice/ai_insights/ins_1').set(validInsight('alice')));
    await assertSucceeds(alice.collection('users/alice/ai_insights').get());
    await assertFails(alice.doc('users/alice/ai_insights/ins_bad').set(validInsight('alice', {
      kind: 'UNKNOWN',
    })));
    await assertFails(alice.doc('users/alice/ai_insights/ins_huge').set(validInsight('alice', {
      body: 'a'.repeat(16001),
    })));
  });

  it('verifies configured single database id matches app config', () => {
    const cfg = JSON.parse(fs.readFileSync('firebase.json', 'utf8'));
    if (cfg.firestore.length !== 1 || cfg.firestore[0].database !== DATABASE_ID) {
      throw new Error('firebase.json must define exactly one matching Firestore database');
    }
  });
});
