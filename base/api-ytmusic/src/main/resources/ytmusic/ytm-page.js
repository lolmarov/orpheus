/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Orpheon page script for music.youtube.com (the official web app), injected by the host after each
 * page load (Android WebView or desktop Chrome over CDP). It only tells the host what the web app
 * says about itself (signed in, its client version, language and country), for the app's own API
 * requests. It plays nothing, and touches neither the page's player nor its ads.
 *
 * Page -> host: one JSON string per message, to window.MyspotiHost.postMessage (Android) or
 *   window.__mspHostPost (CDP binding): {type: "ready", page, signedIn, clientVersion, hl, gl, authUser}
 *   | {type: "result", id, ok, value | error}
 */
(() => {
  if (window.MyspotiPage && window.MyspotiPage.version) {
    if (window.__mspReannounce) { window.__mspReannounce = false; window.MyspotiPage.announce(); }
    return;
  }

  const post = (m) => {
    const s = JSON.stringify(m);
    try {
      if (window.MyspotiHost && typeof window.MyspotiHost.postMessage === 'function') window.MyspotiHost.postMessage(s);
      else if (typeof window.__mspHostPost === 'function') window.__mspHostPost(s);
    } catch (e) { /* the host went away */ }
  };

  const cfg = (k) => {
    try { return window.ytcfg && typeof window.ytcfg.get === 'function' ? window.ytcfg.get(k) : undefined; } catch (e) { return undefined; }
  };

  const announce = () => {
    const rawIdx = cfg('SESSION_INDEX');
    const authUser = (rawIdx !== undefined && rawIdx !== null && String(rawIdx).trim() !== '')
      ? String(rawIdx).trim()
      : null;
    const rawSts = cfg('STS');
    const sts = (rawSts !== undefined && rawSts !== null && String(rawSts).trim() !== '')
      ? String(rawSts).trim()
      : null;
    post({
      type: 'ready', page: window.__mspPageGen, signedIn: cfg('LOGGED_IN') === true,
      clientVersion: cfg('INNERTUBE_CLIENT_VERSION') || null, hl: cfg('HL') || null, gl: cfg('GL') || null,
      authUser,
      delegatedSessionId: cfg('DELEGATED_SESSION_ID') || null,
      dataSyncId: cfg('DATASYNC_ID') || null,
      visitorData: cfg('VISITOR_DATA') || null,
      sts,
    });
  };

  const readCookie = (name) => {
    try {
      const m = document.cookie.match(new RegExp('(?:^|;\\s*)' + name.replace(/[-/\\^$*+?.()|[\]{}]/g, '\\$&') + '=([^;]+)'));
      return m ? decodeURIComponent(m[1]) : null;
    } catch (e) { return null; }
  };

  const sapisidAuthHeader = async () => {
    const sapisid = readCookie('SAPISID') || readCookie('__Secure-3PAPISID') || readCookie('__Secure-1PAPISID');
    if (!sapisid || !window.crypto || !window.crypto.subtle) return null;
    const ts = Math.floor(Date.now() / 1000);
    const input = ts + ' ' + sapisid + ' https://music.youtube.com';
    const data = new TextEncoder().encode(input);
    const hashBuf = await window.crypto.subtle.digest('SHA-1', data);
    const hex = Array.from(new Uint8Array(hashBuf)).map((b) => b.toString(16).padStart(2, '0')).join('');
    return 'SAPISIDHASH ' + ts + '_' + hex;
  };

  const sanitizeFormat = (f) => {
    if (!f || typeof f !== 'object') return null;
    const out = {
      itag: f.itag,
      mimeType: f.mimeType,
      bitrate: f.bitrate,
      width: f.width,
      height: f.height,
      fps: f.fps,
      quality: f.quality,
      isDrc: f.isDrc,
      lastModified: f.lastModified,
      xtags: f.xtags,
      initRange: f.initRange,
      indexRange: f.indexRange,
      audioSampleRate: f.audioSampleRate,
      audioChannels: f.audioChannels,
      audioTrack: f.audioTrack,
    };
    if (typeof f.url === 'string' && f.url) out.url = f.url;
    if (typeof f.signatureCipher === 'string' && f.signatureCipher) out.signatureCipher = f.signatureCipher;
    if (typeof f.cipher === 'string' && f.cipher) out.cipher = f.cipher;
    return out;
  };

  const sanitizePlayerResponse = (client, json) => {
    const ps = (json && json.playabilityStatus) || {};
    const vd = (json && json.videoDetails) || {};
    const sd = (json && json.streamingData) || {};
    return {
      client,
      playabilityStatus: {
        status: typeof ps.status === 'string' ? ps.status : null,
        reason: typeof ps.reason === 'string' ? ps.reason : null,
      },
      videoDetails: {
        videoId: typeof vd.videoId === 'string' ? vd.videoId : null,
        title: typeof vd.title === 'string' ? vd.title : null,
        author: typeof vd.author === 'string' ? vd.author : null,
        lengthSeconds: vd.lengthSeconds !== undefined && vd.lengthSeconds !== null ? String(vd.lengthSeconds) : null,
        isLive: vd.isLive === true,
        isLiveContent: vd.isLiveContent === true,
        isLiveNow: vd.isLiveNow === true,
      },
      streamingData: {
        adaptiveFormats: Array.isArray(sd.adaptiveFormats) ? sd.adaptiveFormats.map(sanitizeFormat).filter(Boolean) : [],
        formats: Array.isArray(sd.formats) ? sd.formats.map(sanitizeFormat).filter(Boolean) : [],
      },
    };
  };

  const fetchPlayer = async (args) => {
    const videoId = args && typeof args.videoId === 'string' ? args.videoId.trim() : '';
    if (!/^[A-Za-z0-9_-]{11}$/.test(videoId)) throw new Error('invalid videoId');
    const cpn = args && typeof args.cpn === 'string' ? args.cpn.trim() : '';
    const stsRaw = Number(args && args.sts) || Number(cfg('STS')) || 0;
    const apiKey = cfg('INNERTUBE_API_KEY');
    const hl = cfg('HL') || 'en';
    const gl = cfg('GL') || 'US';
    const visitorData = cfg('VISITOR_DATA') || undefined;
    const authUser = cfg('SESSION_INDEX');
    const pageId = cfg('DELEGATED_SESSION_ID');
    const auth = await sapisidAuthHeader();

    const headers = {
      'Content-Type': 'application/json',
      'X-Origin': 'https://music.youtube.com',
      'X-Goog-Api-Format-Version': '2',
    };
    if (auth) headers['Authorization'] = auth;
    if (authUser !== undefined && authUser !== null && String(authUser).trim() !== '') {
      headers['X-Goog-AuthUser'] = String(authUser).trim();
    }
    if (pageId) headers['X-Goog-PageId'] = String(pageId);
    if (visitorData) headers['X-Goog-Visitor-Id'] = String(visitorData);

    const endpoint = '/youtubei/v1/player?prettyPrint=false' +
      (apiKey && typeof apiKey === 'string' ? '&key=' + encodeURIComponent(apiKey) : '');

    const webRemixVersion = cfg('INNERTUBE_CLIENT_VERSION') || '1.20250929.01.00';
    const client = { clientName: 'WEB_REMIX', clientVersion: webRemixVersion, hl: 'en', gl };
    if (visitorData) client.visitorData = visitorData;
    const contentPlaybackContext = { html5Preference: 'HTML5_PREF_WANTS' };
    if (stsRaw > 0) contentPlaybackContext.signatureTimestamp = stsRaw;
    const body = {
      context: { client },
      videoId,
      contentCheckOk: true,
      racyCheckOk: true,
      playbackContext: { contentPlaybackContext },
    };
    if (cpn) body.cpn = cpn;
    const poToken = args && typeof args.poToken === 'string' ? args.poToken.trim() : '';
    if (poToken) body.serviceIntegrityDimensions = { poToken };
    headers['X-YouTube-Client-Name'] = '67';
    headers['X-YouTube-Client-Version'] = webRemixVersion;
    const resp = await fetch(endpoint, {
      method: 'POST',
      credentials: 'include',
      headers,
      body: JSON.stringify(body),
    });
    if (!resp.ok) throw new Error('player fetch http ' + resp.status);
    const data = await resp.json();
    const isPlayableNonDrm = (f) => f &&
      (!Array.isArray(f.drmFamilies) || f.drmFamilies.length === 0) &&
      f.isDrc !== true &&
      (typeof f.url === 'string' && f.url || typeof f.signatureCipher === 'string' && f.signatureCipher || typeof f.cipher === 'string' && f.cipher);
    if (data && data.streamingData) {
      if (Array.isArray(data.streamingData.adaptiveFormats)) {
        data.streamingData.adaptiveFormats = data.streamingData.adaptiveFormats.filter(isPlayableNonDrm);
      }
      if (Array.isArray(data.streamingData.formats)) {
        data.streamingData.formats = data.streamingData.formats.filter(isPlayableNonDrm);
      }
    }
    return sanitizePlayerResponse('WEB_REMIX', data);
  };

  window.MyspotiPage = {
    version: 3,
    announce,
    call: (id, method, args) => {
      if (method === 'fetchPlayer') {
        fetchPlayer(args).then(
          (value) => post({ type: 'result', id, ok: true, value }),
          (err) => post({ type: 'result', id, ok: false, error: (err && err.message) ? String(err.message) : 'fetchPlayer failed' }),
        );
        return;
      }
      post({ type: 'result', id, ok: false, error: 'unknown method ' + method });
    },
  };

  // Ready once the app's configuration is there.
  const wait = setInterval(() => { if (cfg('INNERTUBE_CLIENT_VERSION') !== undefined) { clearInterval(wait); announce(); } }, 250);
})();
