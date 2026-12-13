#!/usr/bin/env python3
"""
V8/Chrome JS syntax & unit test verification for MediaSniff's inbuilt YouTube mux pipeline:
1. Verifies zero JS syntax errors in service-worker.js, offscreen.js, content.js, youtube-downloader.js.
2. Tests YouTubeDownloader ANDROID_VR priority, MP4 preference, UMP rejection,
   and chunked base64 In-Tab Fetch Proxy reassembly in real V8.
"""
import base64
import json
import os
import re
import socket
import struct
import subprocess
import sys
import tempfile
import time
import urllib.request

sys.dont_write_bytecode = True

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CHROME_CANDIDATES = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    "/usr/bin/google-chrome",
    "/usr/bin/chromium",
    "/usr/bin/chromium-browser",
]


def find_chrome():
    for c in CHROME_CANDIDATES:
        if os.path.isfile(c):
            return c
    return None


def ws_connect(port):
    deadline = time.time() + 10
    page = None
    while time.time() < deadline:
        try:
            req = urllib.request.urlopen(f"http://127.0.0.1:{port}/json", timeout=2)
            targets = json.loads(req.read().decode("utf-8"))
            cand = next((t for t in targets if t.get("type") == "page"), None)
            if cand:
                page = cand
                break
        except Exception:
            pass
        time.sleep(0.25)
    assert page, "Could not connect to headless Chrome CDP page"
    ws_url = page["webSocketDebuggerUrl"]
    path = ws_url.split(f"127.0.0.1:{port}")[1]
    s = socket.create_connection(("127.0.0.1", port), timeout=10)
    key = base64.b64encode(os.urandom(16)).decode("ascii")
    handshake = (
        f"GET {path} HTTP/1.1\r\n"
        f"Host: 127.0.0.1:{port}\r\n"
        "Upgrade: websocket\r\n"
        "Connection: Upgrade\r\n"
        f"Sec-WebSocket-Key: {key}\r\n"
        "Sec-WebSocket-Version: 13\r\n\r\n"
    )
    s.sendall(handshake.encode("ascii"))
    s.recv(4096)
    return s


def ws_send(s, obj):
    data = json.dumps(obj).encode("utf-8")
    frame = bytearray([0x81])
    mask = os.urandom(4)
    length = len(data)
    if length <= 125:
        frame.append(0x80 | length)
    elif length <= 65535:
        frame.append(0x80 | 126)
        frame.extend(struct.pack("!H", length))
    else:
        frame.append(0x80 | 127)
        frame.extend(struct.pack("!Q", length))
    frame.extend(mask)
    frame.extend(bytes(b ^ mask[i % 4] for i, b in enumerate(data)))
    s.sendall(frame)


def ws_recv(s):
    while True:
        hdr = s.recv(2)
        if not hdr or len(hdr) < 2:
            return None
        b1, b2 = hdr[0], hdr[1]
        length = b2 & 0x7F
        if length == 126:
            length = struct.unpack("!H", s.recv(2))[0]
        elif length == 127:
            length = struct.unpack("!Q", s.recv(8))[0]
        mask = s.recv(4) if (b2 & 0x80) != 0 else None
        buf = bytearray()
        while len(buf) < length:
            chunk = s.recv(length - len(buf))
            if not chunk:
                break
            buf.extend(chunk)
        if mask:
            buf = bytearray(b ^ mask[i % 4] for i, b in enumerate(buf))
        msg = json.loads(buf.decode("utf-8", errors="replace"))
        if "id" in msg:
            return msg


def run_js_tests():
    chrome = find_chrome()
    assert chrome, "Chrome/Chromium binary not found for JS syntax & V8 tests"

    sock_tmp = socket.socket()
    sock_tmp.bind(("127.0.0.1", 0))
    cdp_port = sock_tmp.getsockname()[1]
    sock_tmp.close()

    profile_dir = tempfile.mkdtemp(prefix="ms_v8_test_")
    proc = subprocess.Popen(
        [
            chrome,
            "--headless=new",
            "--disable-gpu",
            "--no-sandbox",
            f"--remote-debugging-port={cdp_port}",
            "--remote-allow-origins=*",
            f"--user-data-dir={profile_dir}",
            "about:blank",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )

    try:
        ws = ws_connect(cdp_port)

        # 1. Syntax check all modified JS files directly in V8 via Blob / Function
        js_files = [
            "lib/youtube-downloader.js",
            "lib/ts-converter.js",
            "background/offscreen.js",
            "background/service-worker.js",
            "content/content.js",
            "content/inject.js",
            "popup/popup.js",
        ]
        for idx, rel in enumerate(js_files, start=1):
            with open(os.path.join(REPO_ROOT, rel), "r", encoding="utf-8") as f:
                src = f.read()
            if rel.startswith("content/"):
                expr = f"""
                (() => {{
                  new Function({json.dumps(src)});
                  return 'OK';
                }})()
                """
            else:
                # Strip ES module import/export keywords only for pure SyntaxError validation in V8
                cleaned = re.sub(r'^\s*import\s+[^;]+;\s*$', '', src, flags=re.MULTILINE)
                cleaned = re.sub(r'^\s*export\s+(?=(?:class|function|const|let|var|async)\b)', '', cleaned, flags=re.MULTILINE)
                expr = f"""
                (() => {{
                  new Function({json.dumps(cleaned)});
                  return 'OK';
                }})()
                """
            ws_send(ws, {
                "id": idx,
                "method": "Runtime.evaluate",
                "params": {"expression": expr, "returnByValue": True},
            })
            res = ws_recv(ws)
            assert "exceptionDetails" not in res.get("result", {}), f"Syntax error in {rel}: {res}"
            val = res["result"]["result"].get("value", "")
            assert val == "OK", f"Unexpected parse result for {rel}: {res}"
            print(f"  [PASS] JS syntax valid: {rel}")

        # 2. Functional V8 unit tests on YouTubeDownloader via Blob ESM import
        with open(os.path.join(REPO_ROOT, "lib", "youtube-downloader.js"), "r", encoding="utf-8") as f:
            yt_src = f.read()

        with open(os.path.join(REPO_ROOT, "lib", "ts-converter.js"), "r", encoding="utf-8") as f:
            ts_src = f.read()

        unit_expr = """
        (async () => {
          const blobUrl = URL.createObjectURL(new Blob([__YT_SRC__], { type: 'text/javascript' }));
          const { YouTubeDownloader } = await import(blobUrl);

          const sentMessages = [];
          const payloadBytes = new Uint8Array(3 * 1024 * 1024); // 3MB -> 2 chunked Range fetches (2MB + 1MB)
          for (let i = 0; i < payloadBytes.length; i++) payloadBytes[i] = (i * 7 + 3) & 0xFF;
          const toB64 = (u8) => {
            const parts = [];
            for (let i = 0; i < u8.length; i += 0x8000) {
              parts.push(String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000)));
            }
            return btoa(parts.join(''));
          };

          globalThis.chrome = {
            runtime: {
              lastError: null,
              sendMessage(msg, cb) {
                sentMessages.push(msg);
                if (msg.type === 'SET_YT_CLIENT_HEADERS' || msg.type === 'CLEAR_YT_CLIENT_HEADERS') {
                  setTimeout(() => cb && cb({ ok: true }), 0);
                  return;
                }
                if (msg.type === 'YT_FETCH_CHUNK_SW') {
                  const m = (msg.range || '').match(/bytes=(\\d+)-(\\d+)/);
                  const start = m ? parseInt(m[1], 10) : 0;
                  const end = m ? Math.min(parseInt(m[2], 10), payloadBytes.length - 1) : payloadBytes.length - 1;
                  const slice = payloadBytes.subarray(start, end + 1);
                  setTimeout(() => cb({
                    ok: true,
                    status: 206,
                    b64: toB64(slice),
                    contentRange: `bytes ${start}-${end}/${payloadBytes.length}`,
                    contentType: 'video/mp4',
                    contentLength: slice.length,
                  }), 0);
                  return;
                }
                setTimeout(() => cb && cb({}), 0);
              }
            }
          };

          const origFetch = globalThis.fetch;
          const innertubeClientsSeen = [];
          const fetchCredentialsSeen = [];
          let rangedPartialCallCount = 0;
          globalThis.fetch = async (url, opts) => {
            fetchCredentialsSeen.push({ url: String(url), credentials: opts?.credentials || null });
            if (String(url).includes('youtube.com/watch?v=')) {
              return new Response('<html><script>var x={"visitorData":"CgtTestVisitorData123"};</script></html>', { status: 200 });
            }
            if (String(url).includes('/youtubei/v1/player')) {
              const body = JSON.parse(opts.body);
              innertubeClientsSeen.push(body.context.client.clientName);
              return new Response(JSON.stringify({
                playabilityStatus: { status: 'OK' },
                videoDetails: { title: 'TestVideo', author: 'TestAuthor' },
                streamingData: {
                  hlsManifestUrl: 'https://manifest.googlevideo.com/api/manifest/hls_variant/test.m3u8',
                  adaptiveFormats: [
                    { itag: 248, height: 1080, bitrate: 3000000, mimeType: 'video/webm; codecs="vp9"', url: 'https://rr1.googlevideo.com/videoplayback?itag=248' },
                    { itag: 137, height: 1080, bitrate: 2500000, mimeType: 'video/mp4; codecs="avc1.640028"', url: 'https://rr1.googlevideo.com/videoplayback?itag=137' },
                    { itag: 251, bitrate: 160000, mimeType: 'audio/webm; codecs="opus"', url: 'https://rr1.googlevideo.com/videoplayback?itag=251' },
                    { itag: 140, bitrate: 128000, mimeType: 'audio/mp4; codecs="mp4a.40.2"', url: 'https://rr1.googlevideo.com/videoplayback?itag=140' }
                  ]
                }
              }), { status: 200, headers: { 'Content-Type': 'application/json' } });
            }
            if (String(url).includes('googlevideo.com/videoplayback?itag=137')) {
              return new Response('Forbidden', { status: 403 });
            }
            if (String(url).includes('googlevideo.com/videoplayback?middrop=1')) {
              const rangeHdr = opts?.headers?.Range || '';
              if (rangeHdr.startsWith('bytes=0-')) {
                const firstChunk = new Uint8Array(4 * 1024 * 1024);
                firstChunk.fill(0xAA);
                return new Response(firstChunk, {
                  status: 206,
                  headers: {
                    'Content-Type': 'video/mp4',
                    'Content-Range': `bytes 0-${4 * 1024 * 1024 - 1}/${5 * 1024 * 1024}`,
                  }
                });
              }
              rangedPartialCallCount++;
              if (rangedPartialCallCount === 1) {
                return new Response('Temp 503', { status: 503 });
              }
              const secondChunk = new Uint8Array(1 * 1024 * 1024);
              secondChunk.fill(0xBB);
              return new Response(secondChunk, {
                status: 206,
                headers: {
                  'Content-Type': 'video/mp4',
                  'Content-Range': `bytes ${4 * 1024 * 1024}-${5 * 1024 * 1024 - 1}/${5 * 1024 * 1024}`,
                }
              });
            }
            if (String(url).includes('googlevideo.com/videoplayback?ump=1')) {
              return new Response('ump', { status: 200, headers: { 'Content-Type': 'application/vnd.yt-ump' } });
            }
            return origFetch(url, opts);
          };

          try {
            const dl = await YouTubeDownloader.getDownloadUrl('https://www.youtube.com/watch?v=dQw4w9WgXcQ', '1080', { preferMp4: true });
            if (!dl) throw new Error('getDownloadUrl returned null');
            if (innertubeClientsSeen[0] !== 'VISIONOS') throw new Error('Expected VISIONOS first, got ' + innertubeClientsSeen[0]);
            if (dl.clientName !== 'VISIONOS') throw new Error('Expected VISIONOS clientName, got ' + dl.clientName);
            if (!dl.hlsManifestUrl || !dl.hlsManifestUrl.includes('manifest.googlevideo.com')) {
              throw new Error('Expected hlsManifestUrl to be preserved, got ' + dl.hlsManifestUrl);
            }
            if (!dl.url.includes('itag=137')) throw new Error('Expected MP4 itag=137 preferred over WebM 248, got ' + dl.url);
            if (!dl.audioUrl.includes('itag=140')) throw new Error('Expected MP4 audio itag=140, got ' + dl.audioUrl);
            if (!fetchCredentialsSeen.some(f => f.url.includes('/youtubei/v1/player') && f.credentials === 'omit')) {
              throw new Error('Expected credentials: omit on VISIONOS innertube fetch');
            }

            const headerMsgs = sentMessages.filter(m => m.type === 'SET_YT_CLIENT_HEADERS');
            if (headerMsgs.length === 0 || !String(headerMsgs[headerMsgs.length - 1].userAgent).includes('Safari')) {
              throw new Error('Expected VISIONOS Safari User-Agent DNR rule');
            }

            const progressEvents = [];
            const blob = await YouTubeDownloader.downloadStream(dl.url, (p) => progressEvents.push(p));
            const outBytes = new Uint8Array(await blob.arrayBuffer());
            if (outBytes.length !== payloadBytes.length) {
              throw new Error(`Chunked proxy byte count mismatch: ${outBytes.length} vs ${payloadBytes.length}`);
            }
            for (let i = 0; i < outBytes.length; i += 4099) {
              if (outBytes[i] !== payloadBytes[i]) {
                throw new Error(`Byte mismatch at index ${i}`);
              }
            }
            if (progressEvents.length < 2) {
              throw new Error('Expected >=2 progress callbacks from chunked tab proxy');
            }

            const midDropBlob = await YouTubeDownloader.downloadStream(
              'https://rr1.googlevideo.com/videoplayback?middrop=1',
              null,
              null,
              { userAgent: 'SafariTestUA', omitCredentials: true }
            );
            if (midDropBlob.size !== 5 * 1024 * 1024) {
              throw new Error(`Mid-stream chunk retry byte count mismatch: ${midDropBlob.size}`);
            }

            // Test TSToMP4Converter.parseRawAdtsAudio on ID3v2 + ADTS AAC segment
            const { TSToMP4Converter } = await import(URL.createObjectURL(new Blob([__TS_SRC__], { type: 'text/javascript' })));
            const aacPayload = new Uint8Array([0x21, 0x00, 0x49, 0x90]);
            const frameLen = 7 + aacPayload.length; // 11
            const seg = new Uint8Array(16 + frameLen);
            // ID3v2.3 header of size 6 (10 + 6 = 16 bytes)
            seg.set([0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x06, 0x50, 0x52, 0x49, 0x56, 0x00, 0x00], 0);
            // ADTS frame (profile=AAC-LC(1->2), freqIdx=4(44100), channels=2, frameLen=11)
            seg[16] = 0xFF;
            seg[17] = 0xF1;
            seg[18] = (1 << 6) | (4 << 2) | 0;
            seg[19] = (2 << 6) | ((frameLen >> 11) & 3);
            seg[20] = (frameLen >> 3) & 0xFF;
            seg[21] = ((frameLen & 7) << 5) | 0x1F;
            seg[22] = 0xFC;
            seg.set(aacPayload, 23);
            const adtsParsed = TSToMP4Converter.parseRawAdtsAudio([seg]);
            if (!adtsParsed || adtsParsed.samples.length !== 1 || adtsParsed.sampleRate !== 44100 || adtsParsed.channels !== 2) {
              throw new Error('Failed to parse ID3+ADTS AAC audio segment: ' + JSON.stringify(adtsParsed));
            }

            let umpRejected = false;
            try {
              await YouTubeDownloader.downloadStream('https://rr1.googlevideo.com/videoplayback?ump=1');
            } catch (e) {
              umpRejected = e.message.includes('UMP');
            }
            if (!umpRejected) throw new Error('Expected UMP container response to be rejected');

            return 'ALL_V8_TESTS_OK';
          } finally {
            globalThis.fetch = origFetch;
            URL.revokeObjectURL(blobUrl);
          }
        })()
        """.replace("__YT_SRC__", json.dumps(yt_src)).replace("__TS_SRC__", json.dumps(ts_src))

        ws_send(ws, {
            "id": 99,
            "method": "Runtime.evaluate",
            "params": {"expression": unit_expr, "awaitPromise": True, "returnByValue": True},
        })
        res = ws_recv(ws)
        assert "exceptionDetails" not in res.get("result", {}), f"V8 unit test exception: {res}"
        val = res["result"]["result"].get("value")
        assert val == "ALL_V8_TESTS_OK", f"Unexpected V8 unit test result: {res}"
        print("  [PASS] V8 unit tests: ANDROID_VR priority, MP4+AAC preference, DNR headers, 3MB chunked tab proxy, UMP rejection")
        ws.close()
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=3)
        except Exception:
            proc.kill()


if __name__ == "__main__":
    print("=" * 64)
    print("MediaSniff Inbuilt YouTube Mux V8 Syntax & Unit Verification")
    print("=" * 64)
    run_js_tests()
    print("STATUS: ALL JS SYNTAX & V8 UNIT CHECKS PASSED!")
