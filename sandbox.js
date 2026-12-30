'use strict';

// Pure classic script (no ES module imports) so Chrome MV3 sandbox opaque origin ("null") never fails CORS.
var solverCache = new Map(); // jsUrl -> { solveN, solveSig }
var botguardMinters = new Map(); // sessionId -> mintFactory(itBytes) => (idBytes) => Uint8Array

function uint8ToBase64Url(bytes) {
  var bin = '';
  for (var i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function base64ToUint8(b64) {
  var norm = String(b64 || '').replace(/-/g, '+').replace(/_/g, '/');
  while (norm.length % 4) norm += '=';
  var bin = atob(norm);
  var out = new Uint8Array(bin.length);
  for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function bindSolvedFunctionsInSandbox(playerObj, nSites, sigSites) {
  var fns = (playerObj && playerObj.__msFns) ? playerObj.__msFns : {};
  var solveN = null;
  var solveSig = null;

  var testN = '0123456789abcdef';
  for (var i = 0; i < nSites.length; i++) {
    var nSite = nSites[i];
    var nFn = fns[nSite.fn];
    if (typeof nFn !== 'function') continue;
    for (var a = 0; a < 64; a++) {
      try {
        var captured = null;
        var mockUrl = {
          set: function (k, v) { if (k === 'n' && typeof v === 'string') captured = v; }
        };
        var out = nFn.call(playerObj, a, a ^ nSite.fKey, testN, mockUrl);
        var cand = captured || (typeof out === 'string' ? out : null);
        if (cand && cand !== testN && cand.length >= 6 && cand.indexOf('enhanced_except') !== 0) {
          solveN = (function (fnRef, fixedA, fixedB) {
            return function (nVal) {
              if (!nVal || typeof nVal !== 'string') return nVal;
              try {
                var res = null;
                var u = { set: function (k, v) { if (k === 'n' && typeof v === 'string') res = v; } };
                var ret = fnRef.call(playerObj, fixedA, fixedB, nVal, u);
                var val = res || (typeof ret === 'string' ? ret : null);
                return (val && val.indexOf('enhanced_except') !== 0) ? val : nVal;
              } catch (_) {
                return nVal;
              }
            };
          })(nFn, a, a ^ nSite.fKey);
          break;
        }
      } catch (_) {}
    }
    if (solveN) break;
  }

  var testSig = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcdef';
  for (var j = 0; j < sigSites.length; j++) {
    var sigSite = sigSites[j];
    var sFn = fns[sigSite.fn];
    if (typeof sFn !== 'function') continue;
    for (var sa = 0; sa < 64; sa++) {
      try {
        var sRes = sFn.call(playerObj, sa, sa ^ sigSite.fKey, testSig);
        if (typeof sRes === 'string' && sRes !== testSig && sRes.length >= 20 && sRes.length <= testSig.length) {
          var validChars = true;
          for (var c = 0; c < sRes.length; c++) {
            if (testSig.indexOf(sRes.charAt(c)) === -1) { validChars = false; break; }
          }
          if (validChars) {
            solveSig = (function (fnRef, fixedA, fixedB) {
              return function (sigVal) {
                if (!sigVal || typeof sigVal !== 'string') return sigVal;
                var sOut = fnRef.call(playerObj, fixedA, fixedB, sigVal);
                if (typeof sOut !== 'string' || !sOut) {
                  throw new Error('Sig solver returned empty result');
                }
                return sOut;
              };
            })(sFn, sa, sa ^ sigSite.fKey);
            break;
          }
        }
      } catch (_) {}
    }
    if (solveSig) break;
  }

  return { solveN: solveN, solveSig: solveSig };
}

function makeMemoryStorage() {
  var store = Object.create(null);
  return {
    getItem: function (k) { return Object.prototype.hasOwnProperty.call(store, k) ? store[k] : null; },
    setItem: function (k, v) { store[k] = String(v); },
    removeItem: function (k) { delete store[k]; },
    clear: function () { store = Object.create(null); }
  };
}

function createSandboxedWindowEnv() {
  var memLS = makeMemoryStorage();
  var memSS = makeMemoryStorage();
  var fakeLoc = {
    protocol: 'https:',
    host: 'www.youtube.com',
    hostname: 'www.youtube.com',
    port: '',
    origin: 'https://www.youtube.com',
    pathname: '/watch',
    search: '',
    href: 'https://www.youtube.com/watch'
  };
  var fakeCookie = '';
  var docProxy = new Proxy(document, {
    get: function (target, prop) {
      if (prop === 'cookie') return fakeCookie;
      if (prop === 'location') return fakeLoc;
      if (prop === 'domain') return 'www.youtube.com';
      if (prop === 'origin') return fakeLoc.origin;
      if (prop === 'referrer') return 'https://www.youtube.com/';
      if (prop === 'URL') return fakeLoc.href;
      if (prop === 'defaultView') return winProxy;
      var val = target[prop];
      return typeof val === 'function' ? val.bind(target) : val;
    },
    set: function (target, prop, value) {
      if (prop === 'cookie') { fakeCookie = String(value); return true; }
      try { target[prop] = value; } catch (_) {}
      return true;
    }
  });
  var bindWinMethods = new Set([
    'setTimeout', 'clearTimeout', 'setInterval', 'clearInterval',
    'requestAnimationFrame', 'cancelAnimationFrame', 'addEventListener',
    'removeEventListener', 'postMessage', 'matchMedia', 'getComputedStyle',
    'atob', 'btoa', 'fetch', 'dispatchEvent'
  ]);
  var scratchProps = Object.create(null);
  var winProxy = new Proxy(window, {
    get: function (target, prop) {
      if (prop === 'window' || prop === 'self' || prop === 'globalThis' || prop === 'top' || prop === 'parent') return winProxy;
      if (prop === 'origin') return fakeLoc.origin;
      if (prop === 'localStorage') return memLS;
      if (prop === 'sessionStorage') return memSS;
      if (prop === 'indexedDB' || prop === 'caches') return undefined;
      if (prop === 'location') return fakeLoc;
      if (prop === 'document') return docProxy;
      if (Object.prototype.hasOwnProperty.call(scratchProps, prop)) return scratchProps[prop];
      var val = target[prop];
      return (typeof val === 'function' && bindWinMethods.has(prop)) ? val.bind(target) : val;
    },
    set: function (target, prop, value) {
      scratchProps[prop] = value;
      return true;
    },
    has: function (target, prop) {
      if (prop === 'origin' || prop === 'localStorage' || prop === 'sessionStorage' || prop === 'location' || prop === 'document') return true;
      return (prop in scratchProps) || (prop in target);
    }
  });
  return { winProxy: winProxy, scratchProps: scratchProps };
}

function executePlayerScriptInSandbox(patchedCode) {
  var env = createSandboxedWindowEnv();
  var boundCode = String(patchedCode || '').replace(/\bvar\s+window\s*=\s*this\b/g, 'var window=__msWin');
  var runner = new Function(
    '__msWin',
    'with(__msWin){\n' + boundCode + '\nreturn typeof _yt_player!=="undefined"?_yt_player:__msWin._yt_player;\n}'
  );
  return runner.call(env.winProxy, env.winProxy);
}

function executeBotguardSnapshot(bgCode, program, globalName, reply) {
  var env = createSandboxedWindowEnv();
  var runner = new Function('__msWin', 'with(__msWin){\n' + String(bgCode || '') + '\n}');
  runner.call(env.winProxy, env.winProxy);
  var bgObj = env.scratchProps[globalName] || env.winProxy[globalName];
  if (!bgObj || typeof bgObj.a !== 'function') {
    reply({ ok: false, error: 'BotGuard global "' + globalName + '" not initialized' });
    return;
  }
  var settled = false;
  var finishErr = function (e) {
    if (settled) return;
    settled = true;
    reply({ ok: false, error: (e && e.message) ? e.message : String(e) });
  };
  var timer = setTimeout(function () { finishErr('BotGuard snapshot timeout'); }, 8000);
  try {
    bgObj.a(
      program,
      function (snapshotFn, disposeFn) {
        if (typeof snapshotFn !== 'function') {
          clearTimeout(timer);
          finishErr('BotGuard snapshot function missing');
          return;
        }
        var minterArr = [];
        try {
          snapshotFn(function (bgResponse) {
            clearTimeout(timer);
            if (settled) return;
            settled = true;
            var sessionId = null;
            if (typeof minterArr[0] === 'function') {
              sessionId = 'bg_' + Date.now() + '_' + Math.random().toString(36).slice(2, 8);
              botguardMinters.set(sessionId, { factory: minterArr[0], dispose: disposeFn });
              // Evict oldest if > 4 sessions
              if (botguardMinters.size > 4) {
                var oldestKey = botguardMinters.keys().next().value;
                var oldEntry = botguardMinters.get(oldestKey);
                try { if (oldEntry && oldEntry.dispose) oldEntry.dispose(); } catch (_) {}
                botguardMinters.delete(oldestKey);
              }
            } else {
              try { if (typeof disposeFn === 'function') disposeFn(); } catch (_) {}
            }
            reply({
              ok: Boolean(bgResponse),
              bgResponse: bgResponse || null,
              hasMinter: Boolean(sessionId),
              mintSessionId: sessionId
            });
          }, [{}, undefined, minterArr, undefined]);
        } catch (snapErr) {
          clearTimeout(timer);
          finishErr(snapErr);
        }
      },
      true,
      undefined,
      function () {},
      [[], []]
    );
  } catch (e) {
    clearTimeout(timer);
    finishErr(e);
  }
}

window.addEventListener('message', function (event) {
  var msg = event.data;
  if (!msg || !msg.reqId || !msg.type) return;

  var reply = function (payload) {
    try {
      if (event.source && event.source.postMessage) {
        event.source.postMessage(Object.assign({ reqId: msg.reqId }, payload), '*');
      }
    } catch (_) {}
  };

  try {
    if (msg.type === 'PING') {
      reply({ ok: true });
      return;
    }

    if (msg.type === 'LOAD_PLAYER') {
      var jsUrl = msg.jsUrl;
      if (!solverCache.has(jsUrl)) {
        var playerObj = executePlayerScriptInSandbox(msg.patchedCode);
        var solved = bindSolvedFunctionsInSandbox(playerObj, msg.nSites || [], msg.sigSites || []);
        solverCache.set(jsUrl, solved);
      }
      var entry = solverCache.get(jsUrl);
      reply({
        ok: true,
        hasSig: Boolean(entry && entry.solveSig),
        hasN: Boolean(entry && entry.solveN)
      });
      return;
    }

    if (msg.type === 'MINT_BOTGUARD_POT') {
      executeBotguardSnapshot(msg.bgCode, msg.program, msg.globalName, reply);
      return;
    }

    if (msg.type === 'RUN_BOTGUARD_MINTER') {
      var minterEntry = botguardMinters.get(msg.mintSessionId);
      if (!minterEntry || typeof minterEntry.factory !== 'function') {
        reply({ ok: false, error: 'BotGuard minter session not found' });
        return;
      }
      var itBytes = base64ToUint8(msg.integrityToken);
      var minterFn = minterEntry.factory(itBytes);
      if (typeof minterFn !== 'function') {
        reply({ ok: false, error: 'BotGuard integrityToken did not yield minter function' });
        return;
      }
      var idStr = String(msg.identifier || '');
      var idBytes = new TextEncoder().encode(idStr);
      var rawToken = minterFn(idBytes);
      var poToken = (rawToken instanceof Uint8Array) ? uint8ToBase64Url(rawToken) : null;
      reply({ ok: Boolean(poToken), poToken: poToken });
      return;
    }

    if (msg.type === 'DECIPHER_BATCH') {
      var cached = solverCache.get(msg.jsUrl);
      if (!cached) {
        reply({ ok: false, error: 'Player script not loaded' });
        return;
      }
      var items = msg.items || [];
      var results = [];
      for (var i = 0; i < items.length; i++) {
        var item = items[i];
        var sig = null;
        var n = null;
        if (item.s && cached.solveSig) {
          try { sig = cached.solveSig(item.s); } catch (_) {}
        }
        if (item.n && cached.solveN) {
          try { n = cached.solveN(item.n); } catch (_) {}
        }
        results.push({ id: item.id, sig: sig, n: n });
      }
      reply({ ok: true, results: results });
      return;
    }
  } catch (err) {
    reply({ ok: false, error: (err && err.message) ? err.message : String(err) });
  }
});
