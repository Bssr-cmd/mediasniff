package net.mediasniff.android.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Isolated V8 JS sandbox backed by a headless network-blocked Chromium WebView on `https://www.youtube.com/watch`.
 * Hosts exact ports of lib/yt-player-solver.js (`g.d` XOR-diff locator) and sandbox.js (BotGuard + solver runtime)
 * so Android solves YouTube `n`-challenges, `signatureCipher`, and BotGuard WebPO tokens on-device.
 */
class YtJsSandbox(private val appContext: Context) {
    data class PlayerCaps(val ok: Boolean, val hasSig: Boolean, val hasN: Boolean, val sts: Int?)
    data class CipherItem(val id: Int, val s: String?, val n: String?)
    data class SolvedItem(val id: Int, val sig: String?, val n: String?)
    data class BotguardResult(val ok: Boolean, val bgResponse: String?, val mintSessionId: String?, val error: String? = null)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val loadedJsUrls = ConcurrentHashMap.newKeySet<String>()
    private val stsByJsUrl = ConcurrentHashMap<String, Int>()
    private val reqSeq = AtomicLong(0L)

    @Volatile
    private var webView: WebView? = null
    @Volatile
    private var readyDeferred: CompletableDeferred<Boolean>? = null
    private val initLock = Any()

    fun getCachedSts(jsUrl: String): Int? = stsByJsUrl[jsUrl]

    /**
     * Generates a LuanRT/BgUtils WebPO cold-start token usable while SPS === 2
     * or before Waa/GenerateIT finishes.
     */
    fun createColdStartToken(contentBinding: String, clientState: Int = 1): String? {
        if (contentBinding.isBlank()) return null
        val bindingBytes = contentBinding.toByteArray(Charsets.UTF_8)
        val ts = (System.currentTimeMillis() / 1000L).toInt()
        val k0 = Random.nextInt(256).toByte()
        val k1 = Random.nextInt(256).toByte()
        val header = byteArrayOf(
            k0, k1, 0, (clientState and 0xFF).toByte(),
            ((ts ushr 24) and 0xFF).toByte(),
            ((ts ushr 16) and 0xFF).toByte(),
            ((ts ushr 8) and 0xFF).toByte(),
            (ts and 0xFF).toByte()
        )
        val packet = ByteArray(2 + header.size + bindingBytes.size)
        packet[0] = 34
        packet[1] = (header.size + bindingBytes.size).toByte()
        System.arraycopy(header, 0, packet, 2, header.size)
        System.arraycopy(bindingBytes, 0, packet, 2 + header.size, bindingBytes.size)
        for (i in 4 until packet.size) {
            val keyIdx = 2 + ((i - 2) % 2)
            packet[i] = (packet[i].toInt() xor packet[keyIdx].toInt()).toByte()
        }
        return Base64.encodeToString(packet, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    suspend fun ensureReady(): Boolean {
        val cur = readyDeferred
        if (cur != null && cur.isCompleted) {
            return cur.getCompleted()
        }
        val deferred = synchronized(initLock) {
            readyDeferred?.let { return@synchronized it }
            CompletableDeferred<Boolean>().also { d ->
                readyDeferred = d
                mainHandler.post { initWebView(d) }
            }
        }
        return withTimeoutOrNull(8000L) { deferred.await() } ?: false
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView(ready: CompletableDeferred<Boolean>) {
        try {
            val wv = WebView(appContext).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    blockNetworkImage = true
                }
                addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onReply(rawJson: String) {
                        runCatching {
                            val obj = JSONObject(rawJson)
                            val reqId = obj.optString("reqId")
                            if (reqId.isNotBlank()) {
                                pending.remove(reqId)?.complete(obj)
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onSandboxReady() {
                        ready.complete(true)
                    }
                }, "MsSandboxBridge")

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val url = request?.url?.toString().orEmpty()
                        if (url.startsWith("https://www.youtube.com/watch")) return null
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }
            }
            webView = wv
            wv.loadDataWithBaseURL("https://www.youtube.com/watch", SANDBOX_HTML, "text/html", "UTF-8", null)
        } catch (_: Exception) {
            ready.complete(false)
        }
    }

    private suspend fun callSandbox(payload: JSONObject, timeoutMs: Long = 10000L): JSONObject? {
        if (!ensureReady()) return null
        val reqId = "sb_${reqSeq.incrementAndGet()}"
        payload.put("reqId", reqId)
        val def = CompletableDeferred<JSONObject>()
        pending[reqId] = def
        val jsCall = "window.__msSandboxHandle && window.__msSandboxHandle(${JSONObject.quote(payload.toString())});"
        mainHandler.post {
            val wv = webView
            if (wv == null) {
                pending.remove(reqId)?.complete(JSONObject().put("ok", false))
            } else {
                wv.evaluateJavascript(jsCall, null)
            }
        }
        val res = withTimeoutOrNull(timeoutMs) { def.await() }
        if (res == null) pending.remove(reqId)
        return res
    }

    suspend fun loadPlayer(jsUrl: String, jsCode: String): PlayerCaps {
        val stsMatch = Regex("""signatureTimestamp\s*[:=]\s*(\d{5})""").find(jsCode)
        stsMatch?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { stsByJsUrl[jsUrl] = it }

        if (jsUrl in loadedJsUrls) {
            return PlayerCaps(ok = true, hasSig = true, hasN = true, sts = stsByJsUrl[jsUrl])
        }
        val req = JSONObject()
            .put("type", "LOAD_PLAYER_RAW")
            .put("jsUrl", jsUrl)
            .put("jsCode", jsCode)
        val res = callSandbox(req, 12000L)
        val ok = res?.optBoolean("ok", false) == true
        val hasSig = res?.optBoolean("hasSig", false) == true
        val hasN = res?.optBoolean("hasN", false) == true
        if (ok && (hasSig || hasN)) {
            loadedJsUrls.add(jsUrl)
        }
        return PlayerCaps(ok = ok && (hasSig || hasN), hasSig = hasSig, hasN = hasN, sts = stsByJsUrl[jsUrl])
    }

    suspend fun decipherBatch(jsUrl: String, items: List<CipherItem>): Map<Int, SolvedItem> {
        if (items.isEmpty() || jsUrl !in loadedJsUrls) return emptyMap()
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("s", it.s ?: JSONObject.NULL)
                    .put("n", it.n ?: JSONObject.NULL)
            )
        }
        val req = JSONObject()
            .put("type", "DECIPHER_BATCH")
            .put("jsUrl", jsUrl)
            .put("items", arr)
        val res = callSandbox(req, 8000L) ?: return emptyMap()
        if (!res.optBoolean("ok", false)) return emptyMap()
        val resArr = res.optJSONArray("results") ?: return emptyMap()
        val out = HashMap<Int, SolvedItem>(resArr.length())
        for (i in 0 until resArr.length()) {
            val row = resArr.optJSONObject(i) ?: continue
            val id = row.optInt("id", -1)
            if (id < 0) continue
            val sig = row.optString("sig").takeIf { it.isNotBlank() && it != "null" }
            val n = row.optString("n").takeIf { it.isNotBlank() && it != "null" }
            out[id] = SolvedItem(id, sig, n)
        }
        return out
    }

    suspend fun mintBotguardPot(bgCode: String, program: String, globalName: String): BotguardResult {
        val req = JSONObject()
            .put("type", "MINT_BOTGUARD_POT")
            .put("bgCode", bgCode)
            .put("program", program)
            .put("globalName", globalName)
        val res = callSandbox(req, 12000L)
            ?: return BotguardResult(false, null, null, "Sandbox timeout")
        return BotguardResult(
            ok = res.optBoolean("ok", false),
            bgResponse = res.optString("bgResponse").takeIf { it.isNotBlank() && it != "null" },
            mintSessionId = res.optString("mintSessionId").takeIf { it.isNotBlank() && it != "null" },
            error = res.optString("error").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    suspend fun runBotguardMinter(mintSessionId: String, integrityToken: String, identifier: String): String? {
        val req = JSONObject()
            .put("type", "RUN_BOTGUARD_MINTER")
            .put("mintSessionId", mintSessionId)
            .put("integrityToken", integrityToken)
            .put("identifier", identifier)
        val res = callSandbox(req, 5000L) ?: return null
        if (!res.optBoolean("ok", false)) return null
        return res.optString("poToken").takeIf { it.isNotBlank() && it != "null" }
    }

    companion object {
        private val SANDBOX_HTML = """
<!doctype html>
<html>
<head><meta charset="utf-8"></head>
<body>
<script>
(function () {
  var solverCache = new Map();
  var botguardMinters = new Map();

  function uint8ToBase64Url(bytes) {
    var bin = '';
    for (var i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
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

  function prepareSandboxedPlayerScript(jsCode) {
    if (!jsCode || typeof jsCode !== 'string') throw new Error('Empty player JS');
    var dictMatch = jsCode.match(/([a-zA-Z0-9${'$'}_]+\.d)\s*=\s*(['"])([\s\S]+?)\2\.split\(\s*(['"])([\s\S]+?)\4\s*\)/);
    var dictVar = null;
    var dict = null;
    if (dictMatch) {
      dictVar = dictMatch[1];
      try {
        var decodeQuoted = function (q, body) { return Function('return ' + q + body + q)(); };
        var rawStr = decodeQuoted(dictMatch[2], dictMatch[3]);
        var delim = decodeQuoted(dictMatch[4], dictMatch[5]);
        dict = rawStr.split(delim);
      } catch (_) {
        dict = null;
      }
    }

    var nSites = [];
    var sigSites = [];

    function findEnclosingFuncName(pos) {
      var start = Math.max(0, pos - 4000);
      var head = jsCode.slice(start, pos);
      var re = /(?:^|[;,\n\r}\s])([a-zA-Z0-9${'$'}._]+)\s*=\s*function\s*\(([^)]*)\)\s*\{/g;
      var last = null;
      var m;
      while ((m = re.exec(head)) !== null) {
        last = {
          name: m[1],
          params: m[2].split(',').map(function (s) { return s.trim(); }).filter(Boolean),
          bodyStart: start + m.index + m[0].length
        };
      }
      return last;
    }

    if (dict && dictVar) {
      var escapedDictVar = dictVar.replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\${'$'}&');
      var setIdx = dict.indexOf('set');
      var nIdx = dict.indexOf('n');
      var splitIdx = dict.indexOf('split');
      var joinIdx = dict.indexOf('join');
      var emptyIdx = dict.indexOf('');

      if (setIdx >= 0 && nIdx >= 0) {
        var targetDiff = setIdx ^ nIdx;
        var setRe = new RegExp('\\[' + escapedDictVar + '\\[([a-zA-Z0-9${'$'}_]+)\\^(\\d+)\\]\\]\\(' + escapedDictVar + '\\[\\1\\^(\\d+)\\]\\s*,\\s*([a-zA-Z0-9${'$'}_]+)', 'g');
        var mSet;
        while ((mSet = setRe.exec(jsCode)) !== null) {
          var a = parseInt(mSet[2], 10);
          var b = parseInt(mSet[3], 10);
          if ((a ^ b) === targetDiff) {
            var fKey = a ^ setIdx;
            if (dict[fKey ^ a] === 'set' && dict[fKey ^ b] === 'n') {
              var enc = findEnclosingFuncName(mSet.index);
              if (enc) nSites.push({ fn: enc.name, paramCount: enc.params.length, fKey: fKey, kind: 'set_n' });
            }
          }
        }
      }

      if (splitIdx >= 0 && emptyIdx >= 0 && joinIdx >= 0) {
        var splitEmptyDiff = splitIdx ^ emptyIdx;
        var splitRe = new RegExp('\\[' + escapedDictVar + '\\[([a-zA-Z0-9${'$'}_]+)\\^(\\d+)\\]\\]\\(' + escapedDictVar + '\\[\\1\\^(\\d+)\\]\\)', 'g');
        var mSpl;
        while ((mSpl = splitRe.exec(jsCode)) !== null) {
          var sa = parseInt(mSpl[2], 10);
          var sb = parseInt(mSpl[3], 10);
          if ((sa ^ sb) !== splitEmptyDiff) continue;
          var sfKey = sa ^ splitIdx;
          if (dict[sfKey ^ sa] !== 'split' || dict[sfKey ^ sb] !== '') continue;
          var joinXor = sfKey ^ joinIdx;
          var emptyXor = sfKey ^ emptyIdx;
          var vEsc = mSpl[1].replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\${'$'}&');
          var windowStr = jsCode.slice(mSpl.index, mSpl.index + 800);
          var joinNeedleRe = new RegExp('\\[' + escapedDictVar + '\\[' + vEsc + '\\^' + joinXor + '\\]\\]\\(' + escapedDictVar + '\\[' + vEsc + '\\^' + emptyXor + '\\]\\)');
          if (joinNeedleRe.test(windowStr)) {
            var senc = findEnclosingFuncName(mSpl.index);
            if (senc && !sigSites.some(function (s) { return s.fn === senc.name && s.fKey === sfKey; })) {
              sigSites.push({ fn: senc.name, paramCount: senc.params.length, fKey: sfKey, kind: 'split_join' });
            }
          }
        }
      }
    }

    var seenFns = new Set(nSites.map(function (s) { return s.fn; }).concat(sigSites.map(function (s) { return s.fn; })).filter(Boolean));
    var exportsObjLines = Array.from(seenFns)
      .map(function (fn) { return 'try{if(typeof ' + fn + '==="function")g.__msFns[' + JSON.stringify(fn) + ']=' + fn + ';}catch(_){}'; })
      .join('');
    var injectFooter = ';(typeof g!=="undefined"?g:(_yt_player)).__msFns={};' + exportsObjLines;
    var iifeCloseIdx = jsCode.lastIndexOf('})(_yt_player);');
    var patchedCode = iifeCloseIdx !== -1
      ? jsCode.slice(0, iifeCloseIdx) + injectFooter + jsCode.slice(iifeCloseIdx)
      : jsCode + injectFooter;
    return { patchedCode: patchedCode, nSites: nSites, sigSites: sigSites };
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
          var mockUrl = { set: function (k, v) { if (k === 'n' && typeof v === 'string') captured = v; } };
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
                  if (typeof sOut !== 'string' || !sOut) throw new Error('Sig solver returned empty');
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
                if (botguardMinters.size > 4) {
                  var oldestKey = botguardMinters.keys().next().value;
                  var oldEntry = botguardMinters.get(oldestKey);
                  try { if (oldEntry && oldEntry.dispose) oldEntry.dispose(); } catch (_) {}
                  botguardMinters.delete(oldestKey);
                }
              } else {
                try { if (typeof disposeFn === 'function') disposeFn(); } catch (_) {}
              }
              reply({ ok: Boolean(bgResponse), bgResponse: bgResponse || null, mintSessionId: sessionId });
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

  window.__msSandboxHandle = function (rawJson) {
    var msg;
    try { msg = JSON.parse(rawJson); } catch (_) { return; }
    var reply = function (payload) {
      try {
        MsSandboxBridge.onReply(JSON.stringify(Object.assign({ reqId: msg.reqId }, payload)));
      } catch (_) {}
    };
    try {
      if (msg.type === 'LOAD_PLAYER_RAW') {
        var jsUrl = msg.jsUrl;
        if (!solverCache.has(jsUrl)) {
          var prep = prepareSandboxedPlayerScript(msg.jsCode);
          var playerObj = executePlayerScriptInSandbox(prep.patchedCode);
          var solved = bindSolvedFunctionsInSandbox(playerObj, prep.nSites, prep.sigSites);
          solverCache.set(jsUrl, solved);
        }
        var entry = solverCache.get(jsUrl);
        reply({ ok: true, hasSig: Boolean(entry && entry.solveSig), hasN: Boolean(entry && entry.solveN) });
        return;
      }
      if (msg.type === 'DECIPHER_BATCH') {
        var cached = solverCache.get(msg.jsUrl);
        if (!cached) { reply({ ok: false, error: 'Player script not loaded' }); return; }
        var items = msg.items || [];
        var results = [];
        for (var i = 0; i < items.length; i++) {
          var item = items[i];
          var sig = null;
          var n = null;
          if (item.s && cached.solveSig) { try { sig = cached.solveSig(item.s); } catch (_) {} }
          if (item.n && cached.solveN) { try { n = cached.solveN(item.n); } catch (_) {} }
          results.push({ id: item.id, sig: sig, n: n });
        }
        reply({ ok: true, results: results });
        return;
      }
      if (msg.type === 'MINT_BOTGUARD_POT') {
        executeBotguardSnapshot(msg.bgCode, msg.program, msg.globalName, reply);
        return;
      }
      if (msg.type === 'RUN_BOTGUARD_MINTER') {
        var me = botguardMinters.get(msg.mintSessionId);
        if (!me || typeof me.factory !== 'function') {
          reply({ ok: false, error: 'Minter session missing' });
          return;
        }
        var itBytes = base64ToUint8(msg.integrityToken);
        var mFn = me.factory(itBytes);
        if (typeof mFn !== 'function') {
          reply({ ok: false, error: 'Invalid integrityToken' });
          return;
        }
        var idBytes = new TextEncoder().encode(String(msg.identifier || ''));
        var rawTok = mFn(idBytes);
        var poTok = (rawTok instanceof Uint8Array) ? uint8ToBase64Url(rawTok) : null;
        reply({ ok: Boolean(poTok), poToken: poTok });
        return;
      }
    } catch (err) {
      reply({ ok: false, error: (err && err.message) ? err.message : String(err) });
    }
  };

  try { MsSandboxBridge.onSandboxReady(); } catch (_) {}
})();
</script>
</body>
</html>
        """.trimIndent()
    }
}
