// -----------------------------------------------------------------------------
// UH Capture Studio v2 — Offline Multi-Stage JavaScript Unpacker & Deobfuscator
// Runs inside the isolated extension background context on demand.
// Stages:
//   1. URL / unescape wrapper decoder
//   2. Recursive Dean Edwards Packer (eval(function(p,a,c,k,e,d/r){...}))
//   3. Hex/Unicode/charCode decoding
//   4. Offline obfuscator.io rotated string-array + Base64/RC4 decoder resolver
//      (executes ONLY the isolated preamble in a hardened sandbox)
//   5. Static string-array lookup + concat folding + syntax normalization
//   6. Full offline code formatting (uhFormatJs) + URL/API/token extraction
// -----------------------------------------------------------------------------
(function (root) {
    "use strict";

    const MAX_INPUT_CHARS = 2 * 1024 * 1024; // 2 MB hard cap for responsive mobile analysis
    const MAX_PACKER_DEPTH = 6;
    const MAX_SANDBOX_PREAMBLE_CHARS = 260 * 1024;
    const MAX_DECODER_REPLACEMENTS = 6000;

    function encodeRadix(c, a) {
        const first = c < a ? "" : encodeRadix(parseInt(c / a, 10), a);
        const rem = c % a;
        return first + (rem > 35 ? String.fromCharCode(rem + 29) : rem.toString(36));
    }

    function unpackDeanEdwardsOnce(src) {
        const re = /eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*[dr]\s*\)\s*\{[\s\S]*?return\s+p\s*\}\s*\(\s*(['"])([\s\S]*?)\1\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(['"])([\s\S]*?)\5\.split\(\s*(['"])\|\7\s*\)/;
        const m = re.exec(src);
        if (!m) return null;
        try {
            let p = m[2]
                .replace(/\\'/g, "'")
                .replace(/\\"/g, '"')
                .replace(/\\n/g, "\n")
                .replace(/\\r/g, "\r")
                .replace(/\\t/g, "\t")
                .replace(/\\\\/g, "\\");
            const a = parseInt(m[3], 10);
            let c = parseInt(m[4], 10);
            const k = m[6].split("|");
            if (!(a >= 2 && a <= 62) || c < 0 || c > 200000) return null;
            const dict = Object.create(null);
            while (c--) {
                const key = encodeRadix(c, a);
                dict[key] = k[c] || key;
            }
            const unpacked = p.replace(/\b\w+\b/g, (tok) => (dict[tok] !== undefined ? dict[tok] : tok));
            if (unpacked && unpacked.length > 0 && unpacked !== p) {
                return src.slice(0, m.index) + unpacked + src.slice(m.index + m[0].length).replace(/^\s*(?:,\s*\d+\s*,\s*\{\s*\}\s*)?\)\s*\)?\s*;?/, "");
            }
        } catch (_e) {}
        return null;
    }

    function unpackUrlEncoded(src) {
        const m = /^\s*(?:eval\s*\(\s*)?(?:unescape|decodeURIComponent)\s*\(\s*(['"])((?:%[0-9a-fA-F]{2}|[^'"\\]){24,})\1\s*\)\s*\)?\s*;?\s*$/.exec(src);
        if (!m) return null;
        try {
            const decoded = decodeURIComponent(m[2]);
            if (decoded && decoded !== src) return decoded;
        } catch (_e) {
            try {
                const decoded = unescape(m[2]);
                if (decoded && decoded !== src) return decoded;
            } catch (_e2) {}
        }
        return null;
    }

    function decodeCharCodeCalls(src) {
        let changed = false;
        const out = src.replace(/String\.fromCharCode\s*\(\s*((?:0x[0-9a-fA-F]+|\d+)(?:\s*,\s*(?:0x[0-9a-fA-F]+|\d+)){2,400})\s*\)/g, (full, nums) => {
            try {
                const parts = nums.split(",").map((s) => {
                    const t = s.trim();
                    return t.startsWith("0x") || t.startsWith("0X") ? parseInt(t, 16) : parseInt(t, 10);
                });
                if (parts.some((n) => !Number.isFinite(n) || n < 0 || n > 0xFFFF)) return full;
                const str = String.fromCharCode.apply(null, parts);
                changed = true;
                return JSON.stringify(str);
            } catch (_e) {
                return full;
            }
        });
        return { code: out, changed };
    }

    function unescapeStringLiterals(src) {
        let changed = false;
        const out = src.replace(/(["'])((?:\\.|(?!\1)[^\\\r\n])*)\1/g, (full, quote, body) => {
            if (!body.includes("\\x") && !body.includes("\\u")) return full;
            try {
                let decoded = body.replace(/\\x([0-9a-fA-F]{2})/g, (_, h) => {
                    const code = parseInt(h, 16);
                    if (code < 0x20 || code === 0x7f) return "\\x" + h;
                    const ch = String.fromCharCode(code);
                    if (ch === quote || ch === "\\") return "\\" + ch;
                    changed = true;
                    return ch;
                });
                decoded = decoded.replace(/\\u([0-9a-fA-F]{4})/g, (_, h) => {
                    const code = parseInt(h, 16);
                    if (code < 0x20 || (code >= 0x7f && code <= 0x9f)) return "\\u" + h;
                    const ch = String.fromCharCode(code);
                    if (ch === quote || ch === "\\") return "\\" + ch;
                    changed = true;
                    return ch;
                });
                decoded = decoded.replace(/\\u\{([0-9a-fA-F]{1,6})\}/g, (orig, h) => {
                    const code = parseInt(h, 16);
                    if (code < 0x20 || code > 0x10FFFF) return orig;
                    const ch = String.fromCodePoint(code);
                    if (ch === quote || ch === "\\") return "\\" + ch;
                    changed = true;
                    return ch;
                });
                return quote + decoded + quote;
            } catch (_e) {
                return full;
            }
        });
        return { code: out, changed };
    }

    // -------------------------------------------------------------------------
    // Stage 3B: Balanced block extractor & hardened obfuscator.io resolver
    // Handles string-array + rotator IIFE + Base64/RC4 decoder + alias bindings
    // -------------------------------------------------------------------------
    function findBalancedEnd(src, startIdx, openCh, closeCh) {
        let depth = 0;
        let quote = "";
        let escaped = false;
        for (let i = startIdx; i < src.length; i++) {
            const ch = src[i];
            if (quote) {
                if (escaped) {
                    escaped = false;
                } else if (ch === "\\") {
                    escaped = true;
                } else if (ch === quote) {
                    quote = "";
                }
                continue;
            }
            if (ch === "'" || ch === '"' || ch === "`") {
                quote = ch;
                continue;
            }
            if (ch === openCh) {
                depth++;
            } else if (ch === closeCh) {
                depth--;
                if (depth === 0) return i + 1;
            }
        }
        return -1;
    }

    function extractStatementBlock(src, startIdx) {
        let idx = startIdx;
        while (idx < src.length && /\s/.test(src[idx])) idx++;
        if (idx >= src.length) return null;

        // Function declaration: function name(...) { ... }
        if (src.startsWith("function", idx)) {
            const brace = src.indexOf("{", idx);
            if (brace < 0) return null;
            const end = findBalancedEnd(src, brace, "{", "}");
            if (end < 0) return null;
            return { start: startIdx, end: src[end] === ";" ? end + 1 : end };
        }

        // Rotator IIFE: (function(...){...}(...)); or !function(...){...}(...);
        if (src[idx] === "(" || src[idx] === "!" || src[idx] === "~") {
            const paren = src.indexOf("(", idx);
            if (paren < 0) return null;
            const endParen = findBalancedEnd(src, paren, "(", ")");
            if (endParen < 0) return null;
            let end = endParen;
            // Handle (function(){...})(...); form
            while (end < src.length && /\s/.test(src[end])) end++;
            if (src[end] === "(") {
                const callEnd = findBalancedEnd(src, end, "(", ")");
                if (callEnd > 0) end = callEnd;
            }
            if (src[end] === ";" || src[end] === ",") end++;
            return { start: startIdx, end };
        }

        // Variable assignment: var/let/const _0x... = ... ;
        const eq = src.indexOf("=", idx);
        if (eq < 0) return null;
        let scan = eq + 1;
        while (scan < src.length && /\s/.test(src[scan])) scan++;
        if (src[scan] === "[") {
            const end = findBalancedEnd(src, scan, "[", "]");
            if (end < 0) return null;
            return { start: startIdx, end: src[end] === ";" ? end + 1 : end };
        }
        if (src.startsWith("function", scan)) {
            const brace = src.indexOf("{", scan);
            if (brace < 0) return null;
            const end = findBalancedEnd(src, brace, "{", "}");
            if (end < 0) return null;
            return { start: startIdx, end: src[end] === ";" ? end + 1 : end };
        }
        return null;
    }

    function resolveObfuscatorIoStringArrays(src) {
        // Quick guard: must contain typical _0x hex-style identifier or rotated string array clues
        if (!/_0x[a-fA-F0-9]{3,}/.test(src)) {
            return { code: src, changed: false, resolvedCount: 0 };
        }

        const blocks = [];
        const declaredFns = new Set();

        // 1) Find string-array declaration (either `var _0x... = [...]` or `function _0x...(){...return _0x...;}`)
        const arrDeclRe = /\b(?:var|let|const)\s+(_0x[a-fA-F0-9]+)\s*=\s*\[/g;
        let m;
        let arrayName = "";
        while ((m = arrDeclRe.exec(src)) !== null) {
            const blk = extractStatementBlock(src, m.index);
            if (blk && blk.end - blk.start >= 40 && blk.end - blk.start <= 180000) {
                arrayName = m[1];
                blocks.push(blk);
                break;
            }
        }
        if (!arrayName) {
            const fnArrRe = /\bfunction\s+(_0x[a-fA-F0-9]+)\s*\(\s*\)\s*\{[\s\S]{0,160}\[\s*['"]/g;
            if ((m = fnArrRe.exec(src)) !== null) {
                const blk = extractStatementBlock(src, m.index);
                if (blk && blk.end - blk.start <= 180000) {
                    arrayName = m[1];
                    blocks.push(blk);
                    declaredFns.add(arrayName);
                }
            }
        }
        if (!arrayName) return { code: src, changed: false, resolvedCount: 0 };

        // 2) Find decoder function(s) referencing `arrayName`
        const decFnRe = /\b(?:function\s+(_0x[a-fA-F0-9]+)\s*\(|(?:var|let|const)\s+(_0x[a-fA-F0-9]+)\s*=\s*function\s*\()/g;
        let decoderName = "";
        while ((m = decFnRe.exec(src)) !== null) {
            const fnName = m[1] || m[2];
            if (!fnName || fnName === arrayName) continue;
            const blk = extractStatementBlock(src, m.index);
            if (!blk || blk.end - blk.start > 35000) continue;
            const snippet = src.slice(blk.start, blk.end);
            if (snippet.includes(arrayName) && /return\s+/.test(snippet)) {
                blocks.push(blk);
                declaredFns.add(fnName);
                if (!decoderName) decoderName = fnName;
                if (blocks.length >= 4) break;
            }
        }
        if (!decoderName) return { code: src, changed: false, resolvedCount: 0 };

        // 3) Find optional rotator IIFE referencing `arrayName` (push/shift shuffle)
        const iifeRe = /\(\s*function\s*\([^)]{1,80}\)\s*\{/g;
        while ((m = iifeRe.exec(src)) !== null) {
            const blk = extractStatementBlock(src, m.index);
            if (!blk || blk.end - blk.start > 16000) continue;
            const snippet = src.slice(blk.start, blk.end);
            if (snippet.includes(arrayName) && /(?:push|shift|parseInt|while\s*\(\s*!!\[\]\s*\)|while\s*\(\s*true\s*\))/.test(snippet)) {
                blocks.push(blk);
                break;
            }
        }

        // Deduplicate & sort preamble blocks in source order
        blocks.sort((a, b) => a.start - b.start);
        const preambleParts = [];
        let lastEnd = -1;
        for (let i = 0; i < blocks.length; i++) {
            if (blocks[i].start < lastEnd) continue;
            preambleParts.push(src.slice(blocks[i].start, blocks[i].end));
            lastEnd = blocks[i].end;
        }
        const preamble = preambleParts.join("\n");
        if (!preamble || preamble.length > MAX_SANDBOX_PREAMBLE_CHARS) {
            return { code: src, changed: false, resolvedCount: 0 };
        }
        // Reject preamble if it attempts network, DOM, or timer side effects
        if (/\b(?:fetch|XMLHttpRequest|WebSocket|document\.write|localStorage|sessionStorage|indexedDB|importScripts)\b/.test(preamble)) {
            return { code: src, changed: false, resolvedCount: 0 };
        }

        // 4) Execute ONLY the isolated preamble in a shadowed sandbox to get the live decoder function
        let decoderFn = null;
        try {
            const safeAtob = typeof atob === "function" ? atob : undefined;
            const sandboxFactory = new Function(
                "window", "self", "globalThis", "document", "fetch", "XMLHttpRequest",
                "WebSocket", "setTimeout", "setInterval", "navigator", "location",
                "localStorage", "sessionStorage", "indexedDB", "chrome", "browser",
                "importScripts", "atob",
                preamble + "\n;return typeof " + decoderName + " === 'function' ? " + decoderName + " : null;"
            );
            decoderFn = sandboxFactory(
                undefined, undefined, undefined, undefined, undefined, undefined,
                undefined, undefined, undefined, undefined, undefined,
                undefined, undefined, undefined, undefined, undefined,
                undefined, safeAtob
            );
        } catch (_e) {
            return { code: src, changed: false, resolvedCount: 0 };
        }

        if (typeof decoderFn !== "function") {
            return { code: src, changed: false, resolvedCount: 0 };
        }

        // 5) Collect decoder name + any direct local aliases (`const _0xAlias = _0xDecoder`)
        const aliasNames = new Set([decoderName]);
        let addedAlias = true;
        for (let round = 0; round < 3 && addedAlias; round++) {
            addedAlias = false;
            const aliasRe = /\b(?:var|let|const)\s+([a-zA-Z_$][\w$]{1,32})\s*=\s*([a-zA-Z_$][\w$]{1,32})\s*[;,]/g;
            while ((m = aliasRe.exec(src)) !== null) {
                if (aliasNames.has(m[2]) && !aliasNames.has(m[1])) {
                    aliasNames.add(m[1]);
                    addedAlias = true;
                }
            }
        }

        const escapedNames = Array.from(aliasNames).map((n) => n.replace(/\$/g, "\\$"));
        const callRe = new RegExp(
            "\\b(?:" + escapedNames.join("|") + ")\\s*\\(\\s*((?:0x[0-9a-fA-F]+|\\d+|['\"](?:0x[0-9a-fA-F]+|\\d+)['\"]))(?:\\s*,\\s*(['\"])((?:\\\\.|(?!\\2)[^\\\\\\r\\n]){1,32})\\2)?\\s*\\)",
            "g"
        );

        let resolvedCount = 0;
        const out = src.replace(callRe, (full, arg1Raw, _q2, arg2Val) => {
            if (resolvedCount >= MAX_DECODER_REPLACEMENTS) return full;
            try {
                let idxArg = arg1Raw;
                if ((idxArg.startsWith("'") && idxArg.endsWith("'")) || (idxArg.startsWith('"') && idxArg.endsWith('"'))) {
                    idxArg = idxArg.slice(1, -1);
                } else {
                    idxArg = idxArg.startsWith("0x") || idxArg.startsWith("0X") ? parseInt(idxArg, 16) : parseInt(idxArg, 10);
                }
                const val = arg2Val !== undefined ? decoderFn(idxArg, arg2Val) : decoderFn(idxArg);
                if (typeof val === "string" && val.length <= 2000) {
                    resolvedCount++;
                    return JSON.stringify(val);
                }
            } catch (_e) {}
            return full;
        });

        return { code: out, changed: resolvedCount > 0, resolvedCount };
    }

    function foldStringConcats(src) {
        let out = src;
        let changed = false;
        for (let pass = 0; pass < 4; pass++) {
            const next = out.replace(/"((?:[^"\\]|\\.){0,300})"\s*\+\s*"((?:[^"\\]|\\.){0,300})"/g, (_, a, b) => {
                changed = true;
                return '"' + a + b + '"';
            }).replace(/'((?:[^'\\]|\\.){0,300})'\s*\+\s*'((?:[^'\\]|\\.){0,300})'/g, (_, a, b) => {
                changed = true;
                return "'" + a + b + "'";
            });
            if (next === out) break;
            out = next;
        }
        return { code: out, changed };
    }

    function resolveSimpleStringArrays(src) {
        const arrRe = /\b(?:var|let|const)\s+(_0x[a-fA-F0-9]+|[a-zA-Z_$][\w$]{0,20})\s*=\s*\[((?:\s*(?:"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*')\s*,?\s*){2,800})\]\s*;/g;
        const arrays = new Map();
        let m;
        while ((m = arrRe.exec(src)) !== null) {
            const name = m[1];
            if (new RegExp("\\b" + name.replace(/\$/g, "\\$") + "\\s*\\.\\s*(?:push|pop|shift|unshift|splice|reverse)\\b").test(src)) {
                continue;
            }
            try {
                const items = [];
                const itemRe = /"((?:[^"\\]|\\.)*)"|'((?:[^'\\]|\\.)*)'/g;
                let im;
                while ((im = itemRe.exec(m[2])) !== null) {
                    const raw = im[1] !== undefined ? im[1] : im[2];
                    items.push(raw);
                }
                if (items.length >= 2) arrays.set(name, items);
            } catch (_e) {}
        }
        if (arrays.size === 0) return { code: src, changed: false, resolvedCount: 0 };

        let out = src;
        let resolvedCount = 0;
        for (const [name, items] of arrays.entries()) {
            const esc = name.replace(/\$/g, "\\$");
            const idxRe = new RegExp("\\b" + esc + "\\s*\\[\\s*(0x[0-9a-fA-F]+|\\d+)\\s*\\]", "g");
            out = out.replace(idxRe, (full, idxStr) => {
                const idx = idxStr.startsWith("0x") || idxStr.startsWith("0X") ? parseInt(idxStr, 16) : parseInt(idxStr, 10);
                if (idx >= 0 && idx < items.length) {
                    resolvedCount++;
                    return '"' + items[idx].replace(/(?<!\\)"/g, '\\"') + '"';
                }
                return full;
            });
        }
        return { code: out, changed: resolvedCount > 0, resolvedCount };
    }

    function decodeInlineBase64AndJoins(src) {
        let changed = false;
        let out = src;
        if (typeof atob === "function") {
            out = out.replace(/\batob\s*\(\s*(['"])([A-Za-z0-9+/=]{8,300})\1\s*\)/g, (full, _q, b64) => {
                try {
                    const dec = atob(b64);
                    if (dec && /^[\x09\x0a\x0d\x20-\x7e]+$/.test(dec)) {
                        changed = true;
                        return JSON.stringify(dec);
                    }
                } catch (_e) {}
                return full;
            });
        }
        out = out.replace(/\[\s*((?:["'](?:[^"'\\]|\\.){0,40}["']\s*,\s*){2,60}["'](?:[^"'\\]|\\.){0,40}["'])\s*\]\s*\.\s*join\s*\(\s*(['"])([^'"]{0,4})\2\s*\)/g, (full, body, _q, sep) => {
            try {
                const items = [];
                const re = /"((?:[^"\\]|\\.)*)"|'((?:[^'\\]|\\.)*)'/g;
                let im;
                while ((im = re.exec(body)) !== null) {
                    items.push(im[1] !== undefined ? im[1] : im[2]);
                }
                if (items.length >= 2) {
                    changed = true;
                    return JSON.stringify(items.join(sep));
                }
            } catch (_e) {}
            return full;
        });
        return { code: out, changed };
    }

    function normalizeSyntaxSugar(src) {
        let changed = false;
        let out = src.replace(/([a-zA-Z0-9_$)\]])\s*\[\s*["']([a-zA-Z_$][a-zA-Z0-9_$]{1,40})["']\s*\]/g, (full, left, prop) => {
            const reserved = new Set(["class", "default", "delete", "return", "function", "var", "let", "const", "if", "else", "for", "while", "switch", "case", "break", "new", "in", "of", "typeof", "void", "try", "catch", "finally", "import", "export"]);
            if (reserved.has(prop)) return full;
            changed = true;
            return left + "." + prop;
        });
        const next = out
            .replace(/(?<![\w$.])!0(?![\w$])/g, () => { changed = true; return "true"; })
            .replace(/(?<![\w$.])!1(?![\w$])/g, () => { changed = true; return "false"; })
            .replace(/(?<![\w$.])void\s+0(?![\w$])/g, () => { changed = true; return "undefined"; });
        return { code: next, changed };
    }

    function extractIntelligenceFromCode(code) {
        const urls = new Set();
        const apiPaths = new Set();
        const tokens = new Set();

        const urlRe = /https?:\/\/[^\s"'`<>()\\]{6,260}/g;
        let m;
        while ((m = urlRe.exec(code)) !== null && urls.size < 120) {
            urls.add(m[0].replace(/[.,;:'")\]}]+$/, ""));
        }

        const pathRe = /["'`](\/(?:api|v[0-9]|ajax|embed|source|stream|player|playlist|video|episode|movie|search|download|cdn|hls|dash|subtitle|sub|token|auth|graphql)[^"'`\s\\]{1,180})["'`]/gi;
        while ((m = pathRe.exec(code)) !== null && apiPaths.size < 100) {
            apiPaths.add(m[1]);
        }

        const secretRe = /\b(?:api[_-]?key|secret|token|bearer|decrypt|aes[_-]?key|hmac|signing[_-]?key|iv|salt)\b\s*[:=]\s*["'`]([^"'`]{8,140})["'`]/gi;
        while ((m = secretRe.exec(code)) !== null && tokens.size < 60) {
            tokens.add(m[0].slice(0, 180));
        }

        return {
            urls: Array.from(urls),
            apiPaths: Array.from(apiPaths),
            tokens: Array.from(tokens)
        };
    }

    function process(rawCode, options) {
        const opts = options || {};
        const stages = [];
        if (typeof rawCode !== "string" || !rawCode.trim()) {
            return { code: "", stages, urls: [], apiPaths: [], tokens: [], truncated: false };
        }
        let truncated = false;
        let code = rawCode;
        if (code.length > MAX_INPUT_CHARS) {
            code = code.slice(0, MAX_INPUT_CHARS);
            truncated = true;
            stages.push("truncated_to_2mb");
        }

        // Stage 1: URL/unescape wrapper
        const urlUnpacked = unpackUrlEncoded(code);
        if (urlUnpacked) {
            code = urlUnpacked;
            stages.push("url_unescape");
        }

        // Stage 2: Recursive Dean Edwards Packer unpack
        let packerLoops = 0;
        while (packerLoops < MAX_PACKER_DEPTH) {
            const next = unpackDeanEdwardsOnce(code);
            if (!next || next === code) break;
            code = next;
            packerLoops++;
        }
        if (packerLoops > 0) stages.push("packer_x" + packerLoops);

        // Stage 3: Hex / Unicode / fromCharCode decoding
        const cc = decodeCharCodeCalls(code);
        if (cc.changed) {
            code = cc.code;
            stages.push("charcode_decode");
        }
        const ue = unescapeStringLiterals(code);
        if (ue.changed) {
            code = ue.code;
            stages.push("hex_unicode_unescape");
        }

        // Stage 3B: Offline obfuscator.io rotated string-array + Base64/RC4 decoder
        const obfRes = resolveObfuscatorIoStringArrays(code);
        if (obfRes.changed) {
            code = obfRes.code;
            stages.push("obfuscator_io_x" + obfRes.resolvedCount);
        }

        // Stage 4: Static string array resolution + concat folding
        const arrRes = resolveSimpleStringArrays(code);
        if (arrRes.changed) {
            code = arrRes.code;
            stages.push("string_array_x" + arrRes.resolvedCount);
        }
        const b64Join = decodeInlineBase64AndJoins(code);
        if (b64Join.changed) {
            code = b64Join.code;
            stages.push("atob_array_join_fold");
        }
        const fc = foldStringConcats(code);
        if (fc.changed) {
            code = fc.code;
            stages.push("string_concat_fold");
        }

        // Stage 5: Bracket-to-dot and boolean/void normalization
        const ns = normalizeSyntaxSugar(code);
        if (ns.changed) {
            code = ns.code;
            stages.push("syntax_normalize");
        }

        // Stage 6: Full offline code formatting via bundled rebranded engine
        if (opts.format !== false && typeof root.uhFormatJs === "function") {
            try {
                code = root.uhFormatJs(code, {
                    indent_size: 2,
                    space_in_empty_paren: false,
                    preserve_newlines: true,
                    max_preserve_newlines: 2,
                    unescape_strings: true,
                    end_with_newline: true
                });
                stages.push("formatted");
            } catch (_e) {}
        }

        const intel = extractIntelligenceFromCode(code);
        return {
            code,
            stages,
            urls: intel.urls,
            apiPaths: intel.apiPaths,
            tokens: intel.tokens,
            truncated
        };
    }

    root.UHCodeUnpacker = {
        process,
        extractIntelligenceFromCode
    };
})(typeof window !== "undefined" ? window : globalThis);
