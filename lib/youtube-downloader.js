/**
 * MediaSniff — YouTube Downloader
 * 
 * Features:
 * 1. Direct YouTube watch page scraping.
 * 2. Static signature deciphering interpreter (MV3 CSP compliant, eval-free).
 * 3. Fallback proxy resolution via dynamic Invidious and Piped APIs.
 */

function parseCipher(cipherStr) {
  const params = {};
  const parts = cipherStr.split('&');
  for (const part of parts) {
    const equalIdx = part.indexOf('=');
    if (equalIdx > 0) {
      const key = decodeURIComponent(part.substring(0, equalIdx));
      const val = decodeURIComponent(part.substring(equalIdx + 1));
      params[key] = val;
    }
  }
  return {
    url: params.url,
    s: params.s,
    sp: params.sp || 'sig'
  };
}

export class YouTubeDownloader {
  // Fallback Invidious API instances in case tracker is offline
  static INVIDIOUS_INSTANCES = [
    'https://invidious.jing.rocks',
    'https://invidious.nerdvpn.de',
    'https://invidious.lunar.icu',
    'https://yewtu.be',
    'https://invidious.projectsegfaut.de',
    'https://inv.nadeko.net',
    'https://vid.puffyan.us',
    'https://invidious.privacyredirect.com',
    'https://iv.nbooo.com',
  ];

  // Piped API instances (alternative)
  static PIPED_INSTANCES = [
    // External API endpoints removed — defunct services
    'https://api.piped.privacydev.net',
  ];

  static _decipherCache = null;
  static _visitorDataCache = null; // { value, fetchedAt }

  static async getVisitorData(videoId = 'dQw4w9WgXcQ', hintVisitorData = null) {
    const now = Date.now();
    if (this._visitorDataCache && (now - this._visitorDataCache.fetchedAt) < 15 * 60 * 1000) {
      return this._visitorDataCache.value;
    }
    if (hintVisitorData && typeof hintVisitorData === 'string') {
      this._visitorDataCache = { value: hintVisitorData, fetchedAt: now };
      return hintVisitorData;
    }
    const urls = [
      `https://www.youtube.com/watch?v=${videoId}`,
      `https://www.youtube.com/embed/${videoId}`,
    ];
    for (const url of urls) {
      try {
        const controller = new AbortController();
        const timeout = setTimeout(() => controller.abort(), 5000);
        const resp = await fetch(url, { signal: controller.signal, credentials: 'omit' });
        clearTimeout(timeout);
        if (resp.ok) {
          const html = await resp.text();
          const match = html.match(/"visitorData"\s*:\s*"([^"]+)"/);
          if (match && match[1]) {
            this._visitorDataCache = { value: match[1], fetchedAt: now };
            return match[1];
          }
        }
      } catch (e) {
        console.warn('[YouTubeDownloader] Failed to fetch visitorData:', e.message);
      }
    }
    return null;
  }

  // Cobalt API instances (final fallback)
  static COBALT_INSTANCES = [
    'https://api.cobalt.tools',
    'https://cobalt-api.kwiatekmiki.com',
  ];

  /**
   * Dynamically fetch healthy Invidious instances from the official tracker
   */
  static async fetchActiveInstances() {
    try {
      const controller = new AbortController();
      const timeout = setTimeout(() => controller.abort(), 6000);

      const resp = await fetch('https://api.invidious.io/instances.json?sort_by=type,api,users', {
        signal: controller.signal,
        headers: { 'Accept': 'application/json' }
      });
      clearTimeout(timeout);

      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const instances = await resp.json();

      const working = [];
      for (const [domain, info] of instances) {
        if (info.type === 'https' && info.monitor && info.monitor.down === false) {
          working.push({
            uri: info.uri || `https://${domain}`,
            uptime: info.monitor.uptime || 0
          });
        }
      }

      // Sort by uptime descending
      working.sort((a, b) => b.uptime - a.uptime);
      return working.map(w => w.uri);
    } catch (e) {
      console.warn('[MediaSniff] Failed to fetch dynamic Invidious instances, using fallbacks:', e.message);
      return [];
    }
  }

  static async _setClientHeaders(headersCfg) {
    try {
      if (typeof chrome !== 'undefined' && chrome.runtime?.sendMessage) {
        await new Promise((resolve) => {
          chrome.runtime.sendMessage({ type: 'SET_YT_CLIENT_HEADERS', ...headersCfg }, () => {
            if (chrome.runtime.lastError) {}
            resolve();
          });
        });
      }
    } catch (_) {}
  }

  static async _clearClientHeaders() {
    try {
      if (typeof chrome !== 'undefined' && chrome.runtime?.sendMessage) {
        await new Promise((resolve) => {
          chrome.runtime.sendMessage({ type: 'CLEAR_YT_CLIENT_HEADERS' }, () => {
            if (chrome.runtime.lastError) {}
            resolve();
          });
        });
      }
    } catch (_) {}
  }

  /**
   * YouTube Innertube API — tries multiple client configurations.
   * VISIONOS (1.02) with visitorData returns unthrottled direct HTTPS MP4/M4A URLs
   * without PO tokens or JS ciphering; IOS / ANDROID_VR / ANDROID / TVHTML5 / WEB are fallbacks.
   */
  static async getInnertubeStreams(videoId, { skipClients = [], hintVisitorData = null } = {}) {
    const skipSet = new Set(skipClients);
    const visitorData = await this.getVisitorData(videoId, hintVisitorData);
    const clients = [
      {
        clientName: 'VISIONOS',
        clientVersion: '1.02',
        clientId: '101',
        deviceMake: 'Apple',
        deviceModel: 'RealityDevice17,1',
        osName: 'visionOS',
        osVersion: '26.5.23O471',
        userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15',
        origin: '__REMOVE__',
        referer: '__REMOVE__',
        requiresVisitorData: true,
        hl: 'en',
        gl: 'US',
      },
      {
        clientName: 'IOS',
        clientVersion: '21.02.3',
        clientId: '5',
        deviceMake: 'Apple',
        deviceModel: 'iPhone16,2',
        osName: 'iPhone',
        osVersion: '18.3.2.22D82',
        userAgent: 'com.google.ios.youtube/21.02.3 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)',
        origin: '__REMOVE__',
        referer: '__REMOVE__',
        hl: 'en',
        gl: 'US',
      },
      {
        clientName: 'ANDROID_VR',
        clientVersion: '1.65.10',
        clientId: '28',
        deviceMake: 'Oculus',
        deviceModel: 'Quest 3',
        androidSdkVersion: 32,
        osName: 'Android',
        osVersion: '12L',
        userAgent: 'com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip',
        origin: '__REMOVE__',
        referer: '__REMOVE__',
        hl: 'en',
        gl: 'US',
      },
      {
        clientName: 'ANDROID',
        clientVersion: '21.02.35',
        clientId: '3',
        androidSdkVersion: 30,
        osName: 'Android',
        osVersion: '11',
        userAgent: 'com.google.android.youtube/21.02.35 (Linux; U; Android 11) gzip',
        origin: '__REMOVE__',
        referer: '__REMOVE__',
        hl: 'en',
        gl: 'US',
      },
      {
        clientName: 'TVHTML5',
        clientVersion: '7.20260114.12.00',
        clientId: '7',
        userAgent: 'Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)',
        origin: 'https://www.youtube.com',
        referer: 'https://www.youtube.com/tv',
        hl: 'en',
        gl: 'US',
      },
      {
        clientName: 'WEB',
        clientVersion: '2.20260114.08.00',
        clientId: '1',
        origin: 'https://www.youtube.com',
        referer: 'https://www.youtube.com/',
        hl: 'en',
        gl: 'US',
      },
    ];

    for (const client of clients) {
      if (skipSet.has(client.clientName)) continue;
      if (client.requiresVisitorData && !visitorData) continue;
      try {
        const controller = new AbortController();
        const timeout = setTimeout(() => controller.abort(), 5000);

        const clientPayload = {
          clientName: client.clientName,
          clientVersion: client.clientVersion,
          hl: client.hl,
          gl: client.gl,
        };
        if (client.deviceMake) clientPayload.deviceMake = client.deviceMake;
        if (client.deviceModel) clientPayload.deviceModel = client.deviceModel;
        if (client.androidSdkVersion) clientPayload.androidSdkVersion = client.androidSdkVersion;
        if (client.osName) clientPayload.osName = client.osName;
        if (client.osVersion) clientPayload.osVersion = client.osVersion;
        if (client.userAgent) clientPayload.userAgent = client.userAgent;
        if (visitorData) clientPayload.visitorData = visitorData;

        const body = {
          videoId,
          context: {
            client: clientPayload,
          },
          contentCheckOk: true,
          racyCheckOk: true,
        };

        const headers = {
          'Content-Type': 'application/json',
          'X-YouTube-Client-Name': client.clientId,
          'X-YouTube-Client-Version': client.clientVersion,
        };
        if (visitorData) {
          headers['X-Goog-Visitor-Id'] = visitorData;
        }

        await this._setClientHeaders({
          userAgent: client.userAgent || null,
          origin: client.origin || null,
          referer: client.referer || null,
        });

        console.log(`[YouTubeDownloader] Trying innertube client: ${client.clientName}`);
        const resp = await fetch(
          'https://www.youtube.com/youtubei/v1/player?prettyPrint=false',
          {
            method: 'POST',
            credentials: client.clientName === 'WEB' ? 'same-origin' : 'omit',
            headers,
            body: JSON.stringify(body),
            signal: controller.signal,
          }
        );
        clearTimeout(timeout);

        if (!resp.ok) {
          console.warn(`[YouTubeDownloader] Innertube ${client.clientName}: HTTP ${resp.status}`);
          continue;
        }

        const data = await resp.json();
        if (data.playabilityStatus?.status !== 'OK') {
          console.warn(`[YouTubeDownloader] Innertube ${client.clientName}: playability ${data.playabilityStatus?.status}`);
          continue;
        }

        const streamingData = data.streamingData;
        if (!streamingData) continue;

        const adaptiveFormats = streamingData.adaptiveFormats || [];
        const formats = streamingData.formats || [];
        const allFormats = [...adaptiveFormats, ...formats];

        // Check if we have any formats with direct URLs (no cipher)
        const hasDirectUrls = allFormats.some(f => f.url && !f.signatureCipher && !f.cipher);
        if (!hasDirectUrls) {
          console.warn(`[YouTubeDownloader] Innertube ${client.clientName}: all formats require cipher, trying next client...`);
          continue;
        }

        console.log(`[YouTubeDownloader] Innertube ${client.clientName}: got ${allFormats.length} formats with direct URLs`);
        return {
          playerResponse: data,
          jsUrl: null,
          clientName: client.clientName,
          clientUserAgent: client.userAgent || null,
          clientOrigin: client.origin || null,
          clientReferer: client.referer || null,
        };
      } catch (e) {
        console.warn(`[YouTubeDownloader] Innertube ${client.clientName} failed:`, e.message);
      }
    }
    return null;
  }

  /**
   * Cobalt.tools API — open-source video download service
   */
  static async getCobaltUrl(videoUrl, quality = '1080') {
    for (const instance of this.COBALT_INSTANCES) {
      try {
        const controller = new AbortController();
        const timeout = setTimeout(() => controller.abort(), 15000);

        console.log(`[YouTubeDownloader] Trying cobalt instance: ${instance}`);
        const resp = await fetch(instance, {
          method: 'POST',
          headers: {
            'Accept': 'application/json',
            'Content-Type': 'application/json',
          },
          body: JSON.stringify({
            url: videoUrl,
            videoQuality: quality,
            filenameStyle: 'pretty',
            downloadMode: 'auto',
          }),
          signal: controller.signal,
        });
        clearTimeout(timeout);

        if (!resp.ok) {
          console.warn(`[YouTubeDownloader] Cobalt ${instance}: HTTP ${resp.status}`);
          continue;
        }

        const data = await resp.json();
        if (data.status === 'tunnel' || data.status === 'redirect' || data.status === 'stream' || data.url) {
          console.log(`[YouTubeDownloader] Cobalt resolved: ${data.status || 'url'}`);
          return {
            url: data.url,
            filename: data.filename || null,
            isCombined: true,
          };
        } else if (data.status === 'picker' && data.picker?.length > 0) {
          // Multiple options — pick the first video
          const videoItem = data.picker.find(p => p.type === 'video') || data.picker[0];
          return {
            url: videoItem.url,
            filename: data.filename || null,
            isCombined: true,
          };
        }
        console.warn(`[YouTubeDownloader] Cobalt ${instance}: unexpected status ${data.status}`);
      } catch (e) {
        console.warn(`[YouTubeDownloader] Cobalt ${instance} failed:`, e.message);
      }
    }
    return null;
  }

  /**
   * Directly scrape YouTube watch page and retrieve player config & JS assets
   */
  static async getDirectStreams(videoId) {
    try {
      const url = `https://www.youtube.com/watch?v=${videoId}&bpctr=9999999999&has_verified=1`;
      console.log(`[YouTubeDownloader] Scrape request: ${url}`);
      const resp = await fetch(url, {
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36',
          'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
          'Accept-Language': 'en-US,en;q=0.5'
        }
      });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const html = await resp.text();

      // 1. Extract ytInitialPlayerResponse JSON
      const playerResponseMatch = html.match(/ytInitialPlayerResponse\s*=\s*(\{.+?\});\s*(?:var\s|script)/)
        || html.match(/ytInitialPlayerResponse\s*=\s*(\{.+?\});/)
        || html.match(/var\s+ytInitialPlayerResponse\s*=\s*(\{.+?\});/);

      if (!playerResponseMatch) {
        throw new Error('ytInitialPlayerResponse not found in page source');
      }

      const playerResponse = JSON.parse(playerResponseMatch[1]);
      const streamingData = playerResponse.streamingData;
      const videoDetails = playerResponse.videoDetails;

      if (!streamingData) {
        throw new Error('No streamingData found in player response');
      }

      // 2. Extract player JS asset URL
      const assetsMatch = html.match(/"jsUrl"\s*:\s*"([^"]+)"/)
        || html.match(/href="([^"]+base\.js)"/)
        || html.match(/"assets"\s*:\s*\{\s*"js"\s*:\s*"([^"]+)"/)
        || html.match(/\/s\/player\/[a-zA-Z0-9_-]+\/player_ias\.vflset\/[a-zA-Z0-9_/-]+\/base\.js/);

      let jsUrl = null;
      if (assetsMatch) {
        jsUrl = assetsMatch[1] || assetsMatch[0];
        if (jsUrl.startsWith('//')) jsUrl = 'https:' + jsUrl;
        else if (jsUrl.startsWith('/')) jsUrl = 'https://www.youtube.com' + jsUrl;
      }

      return { playerResponse, jsUrl };
    } catch (e) {
      console.warn('[YouTubeDownloader] Scrape failed:', e.message);
      return null;
    }
  }

  /**
   * Parses base.js to dynamically rebuild the decipher function without eval/new Function.
   *
   * Supports two extraction pipelines:
   *   Pipeline C (primary):  2026/06+ c-array + Nx-style helper + iv/Ta XOR-obfuscated decipher
   *   Pipeline B (fallback): Classic dot-notation split("") → helper.method(a,N) → join("")
   */
  static async getDecipherFunction(jsUrl) {
    if (this._decipherCache && this._decipherCache.jsUrl === jsUrl) {
      return this._decipherCache.decipher;
    }

    if (!jsUrl) return null;

    try {
      console.log('[YouTubeDownloader] Fetching player JS asset:', jsUrl);
      const resp = await fetch(jsUrl);
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const js = await resp.text();

      // ─── Pipeline C: c-array + Nx-style helper + iv/Ta XOR decipher (2026/06+) ───
      try {
        console.log('[YouTubeDownloader] Attempting Pipeline C (c-array XOR decipher)...');

        // 1. Extract the global `c` array — defined near the top of base.js as:
        //    var c = "str1{str2{str3{...".split("{")  OR  c = "...".split("{")
        //    The separator can be { or ; depending on the build.
        const cArrayMatch = js.match(/(?:var\s+)?c\s*=\s*"([^"]{100,})"/)
          || js.match(/(?:var\s+)?c\s*=\s*'([^']{100,})'/);
        if (!cArrayMatch) throw new Error('c-array not found');

        // Detect separator from the .split() call following the string
        const cContext = js.substring(cArrayMatch.index, cArrayMatch.index + cArrayMatch[0].length + 30);
        const sepMatch = cContext.match(/\.split\(\s*"([^"]*)"/);
        const sep = sepMatch ? sepMatch[1] : '{';
        const cArray = cArrayMatch[1].split(sep);
        console.log(`[YouTubeDownloader] c-array: ${cArray.length} elements, sep='${sep}'`);

        // Identify key c-array indices for operations
        const spliceIdx = cArray.indexOf('splice');
        const reverseIdx = cArray.indexOf('reverse');
        const lengthIdx = cArray.indexOf('length');
        const splitIdx = cArray.indexOf('split');
        const joinIdx = cArray.indexOf('join');
        if (spliceIdx === -1 || reverseIdx === -1 || lengthIdx === -1) {
          throw new Error('c-array missing required method names');
        }
        console.log(`[YouTubeDownloader] c-array indices: splice=${spliceIdx}, reverse=${reverseIdx}, length=${lengthIdx}, split=${splitIdx}, join=${joinIdx}`);

        // 2. Find the helper object (e.g. Nx) — it's an object whose methods
        //    reference c[spliceIdx], c[reverseIdx], c[lengthIdx] for the three
        //    classic operations (splice, reverse, swap).
        //    Pattern: Nx={name1:function(R,K){...R[0]...R[K%R[c[lengthIdx]]]...}, name2:function(R){R[c[reverseIdx]]()}, name3:function(R,K){R[c[spliceIdx]](0,K)}}
        const helperRegex = new RegExp(
          `([a-zA-Z0-9$_]+)\\s*=\\s*\\{\\s*` +
          `([a-zA-Z0-9$_]+)\\s*:\\s*function\\s*\\([^)]*\\)\\s*\\{[^}]*c\\[${lengthIdx}\\][^}]*\\}\\s*,\\s*` +
          `([a-zA-Z0-9$_]+)\\s*:\\s*function\\s*\\([^)]*\\)\\s*\\{[^}]*c\\[${reverseIdx}\\][^}]*\\}\\s*,\\s*` +
          `([a-zA-Z0-9$_]+)\\s*:\\s*function\\s*\\([^)]*\\)\\s*\\{[^}]*c\\[${spliceIdx}\\][^}]*\\}`
        );
        // Also try reverse order: splice, swap, reverse  OR  splice, reverse, swap etc.
        let helperMatch = js.match(helperRegex);

        // If the first regex didn't match, try a more flexible approach:
        // Find any object with exactly 3 methods that reference c[spliceIdx], c[reverseIdx], c[lengthIdx]
        if (!helperMatch) {
          const flexRegex = new RegExp(
            `([a-zA-Z0-9$_]+)\\s*=\\s*\\{\\s*` +
            `([a-zA-Z0-9$_]+)\\s*:\\s*function[^}]+\\}\\s*,\\s*` +
            `([a-zA-Z0-9$_]+)\\s*:\\s*function[^}]+\\}\\s*,\\s*` +
            `([a-zA-Z0-9$_]+)\\s*:\\s*function[^}]+\\}`,
            'g'
          );
          let flexMatch;
          while ((flexMatch = flexRegex.exec(js)) !== null) {
            const objBody = flexMatch[0];
            if (objBody.includes(`c[${spliceIdx}]`) && objBody.includes(`c[${reverseIdx}]`) && objBody.includes(`c[${lengthIdx}]`)) {
              helperMatch = flexMatch;
              break;
            }
          }
        }

        if (!helperMatch) throw new Error('Helper object (Nx-style) not found');

        const helperObjName = helperMatch[1];
        // Map each method name to its operation by inspecting which c[] index it uses
        const helperBody = helperMatch[0];
        const helperMethodNames = [helperMatch[2], helperMatch[3], helperMatch[4]];
        const helperOps = {};

        for (const methodName of helperMethodNames) {
          // Extract this method's body from the helper
          const methodBodyRegex = new RegExp(
            `${methodName}\\s*:\\s*function\\s*\\([^)]*\\)\\s*\\{([^}]+)\\}`
          );
          const bodyMatch = helperBody.match(methodBodyRegex);
          if (!bodyMatch) continue;
          const body = bodyMatch[1];

          if (body.includes(`c[${reverseIdx}]`)) {
            helperOps[methodName] = 'reverse';
          } else if (body.includes(`c[${spliceIdx}]`)) {
            helperOps[methodName] = 'splice';
          } else if (body.includes(`c[${lengthIdx}]`)) {
            helperOps[methodName] = 'swap';
          }
        }
        console.log(`[YouTubeDownloader] Helper '${helperObjName}' ops:`, JSON.stringify(helperOps));

        // Build reverse map: c-array value -> operation
        const cValueToOp = {};
        for (const [name, op] of Object.entries(helperOps)) {
          cValueToOp[name] = op;
        }

        // 3. Find the entry function that sets "alr" and calls the decipher with
        //    XOR constants.  Pattern:
        //    Ta=function(R,K="",x=""){R=new g.N0(R,!0);R.set("alr","yes");
        //        x&&(x=iv(21,595,Rg(30,1091,x)),R[c[22]](K,K2(43,6163,x)));return R}
        //    We need: the decipher function name (iv) and its two constant args.
        const entryMatch = js.match(
          /([a-zA-Z0-9$_]+)\s*=\s*function\s*\([^)]*\)\s*\{[^}]*\.set\(\s*"alr"\s*,\s*"yes"\s*\)[^}]*?([a-zA-Z0-9$_]+)\s*\(\s*(\d+)\s*,\s*(\d+)\s*,\s*[a-zA-Z0-9$_]+\s*\(\s*\d+\s*,\s*\d+\s*,\s*[a-zA-Z0-9$_]+\s*\)\s*\)[^}]*\}/
        );
        if (!entryMatch) throw new Error('Entry function (Ta-style with "alr") not found');

        const entryFuncName = entryMatch[1];
        const decipherFuncName = entryMatch[2];
        const rConst = parseInt(entryMatch[3]);
        const kConst = parseInt(entryMatch[4]);
        const S = kConst ^ rConst;
        console.log(`[YouTubeDownloader] Entry '${entryFuncName}': decipher='${decipherFuncName}', R=${rConst}, K=${kConst}, S=${S}`);

        // 4. Find the decipher function (iv) and extract operations.
        //    The function body contains a block with:
        //      var t = x[c[S^A]](c[S^B])     // split("")
        //      Helper[c[S^C]](t, arg)         // operation calls
        //      ...
        //      p = t[c[S^D]](c[S^E])          // join("")
        const decipherDefRegex = new RegExp(`\\b${decipherFuncName}\\s*=\\s*function\\s*\\(`);
        const decipherDefMatch = js.match(decipherDefRegex);
        if (!decipherDefMatch) throw new Error(`Decipher function '${decipherFuncName}' definition not found`);

        // Extract function body (up to 5000 chars should be plenty)
        const decipherBody = js.substring(decipherDefMatch.index, decipherDefMatch.index + 5000);

        // Find all Helper[c[S^N]](t, arg) calls in the decipher body
        const helperEscaped = helperObjName.replace(/[$]/g, '\\$');
        const callRegex = new RegExp(
          `${helperEscaped}\\[c\\[S\\^(\\d+)\\]\\]\\(\\s*[a-zA-Z0-9$_]+\\s*(?:,\\s*(?:(\\d+)|S\\^(\\d+)))?\\s*\\)`,
          'g'
        );

        let callMatch;
        const instructions = [];
        while ((callMatch = callRegex.exec(decipherBody)) !== null) {
          const methodXor = parseInt(callMatch[1]);
          const methodCIdx = S ^ methodXor;
          const methodName = cArray[methodCIdx];
          const op = cValueToOp[methodName];

          let argVal = 0;
          if (callMatch[2]) {
            argVal = parseInt(callMatch[2]);
          } else if (callMatch[3]) {
            argVal = S ^ parseInt(callMatch[3]);
          }

          if (op) {
            instructions.push({ op, arg: argVal });
          } else {
            console.warn(`[YouTubeDownloader] Unknown helper method '${methodName}' at c[${methodCIdx}]`);
          }
        }

        if (instructions.length > 0) {
          console.log(`[YouTubeDownloader] Pipeline C: extracted ${instructions.length} decipher operations!`);
          for (const inst of instructions) {
            console.log(`[YouTubeDownloader]   ${inst.op}(${inst.arg})`);
          }

          const decipher = (sig) => {
            let arr = sig.split('');
            for (const inst of instructions) {
              if (inst.op === 'reverse') {
                arr.reverse();
              } else if (inst.op === 'splice') {
                arr.splice(0, inst.arg);
              } else if (inst.op === 'swap') {
                const idx = inst.arg % arr.length;
                const tmp = arr[0];
                arr[0] = arr[idx];
                arr[idx] = tmp;
              }
            }
            return arr.join('');
          };

          this._decipherCache = { jsUrl, decipher };
          return decipher;
        }
        throw new Error('No decipher operations extracted from Pipeline C');
      } catch (err) {
        console.warn('[YouTubeDownloader] Pipeline C failed:', err.message);
      }

      // ─── Pipeline B (fallback): Classic dot-notation split/join decipher ───
      // Pattern: funcName=function(a){a=a.split("");helper.method(a,N);...;return a.join("")}
      const funcMatch =
        js.match(/([a-zA-Z0-9$_]+)\s*=\s*function\(([a-zA-Z0-9$_]+)\)\{\s*\2\s*=\s*\2\.split\(\s*(?:""|'')\s*\);\s*([^\}]+)\s*return\s+\2\.join\(\s*(?:""|'')\s*\)\s*\}/)
        || js.match(/function\s+([a-zA-Z0-9$_]+)\(([a-zA-Z0-9$_]+)\)\{\s*\2\s*=\s*\2\.split\(\s*(?:""|'')\s*\);\s*([^\}]+)\s*return\s+\2\.join\(\s*(?:""|'')\s*\)\s*\}/)
        || js.match(/([a-zA-Z0-9$_]+)\s*=\s*\(([a-zA-Z0-9$_]+)\)\s*=>\s*\{\s*\2\s*=\s*\2\.split\(\s*(?:""|'')\s*\);\s*([^\}]+)\s*return\s+\2\.join\(\s*(?:""|'')\s*\)\s*\}/);

      if (!funcMatch) {
        throw new Error('No decipher function pattern found (Pipeline B)');
      }

      const funcBody = funcMatch[3];

      // Parse instruction sequences: helper.method(a, N)
      const stmtRegex = /([a-zA-Z0-9$_]+)\.([a-zA-Z0-9$_]+)\(\s*[a-zA-Z0-9$_]+\s*,\s*(\d+)\s*\)/g;
      let stmtMatch;
      const instructions = [];
      let helperName = null;

      while ((stmtMatch = stmtRegex.exec(funcBody)) !== null) {
        helperName = stmtMatch[1];
        instructions.push({
          methodName: stmtMatch[2],
          param: parseInt(stmtMatch[3])
        });
      }

      if (!helperName || instructions.length === 0) {
        throw new Error('Could not parse decipher instructions (Pipeline B)');
      }

      // Extract the helper object definition
      const helperEscaped = helperName.replace(/[$]/g, '\\$');
      const helperStartRegex = new RegExp(`(?:var\\s+|const\\s+|let\\s+|\\b)${helperEscaped}\\s*=\\s*\\{`);
      const startMatch = js.match(helperStartRegex);
      if (!startMatch) {
        throw new Error(`Helper object ${helperName} start not found`);
      }

      const startIdx = startMatch.index + startMatch[0].length - 1;
      let braceCount = 1;
      let endIdx = startIdx + 1;
      while (braceCount > 0 && endIdx < js.length) {
        const char = js[endIdx];
        if (char === '{') braceCount++;
        else if (char === '}') braceCount--;
        endIdx++;
      }

      if (braceCount > 0) {
        throw new Error(`Unmatched braces for helper object ${helperName}`);
      }

      const helperBody = js.substring(startIdx + 1, endIdx - 1);

      // Map helper methods to operations
      const methodRegex = /([a-zA-Z0-9$_]+)\s*(?::\s*function\s*\([^)]*\)|:\s*\([^)]*\)\s*=>|\([^)]*\))\s*\{([^}]+)\}/g;
      let methodMatch;
      const methodsMap = Object.create(null);

      while ((methodMatch = methodRegex.exec(helperBody)) !== null) {
        const name = methodMatch[1];
        if (name === '__proto__' || name === 'constructor' || name === 'prototype') continue;
        const body = methodMatch[2];

        if (body.includes('.reverse')) {
          methodsMap[name] = 'reverse';
        } else if (body.includes('.splice') || body.includes('.slice')) {
          methodsMap[name] = 'slice';
        } else {
          methodsMap[name] = 'swap';
        }
      }

      const decipher = (sig) => {
        let arr = sig.split('');
        for (const inst of instructions) {
          const op = methodsMap[inst.methodName];
          const val = inst.param;
          if (!op) continue;

          if (op === 'reverse') {
            arr.reverse();
          } else if (op === 'slice') {
            arr.splice(0, val);
          } else if (op === 'swap') {
            const tmp = arr[0];
            arr[0] = arr[val % arr.length];
            arr[val % arr.length] = tmp;
          }
        }
        return arr.join('');
      };

      this._decipherCache = { jsUrl, decipher };
      console.log('[YouTubeDownloader] Decipher extracted via Pipeline B (classic)!');
      return decipher;
    } catch (e) {
      console.error('[YouTubeDownloader] Signature extraction failed:', e.message);
      return null;
    }
  }

  /**
   * Get direct download URL for a YouTube video.
   * @param {string} videoUrl - YouTube watch URL
   * @param {string} quality - Desired height (e.g. '1080', '720')
   * @returns {Promise<{url: string, filename: string, audioUrl?: string, isCombined: boolean}|null>}
   */
  static async getDownloadUrl(videoUrl, quality = '1080', { preferMp4 = true, skipClients = [], innertubeOnly = false, hintVisitorData = null } = {}) {
    const videoId = this._extractVideoId(videoUrl);
    if (!videoId) return null;

    const scoreVideoFormat = (f) => {
      const mime = f.mimeType || '';
      const isMp4 = mime.includes('video/mp4');
      const isAvc = mime.includes('avc1');
      if (preferMp4) {
        return (isMp4 ? 2000 : 0) + (isAvc ? 500 : 0);
      }
      return 0;
    };

    const sortVideoFormats = (a, b) => {
      const ha = a.height || 0;
      const hb = b.height || 0;
      if (ha !== hb) return hb - ha;
      const sa = scoreVideoFormat(a);
      const sb = scoreVideoFormat(b);
      if (sa !== sb) return sb - sa;
      return (b.bitrate || 0) - (a.bitrate || 0);
    };

    // ─── Pipeline 0: Innertube API (most reliable for direct URLs) ───
    try {
      console.log(`[YouTubeDownloader] Innertube pipeline starting for ID: ${videoId}`);
      const innertube = await this.getInnertubeStreams(videoId, { skipClients, hintVisitorData });
      if (innertube && innertube.playerResponse) {
        const streamingData = innertube.playerResponse.streamingData;
        const videoDetails = innertube.playerResponse.videoDetails;
        const adaptiveFormats = streamingData.adaptiveFormats || [];
        const formats = streamingData.formats || [];

        const videoStreams = adaptiveFormats
          .filter(f => f.mimeType?.startsWith('video/') && f.url && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
          .sort(sortVideoFormats);

        const audioStreams = adaptiveFormats
          .filter(f => f.mimeType?.startsWith('audio/') && f.url)
          .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));

        const targetHeight = parseInt(quality) || 1080;
        const mp4Videos = videoStreams.filter(f => f.mimeType?.includes('video/mp4'));
        const webmVideos = videoStreams.filter(f => f.mimeType?.includes('video/webm'));
        const mp4Audio = audioStreams.find(a => (a.mimeType?.includes('mp4') || a.mimeType?.includes('aac')) && a.url) || null;
        const webmAudio = audioStreams.find(a => (a.mimeType?.includes('webm') || a.mimeType?.includes('opus')) && a.url) || null;

        let bestVideo = null;
        let matchedAudio = null;
        if (preferMp4 && mp4Videos.length > 0 && mp4Audio) {
          bestVideo = mp4Videos.find(f => (f.height || 0) <= targetHeight) || mp4Videos[0];
          matchedAudio = mp4Audio;
        } else if (!preferMp4 && webmVideos.length > 0 && webmAudio) {
          bestVideo = webmVideos.find(f => (f.height || 0) <= targetHeight) || webmVideos[0];
          matchedAudio = webmAudio;
        } else if (mp4Videos.length > 0 && mp4Audio) {
          bestVideo = mp4Videos.find(f => (f.height || 0) <= targetHeight) || mp4Videos[0];
          matchedAudio = mp4Audio;
        } else if (webmVideos.length > 0 && webmAudio) {
          bestVideo = webmVideos.find(f => (f.height || 0) <= targetHeight) || webmVideos[0];
          matchedAudio = webmAudio;
        }

        if (bestVideo && matchedAudio) {
          const title = videoDetails?.title || 'YouTube Video';
          const author = videoDetails?.author || '';
          const isWebmVideo = bestVideo.mimeType?.includes('webm');
          const ext = isWebmVideo ? '.webm' : '.mp4';
          console.log(`[YouTubeDownloader] Innertube resolved adaptive stream: ${bestVideo.qualityLabel || bestVideo.height + 'p'} (${bestVideo.mimeType}) via ${innertube.clientName}`);
          return {
            url: bestVideo.url,
            audioUrl: matchedAudio.url,
            filename: author ? `${author} - ${title}${ext}` : `${title}${ext}`,
            quality: bestVideo.qualityLabel || `${bestVideo.height}p`,
            isCombined: false,
            hlsManifestUrl: streamingData.hlsManifestUrl || null,
            clientName: innertube.clientName,
            clientUserAgent: innertube.clientUserAgent,
            clientOrigin: innertube.clientOrigin,
            clientReferer: innertube.clientReferer,
          };
        }

        // Fall back to combined stream (video + audio in one file)
        const combinedStream = formats
          .filter(f => f.url && f.mimeType?.startsWith('video/'))
          .sort((a, b) => (b.height || 0) - (a.height || 0))
          .find(f => (f.height || 0) <= targetHeight) || formats.filter(f => f.url)[0];

        if (combinedStream) {
          const title = videoDetails?.title || 'YouTube Video';
          const author = videoDetails?.author || '';
          console.log(`[YouTubeDownloader] Innertube resolved combined stream: ${combinedStream.qualityLabel || combinedStream.height + 'p'}`);
          return {
            url: combinedStream.url,
            filename: author ? `${author} - ${title}.mp4` : `${title}.mp4`,
            quality: combinedStream.qualityLabel || `${combinedStream.height}p`,
            isCombined: true,
            hlsManifestUrl: streamingData.hlsManifestUrl || null,
            clientName: innertube.clientName,
            clientUserAgent: innertube.clientUserAgent,
            clientOrigin: innertube.clientOrigin,
            clientReferer: innertube.clientReferer,
          };
        }
      }
    } catch (e) {
      console.warn('[YouTubeDownloader] Innertube pipeline failed:', e.message);
    }

    if (innertubeOnly) {
      return null;
    }

    // ─── Pipeline 1: Native Direct Scrape + Signature Deciphering ───
    try {
      console.log(`[YouTubeDownloader] Decipher pipeline starting for ID: ${videoId}`);
      const direct = await this.getDirectStreams(videoId);

      if (direct && direct.playerResponse) {
        const streamingData = direct.playerResponse.streamingData;
        const videoDetails = direct.playerResponse.videoDetails;

        const adaptiveFormats = streamingData.adaptiveFormats || [];
        const formats = streamingData.formats || [];

        const hasCipher = adaptiveFormats.some(f => f.signatureCipher || f.cipher)
          || formats.some(f => f.signatureCipher || f.cipher);

        let decipher = null;
        if (hasCipher && direct.jsUrl) {
          decipher = await this.getDecipherFunction(direct.jsUrl);
        }

        const resolveStreamUrl = (fmt) => {
          if (fmt.url) return fmt.url;
          const cipherStr = fmt.signatureCipher || fmt.cipher;
          if (!cipherStr) return null;

          const parsed = parseCipher(cipherStr);
          if (!parsed.url) return null;

          if (parsed.s) {
            if (decipher) {
              try {
                const signature = decipher(parsed.s);
                const urlObj = new URL(parsed.url);
                urlObj.searchParams.set(parsed.sp, signature);
                urlObj.searchParams.set('ratebypass', 'yes'); // prevent YouTube playback throttle
                return urlObj.href;
              } catch (err) {
                console.warn('[YouTubeDownloader] Decipher evaluation crashed:', err.message);
                return null; // Return null so we fall back
              }
            }
            return null; // Return null if decipher is missing so we fall back
          }
          return parsed.url;
        };

        const videoStreams = adaptiveFormats
          .filter(f => f.mimeType?.startsWith('video/') && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
          .map(f => {
             try { return { ...f, resolvedUrl: resolveStreamUrl(f) }; }
             catch(e) { return { ...f, resolvedUrl: null }; }
          })
          .filter(f => f.resolvedUrl)
          .sort((a, b) => {
            const ha = a.height || 0;
            const hb = b.height || 0;
            if (ha !== hb) return hb - ha;
            return (b.bitrate || 0) - (a.bitrate || 0);
          });

        // Extract Audio Streams (both MP4 and WebM so matched container pairing never fails)
        const audioStreams = adaptiveFormats
          .filter(f => f.mimeType?.startsWith('audio/') && (f.mimeType?.includes('mp4') || f.mimeType?.includes('webm')))
          .map(f => {
             try { return { ...f, resolvedUrl: resolveStreamUrl(f) }; }
             catch(e) { return { ...f, resolvedUrl: null }; }
          })
          .filter(f => f.resolvedUrl)
          .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));

        const targetHeight = parseInt(quality) || 1080;
        const mp4Vids = videoStreams.filter(f => f.mimeType?.includes('video/mp4'));
        const webmVids = videoStreams.filter(f => f.mimeType?.includes('video/webm'));
        const mp4Aud = audioStreams.find(a => (a.mimeType?.includes('mp4') || a.mimeType?.includes('aac')) && a.resolvedUrl) || null;
        const webmAud = audioStreams.find(a => (a.mimeType?.includes('webm') || a.mimeType?.includes('opus')) && a.resolvedUrl) || null;

        let bestVideo = null;
        let matchedAudio = null;
        if (mp4Vids.length > 0 && mp4Aud) {
          bestVideo = mp4Vids.find(f => (f.height || 0) <= targetHeight) || mp4Vids[0];
          matchedAudio = mp4Aud;
        } else if (webmVids.length > 0 && webmAud) {
          bestVideo = webmVids.find(f => (f.height || 0) <= targetHeight) || webmVids[0];
          matchedAudio = webmAud;
        }

        if (bestVideo && matchedAudio) {
          const isWebmVideo = bestVideo.mimeType?.includes('webm');
          const ext = isWebmVideo ? '.webm' : '.mp4';
          const title = videoDetails.title || 'YouTube Video';
          const author = videoDetails.author || '';
          const filename = author ? `${author} - ${title}${ext}` : `${title}${ext}`;

          console.log(`[YouTubeDownloader] Successfully resolved direct deciphered stream: ${bestVideo.qualityLabel || bestVideo.height + 'p'}`);
          return {
            url: bestVideo.resolvedUrl,
            audioUrl: matchedAudio.resolvedUrl,
            filename: filename,
            quality: bestVideo.qualityLabel || `${bestVideo.height}p`,
            isCombined: false
          };
        }
      }
    } catch (e) {
      console.warn('[YouTubeDownloader] Native deciphering pipeline failed, falling back:', e.message);
    }

    // ─── Pipeline 2: Fallback Invidious API with Local proxying ───
    const dynamicInstances = await this.fetchActiveInstances();
    const instancesToTry = [...new Set([...dynamicInstances, ...this.INVIDIOUS_INSTANCES])];
    console.log(`[MediaSniff] Attempting stream resolution via ${instancesToTry.length} Invidious instances`);

    for (const instance of instancesToTry) {
      try {
        console.log(`[MediaSniff] Querying Invidious instance: ${instance}`);
        const result = await this._tryInvidious(instance, videoId, parseInt(quality));
        if (result) {
          console.log(`[MediaSniff] Successfully resolved stream from: ${instance}`);
          return result;
        }
      } catch (e) {
        console.warn(`[MediaSniff] Invidious ${instance} failed:`, e.message);
      }
    }

    // ─── Pipeline 3: Fallback Piped API ───
    for (const instance of this.PIPED_INSTANCES) {
      try {
        console.log(`[MediaSniff] Querying Piped instance: ${instance}`);
        const result = await this._tryPiped(instance, videoId, parseInt(quality));
        if (result) {
          console.log(`[MediaSniff] Successfully resolved stream from Piped: ${instance}`);
          return result;
        }
      } catch (e) {
        console.warn(`[MediaSniff] Piped ${instance} failed:`, e.message);
      }
    }

    // ─── Pipeline 4: Cobalt.tools API (final fallback) ───
    try {
      console.log(`[YouTubeDownloader] Trying Cobalt API as final fallback`);
      const cobaltResult = await this.getCobaltUrl(videoUrl, quality);
      if (cobaltResult) {
        console.log(`[YouTubeDownloader] Cobalt resolved successfully`);
        return cobaltResult;
      }
    } catch (e) {
      console.warn('[YouTubeDownloader] Cobalt pipeline failed:', e.message);
    }

    return null;
  }

  static _extractVideoId(url) {
    try {
      const u = new URL(url);
      if (u.pathname.startsWith('/shorts/')) {
        return u.pathname.split('/shorts/')[1]?.split(/[?#/]/)[0] || null;
      }
      if (u.pathname.startsWith('/embed/')) {
        return u.pathname.split('/embed/')[1]?.split(/[?#/]/)[0] || null;
      }
      if (u.pathname.startsWith('/live/')) {
        return u.pathname.split('/live/')[1]?.split(/[?#/]/)[0] || null;
      }
      if (u.hostname.includes('youtube.com')) {
        return u.searchParams.get('v');
      }
      if (u.hostname === 'youtu.be') {
        return u.pathname.slice(1);
      }
    } catch { }
    const match = url.match(/(?:v=|youtu\.be\/)([a-zA-Z0-9_-]{11})/);
    return match ? match[1] : null;
  }

  static async _tryInvidious(instance, videoId, targetHeight) {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 12000);
    try {
      const resp = await fetch(`${instance}/api/v1/videos/${videoId}?local=true`, {
        signal: controller.signal,
        headers: { 'Accept': 'application/json' },
      });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const data = await resp.json();
      const adaptiveFormats = data.adaptiveFormats || [];
      const videoStreams = adaptiveFormats
        .filter(f => f.type?.startsWith('video/') && f.url && (f.type?.includes('mp4') || f.type?.includes('webm')))
        .sort((a, b) => (b.resolution ? parseInt(b.resolution) : 0) - (a.resolution ? parseInt(a.resolution) : 0));
      const audioStreams = adaptiveFormats
        .filter(f => f.type?.startsWith('audio/') && f.url && (f.type?.includes('mp4') || f.type?.includes('webm')))
        .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));

      let videoStream = videoStreams.find(f => {
        const h = parseInt(f.resolution) || f.qualityLabel?.match(/(\d+)p/)?.[1];
        return h && h <= targetHeight;
      }) || videoStreams[0];

      const formatStreams = data.formatStreams || [];
      const combinedStream = formatStreams
        .filter(f => f.url)
        .sort((a, b) => {
          const ha = parseInt(a.resolution) || 0;
          const hb = parseInt(b.resolution) || 0;
          return hb - ha;
        })
        .find(f => {
          const h = parseInt(f.resolution) || 0;
          return h <= targetHeight;
        }) || formatStreams[0];

      const resolveUrl = (urlStr) => {
        if (!urlStr) return null;
        if (urlStr.startsWith('/')) {
          return `${instance}${urlStr}`;
        }
        return urlStr;
      };

      // Prefer high-quality adaptive stream if targetHeight is >= 720 and we have a video and audio stream
      if (targetHeight >= 720 && videoStream?.url && audioStreams[0]?.url) {
        const title = data.title || 'YouTube Video';
        const author = data.author || '';
        return {
          url: resolveUrl(videoStream.url),
          audioUrl: resolveUrl(audioStreams[0].url),
          filename: author ? `${author} - ${title}.mp4` : `${title}.mp4`,
          quality: videoStream.qualityLabel || videoStream.resolution || 'Unknown',
          isCombined: false,
        };
      }

      if (combinedStream?.url) {
        const title = data.title || 'YouTube Video';
        const author = data.author || '';
        return {
          url: resolveUrl(combinedStream.url),
          filename: author ? `${author} - ${title}.mp4` : `${title}.mp4`,
          quality: combinedStream.qualityLabel || combinedStream.resolution || 'Unknown',
          isCombined: true,
        };
      }

      if (videoStream?.url) {
        const title = data.title || 'YouTube Video';
        const author = data.author || '';
        return {
          url: resolveUrl(videoStream.url),
          audioUrl: resolveUrl(audioStreams[0]?.url) || null,
          filename: author ? `${author} - ${title}.mp4` : `${title}.mp4`,
          quality: videoStream.qualityLabel || videoStream.resolution || 'Unknown',
          isCombined: false,
        };
      }
      return null;
    } finally {
      clearTimeout(timeout);
    }
  }

  static async _tryPiped(instance, videoId, targetHeight) {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 12000);
    try {
      const resp = await fetch(`${instance}/streams/${videoId}`, {
        signal: controller.signal,
        headers: { 'Accept': 'application/json' },
      });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const data = await resp.json();
      const videoStreams = (data.videoStreams || [])
        .filter(s => s.url && s.videoOnly === false)
        .sort((a, b) => (b.height || 0) - (a.height || 0));

      let stream = videoStreams.find(s => (s.height || 0) <= targetHeight) || videoStreams[0];
      if (stream?.url) {
        const title = data.title || 'YouTube Video';
        const uploader = data.uploader || '';
        return {
          url: stream.url,
          filename: uploader ? `${uploader} - ${title}.mp4` : `${title}.mp4`,
          quality: `${stream.height}p`,
          isCombined: true,
        };
      }
      return null;
    } finally {
      clearTimeout(timeout);
    }
  }

  static _base64ToUint8Array(b64) {
    const binary = atob(b64);
    const len = binary.length;
    const bytes = new Uint8Array(len);
    for (let i = 0; i < len; i++) {
      bytes[i] = binary.charCodeAt(i);
    }
    return bytes;
  }

  static _sendTabFetchChunk(url, range = '') {
    return new Promise((resolve) => {
      const timeout = setTimeout(() => resolve({ ok: false, error: 'SW proxy timeout' }), 45000);
      chrome.runtime.sendMessage(
        { type: 'YT_FETCH_CHUNK_SW', url, range },
        (resp) => {
          clearTimeout(timeout);
          if (chrome.runtime.lastError) {
            resolve({ ok: false, error: chrome.runtime.lastError.message });
          } else {
            resolve(resp || { ok: false, error: 'No response' });
          }
        }
      );
    });
  }

  static _concatChunks(chunks) {
    let totalLen = 0;
    for (let i = 0; i < chunks.length; i++) {
      totalLen += chunks[i].byteLength;
    }
    const out = new Uint8Array(totalLen);
    let offset = 0;
    for (let i = 0; i < chunks.length; i++) {
      out.set(chunks[i], offset);
      offset += chunks[i].byteLength;
    }
    return out.buffer;
  }

  static async _downloadViaTabProxy(downloadUrl, onProgress, signal, returnBuffer = false) {
    const CHUNK_SIZE = 2 * 1024 * 1024; // 2 MB per IPC message
    let targetUrl = downloadUrl;
    let offset = 0;
    let totalBytes = 0;
    let contentType = 'video/mp4';
    const chunks = [];
    const startTime = Date.now();

    while (true) {
      if (signal?.aborted) {
        throw new DOMException('Aborted', 'AbortError');
      }
      const end = offset + CHUNK_SIZE - 1;
      const rangeHeader = `bytes=${offset}-${end}`;
      const res = await this._sendTabFetchChunk(targetUrl, rangeHeader);

      if (!res.ok || !res.b64) {
        throw new Error(res.error || `Tab proxy failed (status ${res.status || 'unknown'})`);
      }

      if (res.resolvedUrl) targetUrl = res.resolvedUrl;
      if (res.contentType) contentType = res.contentType;

      const bytes = this._base64ToUint8Array(res.b64);
      chunks.push(bytes);
      offset += bytes.length;

      // Parse Content-Range: bytes start-end/total
      const crMatch = res.contentRange && res.contentRange.match(/bytes\s+\d+-\d+\/(\d+)/i);
      if (crMatch) {
        totalBytes = parseInt(crMatch[1], 10);
      } else if (res.status === 200) {
        totalBytes = bytes.length;
      }

      if (onProgress) {
        const elapsed = (Date.now() - startTime) / 1000;
        const speed = elapsed > 0 ? offset / elapsed : 0;
        const percent = totalBytes > 0 ? Math.min(100, Math.round((offset / totalBytes) * 100)) : 0;
        onProgress({
          percent,
          received: offset,
          total: totalBytes,
          speed,
          speedLabel: speed > 0 ? `${(speed / (1024 * 1024)).toFixed(1)} MB/s` : '',
          sizeLabel: `${(offset / (1024 * 1024)).toFixed(1)} MB`,
        });
      }

      if (res.status === 200 || bytes.length === 0) break;
      if (totalBytes > 0 && offset >= totalBytes) break;
      if (bytes.length < CHUNK_SIZE) break;
    }

    return returnBuffer ? this._concatChunks(chunks) : new Blob(chunks, { type: contentType });
  }

  static async _downloadChunkedDirect(downloadUrl, onProgress, signal, fetchOptions = {}) {
    const CHUNK_SIZE = 4 * 1024 * 1024; // 4 MB chunks to bypass un-ranged throttling / 403
    const CONCURRENCY = 4; // Parallel workers for high-speed YouTube CDN transfers
    const omitCredentials = fetchOptions.omitCredentials ?? Boolean(fetchOptions.userAgent);
    let currentUrl = downloadUrl;
    let totalBytes = 0;
    let contentType = 'video/mp4';
    const startTime = Date.now();

    const fetchRangeChunk = async (rangeStart, rangeEnd, allowRedirect) => {
      const rangeHeader = `bytes=${rangeStart}-${rangeEnd}`;
      let lastErr = null;

      for (let attempt = 0; attempt < 3; attempt++) {
        if (signal?.aborted) {
          throw new DOMException('Aborted', 'AbortError');
        }
        try {
          const resp = await fetch(currentUrl, {
            signal,
            credentials: omitCredentials ? 'omit' : 'same-origin',
            headers: { 'Range': rangeHeader }
          });

          if (!resp.ok) {
            const err = new Error(`Download failed: HTTP ${resp.status}`);
            err.status = resp.status;
            throw err;
          }

          const cType = resp.headers.get('content-type') || '';
          const cRange = resp.headers.get('content-range') || '';
          if (cType.includes('application/vnd.yt-ump')) {
            throw new Error('Received YouTube UMP container stream instead of MP4/WebM');
          }

          const cLenHdr = parseInt(resp.headers.get('content-length') || '0', 10);
          if (allowRedirect && cLenHdr > 0 && cLenHdr < 4096 && (cType.toLowerCase().includes('text/') || currentUrl.includes('alr=yes'))) {
            const txt = (await resp.text()).trim();
            if (/^https:\/\/[^\s]+googlevideo\.com\//.test(txt)) {
              return { redirectedUrl: txt };
            }
          }

          const buf = new Uint8Array(await resp.arrayBuffer());
          return { buf, status: resp.status, cType, cRange };
        } catch (err) {
          if (err.name === 'AbortError') throw err;
          if (err.message && err.message.includes('UMP')) throw err;
          lastErr = err;
          if (rangeStart === 0 && err.status === 403) break;
          if (attempt < 2) {
            await new Promise(r => setTimeout(r, 250 * (attempt + 1)));
          }
        }
      }

      if (rangeStart > 0) {
        const res = await this._sendTabFetchChunk(currentUrl, rangeHeader);
        if (res.ok && res.b64) {
          if (res.resolvedUrl) currentUrl = res.resolvedUrl;
          return {
            buf: this._base64ToUint8Array(res.b64),
            status: res.status || 206,
            cType: res.contentType || '',
            cRange: res.contentRange || ''
          };
        }
      }
      throw lastErr || new Error('Download failed: Empty chunk response');
    };

    // 1. Fetch Chunk 0 first (resolves any alr=yes redirect & discovers exact totalBytes)
    let firstRes = null;
    for (let r = 0; r < 3; r++) {
      const attemptRes = await fetchRangeChunk(0, CHUNK_SIZE - 1, true);
      if (attemptRes.redirectedUrl) {
        currentUrl = attemptRes.redirectedUrl;
        continue;
      }
      firstRes = attemptRes;
      break;
    }
    if (!firstRes || !firstRes.buf) {
      throw new Error('Download failed: Empty initial chunk response');
    }

    if (firstRes.cType) contentType = firstRes.cType;
    const crMatch0 = firstRes.cRange.match(/bytes\s+\d+-\d+\/(\d+)/i);
    if (crMatch0) {
      totalBytes = parseInt(crMatch0[1], 10);
    } else if (firstRes.status === 200) {
      totalBytes = firstRes.buf.length;
    }

    let receivedBytes = firstRes.buf.length;
    const reportProg = () => {
      if (!onProgress) return;
      const elapsed = (Date.now() - startTime) / 1000;
      const speed = elapsed > 0 ? receivedBytes / elapsed : 0;
      const percent = totalBytes > 0 ? Math.min(100, Math.round((receivedBytes / totalBytes) * 100)) : 0;
      onProgress({
        percent,
        received: receivedBytes,
        total: totalBytes,
        speed,
        speedLabel: speed > 0 ? `${(speed / (1024 * 1024)).toFixed(1)} MB/s` : '',
        sizeLabel: `${(receivedBytes / (1024 * 1024)).toFixed(1)} MB`,
      });
    };
    reportProg();

    // If entire file fit in chunk 0 or server ignored Range (200), return immediately
    if (firstRes.status === 200 || firstRes.buf.length === 0 || firstRes.buf.length < CHUNK_SIZE || (totalBytes > 0 && receivedBytes >= totalBytes)) {
      return fetchOptions.returnBuffer ? firstRes.buf.buffer : new Blob([firstRes.buf], { type: contentType });
    }

    // 2. If totalBytes is known, download remaining chunks in parallel (4x faster)
    if (totalBytes > receivedBytes) {
      const tasks = [];
      for (let off = firstRes.buf.length; off < totalBytes; off += CHUNK_SIZE) {
        tasks.push({ start: off, end: Math.min(off + CHUNK_SIZE - 1, totalBytes - 1) });
      }
      const chunks = new Array(1 + tasks.length);
      chunks[0] = firstRes.buf;
      let nextIdx = 0;

      const worker = async () => {
        while (nextIdx < tasks.length) {
          const i = nextIdx++;
          const t = tasks[i];
          const res = await fetchRangeChunk(t.start, t.end, false);
          chunks[i + 1] = res.buf;
          receivedBytes += res.buf.length;
          reportProg();
        }
      };

      const workers = [];
      for (let w = 0; w < Math.min(CONCURRENCY, tasks.length); w++) {
        workers.push(worker());
      }
      await Promise.all(workers);
      return fetchOptions.returnBuffer ? this._concatChunks(chunks) : new Blob(chunks, { type: contentType });
    }

    // 3. Fallback sequential loop if server omitted Content-Range total
    const chunks = [firstRes.buf];
    let offset = firstRes.buf.length;
    while (true) {
      const res = await fetchRangeChunk(offset, offset + CHUNK_SIZE - 1, false);
      chunks.push(res.buf);
      offset += res.buf.length;
      receivedBytes = offset;
      const crMatch = res.cRange.match(/bytes\s+\d+-\d+\/(\d+)/i);
      if (crMatch) totalBytes = parseInt(crMatch[1], 10);
      reportProg();
      if (res.status === 200 || res.buf.length === 0 || res.buf.length < CHUNK_SIZE || (totalBytes > 0 && offset >= totalBytes)) break;
    }

    return fetchOptions.returnBuffer ? this._concatChunks(chunks) : new Blob(chunks, { type: contentType });
  }

  static async downloadStreamBuffer(downloadUrl, onProgress, signal, fetchOptions = {}) {
    return await this.downloadStream(downloadUrl, onProgress, signal, { ...fetchOptions, returnBuffer: true });
  }

  /**
   * Download video with progress tracking.
   * Uses session DNR headers for matching Innertube client / Origin, chunked Range fetching
   * on googlevideo.com to avoid un-ranged 403/throttling, and falls back to the YouTube tab proxy.
   */
  static async downloadStream(downloadUrl, onProgress, signal, fetchOptions = {}) {
    if (downloadUrl.includes('googlevideo.com')) {
      await this._setClientHeaders({
        userAgent: fetchOptions.userAgent || null,
        origin: fetchOptions.origin || (fetchOptions.userAgent ? '__REMOVE__' : 'https://www.youtube.com'),
        referer: fetchOptions.referer || (fetchOptions.userAgent ? '__REMOVE__' : 'https://www.youtube.com/'),
      });
    }

    const omitCredentials = fetchOptions.omitCredentials ?? Boolean(fetchOptions.userAgent);
    let currentUrl = downloadUrl;

    // For googlevideo.com streams, try chunked Range fetch first (avoids un-ranged 403 & mid-stream drops)
    if (currentUrl.includes('googlevideo.com')) {
      try {
        return await this._downloadChunkedDirect(currentUrl, onProgress, signal, { ...fetchOptions, omitCredentials });
      } catch (rangeErr) {
        if (rangeErr.name === 'AbortError') throw rangeErr;
        if (rangeErr.message && rangeErr.message.includes('UMP')) throw rangeErr;
        console.warn(`[YouTubeDownloader] Chunked direct fetch failed (${rangeErr.message}), trying single fetch / tab proxy...`);
      }
    }

    let response;
    let fetchError = null;
    try {
      response = await fetch(currentUrl, {
        signal,
        credentials: omitCredentials ? 'omit' : 'same-origin',
      });
      // Handle alr=yes redirect body if returned as small plaintext URL
      if (response.ok) {
        const cType = (response.headers.get('content-type') || '').toLowerCase();
        const cLen = parseInt(response.headers.get('content-length') || '0', 10);
        if (cLen > 0 && cLen < 4096 && (cType.includes('text/') || currentUrl.includes('alr=yes'))) {
          const cloned = response.clone();
          const txt = (await cloned.text()).trim();
          if (/^https:\/\/[^\s]+googlevideo\.com\//.test(txt)) {
            currentUrl = txt;
            response = await fetch(currentUrl, {
              signal,
              credentials: omitCredentials ? 'omit' : 'same-origin',
            });
          }
        }
      }
    } catch (err) {
      if (err.name === 'AbortError') throw err;
      fetchError = err;
    }

    // On 403 or CORS/network block from googlevideo.com, retry via chunked YouTube tab proxy
    const shouldTryTabProxy = currentUrl.includes('googlevideo.com') && (fetchError || (response && response.status === 403));
    if (shouldTryTabProxy) {
      console.warn(`[YouTubeDownloader] Direct fetch ${fetchError ? fetchError.message : 'HTTP ' + response.status}, retrying via chunked YouTube tab proxy...`);
      try {
        return await this._downloadViaTabProxy(currentUrl, onProgress, signal, Boolean(fetchOptions.returnBuffer));
      } catch (proxyErr) {
        if (proxyErr.name === 'AbortError') throw proxyErr;
        console.warn('[YouTubeDownloader] Tab proxy also failed:', proxyErr.message);
      }
      if (fetchError) throw fetchError;
      throw new Error(`Download failed: HTTP ${response.status}`);
    }

    if (fetchError) throw fetchError;
    if (!response.ok) throw new Error(`Download failed: HTTP ${response.status}`);

    const contentType = response.headers.get('content-type') || '';
    if (contentType.includes('application/vnd.yt-ump')) {
      throw new Error('Received YouTube UMP container stream instead of MP4/WebM');
    }

    const contentLength = parseInt(response.headers.get('content-length')) || 0;
    const reader = response.body.getReader();
    const chunks = [];
    let received = 0;
    const startTime = Date.now();
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      chunks.push(value);
      received += value.length;
      if (onProgress) {
        const elapsed = (Date.now() - startTime) / 1000;
        const speed = elapsed > 0 ? received / elapsed : 0;
        const percent = contentLength > 0 ? Math.round((received / contentLength) * 100) : 0;
        onProgress({
          percent: Math.min(percent, 100),
          received,
          total: contentLength,
          speed,
          speedLabel: speed > 0 ? `${(speed / (1024 * 1024)).toFixed(1)} MB/s` : '',
          sizeLabel: `${(received / (1024 * 1024)).toFixed(1)} MB`,
        });
      }
    }
    return fetchOptions.returnBuffer ? this._concatChunks(chunks) : new Blob(chunks, { type: contentType });
  }
}
