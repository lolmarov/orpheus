'use strict';

/**
 * Audit test suite for synchronous Spotify ad muting and expanded ad markers in player-bridge.js.
 */

const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const BRIDGE_PATH = path.resolve(__dirname, '../../main/resources/bridge/player-bridge.js');
const BRIDGE_SOURCE = fs.readFileSync(BRIDGE_PATH, 'utf8');
const SILENT = 0.001;

function createAdHarness({ keepAds = false } = {}) {
  const hostMessages = [];
  const volumeAtStatePost = [];

  class FakeHTMLMediaElement {
    constructor(name, src = '') {
      this._name = name;
      this._volume = 1.0;
      this._muted = false;
      this.currentSrc = src;
      this.currentTime = 0;
      this.paused = false;
      this.readyState = 4;
      this._listeners = new Map();
    }
    get volume() { return this._volume; }
    set volume(v) {
      this._volume = Number(v);
      this.dispatchEvent('volumechange');
    }
    get muted() { return this._muted; }
    set muted(v) { this._muted = !!v; }
    addEventListener(type, fn) {
      if (!this._listeners.has(type)) this._listeners.set(type, new Set());
      this._listeners.get(type).add(fn);
    }
    dispatchEvent(type) {
      const set = this._listeners.get(type);
      if (!set) return;
      for (const fn of [...set]) fn({ type, target: this });
    }
  }

  const elemA = new FakeHTMLMediaElement('elemA', 'https://adstudio-assets.scdn.co/ad1.mp3');
  const elemB = new FakeHTMLMediaElement('elemB', 'https://audio-fa.scdn.co/audio/trackB.mp3');
  const localPlayerObj = { _player: elemA, _playerVolume: 1.0, _cubicVolume: false };

  let currentState = {
    item: { type: 'track', uri: 'spotify:track:A', uid: 'uA', name: 'Track A', duration: { milliseconds: 200000 } },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [],
    nextItems: [],
    isPaused: false,
    isBuffering: false,
    positionAsOfTimestamp: 1000,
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
  const adManagersSym = sym('AdManagers');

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
    }],
    [playbackApiSym, { getVolume: async () => 1.0, setVolume: async () => {} }],
    [libraryApiSym, { contains: async () => [] }],
    [tokenSym, { getToken: async () => ({ accessToken: 'tok', accessTokenExpirationTimestampMs: 0, clientId: 'cid', isAnonymous: false }) }],
    [playerSdkSym, { harmony: { _streamer: { _player: elemA, _playerPromise: Promise.resolve(localPlayerObj) } } }],
    [connectDevicesSym, { getDevices: async () => [{ isLocal: true, isActive: true }] }],
    [adManagersSym, { audio: { enabled: true, disable: function () { this.enabled = false; }, enable: () => true, inStreamApi: { enabled: true, disable: function () { this.enabled = false; } } } }],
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
  function Document() {}
  const doc = Object.create(Document.prototype);
  doc.getElementById = id => (id === 'main' ? mainEl : null);
  doc.body = mainEl;
  doc.querySelectorAll = () => [];
  doc.addEventListener = () => {};

  const sandbox = {
    console, Math, Number, String, Boolean, Array, Object, Map, Set, WeakMap, WeakSet,
    Date, JSON, Error, Promise, Uint8Array, ArrayBuffer,
    HTMLMediaElement: FakeHTMLMediaElement,
    Node: function Node() {},
    Window: function Window() {},
    Document,
    document: doc,
    location: { pathname: '/preferences' },
    navigator: {},
    performance: { now: () => Date.now() },
    setTimeout,
    clearTimeout,
    __mspKeepAds: keepAds,
    __mspMedia: new Set([elemA, elemB]),
  };
  sandbox.window = sandbox;
  sandbox.addEventListener = () => {};
  sandbox.__mspHostPost = json => {
    const msg = JSON.parse(json);
    if (msg.type === 'state') {
      volumeAtStatePost.push({ trackKind: msg.state && msg.state.track && msg.state.track.kind, vol: elemA.volume, adMuted: !!sandbox.__mspAdMuted });
    }
    hostMessages.push(msg);
  };

  vm.createContext(sandbox);
  vm.runInContext(BRIDGE_SOURCE, sandbox, { filename: 'player-bridge.js' });

  return {
    sandbox,
    elemA,
    elemB,
    localPlayerObj,
    hostMessages,
    volumeAtStatePost,
    setState: s => { currentState = s; },
    emitUpdate: () => {
      for (const fn of (eventsListeners.get('update') || [])) fn();
    },
    call: (method, args = {}) => sandbox.Orpheus.call(1, method, args),
  };
}

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('1. Expanded ad markers map to kind=ad', async () => {
  const h = createAdHarness();
  const base = {
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 0, timestamp: 1000,
    duration: 15000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  };

  const cases = [
    { ...base, item: { type: 'track', uri: 'spotify:track:x1', name: 'Ad', metadata: { advertisement_id: 'ad-99' } } },
    { ...base, item: { type: 'track', uri: 'spotify:track:x2', name: 'Ad', metadata: { track_type: 'ad' } } },
    { ...base, item: { type: 'track', uri: 'spotify:track:x3', contentType: 'AD', name: 'Ad' } },
    { ...base, item: { type: 'track', uri: 'spotify:interruption:abc', name: 'Ad' } },
    { ...base, context: { uri: 'spotify:ad:ctx1' }, item: { type: 'track', uri: 'spotify:track:x4', name: 'Ad' } },
  ];

  for (const s of cases) {
    h.setState(s);
    const mapped = await h.call('player.state');
    assert.strictEqual(mapped.track.kind, 'ad', `Expected ad kind for ${s.item.uri} / ${s.context.uri}`);
    assert.strictEqual(mapped.track.isAd, true);
  }
});

test('2. pushState synchronously mutes ad BEFORE state message is posted (0ms leak), while __mspKeepAds ignores', async () => {
  const h = createAdHarness({ keepAds: false });
  assert.strictEqual(h.elemA.volume, 1.0);

  h.setState({
    item: { type: 'track', uri: 'spotify:track:ad1', name: 'Sponsor Ad', advertiser: 'Brand', metadata: {} },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 0, timestamp: 2000,
    duration: 30000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  });
  h.volumeAtStatePost.length = 0;
  h.emitUpdate();

  assert.strictEqual(h.sandbox.__mspAdMuted, true);
  assert.strictEqual(h.elemA.volume, SILENT);
  assert.strictEqual(h.volumeAtStatePost.length, 1);
  assert.strictEqual(h.volumeAtStatePost[0].trackKind, 'ad');
  assert.ok(h.volumeAtStatePost[0].vol <= SILENT + 1e-6, 'Element must already be SILENT when state event posts');
  assert.strictEqual(h.volumeAtStatePost[0].adMuted, true);
  assert.strictEqual(h.sandbox.__mspIsAdNow(), true);

  // Brief ad ends directly to real track without explicit media.mute(false)
  h.setState({
    item: { type: 'track', uri: 'spotify:track:real2', name: 'Real Track', metadata: {} },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 100, timestamp: 3000,
    duration: 200000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  });
  h.emitUpdate();
  assert.strictEqual(h.sandbox.__mspAdMuted, false);
  assert.strictEqual(h.elemA.volume, 1.0);

  // Premium __mspKeepAds=true must NOT silence
  const prem = createAdHarness({ keepAds: true });
  prem.setState({
    item: { type: 'ad', uri: 'spotify:ad:1', name: 'Promo' },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 0, timestamp: 2000,
    duration: 30000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  });
  prem.emitUpdate();
  assert.ok(!prem.sandbox.__mspAdMuted);
  assert.strictEqual(prem.elemA.volume, 1.0);
});

test('3. media.mute({on:false}) clears __mspAdMuted and restores volume on real track', async () => {
  const h = createAdHarness();
  await h.call('media.mute', { on: true });
  assert.strictEqual(h.sandbox.__mspMuted, true);
  assert.strictEqual(h.sandbox.__mspAdMuted, true);
  assert.strictEqual(h.elemA.volume, SILENT);

  await h.call('media.mute', { on: false });
  assert.strictEqual(h.sandbox.__mspMuted, false);
  assert.strictEqual(h.sandbox.__mspAdMuted, false);
  assert.strictEqual(h.elemA.volume, 1.0);
});

test('4. pushState ad mute/clear keeps retired elemA SILENT after A -> B switch and respects media.hush', async () => {
  const h = createAdHarness();
  const FADE_OUT_STEPS = [0.5, 0.2, 0.05, 0.002];
  h.elemA.currentTime = 20.0;

  await h.call('media.fade', { opId: 1, steps: FADE_OUT_STEPS, ms: 16, rise: { ms: 80, wait: 12000 } });
  await new Promise(r => setTimeout(r, 100));
  h.localPlayerObj._player = h.elemB;
  h.elemB.currentTime = 0.0;
  h.elemB.paused = false;
  h.elemB.dispatchEvent('loadeddata');
  await h.call('media.rise', { opId: 1, ms: 80, wait: 4000, keep: true, confirmed: true, sameUri: false });
  await new Promise(r => setTimeout(r, 30));
  h.elemB.currentTime = 0.1;
  await new Promise(r => setTimeout(r, 30));
  h.elemB.currentTime = 0.2;
  await new Promise(r => setTimeout(r, 180));
  assert.strictEqual(h.elemB.volume, 1.0);
  assert.ok(h.elemA.volume <= SILENT + 1e-6);

  // Ad starts synchronously via pushState -> both elements SILENT, retired lock preserved on elemA
  h.setState({
    item: { type: 'ad', uri: 'spotify:ad:99', name: 'Ad' },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 0, timestamp: 2000,
    duration: 30000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  });
  h.emitUpdate();
  assert.strictEqual(h.sandbox.__mspAdMuted, true);
  assert.ok(h.elemA.volume <= SILENT + 1e-6);
  assert.ok(h.elemB.volume <= SILENT + 1e-6);

  // Ad ends via pushState -> ONLY active elemB restores, retired elemA stays SILENT
  h.setState({
    item: { type: 'track', uri: 'spotify:track:B', name: 'Track B' },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 100, timestamp: 3000,
    duration: 200000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  });
  h.emitUpdate();
  assert.strictEqual(h.sandbox.__mspAdMuted, false);
  assert.strictEqual(h.elemB.volume, 1.0, 'active elemB must restore after ad');
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'retired elemA must stay SILENT after clearAdMuteSync');

  // Overlapping hush: ad ends while media.hush is active -> elemB stays SILENT until hush clears
  await h.call('media.hush', { on: true });
  h.setState({
    item: { type: 'ad', uri: 'spotify:ad:100', name: 'Ad 2' },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 0, timestamp: 4000,
    duration: 30000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  });
  h.emitUpdate();
  h.setState({
    item: { type: 'track', uri: 'spotify:track:B2', name: 'Track B2' },
    context: { uri: 'spotify:playlist:test' },
    previousItems: [], nextItems: [],
    isPaused: false, isBuffering: false, positionAsOfTimestamp: 100, timestamp: 5000,
    duration: 200000, shuffle: false, repeat: 0, speed: 1, restrictions: {},
  });
  h.emitUpdate();
  assert.strictEqual(h.sandbox.__mspAdMuted, false);
  assert.ok(h.elemB.volume <= SILENT + 1e-6, 'elemB must stay SILENT while hush is active');
  await h.call('media.hush', { on: false });
  assert.strictEqual(h.elemB.volume, 1.0, 'elemB restores once hush clears');
  assert.ok(h.elemA.volume <= SILENT + 1e-6, 'retired elemA still SILENT');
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
