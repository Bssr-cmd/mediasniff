/**
 * MediaSniff — YouTube Player JS (base.js) Generic V8 Challenge Locator
 *
 * Locates both the signature decipherer (`sig` / `s`) and throttling token solver (`n`)
 * inside modern obfuscated YouTube `base.js` scripts (including `g.d` XOR string-table builds)
 * using structural XOR-difference invariants instead of brittle literal regexes.
 * Executed inside Chrome MV3 `sandbox.html` (isolated V8) or Node `vm` for tests.
 */

export function prepareSandboxedPlayerScript(jsCode) {
  if (!jsCode || typeof jsCode !== 'string') {
    throw new Error('Empty player JS');
  }

  // Detect `g.d = "...".split("...")` string dictionary declaration
  const dictMatch = jsCode.match(/([a-zA-Z0-9$_]+\.d)\s*=\s*(['"])([\s\S]+?)\2\.split\(\s*(['"])([\s\S]+?)\4\s*\)/);
  let dictVar = null;
  let dict = null;
  if (dictMatch) {
    dictVar = dictMatch[1];
    try {
      const decodeQuoted = (q, body) => Function(`return ${q}${body}${q}`)();
      const rawStr = decodeQuoted(dictMatch[2], dictMatch[3]);
      const delim = decodeQuoted(dictMatch[4], dictMatch[5]);
      dict = rawStr.split(delim);
    } catch (_) {
      dict = null;
    }
  }

  const nSites = [];
  const sigSites = [];

  const findEnclosingFuncName = (pos) => {
    const head = jsCode.slice(Math.max(0, pos - 4000), pos);
    const re = /(?:^|[;,\n\r}\s])([a-zA-Z0-9$._]+)\s*=\s*function\s*\(([^)]*)\)\s*\{/g;
    let last = null;
    let m;
    while ((m = re.exec(head)) !== null) {
      last = {
        name: m[1],
        params: m[2].split(',').map(s => s.trim()).filter(Boolean),
        bodyStart: Math.max(0, pos - 4000) + m.index + m[0].length
      };
    }
    return last;
  };

  if (dict && dictVar) {
    const escapedDictVar = dictVar.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const setIdx = dict.indexOf('set');
    const nIdx = dict.indexOf('n');
    const splitIdx = dict.indexOf('split');
    const joinIdx = dict.indexOf('join');
    const emptyIdx = dict.indexOf('');

    // 1. Find `n` solver via XOR-diff invariant: `[g.d[v^A]](g.d[v^B]` where (A ^ B) === (setIdx ^ nIdx)
    if (setIdx >= 0 && nIdx >= 0) {
      const targetDiff = setIdx ^ nIdx;
      const setRe = new RegExp(`\\[${escapedDictVar}\\[([a-zA-Z0-9$_]+)\\^(\\d+)\\]\\]\\(${escapedDictVar}\\[\\1\\^(\\d+)\\]\\s*,\\s*([a-zA-Z0-9$_]+)`, 'g');
      for (const m of jsCode.matchAll(setRe)) {
        const a = parseInt(m[2], 10);
        const b = parseInt(m[3], 10);
        if ((a ^ b) === targetDiff) {
          const fKey = a ^ setIdx;
          if (dict[fKey ^ a] === 'set' && dict[fKey ^ b] === 'n') {
            const enc = findEnclosingFuncName(m.index);
            if (enc) {
              nSites.push({ fn: enc.name, paramCount: enc.params.length, fKey, kind: 'set_n' });
            }
          }
        }
      }
    }

    // 2. Find `sig` decipher via XOR-diff invariant: `[g.d[v^A]](g.d[v^B])` -> split("") paired with join("")
    if (splitIdx >= 0 && emptyIdx >= 0 && joinIdx >= 0) {
      const splitEmptyDiff = splitIdx ^ emptyIdx;
      const splitRe = new RegExp(`\\[${escapedDictVar}\\[([a-zA-Z0-9$_]+)\\^(\\d+)\\]\\]\\(${escapedDictVar}\\[\\1\\^(\\d+)\\]\\)`, 'g');
      for (const m of jsCode.matchAll(splitRe)) {
        const a = parseInt(m[2], 10);
        const b = parseInt(m[3], 10);
        if ((a ^ b) !== splitEmptyDiff) continue;
        const fKey = a ^ splitIdx;
        if (dict[fKey ^ a] !== 'split' || dict[fKey ^ b] !== '') continue;
        const joinXor = fKey ^ joinIdx;
        const emptyXor = fKey ^ emptyIdx;
        const windowStr = jsCode.slice(m.index, m.index + 800);
        const joinNeedleRe = new RegExp(`\\[${escapedDictVar}\\[${m[1].replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\^${joinXor}\\]\\]\\(${escapedDictVar}\\[${m[1].replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\^${emptyXor}\\]\\)`);
        if (joinNeedleRe.test(windowStr)) {
          const enc = findEnclosingFuncName(m.index);
          if (enc && !sigSites.some(s => s.fn === enc.name && s.fKey === fKey)) {
            sigSites.push({ fn: enc.name, paramCount: enc.params.length, fKey, kind: 'split_join' });
          }
        }
      }
    }
  }

  // Export hook appended cleanly before IIFE close `})(_yt_player);` (or end of script)
  const seenFns = new Set([...nSites.map(s => s.fn), ...sigSites.map(s => s.fn)].filter(Boolean));
  const exportsObjLines = Array.from(seenFns)
    .map(fn => `try{if(typeof ${fn}==='function')g.__msFns[${JSON.stringify(fn)}]=${fn};}catch(_){}`)
    .join('');
  const injectFooter = `;(typeof g!=='undefined'?g:(_yt_player)).__msFns={};${exportsObjLines}`;

  const iifeCloseIdx = jsCode.lastIndexOf('})(_yt_player);');
  const patchedCode = iifeCloseIdx !== -1
    ? jsCode.slice(0, iifeCloseIdx) + injectFooter + jsCode.slice(iifeCloseIdx)
    : jsCode + injectFooter;

  return { patchedCode, nSites, sigSites };
}

/**
 * Resolves live `solveSig(sig)` and `solveN(n)` functions inside the evaluated global context
 * (either Sandbox iframe window or Node vm context).
 */
export function bindSolvedFunctions(globalObj, { nSites = [], sigSites = [] }) {
  const fns = globalObj?._yt_player?.__msFns || {};
  let solveN = null;
  let solveSig = null;

  // Probe N-challenge sites
  const testN = '0123456789abcdef';
  for (const site of nSites) {
    const fn = fns[site.fn];
    if (typeof fn !== 'function') continue;
    for (let a = 0; a < 64; a++) {
      try {
        let captured = null;
        const mockUrl = {
          set(k, v) { if (k === 'n' && typeof v === 'string') captured = v; }
        };
        const out = fn.call(globalObj._yt_player, a, a ^ site.fKey, testN, mockUrl);
        const candidate = captured || (typeof out === 'string' ? out : null);
        if (candidate && candidate !== testN && candidate.length >= 6 && !candidate.startsWith('enhanced_except')) {
          const fixedA = a;
          const fixedB = a ^ site.fKey;
          solveN = (nVal) => {
            if (!nVal || typeof nVal !== 'string') return nVal;
            try {
              let res = null;
              const u = { set(k, v) { if (k === 'n' && typeof v === 'string') res = v; } };
              const ret = fn.call(globalObj._yt_player, fixedA, fixedB, nVal, u);
              const val = res || (typeof ret === 'string' ? ret : null);
              return (val && !val.startsWith('enhanced_except')) ? val : nVal;
            } catch (_) {
              return nVal;
            }
          };
          break;
        }
      } catch (_) {}
    }
    if (solveN) break;
  }

  // Probe Sig decipher sites
  const testSig = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcdef';
  const sortedSigChars = testSig.split('').sort().join('');
  for (const site of sigSites) {
    const fn = fns[site.fn];
    if (typeof fn !== 'function') continue;
    for (let a = 0; a < 64; a++) {
      try {
        const res = fn.call(globalObj._yt_player, a, a ^ site.fKey, testSig);
        if (typeof res === 'string' && res !== testSig && res.length >= 20 && res.length <= testSig.length) {
          // Verify output consists only of characters from testSig (signature ops only swap/reverse/slice)
          const allFromInput = res.split('').every(ch => sortedSigChars.includes(ch));
          if (allFromInput) {
            const fixedA = a;
            const fixedB = a ^ site.fKey;
            solveSig = (sigVal) => {
              if (!sigVal || typeof sigVal !== 'string') return sigVal;
              const out = fn.call(globalObj._yt_player, fixedA, fixedB, sigVal);
              if (typeof out !== 'string' || !out) {
                throw new Error('Sig solver returned empty result');
              }
              return out;
            };
            break;
          }
        }
      } catch (_) {}
    }
    if (solveSig) break;
  }

  return { solveN, solveSig };
}
