// -----------------------------------------------------------------------------
// UH Capture Studio v2 — Stealth Main-World Runtime Hooks
// Loaded ONLY when Capture Studio is actively recording.
// Wraps WebSocket, EventSource, crypto.subtle, WebAssembly, atob/btoa,
// TextDecoder, Worker/ServiceWorker, eval/Function, MSE/EME, SPA History,
// cross-frame postMessage/MessageChannel, smart JSON.parse payload tap,
// user journey clicks/forms/popups, Blob downloads, and optional Anti-Trap Shield.
// -----------------------------------------------------------------------------
(function () {
    "use strict";
    if (window.__uhCaptureHooksInstalled) return;
    window.__uhCaptureHooksInstalled = true;

    let cfg = window.__UH_CAP_CFG__ || { active: true, antiTrapShield: false, modules: {} };
    try { delete window.__UH_CAP_CFG__; } catch (_e) {}

    window.addEventListener("message", function (ev) {
        if (ev && ev.source === window && ev.data && ev.data.type === "UH_CAP_UPDATE_CFG") {
            cfg = ev.data.cfg || { active: false, antiTrapShield: false, modules: {} };
        }
    });

    function isModEnabled(name) {
        if (!cfg || !cfg.active) return false;
        if (!cfg.modules || cfg.modules[name] === undefined) return true;
        return cfg.modules[name] === true;
    }

    function isAntiTrapEnabled() {
        return Boolean(cfg && cfg.active && cfg.antiTrapShield === true);
    }

    // Native toString cloak so anti-tamper checks still see `[native code]`
    const nativeStringMap = new WeakMap();
    const origFnToString = Function.prototype.toString;
    try {
        const cloakedToString = function toString() {
            if (nativeStringMap.has(this)) return nativeStringMap.get(this);
            return origFnToString.call(this);
        };
        nativeStringMap.set(cloakedToString, "function toString() {\n    [native code]\n}");
        Object.defineProperty(Function.prototype, "toString", {
            value: cloakedToString,
            writable: true,
            configurable: true
        });
    } catch (_e) {}

    function cloak(fn, orig) {
        try {
            const label = orig ? origFnToString.call(orig) : "function () {\n    [native code]\n}";
            nativeStringMap.set(fn, label);
        } catch (_e) {}
        return fn;
    }

    // Rate-limited, deduplicated relay to isolated bridge
    const recentFingerprints = new Set();
    let emitBudget = 0;
    let budgetResetAt = Date.now() + 1000;
    const origWindowPostMessage = window.postMessage.bind(window);

    function emit(category, payload, dedupeKey) {
        if (!cfg || !cfg.active) return;
        const now = Date.now();
        if (now > budgetResetAt) {
            emitBudget = 0;
            budgetResetAt = now + 1000;
        }
        if (emitBudget > 75) return;
        if (dedupeKey) {
            const k = category + "|" + dedupeKey;
            if (recentFingerprints.has(k)) return;
            if (recentFingerprints.size > 700) recentFingerprints.clear();
            recentFingerprints.add(k);
        }
        emitBudget++;
        try {
            origWindowPostMessage({
                type: "UH_CAP_HOOK_EVENT",
                category: category,
                payload: payload
            }, "*");
        } catch (_e) {}
    }

    function emitJourney(kind, payload) {
        if (!cfg || !cfg.active) return;
        try {
            origWindowPostMessage({
                type: "UH_CAP_JOURNEY_EVENT",
                kind: kind,
                payload: payload
            }, "*");
        } catch (_e) {}
    }

    function toHex(buf, maxBytes) {
        try {
            const u8 = buf instanceof Uint8Array
                ? buf
                : (ArrayBuffer.isView(buf) ? new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength) : new Uint8Array(buf));
            const lim = Math.min(u8.length, maxBytes || 256);
            let s = "";
            for (let i = 0; i < lim; i++) s += u8[i].toString(16).padStart(2, "0");
            return s;
        } catch (_e) {
            return "";
        }
    }

    function toBase64Bounded(buf, maxBytes) {
        try {
            const u8 = buf instanceof Uint8Array
                ? buf
                : (ArrayBuffer.isView(buf) ? new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength) : new Uint8Array(buf));
            if (u8.length > maxBytes) return "";
            let bin = "";
            const chunk = 0x8000;
            for (let i = 0; i < u8.length; i += chunk) {
                bin += String.fromCharCode.apply(null, u8.subarray(i, Math.min(i + chunk, u8.length)));
            }
            return btoa(bin);
        } catch (_e) {
            return "";
        }
    }

    function tryUtf8Preview(buf, maxChars) {
        try {
            const u8 = buf instanceof Uint8Array
                ? buf
                : (ArrayBuffer.isView(buf) ? new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength) : new Uint8Array(buf));
            const slice = u8.subarray(0, Math.min(u8.length, maxChars || 1024));
            const text = new TextDecoder("utf-8", { fatal: false }).decode(slice);
            let printable = 0;
            for (let i = 0; i < text.length; i++) {
                const c = text.charCodeAt(i);
                if (c === 9 || c === 10 || c === 13 || (c >= 32 && c < 127)) printable++;
            }
            return text.length > 0 && printable / text.length >= 0.7 ? text : "";
        } catch (_e) {
            return "";
        }
    }

    function compactStack() {
        try {
            const lines = String(new Error().stack || "").split("\n");
            const out = [];
            for (let i = 2; i < lines.length && out.length < 3; i++) {
                const l = lines[i].trim();
                if (l && !l.includes("page_hooks.js")) out.push(l.slice(0, 140));
            }
            return out.join(" <- ");
        } catch (_e) {
            return "";
        }
    }

    // -------------------------------------------------------------------------
    // 1. WebSocket & EventSource Capture
    // -------------------------------------------------------------------------
    if (typeof window.WebSocket === "function") {
        const OrigWS = window.WebSocket;
        const WrappedWS = function WebSocket(url, protocols) {
            const ws = protocols !== undefined ? new OrigWS(url, protocols) : new OrigWS(url);
            if (isModEnabled("websocket")) {
                const wsUrl = String(url || "");
                emit("websocket", { event: "open", url: wsUrl, protocols: protocols ? String(protocols) : "" }, "ws_open|" + wsUrl);
                const origSend = ws.send;
                ws.send = cloak(function (data) {
                    if (isModEnabled("websocket")) {
                        const preview = typeof data === "string"
                            ? data.slice(0, 4000)
                            : ("[binary " + (data && data.byteLength ? data.byteLength : 0) + "B] " + toHex(data, 96));
                        emit("websocket", {
                            event: "send",
                            url: wsUrl,
                            size: typeof data === "string" ? data.length : (data && data.byteLength) || 0,
                            data: preview
                        }, "ws_s|" + wsUrl + "|" + preview.slice(0, 80));
                    }
                    return origSend.apply(this, arguments);
                }, origSend);

                ws.addEventListener("message", function (e) {
                    if (!isModEnabled("websocket")) return;
                    const d = e.data;
                    const preview = typeof d === "string"
                        ? d.slice(0, 4000)
                        : ("[binary " + (d && d.byteLength ? d.byteLength : 0) + "B] " + toHex(d, 96));
                    emit("websocket", {
                        event: "recv",
                        url: wsUrl,
                        size: typeof d === "string" ? d.length : (d && d.byteLength) || 0,
                        data: preview
                    }, "ws_r|" + wsUrl + "|" + preview.slice(0, 80));
                });
            }
            return ws;
        };
        WrappedWS.prototype = OrigWS.prototype;
        WrappedWS.CONNECTING = OrigWS.CONNECTING;
        WrappedWS.OPEN = OrigWS.OPEN;
        WrappedWS.CLOSING = OrigWS.CLOSING;
        WrappedWS.CLOSED = OrigWS.CLOSED;
        try { window.WebSocket = cloak(WrappedWS, OrigWS); } catch (_e) {}
    }

    if (typeof window.EventSource === "function") {
        const OrigES = window.EventSource;
        const WrappedES = function EventSource(url, init) {
            const es = init !== undefined ? new OrigES(url, init) : new OrigES(url);
            if (isModEnabled("websocket")) {
                const esUrl = String(url || "");
                emit("websocket", { event: "sse_open", url: esUrl }, "sse|" + esUrl);
                es.addEventListener("message", function (e) {
                    if (!isModEnabled("websocket")) return;
                    const text = String(e.data || "").slice(0, 4000);
                    emit("websocket", { event: "sse_msg", url: esUrl, data: text }, "ssem|" + esUrl + "|" + text.slice(0, 80));
                });
            }
            return es;
        };
        WrappedES.prototype = OrigES.prototype;
        try { window.EventSource = cloak(WrappedES, OrigES); } catch (_e) {}
    }

    // -------------------------------------------------------------------------
    // 2. crypto.subtle (importKey, decrypt, encrypt, deriveKey, digest, sign)
    // -------------------------------------------------------------------------
    if (window.crypto && window.crypto.subtle) {
        const subtle = window.crypto.subtle;
        const keyMeta = new WeakMap();

        ["importKey", "decrypt", "encrypt", "deriveKey", "deriveBits", "digest", "sign"].forEach(function (op) {
            const orig = subtle[op];
            if (typeof orig !== "function") return;
            subtle[op] = cloak(function () {
                const args = arguments;
                const promise = orig.apply(this, args);
                if (!isModEnabled("crypto")) return promise;
                try {
                    if (op === "importKey") {
                        const fmt = String(args[0] || "");
                        const keyData = args[1];
                        const algo = args[2];
                        const algoName = typeof algo === "string" ? algo : (algo && algo.name) || "";
                        const keyHex = fmt === "raw" ? toHex(keyData, 128) : (fmt === "jwk" ? JSON.stringify(keyData).slice(0, 600) : "");
                        const info = { op, format: fmt, algo: algoName, keyHex };
                        if (promise && typeof promise.then === "function") {
                            promise.then(function (k) { try { keyMeta.set(k, info); } catch (_e) {} }).catch(() => {});
                        }
                        emit("crypto", info, "ik|" + algoName + "|" + keyHex.slice(0, 40));
                    } else if (op === "decrypt" || op === "encrypt") {
                        const algo = args[0];
                        const key = args[1];
                        const input = args[2];
                        const algoName = typeof algo === "string" ? algo : (algo && algo.name) || "";
                        const ivHex = algo && algo.iv ? toHex(algo.iv, 64) : (algo && algo.counter ? toHex(algo.counter, 64) : "");
                        const km = keyMeta.get(key) || {};
                        if (promise && typeof promise.then === "function") {
                            promise.then(function (res) {
                                const textPreview = op === "decrypt" ? tryUtf8Preview(res, 2400) : tryUtf8Preview(input, 2400);
                                emit("crypto", {
                                    op: op,
                                    algo: algoName,
                                    ivHex: ivHex,
                                    keyHex: km.keyHex || "",
                                    inputHex: toHex(input, 96),
                                    outputHex: toHex(res, 96),
                                    textPreview: textPreview
                                }, op + "|" + algoName + "|" + ivHex + "|" + (textPreview || toHex(res, 24)).slice(0, 64));
                            }).catch(() => {});
                        }
                    } else {
                        const algo = args[0];
                        const algoName = typeof algo === "string" ? algo : (algo && algo.name) || "";
                        emit("crypto", { op: op, algo: algoName }, op + "|" + algoName);
                    }
                } catch (_e) {}
                return promise;
            }, orig);
        });
    }

    // -------------------------------------------------------------------------
    // 3. WebAssembly (Blobs, Exports, Memory String Scan)
    // -------------------------------------------------------------------------
    if (window.WebAssembly) {
        function inspectWasmExports(instance, tag) {
            if (!instance || !instance.exports) return;
            const expNames = Object.keys(instance.exports);
            let memoryObj = null;
            for (let i = 0; i < expNames.length; i++) {
                const v = instance.exports[expNames[i]];
                if (v instanceof WebAssembly.Memory) memoryObj = v;
            }
            if (isModEnabled("wasm")) {
                emit("wasm_call", { event: "exports", tag: tag, exports: expNames.slice(0, 60) }, "wexp|" + expNames.slice(0, 12).join(","));
            }
            if (memoryObj && isModEnabled("wasm")) {
                setTimeout(function () {
                    try {
                        const u8 = new Uint8Array(memoryObj.buffer);
                        const scanLen = Math.min(u8.length, 512 * 1024);
                        const strings = [];
                        let cur = "";
                        for (let i = 0; i < scanLen && strings.length < 40; i++) {
                            const b = u8[i];
                            if (b >= 32 && b < 127) {
                                cur += String.fromCharCode(b);
                            } else {
                                if (cur.length >= 10 && /(https?:\/\/|m3u8|mpd|token|key|aes|bearer|\/api\/|secret)/i.test(cur)) {
                                    strings.push(cur.slice(0, 220));
                                }
                                cur = "";
                            }
                        }
                        if (strings.length > 0) {
                            emit("wasm_memory", { byteLength: u8.length, strings: strings }, "wmem|" + u8.length + "|" + strings[0].slice(0, 40));
                        }
                    } catch (_e) {}
                }, 1500);
            }
        }

        function captureWasmBytes(buf, sourceTag) {
            if (!isModEnabled("wasm") || !buf) return;
            const u8 = buf instanceof Uint8Array ? buf : (ArrayBuffer.isView(buf) ? new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength) : new Uint8Array(buf));
            const b64 = toBase64Bounded(u8, 2 * 1024 * 1024);
            emit("wasm_blob", {
                source: sourceTag,
                byteLength: u8.length,
                magicHex: toHex(u8, 16),
                base64: b64
            }, "wblob|" + u8.length + "|" + toHex(u8, 16));
        }

        const origInst = WebAssembly.instantiate;
        if (typeof origInst === "function") {
            WebAssembly.instantiate = cloak(function (src) {
                if (isModEnabled("wasm") && (src instanceof ArrayBuffer || ArrayBuffer.isView(src))) {
                    captureWasmBytes(src, "instantiate");
                }
                const p = origInst.apply(this, arguments);
                if (p && typeof p.then === "function") {
                    p.then(function (res) {
                        inspectWasmExports(res && res.instance ? res.instance : res, "instantiate");
                    }).catch(() => {});
                }
                return p;
            }, origInst);
        }

        const origInstStream = WebAssembly.instantiateStreaming;
        if (typeof origInstStream === "function") {
            WebAssembly.instantiateStreaming = cloak(function (respPromise) {
                if (isModEnabled("wasm")) {
                    Promise.resolve(respPromise).then(function (resp) {
                        if (resp && typeof resp.clone === "function") {
                            resp.clone().arrayBuffer().then(function (ab) {
                                captureWasmBytes(ab, resp.url || "instantiateStreaming");
                            }).catch(() => {});
                        }
                    }).catch(() => {});
                }
                const p = origInstStream.apply(this, arguments);
                if (p && typeof p.then === "function") {
                    p.then(function (res) {
                        if (res && res.instance) inspectWasmExports(res.instance, "instantiateStreaming");
                    }).catch(() => {});
                }
                return p;
            }, origInstStream);
        }
    }

    // -------------------------------------------------------------------------
    // 4. atob & TextDecoder
    // -------------------------------------------------------------------------
    if (typeof window.atob === "function") {
        const origAtob = window.atob;
        window.atob = cloak(function (str) {
            const res = origAtob.apply(this, arguments);
            if (isModEnabled("decode") && typeof res === "string" && res.length >= 16) {
                const interesting = /(https?:\/\/|\.m3u8|\.mpd|\.mp4|\.vtt|\.srt|\{|\[|eyJ|token|key|secret|sign)/i.test(res);
                if (interesting || res.length >= 48) {
                    emit("atob", { inputLen: String(str || "").length, data: res.slice(0, 6000) }, "atob|" + res.slice(0, 96));
                }
            }
            return res;
        }, origAtob);
    }

    if (window.TextDecoder && TextDecoder.prototype && TextDecoder.prototype.decode) {
        const origDecode = TextDecoder.prototype.decode;
        TextDecoder.prototype.decode = cloak(function () {
            const res = origDecode.apply(this, arguments);
            if (isModEnabled("decode") && typeof res === "string" && res.length >= 24) {
                const isStoryboard = res.startsWith("WEBVTT") && res.includes("#xywh=");
                if (!isStoryboard && (/(#EXTM3U|<MPD|https?:\/\/|"url"|"file"|"sources"|"stream"|token|eyJ|function\s*\()/i.test(res))) {
                    emit("textdecoder", {
                        encoding: this.encoding || "utf-8",
                        length: res.length,
                        data: res.slice(0, 8000)
                    }, "td|" + res.slice(0, 96));
                }
            }
            return res;
        }, origDecode);
    }

    // -------------------------------------------------------------------------
    // 5. Worker, ServiceWorker & Blob URL / Download Catcher
    // -------------------------------------------------------------------------
    const blobUrlSources = new Map();
    if (window.URL && typeof URL.createObjectURL === "function") {
        const origCreateObjUrl = URL.createObjectURL;
        URL.createObjectURL = cloak(function (obj) {
            const url = origCreateObjUrl.apply(this, arguments);
            if (obj instanceof Blob) {
                const t = (obj.type || "").toLowerCase();
                if (isModEnabled("workers") && obj.size > 0 && obj.size <= 512 * 1024) {
                    if (!t || t.includes("javascript") || t.includes("text") || t.includes("mpegurl") || t.includes("xml") || t.includes("json")) {
                        obj.text().then(function (txt) {
                            blobUrlSources.set(url, { type: t, text: txt, size: obj.size });
                            if (t.includes("mpegurl") || txt.trimStart().startsWith("#EXTM3U") || txt.trimStart().startsWith("<MPD")) {
                                emit("mse_eme", { event: "blob_manifest", url: url, mime: t, data: txt.slice(0, 12000) }, "bman|" + txt.slice(0, 80));
                            }
                        }).catch(() => {});
                    } else {
                        blobUrlSources.set(url, { type: t, text: "", size: obj.size });
                    }
                } else {
                    blobUrlSources.set(url, { type: t, text: "", size: obj.size });
                }
            }
            return url;
        }, origCreateObjUrl);
    }

    if (window.HTMLAnchorElement && HTMLAnchorElement.prototype && HTMLAnchorElement.prototype.click) {
        const origAnchorClick = HTMLAnchorElement.prototype.click;
        HTMLAnchorElement.prototype.click = cloak(function () {
            try {
                const href = String(this.href || this.getAttribute("href") || "");
                const dlName = String(this.getAttribute("download") || "");
                if (isModEnabled("media") && (dlName || href.startsWith("blob:") || href.startsWith("magnet:"))) {
                    const blobMeta = blobUrlSources.get(href);
                    emit("blob_download", {
                        href: href.slice(0, 800),
                        filename: dlName.slice(0, 200),
                        mime: blobMeta ? blobMeta.type : "",
                        size: blobMeta ? blobMeta.size : 0,
                        preview: blobMeta && blobMeta.text ? blobMeta.text.slice(0, 2000) : ""
                    }, "bdl|" + href.slice(0, 80) + "|" + dlName);
                    emitJourney("DOWNLOAD_FOUND", {
                        toUrl: href.slice(0, 800),
                        detail: dlName ? ("Blob/Anchor download: " + dlName) : "Programmatic download click"
                    });
                }
            } catch (_e) {}
            return origAnchorClick.apply(this, arguments);
        }, origAnchorClick);
    }

    if (typeof window.Worker === "function") {
        const OrigWorker = window.Worker;
        const WrappedWorker = function Worker(scriptURL, opts) {
            if (isModEnabled("workers")) {
                const u = String(scriptURL || "");
                const blobInfo = blobUrlSources.get(u);
                emit("worker", {
                    kind: "Worker",
                    url: u,
                    type: (opts && opts.type) || "classic",
                    blobSource: blobInfo ? blobInfo.text.slice(0, 12000) : ""
                }, "wrk|" + u);
            }
            return opts !== undefined ? new OrigWorker(scriptURL, opts) : new OrigWorker(scriptURL);
        };
        WrappedWorker.prototype = OrigWorker.prototype;
        try { window.Worker = cloak(WrappedWorker, OrigWorker); } catch (_e) {}
    }

    if (navigator.serviceWorker && typeof navigator.serviceWorker.register === "function") {
        const origSwReg = navigator.serviceWorker.register;
        navigator.serviceWorker.register = cloak(function (scriptURL, opts) {
            if (isModEnabled("workers")) {
                const u = String(scriptURL || "");
                emit("service_worker", { url: u, scope: (opts && opts.scope) || "" }, "sw|" + u);
            }
            return origSwReg.apply(this, arguments);
        }, origSwReg);
    }

    // -------------------------------------------------------------------------
    // 6. Dynamic eval + Optional Anti-Trap Shield (OFF by default)
    // -------------------------------------------------------------------------
    const DEBUGGER_STMT_RE = /\bdebugger\b\s*;?/g;
    const origEval = window.eval;
    if (typeof origEval === "function") {
        try {
            window.eval = cloak(function (code) {
                let effective = code;
                if (typeof code === "string") {
                    if (isModEnabled("eval") && code.length >= 64) {
                        emit("eval_unpack", {
                            kind: "eval",
                            length: code.length,
                            code: code.slice(0, 24000)
                        }, "eval|" + code.length + "|" + code.slice(0, 80));
                    }
                    if (isAntiTrapEnabled() && DEBUGGER_STMT_RE.test(code)) {
                        effective = code.replace(DEBUGGER_STMT_RE, "/*shield*/");
                    }
                }
                return origEval.call(this, effective);
            }, origEval);
        } catch (_e) {}
    }

    const OrigFunction = window.Function;
    if (typeof OrigFunction === "function") {
        try {
            const WrappedFunction = function Function() {
                const args = Array.prototype.slice.call(arguments);
                if (isAntiTrapEnabled() && args.length > 0) {
                    const lastIdx = args.length - 1;
                    if (typeof args[lastIdx] === "string" && DEBUGGER_STMT_RE.test(args[lastIdx])) {
                        args[lastIdx] = args[lastIdx].replace(DEBUGGER_STMT_RE, "/*shield*/");
                    }
                }
                return OrigFunction.apply(this, args);
            };
            WrappedFunction.prototype = OrigFunction.prototype;
            Object.defineProperty(OrigFunction.prototype, "constructor", {
                value: cloak(WrappedFunction, OrigFunction),
                writable: true,
                configurable: true
            });
            window.Function = cloak(WrappedFunction, OrigFunction);
        } catch (_e) {}
    }

    if (typeof window.setInterval === "function") {
        const origSetInterval = window.setInterval;
        window.setInterval = cloak(function (fn, delay) {
            if (isAntiTrapEnabled()) {
                const ms = Number(delay) || 0;
                const src = typeof fn === "string" ? fn : (typeof fn === "function" ? origFnToString.call(fn) : "");
                if (ms <= 1500 && /\bdebugger\b/.test(src)) {
                    return 0;
                }
            }
            return origSetInterval.apply(this, arguments);
        }, origSetInterval);
    }

    // -------------------------------------------------------------------------
    // 7. MSE & EME (Read-only Metadata: Key System, PSSH initData, Codecs)
    // -------------------------------------------------------------------------
    if (window.MediaSource && MediaSource.prototype && MediaSource.prototype.addSourceBuffer) {
        const origAddSB = MediaSource.prototype.addSourceBuffer;
        MediaSource.prototype.addSourceBuffer = cloak(function (mime) {
            const sb = origAddSB.apply(this, arguments);
            if (isModEnabled("media")) {
                emit("mse_eme", { event: "mse_codec", mime: String(mime || "") }, "mse|" + String(mime || ""));
            }
            return sb;
        }, origAddSB);
    }

    if (navigator.requestMediaKeySystemAccess) {
        const origReqKey = navigator.requestMediaKeySystemAccess;
        navigator.requestMediaKeySystemAccess = cloak(function (keySystem, supportedConfigs) {
            if (isModEnabled("media")) {
                emit("mse_eme", {
                    event: "eme_key_system",
                    keySystem: String(keySystem || ""),
                    configs: JSON.stringify(supportedConfigs || []).slice(0, 2000)
                }, "eme|" + String(keySystem || ""));
            }
            return origReqKey.apply(this, arguments);
        }, origReqKey);
    }

    if (window.MediaKeySession && MediaKeySession.prototype && MediaKeySession.prototype.generateRequest) {
        const origGenReq = MediaKeySession.prototype.generateRequest;
        MediaKeySession.prototype.generateRequest = cloak(function (initDataType, initData) {
            if (isModEnabled("media")) {
                emit("mse_eme", {
                    event: "eme_pssh",
                    initDataType: String(initDataType || ""),
                    psshBase64: toBase64Bounded(initData, 64 * 1024),
                    psshHex: toHex(initData, 256)
                }, "pssh|" + toHex(initData, 32));
            }
            return origGenReq.apply(this, arguments);
        }, origGenReq);
    }

    // -------------------------------------------------------------------------
    // 8. SPA History Route Tracker
    // -------------------------------------------------------------------------
    ["pushState", "replaceState"].forEach(function (fnName) {
        const orig = history[fnName];
        if (typeof orig !== "function") return;
        history[fnName] = cloak(function (state, title, url) {
            const prevUrl = location.href;
            const res = orig.apply(this, arguments);
            if (isModEnabled("dom")) {
                emit("spa_route", { action: fnName, url: location.href, target: url ? String(url) : "" }, "spa|" + location.href);
                if (location.href !== prevUrl) {
                    emitJourney("NAVIGATE", { fromUrl: prevUrl, toUrl: location.href, detail: "SPA " + fnName });
                }
            }
            return res;
        }, orig);
    });

    // -------------------------------------------------------------------------
    // 9. Cross-Frame window.postMessage & MessageChannel Interceptor
    // -------------------------------------------------------------------------
    function serializePostMsg(data) {
        try {
            if (typeof data === "string") return data.slice(0, 6000);
            return JSON.stringify(data).slice(0, 6000);
        } catch (_e) {
            return String(data || "").slice(0, 1000);
        }
    }

    function isInternalCapMessage(data) {
        return Boolean(data && typeof data === "object" && typeof data.type === "string" && data.type.startsWith("UH_CAP_"));
    }

    window.addEventListener("message", function (ev) {
        if (!isModEnabled("decode") || !ev || isInternalCapMessage(ev.data)) return;
        const preview = serializePostMsg(ev.data);
        if (!preview || preview.length < 4) return;
        emit("postmessage", {
            direction: "recv",
            origin: String(ev.origin || ""),
            data: preview
        }, "pm_r|" + String(ev.origin || "") + "|" + preview.slice(0, 80));
    }, true);

    if (typeof window.postMessage === "function") {
        const origPM = window.postMessage;
        try {
            window.postMessage = cloak(function (message, targetOrigin) {
                if (isModEnabled("decode") && !isInternalCapMessage(message)) {
                    const preview = serializePostMsg(message);
                    if (preview && preview.length >= 4) {
                        emit("postmessage", {
                            direction: "send",
                            targetOrigin: String(targetOrigin || "*"),
                            data: preview
                        }, "pm_s|" + preview.slice(0, 80));
                    }
                }
                return origPM.apply(this, arguments);
            }, origPM);
        } catch (_e) {}
    }

    if (window.MessagePort && MessagePort.prototype && typeof MessagePort.prototype.postMessage === "function") {
        const origPortPM = MessagePort.prototype.postMessage;
        MessagePort.prototype.postMessage = cloak(function (message) {
            if (isModEnabled("decode") && !isInternalCapMessage(message)) {
                const preview = serializePostMsg(message);
                if (preview && preview.length >= 12) {
                    emit("postmessage", {
                        direction: "channel",
                        origin: location.origin,
                        data: preview
                    }, "pm_c|" + preview.slice(0, 80));
                }
            }
            return origPortPM.apply(this, arguments);
        }, origPortPM);
    }

    // -------------------------------------------------------------------------
    // 10. Smart JSON.parse Decrypted-Payload Tap (Nested Players & Ciphers)
    // -------------------------------------------------------------------------
    if (window.JSON && typeof JSON.parse === "function") {
        const origJsonParse = JSON.parse;
        const INTERESTING_JSON_RE = /(?:\.m3u8|\.mpd|\.mp4|\.vtt|\.srt|"sources"|"source"|"file"|"stream"|"streams"|"playlist"|"tracks"|"subtitles"|"download"|"embed"|"server"|"servers"|"episode"|"cipher"|"decrypt"|"license"|"token")/i;
        JSON.parse = cloak(function (text) {
            const res = origJsonParse.apply(this, arguments);
            if (isModEnabled("decode") && typeof text === "string" && text.length >= 40 && text.length <= 120000) {
                if (INTERESTING_JSON_RE.test(text)) {
                    emit("json_parse", {
                        length: text.length,
                        stack: compactStack(),
                        data: text.slice(0, 8000)
                    }, "jp|" + text.length + "|" + text.slice(0, 96));
                }
            }
            return res;
        }, origJsonParse);
    }

    // -------------------------------------------------------------------------
    // 11. User Journey Click, <form> Submit & window.open Tracker
    // -------------------------------------------------------------------------
    document.addEventListener("click", function (ev) {
        if (!isModEnabled("dom") || !ev || !ev.target) return;
        try {
            const el = ev.target.closest ? ev.target.closest("a, button, [role='button'], [data-server], [data-episode], [data-url]") : ev.target;
            if (!el) return;
            const href = el.href || el.getAttribute("href") || el.getAttribute("data-url") || "";
            const label = String(el.textContent || el.getAttribute("aria-label") || el.getAttribute("title") || "").replace(/\s+/g, " ").trim().slice(0, 80);
            if (!href && !label) return;
            emitJourney("CLICK", {
                toUrl: String(href || "").slice(0, 600),
                detail: (el.tagName ? el.tagName.toLowerCase() : "el") + (label ? (": " + label) : "")
            });
        } catch (_e) {}
    }, true);

    document.addEventListener("submit", function (ev) {
        if (!isModEnabled("dom") || !ev || !ev.target) return;
        try {
            const form = ev.target;
            const action = String(form.action || form.getAttribute("action") || location.href).slice(0, 600);
            const method = String(form.method || "GET").toUpperCase();
            const hiddenNames = [];
            let queryVal = "";
            form.querySelectorAll("input, select").forEach(function (inp) {
                if (inp.type === "hidden" && hiddenNames.length < 12 && inp.name) hiddenNames.push(inp.name);
                const nm = String(inp.name || inp.placeholder || "").toLowerCase();
                if (!queryVal && (inp.type === "search" || /^(q|s|query|search|keyword|term)$/.test(nm) || nm.includes("search"))) {
                    queryVal = String(inp.value || "").trim().slice(0, 60);
                }
            });
            emitJourney(queryVal ? "SEARCH" : "FORM_SUBMIT", {
                toUrl: action,
                detail: queryVal ? ("Search: " + queryVal) : (method + (hiddenNames.length > 0 ? (" [" + hiddenNames.join(", ") + "]") : ""))
            });
        } catch (_e) {}
    }, true);

    document.addEventListener("keydown", function (ev) {
        if (!isModEnabled("dom") || !ev || ev.key !== "Enter" || !ev.target) return;
        try {
            const t = ev.target;
            if (!t.tagName || t.tagName.toLowerCase() !== "input") return;
            const nm = String(t.name || t.placeholder || t.getAttribute("aria-label") || "").toLowerCase();
            const val = String(t.value || "").trim();
            if (val && (t.type === "search" || /^(q|s|query|search|keyword|term)$/.test(nm) || nm.includes("search"))) {
                emitJourney("SEARCH", {
                    toUrl: location.href,
                    detail: "Search input: " + val.slice(0, 60)
                });
            }
        } catch (_e) {}
    }, true);

    let lastScrolledUrl = "";
    window.addEventListener("scroll", function () {
        if (!isModEnabled("dom")) return;
        try {
            if (lastScrolledUrl !== location.href && (window.scrollY || document.documentElement.scrollTop || 0) > 260) {
                lastScrolledUrl = location.href;
                emitJourney("SCROLL", {
                    toUrl: location.href,
                    detail: "Scrolled feed (" + Math.round(window.scrollY || 0) + "px)"
                });
            }
        } catch (_e) {}
    }, { passive: true });

    if (typeof window.open === "function") {
        const origOpen = window.open;
        window.open = cloak(function (url) {
            if (isModEnabled("dom") && url) {
                emitJourney("POPUP", { toUrl: String(url).slice(0, 600), detail: "window.open()" });
            }
            return origOpen.apply(this, arguments);
        }, origOpen);
    }
})();
