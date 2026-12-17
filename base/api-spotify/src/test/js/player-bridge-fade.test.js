'use strict';

/**
 * Controlled-clock audit test suite for `base/api-spotify/src/main/resources/bridge/player-bridge.js`.
 *
 * Tests all P0 audio transition scenarios from PLAN.MD:27 using a virtual clock and 2 mock
 * HTMLMediaElements, verifying:
 * - After reaching SILENT (0.001), the old element NEVER receives > SILENT volume again
 *   unless that exact opId is explicitly cancelled/aborted.
 * - New source rises exactly ONCE after verified swap + positive currentTime progression.
 * - Stale timers and stale media.rise / media.volume(cancel) calls are ignored.
 * - No raw URLs with query params or tokens are logged in fade events.
 */

const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const BRIDGE_PATH = path.resolve(__dirname, '../../main/resources/bridge/player-bridge.js');
const BRIDGE_SOURCE = fs.readFileSync(BRIDGE_PATH, 'utf8');

const SILENT = 0.001;
// Matches SpotifyPlayer.FADE_OUT_STEPS
const FADE_OUT_STEPS = Array.from({ length: 13 }, (_, idx) => Math.pow(10, (-40 * (idx + 1)) / 13 / 20)).concat([0.002]);

function createHarness() {
  let nowMs = 1000;
  let nextTimerId = 1;
  const timers = new Map();
  const hostMessages = [];
  const volumeWrites = [];

  class FakeHTMLMediaElement {
    constructor(name, src = '', initialTime = 0) {
      this._name = name;
      this._volume = 1.0;
      this._muted = false;
      this.currentSrc = src;
      this.currentTime = initialTime;
      this.paused = false;
      this.playbackRate = 1.0;
      this.readyState = 4;
      this.networkState = 1;
      this.ended = false;
      this.error = null;
      this.mediaKeys = {};
      this._listeners = new Map();
    }
    get volume() { return this._volume; }
    set volume(v) {
      const val = Number(v);
      this._volume = val;
      volumeWrites.push({
        t: nowMs,
        el: this._name,
        volume: val,
        muted: this._muted,
        currentTime: this.currentTime,
        srcId: this.currentSrc ? this.currentSrc.split('?')[0] : '',
        by: this._externalWrite ? 'page' : 'bridge',
      });
      this.dispatchEvent('volumechange');
    }
    get muted() { return this._muted; }
    set muted(v) {
      this._muted = !!v;
      volumeWrites.push({
        t: nowMs,
        el: this._name,
        volume: this._volume,
        muted: this._muted,
        currentTime: this.currentTime,
        srcId: this.currentSrc ? this.currentSrc.split('?')[0] : '',
      });
    }
    addEventListener(type, fn) {
      if (!this._listeners.has(type)) this._listeners.set(type, new Set());
      this._listeners.get(type).add(fn);
    }
    removeEventListener(type, fn) {
      const set = this._listeners.get(type);
      if (set) set.delete(fn);
    }
    dispatchEvent(type) {
      const set = this._listeners.get(type);
      if (!set) return;
      for (const fn of [...set]) fn({ type, target: this });
    }
  }

  const elemA = new FakeHTMLMediaElement('elemA', 'https://audio-fa.scdn.co/audio/trackA?token=secretA&sig=123', 15.0);
  const elemB = new FakeHTMLMediaElement('elemB', 'https://audio-fa.scdn.co/audio/trackB?token=secretB&sig=456', 0.0);
  elemB.paused = true;

  const localPlayerObj = {
    _player: elemA,
    _playerVolume: 1.0,
    _cubicVolume: false,
  };

  let currentState = {
    item: { kind: 'track', uri: 'spotify:track:A', uid: 'uA', name: 'Track A', duration: { milliseconds: 200000 } },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [],
    nextItems: [],
    isPaused: false,
    isBuffering: false,
    positionAsOfTimestamp: 15000,
    timestamp: 1000,
    duration: 200000,
    shuffle: false,
    repeat: 0,
    speed: 1,
    restrictions: {},
    playbackId: 'pb-A',
  };

  const eventsListeners = new Map();
  const registryMap = new Map();
  const sym = desc => Symbol(desc);
  const playerApiSym = sym('PlayerAPI');
  const playbackApiSym = sym('PlaybackAPI');
  const libraryApiSym = sym('LibraryAPI');
  const tokenSym = sym('TokenProvider');
  const playerSdkSym = sym('PlayerSDK');
  const connectDevicesSym = sym('ConnectDevicesAPI');

  const servicesImpl = new Map([
    [playerApiSym, {
      getState: () => currentState,
      getQueue: () => ({ current: currentState.item, queued: [], nextUp: [] }),
      getEvents: () => ({
        addListener: (name, fn) => {
          if (!eventsListeners.has(name)) eventsListeners.set(name, new Set());
          eventsListeners.get(name).add(fn);
        },
      }),
      skipToNext: () => {},
      skipToPrevious: () => {},
      seekTo: () => {},
      pause: () => {},
      resume: () => {},
      play: () => {},
    }],
    [playbackApiSym, { getVolume: async () => 1.0, setVolume: async () => {} }],
    [libraryApiSym, { contains: async () => [], add: async () => {}, remove: async () => {} }],
    [tokenSym, { getToken: async () => ({ accessToken: 'tok', accessTokenExpirationTimestampMs: 0, clientId: 'cid', isAnonymous: false }) }],
    [playerSdkSym, { harmony: { _streamer: { _playerPromise: Promise.resolve(localPlayerObj) } } }],
    [connectDevicesSym, { getDevices: async () => [{ isLocal: true, isActive: true }] }],
  ]);
  for (const k of servicesImpl.keys()) registryMap.set(k, true);

  const platform = {
    version: '1.0.0',
    getRegistry: () => ({ _map: registryMap, resolve: k => servicesImpl.get(k) }),
    getGraphQLLoader: () => async () => ({}),
    getHistory: () => ({ replace: () => {} }),
  };

  const mainEl = {
    __reactContainer$test: { memoizedProps: { value: platform }, sibling: null, child: null },
    querySelectorAll: () => [],
  };

  function fakeSetTimeout(fn, delay = 0) {
    const id = nextTimerId++;
    timers.set(id, { id, fn, at: nowMs + Math.max(0, Number(delay) || 0) });
    return id;
  }
  function fakeClearTimeout(id) {
    timers.delete(id);
  }

  function Document() {}
  Document.prototype = { addEventListener: () => {} };
  const doc = Object.create(Document.prototype);
  doc.getElementById = id => (id === 'main' ? mainEl : null);
  doc.body = mainEl;
  doc.querySelectorAll = () => [];
  doc.addEventListener = () => {};

  const sandbox = {
    console,
    Math,
    Number,
    String,
    Boolean,
    Array,
    Object,
    Map,
    Set,
    WeakMap,
    WeakSet,
    Date: { now: () => nowMs },
    JSON,
    Error,
    Promise,
    Uint8Array,
    ArrayBuffer,
    HTMLMediaElement: FakeHTMLMediaElement,
    Node: function Node() {},
    Window: function Window() {},
    Document,
    document: doc,
    location: { pathname: '/preferences' },
    navigator: {},
    performance: { now: () => nowMs },
    setTimeout: fakeSetTimeout,
    clearTimeout: fakeClearTimeout,
  };
  sandbox.window = sandbox;
  sandbox.__mspMedia = new Set([elemA, elemB]);
  sandbox.addEventListener = () => {};
  sandbox.__mspHostPost = json => { hostMessages.push(JSON.parse(json)); };

  vm.createContext(sandbox);
  vm.runInContext(BRIDGE_SOURCE, sandbox, { filename: 'player-bridge.js' });

  let callSeq = 1;
  async function call(method, args = {}) {
    return sandbox.Orpheus.call(callSeq++, method, args);
  }

  async function flushMicrotasks() {
    for (let i = 0; i < 6; i++) await Promise.resolve();
  }

  async function advance(ms, onStep) {
    const target = nowMs + ms;
    while (true) {
      let next = null;
      for (const t of timers.values()) {
        if (t.at <= target && (!next || t.at < next.at || (t.at === next.at && t.id < next.id))) {
          next = t;
        }
      }
      if (!next) {
        const dt = target - nowMs;
        if (dt > 0 && onStep) onStep(dt);
        nowMs = target;
        await flushMicrotasks();
        break;
      }
      const dt = next.at - nowMs;
      if (dt > 0 && onStep) onStep(dt);
      nowMs = next.at;
      timers.delete(next.id);
      next.fn();
      await flushMicrotasks();
    }
  }

  function advanceMediaPlaying(el, dtMs) {
    if (!el.paused) el.currentTime += dtMs / 1000;
  }

  function firstSilentIndex(elName, fromIdx = 0) {
    for (let i = fromIdx; i < volumeWrites.length; i++) {
      if (volumeWrites[i].el === elName && volumeWrites[i].volume <= SILENT + 1e-6) return i;
    }
    return -1;
  }

  function assertNeverUnmutedAfterSilent(elName, fromIdx = 0) {
    const sIdx = firstSilentIndex(elName, fromIdx);
    assert.ok(sIdx >= 0, `expected ${elName} to reach SILENT`);
    const leaks = volumeWrites.slice(sIdx + 1).filter(w => w.el === elName && w.by !== 'page' && w.volume > SILENT + 1e-6);
    assert.strictEqual(leaks.length, 0, `${elName} received non-silent bridge volume after SILENT: ${JSON.stringify(leaks)}`);
  }

  function assertNoSecretsInFadeLogs() {
    const logs = sandbox.Orpheus.fadeLog();
    for (const entry of logs) {
      const s = JSON.stringify(entry);
      assert.ok(!s.includes('token='), `fadeLog leaked query param: ${s}`);
      assert.ok(!s.includes('sig='), `fadeLog leaked sig param: ${s}`);
      assert.ok(!s.includes('https://'), `fadeLog leaked raw URL: ${s}`);
    }
    for (const msg of hostMessages) {
      if (msg.type === 'fade') {
        const s = JSON.stringify(msg);
        assert.ok(!s.includes('token='), `posted fade msg leaked query param: ${s}`);
        assert.ok(!s.includes('https://'), `posted fade msg leaked raw URL: ${s}`);
      }
    }
  }

  return {
    sandbox,
    elemA,
    elemB,
    localPlayerObj,
    hostMessages,
    volumeWrites,
    getNow: () => nowMs,
    call,
    advance,
    advanceMediaPlaying,
    firstSilentIndex,
    assertNeverUnmutedAfterSilent,
    assertNoSecretsInFadeLogs,
    fadeEvents: () => sandbox.Orpheus.fadeLog(),
    riseStarts: opId => sandbox.Orpheus.fadeLog().filter(e => e.ev === 'rise_start' && (opId === undefined || e.opId === opId)),
  };
}

const tests = [];
function test(name, fn) { tests.push({ name, fn }); }

// Scenario 1: Next at 0.4s (the exact classic race where old positionMs < 1500 fired media.rise(keep=true) immediately!)
test('1. Next at 0.4s: host media.rise(keep=true) does NOT unmute old elemA before track swap', async () => {
  const h = createHarness();
  h.elemA.currentTime = 0.4;
  h.elemA.volume = 1.0;

  await h.call('media.fade', { opId: 1, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  // Advance through fade-out while old track still plays its tail buffer.
  await h.advance(250, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'elemA must be SILENT after fade-out');

  // Even if Kotlin confirms early (or while elemA is still active), elemA MUST stay SILENT!
  await h.call('media.rise', { opId: 1, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h.advance(120, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'elemA must remain SILENT after host confirm while still on old elem');

  // Even if the page player tries to write volume=1.0 back onto elemA, fade guard clamps it immediately.
  h.elemA._externalWrite = true;
  h.elemA.volume = 1.0;
  h.elemA._externalWrite = false;
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'elemA must stay clamped SILENT against page volume writes');

  // Now the page swaps to elemB for the new track and starts moving its clock.
  h.localPlayerObj._player = h.elemB;
  h.elemB.paused = false;
  h.elemB.currentTime = 0.0;
  await h.advance(32); // swapped, but no time progression yet -> stays silent
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'elemB must stay SILENT before currentTime moves');

  // Real positive time progression on elemB triggers exactly ONE rise.
  await h.advance(150, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0, 'elemB must rise to ownLevel=1.0');
  assert.strictEqual(h.riseStarts(1).length, 1, 'new track must rise exactly once');
  h.assertNeverUnmutedAfterSilent('elemA');
  h.assertNoSecretsInFadeLogs();
});

// Scenario 2: Next at 15s (standard mid-track skip with two elements)
test('2. Next at 15s: smooth fade-out, old elemA stays SILENT, elemB rises once after real playback', async () => {
  const h = createHarness();
  h.elemA.currentTime = 15.0;
  h.elemA.volume = 1.0;

  await h.call('media.fade', { opId: 2, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Swap to elemB at 0s, buffering for 200ms (no clock movement)
  h.localPlayerObj._player = h.elemB;
  h.elemB.paused = false;
  h.elemB.currentTime = 0.0;
  await h.advance(200);
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'elemB must stay SILENT while buffering');

  // Host confirmation arrives while buffering -> still does NOT unmute before movement
  await h.call('media.rise', { opId: 2, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h.advance(80);
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'elemB must stay SILENT until clock moves');

  // Playback starts advancing
  await h.advance(140, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.strictEqual(h.riseStarts(2).length, 1);
  h.assertNeverUnmutedAfterSilent('elemA');
  h.assertNoSecretsInFadeLogs();
});

// Scenario 3: Old currentTime resetting to 0 BEFORE src actually changes (critical P0 bug!)
test('3. Old currentTime resets to 0 before src change: MUST NOT unmute old track', async () => {
  const h = createHarness();
  h.elemA.currentTime = 18.0;
  h.elemA.volume = 1.0;

  await h.call('media.fade', { opId: 3, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Old element resets currentTime to 0 and even ticks forward slightly BEFORE currentSrc changes!
  h.elemA.currentTime = 0.0;
  await h.advance(200, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'currentTime reset on same src MUST NOT unmute old element');
  assert.strictEqual(h.riseStarts(3).length, 0, 'must not start rise before src changes');

  // Now src actually changes on the reused element and starts playing
  h.elemA.currentSrc = 'https://audio-fa.scdn.co/audio/trackB?token=secretB';
  h.elemA.currentTime = 0.0;
  await h.advance(32); // swap detected, still silent before movement
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  await h.advance(140, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.strictEqual(h.elemA.volume, 1.0, 'reused element rises once new src plays');
  assert.strictEqual(h.riseStarts(3).length, 1);
  h.assertNoSecretsInFadeLogs();
});

// Scenario 4: New URI reported by host BEFORE any sound movement on element
test('4. New URI confirmed before sound movement: stays SILENT until real currentTime delta > 5ms', async () => {
  const h = createHarness();
  h.elemA.currentTime = 12.0;

  await h.call('media.fade', { opId: 4, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));

  // Host confirms new URI immediately
  await h.call('media.rise', { opId: 4, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  // Swap to elemB, readyState=1 (HAVE_METADATA, still buffering, time=0)
  h.localPlayerObj._player = h.elemB;
  h.elemB.paused = false;
  h.elemB.readyState = 1;
  h.elemB.currentTime = 0.0;
  await h.advance(400);
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'must remain SILENT while readyState < 2 and time=0');
  assert.strictEqual(h.riseStarts(4).length, 0);

  // Ready and moving
  h.elemB.readyState = 4;
  await h.advance(140, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.strictEqual(h.riseStarts(4).length, 1);
  h.assertNeverUnmutedAfterSilent('elemA');
});

// Scenario 5a: Reused element with NEW currentSrc
test('5a. Reused element with new currentSrc: holds SILENT through swap then rises once', async () => {
  const h = createHarness();
  h.elemA.currentTime = 25.0;

  await h.call('media.fade', { opId: 5, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  const silentIdx = h.firstSilentIndex('elemA');
  assert.ok(silentIdx >= 0);

  // Still on old src for 100ms
  await h.advance(100, dt => h.advanceMediaPlaying(h.elemA, dt));
  const preSwapLeaks = h.volumeWrites.slice(silentIdx + 1).filter(w => w.volume > SILENT + 1e-6);
  assert.strictEqual(preSwapLeaks.length, 0, 'no leak before src swap');

  // Reused element loads new src
  h.elemA.currentSrc = 'https://audio-fa.scdn.co/audio/trackC?token=secretC';
  h.elemA.currentTime = 0.0;
  await h.advance(16);
  assert.ok(h.elemA.volume <= SILENT + 1e-6);
  await h.advance(140, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.strictEqual(h.elemA.volume, 1.0);
  assert.strictEqual(h.riseStarts(5).length, 1);
});

// Scenario 5b: Reused element with SAME currentSrc (repeat of same URI, e.g. Previous > 3s or Repeat-One)
test('5b. Reused element same currentSrc repeat: waits for host sameUri confirm + clock reset + progression', async () => {
  const h = createHarness();
  h.elemA.currentTime = 30.0;

  await h.call('media.fade', { opId: 6, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Clock resets to 0 on same src BEFORE host confirms sameUri -> still silent!
  h.elemA.currentTime = 0.0;
  h.elemA.dispatchEvent('seeked');
  await h.advance(64, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'must not rise on unconfirmed same-src reset');

  // Host confirms sameUri=true for opId=6 -> now swap is accepted and next movement rises cleanly
  await h.call('media.rise', { opId: 6, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: true });
  await h.advance(140, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.strictEqual(h.elemA.volume, 1.0, 'same-URI repeat must rise after host confirm + clock movement');
  assert.strictEqual(h.riseStarts(6).length, 1);
});

// Scenario 6: Slow buffering > 2.5s (e.g. 4.2s) -> old track NEVER leaks at 2.5s; new track rises at 4.2s; bounded safety deadline also works
test('6. Buffering > 2.5s: stays SILENT past 2.5s, rises cleanly at 4.2s, safety deadline prevents permanent silence', async () => {
  const h = createHarness();
  h.elemA.currentTime = 20.0;

  await h.call('media.fade', { opId: 7, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Swap to elemB, but elemB buffers for 4.2s (exceeds old 2.5s FADE_BACK_MAX_MS)
  h.localPlayerObj._player = h.elemB;
  h.elemB.paused = false;
  h.elemB.currentTime = 0.0;
  await h.advance(4200);
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'must stay SILENT throughout 4.2s buffering');
  assert.strictEqual(h.riseStarts(7).length, 0);

  // Audio finally starts moving at 4.2s
  await h.advance(140, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0, 'must rise cleanly after 4.2s buffering');
  assert.strictEqual(h.riseStarts(7).length, 1);
  h.assertNeverUnmutedAfterSilent('elemA');

  // Sub-case: bounded safety deadline prevents permanent silence if playback never reports swap
  const h2 = createHarness();
  h2.elemA.currentTime = 10.0;
  await h2.call('media.fade', { opId: 8, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 3000 } });
  await h2.advance(2900, dt => h2.advanceMediaPlaying(h2.elemA, dt));
  assert.ok(h2.elemA.volume <= SILENT + 1e-6, 'still silent before safety deadline');
  await h2.advance(200);
  assert.strictEqual(h2.elemA.volume, 1.0, 'bounded safety deadline must restore volume');
});

// Scenario 7: Rapid Next -> Previous supersede (opId 10 superseded by opId 11)
test('7. Rapid Next -> Previous supersede: stale opId=10 timers and media.rise ignored; only opId=11 rises', async () => {
  const h = createHarness();
  h.elemA.currentTime = 15.0;

  // First skip: Next (opId=10)
  await h.call('media.fade', { opId: 10, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(80, dt => h.advanceMediaPlaying(h.elemA, dt));
  const levelBeforeSupersede = h.elemA.volume;

  // Rapid supersede: Previous (opId=11) via media.ramp
  await h.call('media.ramp', { opId: 11, to: 0, ms: 224, rise: { ms: 80, wait: 12000 } });
  assert.ok(h.elemA.volume <= levelBeforeSupersede + 1e-6, 'supersede must not bump volume back up');

  // Stale media.rise and stale cancel for opId=10 MUST be ignored!
  const staleRise = await h.call('media.rise', { opId: 10, ms: 80, wait: 4000, keep: true, confirmed: true });
  assert.strictEqual(staleRise, false, 'stale opId=10 media.rise must be rejected');
  const staleCancel = await h.call('media.volume', { opId: 10, restore: true, cancel: true });
  assert.strictEqual(staleCancel, null, 'stale opId=10 cancel must be rejected');

  await h.advance(250, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Swap to elemB for opId=11
  h.localPlayerObj._player = h.elemB;
  h.elemB.paused = false;
  h.elemB.currentTime = 0.0;
  await h.advance(140, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.strictEqual(h.riseStarts(10).length, 0, 'superseded opId=10 must never rise');
  assert.strictEqual(h.riseStarts(11).length, 1, 'active opId=11 must rise exactly once');
  h.assertNeverUnmutedAfterSilent('elemA');
});

// Scenario 8: Command failure & explicit cancel restore
test('8. Command failure & explicit cancel restore: exact opId restores; stale cancel does not', async () => {
  const h = createHarness();
  h.elemA.currentTime = 15.0;

  await h.call('media.fade', { opId: 20, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(250, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Wrong/stale opId cancel cannot unlock elemA
  const wrongCancel = await h.call('media.volume', { opId: 19, restore: true, cancel: true });
  assert.strictEqual(wrongCancel, null);
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Exact opId=20 cancel (command failed) restores elemA cleanly
  const restored = await h.call('media.volume', { opId: 20, restore: true, cancel: true });
  assert.strictEqual(restored, 1.0);
  assert.strictEqual(h.elemA.volume, 1.0);

  // Subsequent stale media.rise for opId=20 is ignored/no-op
  await h.advance(200, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.strictEqual(h.elemA.volume, 1.0);
  h.assertNoSecretsInFadeLogs();
});

// Scenario 9: Crossfade arm -> end-of-song swap -> host confirm with matching opId (crossfade ON)
test('9. Crossfade ON: fade-out reaches SILENT/floor, swaps to elemB, host confirm does not unmute elemA, elemB rises over 600ms', async () => {
  const h = createHarness();
  h.elemA.currentTime = 196.0;
  const crossfadeSteps = Array.from({ length: 10 }, (_, i) => Math.max(SILENT, Math.pow(1 - (1 - Math.cbrt(0.02)) * ((i + 1) / 10), 3)));

  await h.call('media.fade', { opId: 30, steps: crossfadeSteps, ms: 100, rise: { ms: 600, wait: 10000 } });
  await h.advance(1100, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'elemA must lock at SILENT at end of crossfade');

  // Host onState fires for track B before elemB swaps in
  await h.call('media.rise', { opId: 30, ms: 600, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h.advance(50, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'elemA must NOT unmute on crossfade host confirm');

  // Now elemB swaps in and starts moving
  h.localPlayerObj._player = h.elemB;
  h.elemB.paused = false;
  h.elemB.currentTime = 0.0;
  await h.advance(700, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.strictEqual(h.riseStarts(30).length, 1);
  h.assertNeverUnmutedAfterSilent('elemA');
  h.assertNoSecretsInFadeLogs();
});

// Scenario 10: Same-element crossfade skip (crossfade ON interrupted by Next via media.ramp with rise)
test('10. Crossfade interrupted by Next: media.ramp with new opId supersedes crossfade monotonically without volume bump', async () => {
  const h = createHarness();
  h.elemA.currentTime = 197.0;
  const crossfadeSteps = Array.from({ length: 10 }, (_, i) => Math.max(SILENT, Math.pow(1 - (1 - Math.cbrt(0.02)) * ((i + 1) / 10), 3)));

  await h.call('media.fade', { opId: 40, steps: crossfadeSteps, ms: 100, rise: { ms: 600, wait: 10000 } });
  await h.advance(450, dt => h.advanceMediaPlaying(h.elemA, dt));
  const midVol = h.elemA.volume;
  assert.ok(midVol < 0.8 && midVol > SILENT);

  await h.call('media.ramp', { opId: 41, to: 0, ms: 224, rise: { ms: 600, wait: 12000 } });
  assert.ok(h.elemA.volume <= midVol + 1e-6, 'interrupted crossfade ramp must never jump louder');
  await h.advance(250, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Stale opId=40 confirm must be ignored
  const stale = await h.call('media.rise', { opId: 40, ms: 600, wait: 4000, keep: true, confirmed: true });
  assert.strictEqual(stale, false);

  h.localPlayerObj._player = h.elemB;
  h.elemB.paused = false;
  h.elemB.currentTime = 0.0;
  await h.advance(700, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.strictEqual(h.riseStarts(40).length, 0);
  assert.strictEqual(h.riseStarts(41).length, 1);
  h.assertNeverUnmutedAfterSilent('elemA');
});

// Scenario 11: Same element + same non-empty currentSrc for a DIFFERENT track URI (MSE / blob URL reuse)
test('11. Reused element same currentSrc for DIFFERENT track URI: handles both event orderings and rejects bare seek / stale loadeddata', async () => {
  // 11a: loadeddata + clock reset arrive BEFORE host media.rise(confirmed=true, sameUri=false)
  const h1 = createHarness();
  h1.elemA.currentTime = 20.0;
  await h1.call('media.fade', { opId: 50, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h1.advance(240, dt => h1.advanceMediaPlaying(h1.elemA, dt));
  assert.ok(h1.elemA.volume <= SILENT + 1e-6);

  h1.localPlayerObj._player = h1.elemA;
  h1.elemA.currentTime = 0.0;
  h1.elemA.paused = false;
  h1.elemA.dispatchEvent('loadeddata');
  await h1.call('media.rise', { opId: 50, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h1.advance(3000, dt => h1.advanceMediaPlaying(h1.elemA, dt));
  assert.strictEqual(h1.elemA.volume, 1.0, '11a: same element + same currentSrc new track must rise within fade window');
  assert.strictEqual(h1.riseStarts(50).length, 1);
  assert.strictEqual(h1.fadeEvents().filter(e => e.opId === 50 && e.ev === 'safety_deadline').length, 0);

  // 11b: host media.rise(confirmed=true, sameUri=false) arrives BEFORE loadeddata + clock reset
  const h2 = createHarness();
  h2.elemA.currentTime = 18.0;
  await h2.call('media.fade', { opId: 51, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h2.advance(240, dt => h2.advanceMediaPlaying(h2.elemA, dt));
  await h2.call('media.rise', { opId: 51, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h2.advance(100, dt => h2.advanceMediaPlaying(h2.elemA, dt));
  assert.ok(h2.elemA.volume <= SILENT + 1e-6, '11b: must stay SILENT before clock reset + loadeddata');

  h2.elemA.currentTime = 0.0;
  h2.elemA.paused = false;
  h2.elemA.dispatchEvent('loadeddata');
  await h2.advance(200, dt => h2.advanceMediaPlaying(h2.elemA, dt));
  assert.strictEqual(h2.elemA.volume, 1.0, '11b: must rise once clock reset + loadeddata arrive after confirm');
  assert.strictEqual(h2.riseStarts(51).length, 1);

  // 11c: Stale pre-switch loadeddata + bare seek MUST NOT open old audio even if host confirmed
  const h3 = createHarness();
  h3.elemA.currentTime = 22.0;
  h3.elemA.dispatchEvent('loadeddata'); // stale pre-switch event
  await h3.call('media.fade', { opId: 52, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h3.advance(240, dt => h3.advanceMediaPlaying(h3.elemA, dt));
  h3.elemA.currentTime = 0.0;
  h3.elemA.dispatchEvent('seeked'); // bare seek, no post-arm loadeddata
  await h3.call('media.rise', { opId: 52, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h3.advance(300, dt => h3.advanceMediaPlaying(h3.elemA, dt));
  assert.ok(h3.elemA.volume <= SILENT + 1e-6, '11c: bare seek + stale pre-switch loadeddata must NEVER unmute');
  assert.strictEqual(h3.riseStarts(52).length, 0);
});

// Scenario 12: media.mute after A -> B switch keeps retired elemA locked at SILENT
test('12. media.mute after A -> B switch restores active elemB only and keeps retired elemA at SILENT', async () => {
  const h = createHarness();
  h.elemA.currentTime = 20.0;

  await h.call('media.fade', { opId: 60, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  h.localPlayerObj._player = h.elemB;
  h.elemB.currentTime = 0.0;
  h.elemB.paused = false;
  h.elemB.dispatchEvent('loadeddata');
  await h.call('media.rise', { opId: 60, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h.advance(3000, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  await h.call('media.mute', { on: true });
  assert.ok(h.elemA.volume <= SILENT + 1e-6);
  assert.ok(h.elemB.volume <= SILENT + 1e-6);

  await h.call('media.mute', { on: false });
  assert.strictEqual(h.elemB.volume, 1.0, 'active elemB must restore to 1.0');
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'retired elemA must stay SILENT after media.mute(false)');

  // Page write on retired elemA must still be clamped
  h.elemA._externalWrite = true;
  h.elemA.volume = 1.0;
  h.elemA._externalWrite = false;
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'retired elemA must remain locked against page writes');
  h.assertNeverUnmutedAfterSilent('elemA');
});

// Scenario 13: media.hush after A -> B switch keeps retired elemA locked at SILENT
test('13. media.hush after A -> B switch restores active elemB only and keeps retired elemA at SILENT', async () => {
  const h = createHarness();
  h.elemA.currentTime = 20.0;

  await h.call('media.fade', { opId: 70, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  h.localPlayerObj._player = h.elemB;
  h.elemB.currentTime = 0.0;
  h.elemB.paused = false;
  h.elemB.dispatchEvent('loadeddata');
  await h.call('media.rise', { opId: 70, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h.advance(3000, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  await h.call('media.hush', { on: true });
  assert.ok(h.elemA.volume <= SILENT + 1e-6);
  assert.ok(h.elemB.volume <= SILENT + 1e-6);

  await h.call('media.hush', { on: false });
  assert.strictEqual(h.elemB.volume, 1.0, 'active elemB must restore to 1.0');
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'retired elemA must stay SILENT after media.hush(false)');
  h.assertNeverUnmutedAfterSilent('elemA');
});

// Scenario 14: A -> B -> A element reuse, overlapping mute+hush, unfinished transition lock, and async generation guard
test('14. A -> B -> A reuse, overlapping mute+hush, active transition lock, and late async mute/hush generation guard', async () => {
  const h = createHarness();
  h.elemA.currentTime = 20.0;

  // A -> B
  await h.call('media.fade', { opId: 80, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemA, dt));
  h.localPlayerObj._player = h.elemB;
  h.elemB.currentTime = 0.0;
  h.elemB.paused = false;
  await h.call('media.rise', { opId: 80, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h.advance(200, dt => h.advanceMediaPlaying(h.elemB, dt));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Overlapping mute + hush: clearing only one must keep elemB SILENT; clearing both restores elemB only
  await h.call('media.mute', { on: true });
  await h.call('media.hush', { on: true });
  await h.call('media.mute', { on: false });
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'elemB must stay SILENT while hush is still active');
  assert.ok(h.elemA.volume <= SILENT + 1e-6);
  await h.call('media.hush', { on: false });
  assert.strictEqual(h.elemB.volume, 1.0, 'elemB must restore once both mute and hush clear');
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'retired elemA must remain SILENT');

  // B -> A reuse: elemA reassigned as player._player for confirmed opId=81
  await h.call('media.fade', { opId: 81, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await h.advance(240, dt => h.advanceMediaPlaying(h.elemB, dt));
  h.localPlayerObj._player = h.elemA;
  h.elemA.currentTime = 0.0;
  h.elemA.paused = false;
  h.elemA.dispatchEvent('loadeddata');

  // Clearing mute/hush while transition opId=81 is still unfinished MUST NOT unlock elemA early
  await h.call('media.mute', { on: false });
  await h.call('media.hush', { on: false });
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'unfinished transition lock must keep elemA SILENT');

  await h.call('media.rise', { opId: 81, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await h.advance(200, dt => h.advanceMediaPlaying(h.elemA, dt));
  assert.strictEqual(h.elemA.volume, 1.0, 'reassigned elemA must rise to 1.0');
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'retired elemB must stay SILENT');

  // Mute/hush cycle after B -> A must keep retired elemB SILENT and restore elemA
  await h.call('media.mute', { on: true });
  await h.call('media.mute', { on: false });
  assert.strictEqual(h.elemA.volume, 1.0);
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'retired elemB must stay SILENT after mute cycle');

  // Late async completion across await must not clobber newer mute state
  let resolveSlowPlayer;
  const sdkKey = [...h.sandbox.document.getElementById('main').__reactContainer$test.memoizedProps.value.getRegistry()._map.keys()]
    .find(k => k.description === 'PlayerSDK');
  const streamer = h.sandbox.document.getElementById('main').__reactContainer$test.memoizedProps.value.getRegistry().resolve(sdkKey).harmony._streamer;
  const origPromise = streamer._playerPromise;
  streamer._playerPromise = new Promise(r => { resolveSlowPlayer = r; });

  const staleMuteOn = h.call('media.mute', { on: true });
  streamer._playerPromise = origPromise;
  await h.call('media.mute', { on: false });
  assert.strictEqual(h.elemA.volume, 1.0);
  resolveSlowPlayer(h.localPlayerObj);
  await staleMuteOn;
  assert.strictEqual(h.elemA.volume, 1.0, 'late async media.mute(true) must not clobber newer media.mute(false)');
});

// Scenario 15: fade with restore=true must never restore volume to 1.0 when element is paused or silenced
test('15. media.fade restore=true skips volume restore if paused or silenced mid-fade', async () => {
  const h = createHarness();
  h.elemA.paused = false;

  await h.call('media.fade', { opId: 90, steps: [0.5, 0.25, 0.05], ms: 20, restore: true });
  await h.advance(30, () => {});
  // Simulate pause/handoff to local player or AI DJ mid-fade:
  h.elemA.paused = true;
  await h.advance(100, () => {});
  assert.ok(h.elemA.volume <= 0.25 + 1e-6, 'fade_restore must not bump volume back to 1.0 when element is paused');

  // Repeat with active external silence lock while playing:
  const h2 = createHarness();
  h2.elemA.paused = false;
  await h2.call('media.fade', { opId: 91, steps: [0.5, 0.25, 0.05], ms: 20, restore: true });
  await h2.advance(30, () => {});
  await h2.call('media.mute', { on: true });
  await h2.advance(100, () => {});
  assert.ok(h2.elemA.volume <= SILENT + 1e-6, 'fade_restore must not override mute lock');
});

(async () => {
  let passed = 0;
  for (const t of tests) {
    try {
      await t.fn();
      console.log(`PASS: ${t.name}`);
      passed++;
    } catch (err) {
      console.error(`FAIL: ${t.name}`);
      console.error(err && err.stack ? err.stack : err);
      process.exitCode = 1;
    }
  }
  console.log(`\nSummary: ${passed}/${tests.length} passed`);
})();
