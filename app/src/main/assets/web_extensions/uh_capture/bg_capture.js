// -----------------------------------------------------------------------------
// UH Capture Studio v2 — Zero-Idle Background Network, Journey, SourceMap,
// Cookie & Unpacker Engine.
// Dynamically attaches webRequest + webNavigation listeners ONLY while
// captureActive === true and detaches them immediately on Stop for strictly
// 0% browser overhead during normal browsing.
// -----------------------------------------------------------------------------
(function () {
    "use strict";

    const api = typeof browser !== "undefined" ? browser : chrome;

    let captureActive = false;
    let listenersAttached = false;
    let captureConfig = {
        active: false,
        preset: "smart", // "smart" | "balanced" | "raw"
        autoDomSnapshot: true,
        antiTrapShield: false, // Optional toggle, strictly OFF by default
        modules: {
            network: true,
            websocket: true,
            crypto: true,
            wasm: true,
            decode: true,
            workers: true,
            eval: true,
            media: true,
            dom: true
        }
    };

    let nativePort = null;
    const inflight = new Map(); // requestId -> meta
    const probedSegmentHostCounts = new Map(); // host|kind -> count (up to 2 for differential XOR analysis)
    const fetchedSourceMaps = new Set();

    const MAX_TEXT_BODY_BYTES = 1024 * 1024; // 1 MB inline IPC cap for text/JS/manifests
    const MAX_SOURCEMAP_BYTES = 1024 * 1024; // 1 MB source map cap
    const MAX_WASM_BODY_BYTES = 2 * 1024 * 1024;
    const MAX_SEGMENT_PROBE_BYTES = 4096; // 4 KB first-segment magic-byte & XOR sniffer
    const MAX_PROBES_PER_HOST = 2;

    const NOISE_HOST_RE = /(?:^|\.)(?:doubleclick\.net|googlesyndication\.com|google-analytics\.com|googletagmanager\.com|facebook\.net|connect\.facebook\.net|hotjar\.com|clarity\.ms|mc\.yandex\.ru|scorecardresearch\.com|adnxs\.com|taboola\.com|outbrain\.com|popads\.net|exoclick\.com|juicyads\.com|histats\.com|sentry\.io|datadoghq\.com|newrelic\.com)$/i;
    const MEDIA_MANIFEST_RE = /\.(?:m3u8|mpd|vtt|srt|ass|ssa|ttml|dfxp|smil)(?:[?#]|$)/i;
    const SEGMENT_URL_RE = /\.(?:ts|m4s|m4v|m4a|cmfv|cmfa|aac|seg)(?:[?#]|$)|seg[-_]?\d+/i;
    const DIRECT_VIDEO_RE = /\.(?:mp4|mkv|webm|mov|avi|flv)(?:[?#]|$)/i;
    const STATIC_NOISE_TYPES = new Set(["font", "image", "imageset", "beacon", "csp_report", "ping"]);
    const URL_FILTER = { urls: ["http://*/*", "https://*/*"] };

    function safeHost(url) {
        try { return new URL(url).hostname.toLowerCase(); } catch (_e) { return ""; }
    }

    function sendNative(msg) {
        try {
            if (nativePort) {
                nativePort.postMessage(msg);
                return;
            }
        } catch (_e) {
            nativePort = null;
        }
        try {
            api.runtime.sendNativeMessage("uhApp", msg).catch(() => {});
        } catch (_e) {}
    }

    function broadcastConfigToTabs() {
        if (!api.tabs || !api.tabs.query) return;
        api.tabs.query({}).then(function (tabs) {
            for (let i = 0; i < tabs.length; i++) {
                const t = tabs[i];
                if (!t || typeof t.id !== "number") continue;
                api.tabs.sendMessage(t.id, { type: "UH_CAP_PUSH_CONFIG", cfg: captureConfig }).catch(() => {});
            }
        }).catch(() => {});
    }

    function snapshotActiveTab() {
        if (!api.tabs || !api.tabs.query) return;
        api.tabs.query({ active: true }).then(function (tabs) {
            for (let i = 0; i < tabs.length; i++) {
                const t = tabs[i];
                if (!t || typeof t.id !== "number") continue;
                api.tabs.sendMessage(t.id, { type: "UH_CAP_TRIGGER_SNAPSHOT" }).catch(() => {});
                if (t.url && /^https?:\/\//i.test(t.url)) {
                    fetchCookiesForUrl(t.url, t.incognito === true, t.cookieStoreId || "");
                }
            }
        }).catch(() => {});
    }

    function startSelectorPickerOnActiveTab() {
        if (!api.tabs || !api.tabs.query) return;
        api.tabs.query({ active: true }).then(function (tabs) {
            for (let i = 0; i < tabs.length; i++) {
                const t = tabs[i];
                if (!t || typeof t.id !== "number") continue;
                api.tabs.sendMessage(t.id, { type: "UH_CAP_START_PICKER" }).catch(() => {});
            }
        }).catch(() => {});
    }

    function fetchCookiesForUrl(url, isPrivate, cookieStoreId) {
        if (!api.cookies || !api.cookies.getAll || !url) return;
        const query = { url: url };
        if (cookieStoreId) query.storeId = cookieStoreId;
        api.cookies.getAll(query).then(function (cookies) {
            if (!Array.isArray(cookies) || cookies.length === 0) return;
            const list = cookies.slice(0, 120).map(function (c) {
                return {
                    name: String(c.name || ""),
                    value: String(c.value || "").slice(0, 2000),
                    domain: String(c.domain || ""),
                    path: String(c.path || "/"),
                    httpOnly: Boolean(c.httpOnly),
                    secure: Boolean(c.secure),
                    sameSite: String(c.sameSite || ""),
                    expirationDate: typeof c.expirationDate === "number" ? c.expirationDate : 0
                };
            });
            sendNative({
                type: "CAPTURE_COOKIES",
                url: url,
                host: safeHost(url),
                isPrivate: Boolean(isPrivate),
                cookies: list
            });
        }).catch(() => {});
    }

    function emitJourney(kind, payload) {
        if (!captureActive) return;
        sendNative(Object.assign({
            type: "CAPTURE_JOURNEY_EVENT",
            kind: kind,
            timestamp: Date.now()
        }, payload || {}));
    }

    function shouldSkipRequest(details) {
        if (!captureActive || !captureConfig.modules.network) return true;
        const url = details.url || "";
        if (!url.startsWith("http://") && !url.startsWith("https://")) return true;
        if (captureConfig.preset === "raw") return false;

        const host = safeHost(url);
        if (captureConfig.preset === "smart" && NOISE_HOST_RE.test(host)) return true;

        if (MEDIA_MANIFEST_RE.test(url) || DIRECT_VIDEO_RE.test(url)) return false;
        if (STATIC_NOISE_TYPES.has(details.type)) {
            if (details.type === "image" && /(?:seg|chunk|frag|hls|stream|ts)/i.test(url)) return false;
            return true;
        }
        return false;
    }

    function takeProbeSlot(probeKey) {
        const count = probedSegmentHostCounts.get(probeKey) || 0;
        if (count >= MAX_PROBES_PER_HOST) return false;
        probedSegmentHostCounts.set(probeKey, count + 1);
        return true;
    }

    function determineBodyMode(details) {
        const url = details.url || "";
        const type = details.type || "";
        const host = safeHost(url);

        if (SEGMENT_URL_RE.test(url) || DIRECT_VIDEO_RE.test(url) || type === "media") {
            const probeKey = host + "|" + (SEGMENT_URL_RE.test(url) ? "seg" : "vid");
            if (takeProbeSlot(probeKey)) {
                return { mode: "segment_probe", limit: MAX_SEGMENT_PROBE_BYTES };
            }
            return { mode: "none", limit: 0 };
        }
        if (MEDIA_MANIFEST_RE.test(url) || type === "xmlhttprequest" || type === "fetch" || type === "script" || type === "main_frame" || type === "sub_frame" || type === "other") {
            if (/\.wasm(?:[?#]|$)/i.test(url)) {
                return { mode: "binary", limit: MAX_WASM_BODY_BYTES };
            }
            return { mode: "auto", limit: MAX_TEXT_BODY_BYTES };
        }
        if (type === "image" && /(?:seg|chunk|frag|hls|stream|ts)/i.test(url)) {
            const probeKey = host + "|imgseg";
            if (takeProbeSlot(probeKey)) {
                return { mode: "segment_probe", limit: MAX_SEGMENT_PROBE_BYTES };
            }
        }
        return { mode: "none", limit: 0 };
    }

    function extractRequestBodyPreview(requestBody) {
        if (!requestBody) return "";
        try {
            if (requestBody.formData) {
                return JSON.stringify(requestBody.formData).slice(0, 8000);
            }
            if (Array.isArray(requestBody.raw) && requestBody.raw.length > 0) {
                const chunks = [];
                let total = 0;
                for (let i = 0; i < requestBody.raw.length && total < 8000; i++) {
                    const bytes = requestBody.raw[i].bytes;
                    if (bytes) {
                        const u8 = new Uint8Array(bytes);
                        const slice = u8.subarray(0, Math.min(u8.length, 8000 - total));
                        chunks.push(new TextDecoder("utf-8", { fatal: false }).decode(slice));
                        total += slice.length;
                    }
                }
                return chunks.join("");
            }
        } catch (_e) {}
        return "";
    }

    function bytesToBase64(u8) {
        let bin = "";
        const step = 0x8000;
        for (let i = 0; i < u8.length; i += step) {
            bin += String.fromCharCode.apply(null, u8.subarray(i, Math.min(i + step, u8.length)));
        }
        return btoa(bin);
    }

    function bytesToHex(u8, maxBytes) {
        const lim = Math.min(u8.length, maxBytes || 64);
        let out = "";
        for (let i = 0; i < lim; i++) out += u8[i].toString(16).padStart(2, "0");
        return out;
    }

    function headersToMap(arr) {
        const map = {};
        if (!Array.isArray(arr)) return map;
        for (let i = 0; i < arr.length; i++) {
            const h = arr[i];
            if (!h || !h.name) continue;
            const k = h.name;
            if (map[k] !== undefined) {
                map[k] = map[k] + "\n" + (h.value || "");
            } else {
                map[k] = h.value || "";
            }
        }
        return map;
    }

    function maybeFetchSourceMap(requestId, scriptUrl, scriptText, isPrivate) {
        if (!captureActive || !scriptText || scriptText.length < 32) return;
        const tail = scriptText.slice(-1024);
        const m = /\/\/[#@]\s*sourceMappingURL=([^\s'"*]+)/i.exec(tail) ||
            /\/\*[#@]\s*sourceMappingURL=([^\s'"*]+)\s*\*\//i.exec(tail);
        if (!m || !m[1]) return;
        const rawRef = m[1].trim();

        if (rawRef.startsWith("data:")) {
            const b64Idx = rawRef.indexOf("base64,");
            if (b64Idx > 0 && rawRef.length < MAX_SOURCEMAP_BYTES * 1.4) {
                try {
                    const decoded = atob(rawRef.slice(b64Idx + 7));
                    if (decoded.length <= MAX_SOURCEMAP_BYTES) {
                        sendNative({
                            type: "CAPTURE_SOURCE_MAP",
                            requestId: requestId,
                            scriptUrl: scriptUrl,
                            mapUrl: "inline-data-url",
                            isPrivate: Boolean(isPrivate),
                            sourceMapText: decoded
                        });
                    }
                } catch (_e) {}
            }
            return;
        }

        let resolvedUrl = "";
        try {
            resolvedUrl = new URL(rawRef, scriptUrl).href;
        } catch (_e) {
            return;
        }
        if (!/^https?:\/\//i.test(resolvedUrl) || fetchedSourceMaps.has(resolvedUrl) || fetchedSourceMaps.size > 40) return;
        fetchedSourceMaps.add(resolvedUrl);

        try {
            fetch(resolvedUrl, { credentials: "omit" })
                .then(function (resp) {
                    if (!resp || !resp.ok) return "";
                    return resp.text();
                })
                .then(function (txt) {
                    if (!captureActive || !txt || txt.length > MAX_SOURCEMAP_BYTES) return;
                    if (!txt.trimStart().startsWith("{")) return;
                    sendNative({
                        type: "CAPTURE_SOURCE_MAP",
                        requestId: requestId,
                        scriptUrl: scriptUrl,
                        mapUrl: resolvedUrl,
                        isPrivate: Boolean(isPrivate),
                        sourceMapText: txt
                    });
                })
                .catch(() => {});
        } catch (_e) {}
    }

    function attachBodyFilter(details, meta) {
        if (!api.webRequest || typeof api.webRequest.filterResponseData !== "function") return;
        const plan = determineBodyMode(details);
        if (plan.mode === "none" || plan.limit <= 0) return;

        try {
            const filter = api.webRequest.filterResponseData(details.requestId);
            const chunks = [];
            let capturedBytes = 0;
            let totalBytes = 0;
            let truncated = false;

            filter.ondata = function (event) {
                try { filter.write(event.data); } catch (_e) {}
                const u8 = new Uint8Array(event.data);
                totalBytes += u8.length;
                if (capturedBytes < plan.limit) {
                    const take = Math.min(u8.length, plan.limit - capturedBytes);
                    chunks.push(take === u8.length ? u8.slice() : u8.slice(0, take));
                    capturedBytes += take;
                    if (take < u8.length) truncated = true;
                } else {
                    truncated = true;
                }
            };

            filter.onstop = function () {
                try { filter.disconnect(); } catch (_e) {}
                if (chunks.length === 0) return;
                const merged = new Uint8Array(capturedBytes);
                let offset = 0;
                for (let i = 0; i < chunks.length; i++) {
                    merged.set(chunks[i], offset);
                    offset += chunks[i].length;
                }
                meta.bodyTotalBytes = totalBytes;
                meta.bodyTruncated = truncated;
                meta.magicHex = bytesToHex(merged, 64);

                if (plan.mode === "segment_probe") {
                    meta.bodyEncoding = "segment_probe";
                    meta.bodyBase64 = bytesToBase64(merged.subarray(0, Math.min(merged.length, MAX_SEGMENT_PROBE_BYTES)));
                } else {
                    const ct = (meta.contentType || "").toLowerCase();
                    const isBinary = plan.mode === "binary" ||
                        ct.includes("wasm") ||
                        ct.includes("video/") ||
                        ct.includes("audio/") ||
                        ct.includes("image/") ||
                        ct.includes("octet-stream") ||
                        ct.includes("zip") ||
                        ct.includes("pdf");
                    if (isBinary && !MEDIA_MANIFEST_RE.test(meta.url)) {
                        if (ct.includes("wasm") || /\.wasm(?:[?#]|$)/i.test(meta.url) || meta.magicHex.startsWith("0061736d") || merged.length <= 256 * 1024) {
                            meta.bodyEncoding = "base64";
                            meta.bodyBase64 = bytesToBase64(merged);
                        } else {
                            meta.bodyEncoding = "magic_only";
                        }
                    } else {
                        meta.bodyEncoding = "utf8";
                        meta.bodyText = new TextDecoder("utf-8", { fatal: false }).decode(merged);
                    }
                }
                if (meta.completed && !meta.flushed) {
                    flushEntry(details.requestId);
                }
            };

            filter.onerror = function () {
                try { filter.disconnect(); } catch (_e) {}
            };
            meta.hasFilter = true;
        } catch (_e) {}
    }

    function flushEntry(requestId) {
        const meta = inflight.get(requestId);
        if (!meta || meta.flushed) return;
        meta.flushed = true;
        inflight.delete(requestId);

        sendNative({
            type: "CAPTURE_NET_EVENT",
            requestId: requestId,
            url: meta.url,
            method: meta.method,
            reqType: meta.reqType,
            tabId: meta.tabId,
            frameId: meta.frameId,
            parentFrameId: meta.parentFrameId,
            isPrivate: meta.isPrivate,
            initiator: meta.initiator,
            originUrl: meta.originUrl || "",
            documentUrl: meta.documentUrl || "",
            thirdParty: Boolean(meta.thirdParty),
            startedAt: meta.startedAt,
            durationMs: Math.max(0, Date.now() - meta.startedAt),
            statusCode: meta.statusCode,
            statusLine: meta.statusLine,
            contentType: meta.contentType,
            contentDisposition: meta.contentDisposition || "",
            isAttachmentDownload: Boolean(meta.isAttachmentDownload),
            reqHeaders: meta.reqHeaders,
            resHeaders: meta.resHeaders,
            reqBody: meta.reqBody,
            redirects: meta.redirects,
            bodyEncoding: meta.bodyEncoding || "none",
            bodyText: meta.bodyText || "",
            bodyBase64: meta.bodyBase64 || "",
            bodyTotalBytes: meta.bodyTotalBytes || 0,
            bodyTruncated: Boolean(meta.bodyTruncated),
            magicHex: meta.magicHex || "",
            error: meta.error || ""
        });

        if (meta.bodyEncoding === "utf8" && meta.bodyText && (meta.reqType === "script" || /\.m?js(?:[?#]|$)/i.test(meta.url))) {
            maybeFetchSourceMap(requestId, meta.url, meta.bodyText, meta.isPrivate);
        }
    }

    // -------------------------------------------------------------------------
    // Dynamic Listener Handlers (Attached ONLY while recording -> 0% idle cost)
    // -------------------------------------------------------------------------
    function handleBeforeRequest(details) {
        if (shouldSkipRequest(details)) return {};
        const meta = {
            url: details.url,
            method: details.method || "GET",
            reqType: details.type || "other",
            tabId: typeof details.tabId === "number" ? details.tabId : -1,
            frameId: typeof details.frameId === "number" ? details.frameId : 0,
            parentFrameId: typeof details.parentFrameId === "number" ? details.parentFrameId : -1,
            isPrivate: Boolean(details.incognito),
            initiator: details.originUrl || details.documentUrl || "",
            originUrl: details.originUrl || "",
            documentUrl: details.documentUrl || "",
            thirdParty: Boolean(details.thirdParty),
            startedAt: Date.now(),
            statusCode: 0,
            statusLine: "",
            contentType: "",
            contentDisposition: "",
            isAttachmentDownload: false,
            reqHeaders: {},
            resHeaders: {},
            reqBody: extractRequestBodyPreview(details.requestBody),
            redirects: [],
            bodyEncoding: "none",
            bodyText: "",
            bodyBase64: "",
            bodyTotalBytes: 0,
            bodyTruncated: false,
            magicHex: "",
            hasFilter: false,
            completed: false,
            flushed: false,
            error: ""
        };
        inflight.set(details.requestId, meta);
        if (inflight.size > 400) {
            const oldest = inflight.keys().next().value;
            if (oldest !== undefined) inflight.delete(oldest);
        }
        attachBodyFilter(details, meta);
        return {};
    }

    function handleSendHeaders(details) {
        const meta = inflight.get(details.requestId);
        if (!meta) return;
        meta.reqHeaders = headersToMap(details.requestHeaders);
    }

    function handleBeforeRedirect(details) {
        const meta = inflight.get(details.requestId);
        if (!meta) return;
        const redirectTo = details.redirectUrl || "";
        meta.redirects.push({
            from: details.url,
            to: redirectTo,
            statusCode: details.statusCode || 302
        });
        meta.url = redirectTo || meta.url;
        if (meta.reqType === "main_frame" || meta.reqType === "sub_frame" || meta.reqType === "xmlhttprequest" || meta.reqType === "fetch" || DIRECT_VIDEO_RE.test(redirectTo)) {
            emitJourney("REDIRECT", {
                fromUrl: details.url,
                toUrl: redirectTo,
                statusCode: details.statusCode || 302,
                frameId: meta.frameId,
                parentFrameId: meta.parentFrameId,
                tabId: meta.tabId,
                isPrivate: meta.isPrivate,
                detail: meta.reqType + " HTTP " + (details.statusCode || 302)
            });
        }
    }

    function handleHeadersReceived(details) {
        const meta = inflight.get(details.requestId);
        if (!meta) return;
        meta.statusCode = details.statusCode || 0;
        meta.statusLine = details.statusLine || "";
        meta.resHeaders = headersToMap(details.responseHeaders);
        for (const k of Object.keys(meta.resHeaders)) {
            const lower = k.toLowerCase();
            if (lower === "content-type") {
                meta.contentType = meta.resHeaders[k];
            } else if (lower === "content-disposition") {
                meta.contentDisposition = meta.resHeaders[k];
                if (/attachment|filename\s*=/i.test(meta.contentDisposition)) {
                    meta.isAttachmentDownload = true;
                    emitJourney("DOWNLOAD_FOUND", {
                        fromUrl: meta.initiator || "",
                        toUrl: meta.url,
                        statusCode: meta.statusCode,
                        frameId: meta.frameId,
                        parentFrameId: meta.parentFrameId,
                        tabId: meta.tabId,
                        isPrivate: meta.isPrivate,
                        detail: meta.contentDisposition.slice(0, 180)
                    });
                }
            }
        }
    }

    function handleCompleted(details) {
        const meta = inflight.get(details.requestId);
        if (!meta) return;
        meta.statusCode = details.statusCode || meta.statusCode;
        meta.completed = true;
        if (details.type === "main_frame" && captureActive) {
            fetchCookiesForUrl(details.url, Boolean(details.incognito), details.cookieStoreId || "");
        }
        if (!meta.hasFilter || meta.bodyEncoding !== "none") {
            flushEntry(details.requestId);
        } else {
            setTimeout(function () { flushEntry(details.requestId); }, 450);
        }
    }

    function handleErrorOccurred(details) {
        const meta = inflight.get(details.requestId);
        if (!meta) return;
        meta.error = details.error || "network_error";
        meta.completed = true;
        flushEntry(details.requestId);
    }

    function handleNavCommitted(details) {
        if (!captureActive || !details || !details.url || !/^https?:\/\//i.test(details.url)) return;
        const isTop = (typeof details.frameId === "number" ? details.frameId : 0) === 0;
        emitJourney(isTop ? "NAVIGATE" : "IFRAME_LOAD", {
            fromUrl: "",
            toUrl: details.url,
            frameId: typeof details.frameId === "number" ? details.frameId : 0,
            parentFrameId: typeof details.parentFrameId === "number" ? details.parentFrameId : -1,
            tabId: typeof details.tabId === "number" ? details.tabId : -1,
            detail: String(details.transitionType || "")
        });
    }

    function handleCreatedNavTarget(details) {
        if (!captureActive || !details || !details.url || !/^https?:\/\//i.test(details.url)) return;
        emitJourney("POPUP", {
            fromUrl: "",
            toUrl: details.url,
            frameId: 0,
            parentFrameId: typeof details.sourceFrameId === "number" ? details.sourceFrameId : -1,
            tabId: typeof details.tabId === "number" ? details.tabId : -1,
            detail: "New tab / popup from tab " + String(details.sourceTabId || "")
        });
    }

    function addWebRequestListener(eventObj, fn, baseExtraInfo) {
        if (!eventObj || typeof eventObj.addListener !== "function") return;
        const withExtra = Array.isArray(baseExtraInfo) ? baseExtraInfo.concat(["extraHeaders"]) : ["extraHeaders"];
        try {
            eventObj.addListener(fn, URL_FILTER, withExtra);
        } catch (_err) {
            try {
                eventObj.addListener(fn, URL_FILTER, baseExtraInfo);
            } catch (_fallbackErr) {}
        }
    }

    function attachCaptureListeners() {
        if (listenersAttached) return;
        listenersAttached = true;
        try {
            if (api.webRequest) {
                api.webRequest.onBeforeRequest.addListener(handleBeforeRequest, URL_FILTER, ["blocking", "requestBody"]);
                addWebRequestListener(api.webRequest.onSendHeaders, handleSendHeaders, ["requestHeaders"]);
                addWebRequestListener(api.webRequest.onBeforeRedirect, handleBeforeRedirect, ["responseHeaders"]);
                addWebRequestListener(api.webRequest.onHeadersReceived, handleHeadersReceived, ["responseHeaders"]);
                api.webRequest.onCompleted.addListener(handleCompleted, URL_FILTER);
                api.webRequest.onErrorOccurred.addListener(handleErrorOccurred, URL_FILTER);
            }
            if (api.webNavigation) {
                if (api.webNavigation.onCommitted) {
                    api.webNavigation.onCommitted.addListener(handleNavCommitted);
                }
                if (api.webNavigation.onCreatedNavigationTarget) {
                    api.webNavigation.onCreatedNavigationTarget.addListener(handleCreatedNavTarget);
                }
            }
        } catch (_e) {}
    }

    function detachCaptureListeners() {
        if (!listenersAttached) return;
        listenersAttached = false;
        try {
            if (api.webRequest) {
                api.webRequest.onBeforeRequest.removeListener(handleBeforeRequest);
                api.webRequest.onSendHeaders.removeListener(handleSendHeaders);
                api.webRequest.onBeforeRedirect.removeListener(handleBeforeRedirect);
                api.webRequest.onHeadersReceived.removeListener(handleHeadersReceived);
                api.webRequest.onCompleted.removeListener(handleCompleted);
                api.webRequest.onErrorOccurred.removeListener(handleErrorOccurred);
            }
            if (api.webNavigation) {
                if (api.webNavigation.onCommitted) {
                    api.webNavigation.onCommitted.removeListener(handleNavCommitted);
                }
                if (api.webNavigation.onCreatedNavigationTarget) {
                    api.webNavigation.onCreatedNavigationTarget.removeListener(handleCreatedNavTarget);
                }
            }
        } catch (_e) {}
    }

    function ensurePort() {
        if (nativePort) return;
        try {
            nativePort = api.runtime.connectNative("uhApp");
            nativePort.onMessage.addListener(function (msg) {
                if (!msg || !msg.action) return;
                if (msg.action === "SET_CAPTURE_CONFIG") {
                    const wasActive = captureActive;
                    captureConfig = Object.assign({}, captureConfig, {
                        active: msg.active === true,
                        preset: msg.preset || "smart",
                        autoDomSnapshot: msg.autoDomSnapshot !== false,
                        antiTrapShield: msg.antiTrapShield === true,
                        modules: Object.assign({}, captureConfig.modules, msg.modules || {})
                    });
                    captureActive = captureConfig.active;
                    if (!captureActive) {
                        detachCaptureListeners();
                        inflight.clear();
                    } else {
                        if (!wasActive) {
                            probedSegmentHostCounts.clear();
                            fetchedSourceMaps.clear();
                        }
                        attachCaptureListeners();
                    }
                    broadcastConfigToTabs();
                } else if (msg.action === "SNAPSHOT_ACTIVE_TAB") {
                    snapshotActiveTab();
                } else if (msg.action === "START_SELECTOR_PICKER") {
                    startSelectorPickerOnActiveTab();
                } else if (msg.action === "FETCH_COOKIES" && msg.url) {
                    fetchCookiesForUrl(String(msg.url), msg.isPrivate === true, "");
                } else if (msg.action === "DEOBFUSCATE_SCRIPT") {
                    const reqId = String(msg.requestId || "");
                    const raw = String(msg.code || "");
                    try {
                        const result = typeof UHCodeUnpacker !== "undefined"
                            ? UHCodeUnpacker.process(raw, { format: msg.format !== false })
                            : { code: raw, stages: [], urls: [], apiPaths: [], tokens: [], truncated: false };
                        sendNative({
                            type: "CAPTURE_DEOBFUSCATE_RESULT",
                            requestId: reqId,
                            code: result.code,
                            stages: result.stages,
                            urls: result.urls,
                            apiPaths: result.apiPaths,
                            tokens: result.tokens,
                            truncated: Boolean(result.truncated),
                            error: ""
                        });
                    } catch (err) {
                        sendNative({
                            type: "CAPTURE_DEOBFUSCATE_RESULT",
                            requestId: reqId,
                            code: "",
                            stages: [],
                            urls: [],
                            apiPaths: [],
                            tokens: [],
                            truncated: false,
                            error: String(err && err.message ? err.message : err)
                        });
                    }
                }
            });
            nativePort.onDisconnect.addListener(function () {
                nativePort = null;
                captureActive = false;
                detachCaptureListeners();
                inflight.clear();
            });
            sendNative({ type: "CAPTURE_EXT_READY" });
        } catch (_e) {
            nativePort = null;
        }
    }

    ensurePort();

    // Content-script messaging (state query + hook/DOM/journey/selector relays)
    api.runtime.onMessage.addListener(function (msg, sender) {
        if (!msg || !msg.type) return undefined;
        ensurePort();
        if (msg.type === "CAPTURE_QUERY_STATE") {
            return Promise.resolve(captureConfig);
        }
        const isPrivate = Boolean(sender && sender.tab && sender.tab.incognito === true);
        const frameId = sender && typeof sender.frameId === "number" ? sender.frameId : 0;
        const tabId = sender && sender.tab && typeof sender.tab.id === "number" ? sender.tab.id : -1;

        if (msg.type === "CAPTURE_HOOK_RELAY" && captureActive) {
            sendNative({
                type: "CAPTURE_HOOK_EVENT",
                category: String(msg.category || ""),
                pageUrl: String(msg.pageUrl || ""),
                isTopFrame: msg.isTopFrame !== false,
                frameId: frameId,
                isPrivate: isPrivate,
                payload: msg.payload || {}
            });
            return Promise.resolve({ ok: true });
        }
        if (msg.type === "CAPTURE_DOM_RELAY" && captureActive) {
            sendNative({
                type: "CAPTURE_DOM_SNAPSHOT",
                pageUrl: String(msg.pageUrl || ""),
                isTopFrame: msg.isTopFrame !== false,
                frameId: frameId,
                isPrivate: isPrivate,
                snapshot: msg.snapshot || {}
            });
            return Promise.resolve({ ok: true });
        }
        if (msg.type === "CAPTURE_JOURNEY_RELAY" && captureActive) {
            emitJourney(String(msg.kind || "CLICK"), Object.assign({
                fromUrl: String(msg.pageUrl || ""),
                frameId: frameId,
                tabId: tabId,
                isPrivate: isPrivate
            }, msg.payload || {}));
            return Promise.resolve({ ok: true });
        }
        if (msg.type === "CAPTURE_SELECTOR_RELAY") {
            sendNative({
                type: "CAPTURE_SELECTOR_PICKED",
                pageUrl: String(msg.pageUrl || ""),
                isPrivate: isPrivate,
                selector: msg.selector || {}
            });
            return Promise.resolve({ ok: true });
        }
        return undefined;
    });
})();
