(function () {
    if (window.__uh_bridge_inject_ready) return;
    window.__uh_bridge_inject_ready = true;

    // -------------------------------------------------------------------------
    // 1. On-Demand Network Capture (ONLY hooked when DevTools or Capture starts
    //    so window.fetch / XMLHttpRequest stay pristine [native code] for
    //    verification challenges, anti-bot scripts, and streaming players)
    // -------------------------------------------------------------------------
    const MAX_NET_ENTRIES = 200;
    const earlyNetLog = (window.__uhEarlyNetLog = window.__uhEarlyNetLog || []);
    const netListeners = (window.__uhNetListeners = window.__uhNetListeners || []);

    function notifyNetListeners() {
        for (let i = 0; i < netListeners.length; i++) {
            try { netListeners[i](); } catch (_e) {}
        }
    }

    function installEarlyNetworkCapture() {
        if (window.__uhEarlyNetHooked) return;
        window.__uhEarlyNetHooked = true;

        const origFetch = window.fetch;
        if (typeof origFetch === "function") {
            window.fetch = function (input, init) {
                const start = performance.now();
                let reqUrl = "";
                try {
                    reqUrl = typeof input === "string"
                        ? input
                        : (input && input.url ? input.url : String(input));
                } catch (_e) {
                    reqUrl = "";
                }
                const method = (((init && init.method) || (input && input.method) || "GET") + "").toUpperCase();
                const reqHeaders = {};
                try {
                    const hdrs = (init && init.headers) || (input && input.headers);
                    if (hdrs instanceof Headers) {
                        hdrs.forEach((v, k) => { reqHeaders[k] = v; });
                    } else if (Array.isArray(hdrs)) {
                        hdrs.forEach((pair) => { if (pair && pair.length >= 2) reqHeaders[pair[0]] = pair[1]; });
                    } else if (hdrs && typeof hdrs === "object") {
                        Object.assign(reqHeaders, hdrs);
                    }
                } catch (_e) {}
                const reqBody = init && typeof init.body === "string" ? init.body.slice(0, 4000) : "";

                const entry = {
                    id: Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
                    kind: "fetch",
                    method: method,
                    url: reqUrl,
                    status: 0,
                    statusText: "Pending",
                    durationMs: 0,
                    sizeBytes: 0,
                    contentType: "",
                    reqHeaders: reqHeaders,
                    reqBody: reqBody,
                    resHeaders: {},
                    resBody: "",
                    startedAt: new Date().toLocaleTimeString(),
                    error: null
                };
                earlyNetLog.unshift(entry);
                if (earlyNetLog.length > MAX_NET_ENTRIES) earlyNetLog.pop();
                notifyNetListeners();

                return origFetch.apply(this, arguments).then((resp) => {
                    entry.status = resp.status;
                    entry.statusText = resp.statusText || String(resp.status);
                    entry.durationMs = Math.round(performance.now() - start);
                    try {
                        entry.contentType = resp.headers.get("content-type") || "";
                        resp.headers.forEach((v, k) => { entry.resHeaders[k] = v; });
                        const ct = entry.contentType.toLowerCase();
                        const isTextLike = !ct || ct.includes("json") || ct.includes("text") || ct.includes("xml") || ct.includes("javascript") || ct.includes("urlencoded");
                        if (isTextLike && resp.clone) {
                            resp.clone().text().then((txt) => {
                                entry.sizeBytes = txt.length;
                                entry.resBody = txt.slice(0, 12000);
                                notifyNetListeners();
                            }).catch(() => {});
                        }
                    } catch (_e) {}
                    notifyNetListeners();
                    return resp;
                }).catch((err) => {
                    entry.status = -1;
                    entry.statusText = "ERR";
                    entry.durationMs = Math.round(performance.now() - start);
                    entry.error = String(err && err.message ? err.message : err);
                    notifyNetListeners();
                    throw err;
                });
            };
        }

        if (typeof XMLHttpRequest !== "undefined" && XMLHttpRequest.prototype) {
            const origOpen = XMLHttpRequest.prototype.open;
            const origSend = XMLHttpRequest.prototype.send;
            const origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
            XMLHttpRequest.prototype.open = function (method, url) {
                this.__uhMeta = {
                    method: String(method || "GET").toUpperCase(),
                    url: String(url || ""),
                    reqHeaders: {}
                };
                return origOpen.apply(this, arguments);
            };
            XMLHttpRequest.prototype.setRequestHeader = function (k, v) {
                if (this.__uhMeta) this.__uhMeta.reqHeaders[k] = v;
                return origSetHeader.apply(this, arguments);
            };
            XMLHttpRequest.prototype.send = function (body) {
                const meta = this.__uhMeta || { method: "GET", url: "", reqHeaders: {} };
                const start = performance.now();
                const entry = {
                    id: Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
                    kind: "xhr",
                    method: meta.method,
                    url: meta.url,
                    status: 0,
                    statusText: "Pending",
                    durationMs: 0,
                    sizeBytes: 0,
                    contentType: "",
                    reqHeaders: Object.assign({}, meta.reqHeaders),
                    reqBody: typeof body === "string" ? body.slice(0, 4000) : "",
                    resHeaders: {},
                    resBody: "",
                    startedAt: new Date().toLocaleTimeString(),
                    error: null
                };
                earlyNetLog.unshift(entry);
                if (earlyNetLog.length > MAX_NET_ENTRIES) earlyNetLog.pop();
                notifyNetListeners();

                this.addEventListener("loadend", () => {
                    entry.status = this.status;
                    entry.statusText = this.statusText || String(this.status);
                    entry.durationMs = Math.round(performance.now() - start);
                    try {
                        const rawHdrs = this.getAllResponseHeaders() || "";
                        rawHdrs.trim().split(/[\r\n]+/).forEach((line) => {
                            const idx = line.indexOf(":");
                            if (idx > 0) entry.resHeaders[line.slice(0, idx).trim().toLowerCase()] = line.slice(idx + 1).trim();
                        });
                        entry.contentType = entry.resHeaders["content-type"] || "";
                        if (this.responseType === "" || this.responseType === "text") {
                            const txt = String(this.responseText || "");
                            entry.sizeBytes = txt.length;
                            entry.resBody = txt.slice(0, 12000);
                        }
                    } catch (_e) {}
                    notifyNetListeners();
                });
                return origSend.apply(this, arguments);
            };
        }
    }

    // Expose opt-in hook activator for DevTools / Capture only
    window.__uhEnableNetworkCapture = installEarlyNetworkCapture;

    // -------------------------------------------------------------------------
    // 2. Userscript Safe Executor & Global Zoom
    // -------------------------------------------------------------------------
    function execCodeSafe(code) {
        if (!code) return;
        let blocked = false;
        const marker = "__uh_exec_" + Math.random().toString(36).slice(2);
        const onCsp = (e) => {
            if (e.violatedDirective && e.violatedDirective.indexOf("script-src") !== -1) {
                blocked = true;
            }
        };
        document.addEventListener("securitypolicyviolation", onCsp);
        try {
            const s = document.createElement("script");
            s.textContent = "window['" + marker + "']=1;\n" + code;
            (document.head || document.documentElement).appendChild(s);
            s.remove();
        } catch (_e) {
            blocked = true;
        }
        document.removeEventListener("securitypolicyviolation", onCsp);

        if (blocked || !window[marker]) {
            try {
                const fn = new Function(code);
                fn.call(window);
            } catch (e) {
                try {
                    const blob = new Blob([code], { type: "application/javascript" });
                    const bUrl = URL.createObjectURL(blob);
                    const s2 = document.createElement("script");
                    s2.src = bUrl;
                    (document.head || document.documentElement).appendChild(s2);
                    setTimeout(() => {
                        s2.remove();
                        URL.revokeObjectURL(bUrl);
                    }, 100);
                } catch (_e2) {
                    console.error("UH Bridge fallback exec failed", e);
                }
            }
        }
        try { delete window[marker]; } catch (_e) {}
    }

    function applyGlobalZoom() {
        try {
            const styleEl = document.getElementById("__uh_global_zoom_style");
            if (styleEl) styleEl.remove();
            if (document.documentElement) {
                document.documentElement.style.removeProperty("zoom");
            }
        } catch (_e) {}
    }

    // -------------------------------------------------------------------------
    // 3. Page-World Subtitle Bridge (Xray-free access to YouTube / VJS / JW / Plyr)
    // -------------------------------------------------------------------------
    function resolveYtPagePlayer() {
        try {
            const p = document.getElementById("movie_player") ||
                document.querySelector(".html5-video-player");
            if (p && (typeof p.getOption === "function" || typeof p.setOption === "function" || typeof p.loadModule === "function")) {
                return p;
            }
        } catch (_e) {}
        return null;
    }

    function readYtCaptionState() {
        const p = resolveYtPagePlayer();
        if (!p) return null;
        try {
            if (typeof p.getOption === "function") {
                let list = p.getOption("captions", "tracklist");
                if (!Array.isArray(list) || list.length === 0) {
                    const pr = typeof p.getPlayerResponse === "function"
                        ? p.getPlayerResponse()
                        : (window.ytInitialPlayerResponse || null);
                    const cap = pr && pr.captions && pr.captions.playerCaptionsTracklistRenderer;
                    if (cap && Array.isArray(cap.captionTracks) && cap.captionTracks.length > 0) {
                        list = cap.captionTracks.map((t) => ({
                            languageCode: t.languageCode || "",
                            displayName: (t.name && (t.name.simpleText || (t.name.runs && t.name.runs[0] && t.name.runs[0].text))) || t.languageCode || "",
                            kind: t.kind || "",
                            vssId: t.vssId || ""
                        }));
                    }
                }
                if (!Array.isArray(list) || list.length === 0) return null;
                const active = p.getOption("captions", "track") || {};
                const activeCode = String(active.languageCode || "").trim();
                const activeKind = String(active.kind || "").trim();
                const activeVss = String(active.vssId || "").trim();
                const sameCodeCount = activeCode ? list.filter((x) => x && String(x.languageCode || "").trim() === activeCode).length : 0;
                const tracks = [];
                for (let i = 0; i < list.length && tracks.length < 64; i++) {
                    const item = list[i];
                    if (!item) continue;
                    const code = String(item.languageCode || "").trim();
                    const rawKind = String(item.kind || "").trim();
                    const vss = String(item.vssId || "").trim();
                    const name = String(
                        item.displayName ||
                        (item.name && (item.name.simpleText || item.name)) ||
                        code ||
                        ("Track " + (i + 1))
                    ).trim();
                    const isActive = Boolean(
                        (activeVss && vss && activeVss === vss) ||
                        (activeCode && activeCode === code && (activeKind === rawKind || (!activeKind && rawKind !== "asr"))) ||
                        (activeCode && activeCode === code && sameCodeCount === 1)
                    );
                    const lowKind = rawKind.toLowerCase();
                    tracks.push({
                        index: i,
                        label: lowKind === "asr" ? (name + " (Auto)") : name,
                        language: code,
                        kind: lowKind === "asr" ? "captions" : (lowKind || "subtitles"),
                        active: isActive,
                        _ytRaw: { languageCode: code, kind: rawKind, vssId: vss, name: item.name || name, displayName: item.displayName || name }
                    });
                }
                if (tracks.length > 0) {
                    return { source: "yt", tracks: tracks, player: p };
                }
            }
        } catch (_e) {}
        return null;
    }

    function readPageSubtitleState() {
        const ytState = readYtCaptionState();
        if (ytState) {
            return {
                source: "yt",
                tracks: ytState.tracks.map((t) => ({
                    index: t.index,
                    label: t.label,
                    language: t.language,
                    kind: t.kind,
                    active: t.active
                }))
            };
        }
        try {
            const v = document.querySelector("video");
            const vjsContainer = (v && v.closest && v.closest(".video-js")) || document.querySelector(".video-js");
            const vjsPlayer = (v && v.player) ||
                (vjsContainer && vjsContainer.player) ||
                (typeof window.videojs === "function" && vjsContainer && vjsContainer.id && window.videojs.getPlayer && window.videojs.getPlayer(vjsContainer.id)) ||
                null;
            if (vjsPlayer && typeof vjsPlayer.textTracks === "function") {
                const list = vjsPlayer.textTracks();
                const tracks = [];
                for (let i = 0; i < (list ? list.length : 0) && tracks.length < 64; i++) {
                    const t = list[i];
                    if (!t) continue;
                    const kind = String(t.kind || "subtitles").toLowerCase();
                    if (kind === "metadata" || kind === "chapters") continue;
                    tracks.push({
                        index: i,
                        label: String(t.label || t.language || ("Track " + (tracks.length + 1))).trim(),
                        language: String(t.language || "").trim(),
                        kind: kind,
                        active: t.mode === "showing"
                    });
                }
                if (tracks.length > 0) return { source: "vjs", tracks: tracks };
            }
        } catch (_e) {}
        try {
            if (typeof window.jwplayer === "function") {
                const jwHost = document.querySelector(".jwplayer");
                const jw = (jwHost && jwHost.id) ? window.jwplayer(jwHost.id) : window.jwplayer();
                if (jw && typeof jw.getCaptionsList === "function") {
                    const list = jw.getCaptionsList();
                    const curIdx = typeof jw.getCurrentCaptions === "function" ? Number(jw.getCurrentCaptions()) : 0;
                    if (Array.isArray(list) && list.length > 1) {
                        const tracks = [];
                        for (let i = 1; i < list.length && tracks.length < 64; i++) {
                            const item = list[i];
                            if (!item) continue;
                            tracks.push({
                                index: i,
                                label: String(item.label || item.name || ("Track " + i)).trim(),
                                language: String(item.language || "").trim(),
                                kind: "subtitles",
                                active: curIdx === i
                            });
                        }
                        if (tracks.length > 0) return { source: "jw", tracks: tracks };
                    }
                }
            }
        } catch (_e) {}
        try {
            const plyrHost = document.querySelector(".plyr");
            const plyr = (plyrHost && plyrHost.plyr) || null;
            if (plyr && plyr.captions && Array.isArray(plyr.elements && plyr.media && plyr.media.textTracks ? Array.from(plyr.media.textTracks) : null)) {
                const rawList = Array.from(plyr.media.textTracks);
                const tracks = [];
                for (let i = 0; i < rawList.length && tracks.length < 64; i++) {
                    const t = rawList[i];
                    if (!t) continue;
                    const kind = String(t.kind || "subtitles").toLowerCase();
                    if (kind === "metadata" || kind === "chapters") continue;
                    tracks.push({
                        index: i,
                        label: String(t.label || t.language || ("Track " + (i + 1))).trim(),
                        language: String(t.language || "").trim(),
                        kind: kind,
                        active: t.mode === "showing"
                    });
                }
                if (tracks.length > 0) return { source: "plyr", tracks: tracks };
            }
        } catch (_e) {}
        return { source: "none", tracks: [] };
    }

    function selectPageSubtitleTrack(targetIdx) {
        try {
            const ytState = readYtCaptionState();
            if (ytState && ytState.player) {
                const p = ytState.player;
                try { if (typeof p.loadModule === "function") p.loadModule("captions"); } catch (_e) {}
                if (targetIdx < 0) {
                    if (typeof p.setOption === "function") p.setOption("captions", "track", {});
                    const btn = document.querySelector(".ytp-subtitles-button[aria-pressed='true'], .ytm-caption-button[aria-pressed='true']");
                    if (btn && typeof btn.click === "function") {
                        try {
                            const cur = typeof p.getOption === "function" ? p.getOption("captions", "track") : null;
                            if (cur && cur.languageCode) btn.click();
                        } catch (_e) {}
                    }
                } else {
                    const match = ytState.tracks.find((t) => t.index === targetIdx);
                    const rawTrack = match ? match._ytRaw : null;
                    if (rawTrack && typeof p.setOption === "function") {
                        p.setOption("captions", "track", rawTrack);
                    }
                    const btn = document.querySelector(".ytp-subtitles-button[aria-pressed='false'], .ytm-caption-button[aria-pressed='false']");
                    if (btn && typeof btn.click === "function") {
                        try {
                            const cur = typeof p.getOption === "function" ? p.getOption("captions", "track") : null;
                            if (!cur || !cur.languageCode) btn.click();
                        } catch (_e) {}
                    }
                }
                return true;
            }
        } catch (_e) {}
        try {
            const v = document.querySelector("video");
            const vjsContainer = (v && v.closest && v.closest(".video-js")) || document.querySelector(".video-js");
            const vjsPlayer = (v && v.player) ||
                (vjsContainer && vjsContainer.player) ||
                (typeof window.videojs === "function" && vjsContainer && vjsContainer.id && window.videojs.getPlayer && window.videojs.getPlayer(vjsContainer.id)) ||
                null;
            if (vjsPlayer && typeof vjsPlayer.textTracks === "function") {
                const list = vjsPlayer.textTracks();
                let handled = false;
                for (let i = 0; i < (list ? list.length : 0); i++) {
                    const t = list[i];
                    if (!t) continue;
                    const kind = String(t.kind || "").toLowerCase();
                    if (kind === "metadata" || kind === "chapters") continue;
                    t.mode = (targetIdx >= 0 && i === targetIdx) ? "showing" : "disabled";
                    handled = true;
                }
                if (handled) return true;
            }
        } catch (_e) {}
        try {
            if (typeof window.jwplayer === "function") {
                const jwHost = document.querySelector(".jwplayer");
                const jw = (jwHost && jwHost.id) ? window.jwplayer(jwHost.id) : window.jwplayer();
                if (jw && typeof jw.setCurrentCaptions === "function") {
                    jw.setCurrentCaptions(targetIdx < 0 ? 0 : targetIdx);
                    return true;
                }
            }
        } catch (_e) {}
        try {
            const plyrHost = document.querySelector(".plyr");
            const plyr = (plyrHost && plyrHost.plyr) || null;
            if (plyr && plyr.media && plyr.media.textTracks) {
                const rawList = plyr.media.textTracks;
                let mappedIdx = -1;
                let logicalIdx = 0;
                for (let i = 0; i < rawList.length; i++) {
                    const t = rawList[i];
                    if (!t) continue;
                    const kind = String(t.kind || "").toLowerCase();
                    if (kind === "metadata" || kind === "chapters") continue;
                    if (i === targetIdx) mappedIdx = logicalIdx;
                    t.mode = (targetIdx >= 0 && i === targetIdx) ? "showing" : "disabled";
                    logicalIdx++;
                }
                if (typeof plyr.currentTrack === "number" || "currentTrack" in plyr) {
                    plyr.currentTrack = targetIdx < 0 ? -1 : mappedIdx;
                }
                if (typeof plyr.toggleCaptions === "function") {
                    plyr.toggleCaptions(targetIdx >= 0);
                }
                return true;
            }
        } catch (_e) {}
        return false;
    }

    // -------------------------------------------------------------------------
    // 3B. Page-World Deep Media & Subtitle Sniffer (On-Demand Player Inspection)
    // -------------------------------------------------------------------------
    function resolveAbsUrlSafe(raw) {
        const s = String(raw || "").trim();
        if (!s) return "";
        try {
            const u = new URL(s, window.location.href).href;
            return /^https?:\/\//i.test(u) ? u : "";
        } catch (_e) {
            return "";
        }
    }

    function guessSubExtFromUrl(urlStr) {
        const low = String(urlStr || "").toLowerCase();
        if (low.includes(".srt") || low.includes("fmt=srt")) return "srt";
        if (low.includes(".ttml") || low.includes(".dfxp") || low.includes("fmt=ttml")) return "ttml";
        if (low.includes(".ass") || low.includes(".ssa")) return "ass";
        if (low.includes("fmt=srv3")) return "srv3";
        if (low.includes("fmt=json3")) return "json3";
        return "vtt";
    }

    function queryMediaElementsDeep(root, out) {
        if (!root || out.length >= 24) return;
        try {
            const direct = root.querySelectorAll("video, audio");
            for (let i = 0; i < direct.length && out.length < 24; i++) {
                out.push(direct[i]);
            }
            const all = root.querySelectorAll("*");
            for (let i = 0; i < all.length && out.length < 24; i++) {
                if (all[i] && all[i].shadowRoot) {
                    queryMediaElementsDeep(all[i].shadowRoot, out);
                }
            }
        } catch (_e) {}
    }

    function collectPageSniffBundle() {
        const streams = [];
        const subtitles = [];
        const chapters = [];
        const seenStreamUrls = new Set();
        const seenSubKeys = new Set();

        function pushStream(item) {
            const u = resolveAbsUrlSafe(item && item.url);
            if (!u || seenStreamUrls.has(u) || streams.length >= 60) return;
            seenStreamUrls.add(u);
            streams.push({
                url: u,
                kind: String(item.kind || "video"),
                mime: String(item.mime || ""),
                qualityLabel: String(item.qualityLabel || ""),
                width: Number(item.width) || 0,
                height: Number(item.height) || 0,
                fps: Number(item.fps) || 0,
                bitrateBps: Number(item.bitrateBps) || 0,
                contentLength: Number(item.contentLength) || 0,
                codec: String(item.codec || ""),
                langCode: String(item.langCode || ""),
                label: String(item.label || ""),
                isAudioOnly: Boolean(item.isAudioOnly),
                isVideoOnly: Boolean(item.isVideoOnly)
            });
        }

        function pushSubtitle(item) {
            const u = resolveAbsUrlSafe(item && item.url);
            if (!u || subtitles.length >= 120) return;
            const lang = String(item.langCode || "").trim();
            const label = String(item.label || lang || "Subtitles").trim();
            const isAuto = Boolean(item.isAuto);
            const dedupeKey = u + "|" + lang.toLowerCase() + "|" + label.toLowerCase() + "|" + (isAuto ? "a" : "m");
            if (seenSubKeys.has(dedupeKey)) return;
            seenSubKeys.add(dedupeKey);
            subtitles.push({
                url: u,
                langCode: lang,
                label: label,
                ext: String(item.ext || guessSubExtFromUrl(u)),
                isAuto: isAuto
            });
        }

        let durationSec = 0;

        // 1. HTML5 <video>, <audio>, <source>, and <track> elements (including open Shadow DOM)
        try {
            const mediaNodes = [];
            queryMediaElementsDeep(document, mediaNodes);
            for (let i = 0; i < mediaNodes.length; i++) {
                const m = mediaNodes[i];
                if (!m) continue;
                if (isFinite(m.duration) && m.duration > durationSec) durationSec = Math.round(m.duration);
                const srcCand = m.currentSrc || m.src || m.getAttribute("src") || "";
                if (srcCand) {
                    const low = srcCand.toLowerCase();
                    const k = /\.m3u8(\?|#|$)/i.test(low) ? "hls" : (/\.mpd(\?|#|$)/i.test(low) ? "dash" : (m.tagName === "AUDIO" ? "audio" : "video"));
                    pushStream({ url: srcCand, kind: k, width: m.videoWidth || 0, height: m.videoHeight || 0 });
                }
                const sources = m.querySelectorAll("source");
                for (let j = 0; j < sources.length; j++) {
                    const s = sources[j];
                    const su = (s && (s.src || s.getAttribute("src"))) || "";
                    const st = (s && (s.type || s.getAttribute("type"))) || "";
                    const low = su.toLowerCase();
                    const k = (st.includes("mpegurl") || /\.m3u8/i.test(low)) ? "hls" : ((st.includes("dash+xml") || /\.mpd/i.test(low)) ? "dash" : (m.tagName === "AUDIO" ? "audio" : "video"));
                    pushStream({ url: su, kind: k, mime: st, label: (s && (s.getAttribute("label") || s.getAttribute("title"))) || "" });
                }
                const trackEls = m.querySelectorAll("track");
                for (let j = 0; j < trackEls.length; j++) {
                    const t = trackEls[j];
                    const tKind = String((t && (t.kind || t.getAttribute("kind"))) || "subtitles").toLowerCase();
                    if (tKind === "metadata" || tKind === "chapters") continue;
                    const tSrc = (t && (t.src || t.getAttribute("src"))) || "";
                    if (tSrc) {
                        pushSubtitle({
                            url: tSrc,
                            langCode: (t.srclang || t.getAttribute("srclang") || "").trim(),
                            label: (t.label || t.getAttribute("label") || "").trim(),
                            isAuto: false
                        });
                    }
                }
                // Inspect Hls.js instance attached to media element if present
                const hlsInst = m.hls || m.__hls || null;
                if (hlsInst && typeof hlsInst === "object") {
                    try {
                        if (hlsInst.url) pushStream({ url: hlsInst.url, kind: "hls", mime: "application/vnd.apple.mpegurl" });
                        if (Array.isArray(hlsInst.levels)) {
                            hlsInst.levels.forEach((lv) => {
                                const lvUrl = (Array.isArray(lv.url) ? lv.url[0] : lv.url) || "";
                                if (lvUrl) {
                                    pushStream({
                                        url: lvUrl,
                                        kind: "hls",
                                        width: lv.width || 0,
                                        height: lv.height || 0,
                                        bitrateBps: lv.bitrate || 0,
                                        codec: lv.videoCodec || lv.codecSet || ""
                                    });
                                }
                            });
                        }
                        if (Array.isArray(hlsInst.subtitleTracks)) {
                            hlsInst.subtitleTracks.forEach((st) => {
                                const su = (Array.isArray(st.url) ? st.url[0] : st.url) || st.details && st.details.url || "";
                                if (su) pushSubtitle({ url: su, langCode: st.lang || "", label: st.name || st.lang || "" });
                            });
                        }
                        if (Array.isArray(hlsInst.audioTracks)) {
                            hlsInst.audioTracks.forEach((at) => {
                                const au = (Array.isArray(at.url) ? at.url[0] : at.url) || "";
                                if (au) pushStream({ url: au, kind: "hls", isAudioOnly: true, langCode: at.lang || "", label: at.name || at.lang || "" });
                            });
                        }
                    } catch (_e) {}
                }
            }
        } catch (_e) {}

        // 1B. Top-level Hls.js / Artplayer / DPlayer / Shaka instances
        try {
            const hlsGlobal = window.hls || null;
            if (hlsGlobal && typeof hlsGlobal === "object") {
                if (hlsGlobal.url) pushStream({ url: hlsGlobal.url, kind: "hls", mime: "application/vnd.apple.mpegurl" });
                if (Array.isArray(hlsGlobal.subtitleTracks)) {
                    hlsGlobal.subtitleTracks.forEach((st) => {
                        const su = (Array.isArray(st.url) ? st.url[0] : st.url) || "";
                        if (su) pushSubtitle({ url: su, langCode: st.lang || "", label: st.name || st.lang || "" });
                    });
                }
            }
            const art = window.art || window.artplayer || null;
            if (art && typeof art === "object") {
                if (art.url) pushStream({ url: art.url, kind: /\.m3u8/i.test(art.url) ? "hls" : "video" });
                const subOpt = art.option && art.option.subtitle;
                if (subOpt && subOpt.url) pushSubtitle({ url: subOpt.url, label: subOpt.name || subOpt.html || "Subtitles" });
                if (art.option && Array.isArray(art.option.quality)) {
                    art.option.quality.forEach((q) => {
                        if (q && q.url) pushStream({ url: q.url, kind: /\.m3u8/i.test(q.url) ? "hls" : "video", qualityLabel: q.html || "" });
                    });
                }
            }
            const dp = window.dp || window.dplayer || null;
            if (dp && dp.options && dp.options.video) {
                const dv = dp.options.video;
                if (dv.url) pushStream({ url: dv.url, kind: /\.m3u8/i.test(dv.url) ? "hls" : "video" });
                if (Array.isArray(dv.quality)) {
                    dv.quality.forEach((q) => {
                        if (q && q.url) pushStream({ url: q.url, kind: /\.m3u8/i.test(q.url) ? "hls" : "video", qualityLabel: q.name || "" });
                    });
                }
                if (dp.options.subtitle && dp.options.subtitle.url) {
                    pushSubtitle({ url: dp.options.subtitle.url, label: "Subtitles" });
                }
            }
        } catch (_e) {}

        // 2. YouTube Player Response (ALL captions & unencrypted adaptive/HLS/DASH manifests)
        try {
            const ytP = resolveYtPagePlayer();
            const pr = (ytP && typeof ytP.getPlayerResponse === "function" ? ytP.getPlayerResponse() : null) || window.ytInitialPlayerResponse || null;
            if (pr && typeof pr === "object") {
                const vd = pr.videoDetails;
                if (vd && vd.lengthSeconds) {
                    const ls = parseInt(String(vd.lengthSeconds), 10);
                    if (Number.isFinite(ls) && ls > durationSec) durationSec = ls;
                }
                const cap = pr.captions && pr.captions.playerCaptionsTracklistRenderer;
                if (cap && Array.isArray(cap.captionTracks)) {
                    for (let i = 0; i < cap.captionTracks.length; i++) {
                        const ct = cap.captionTracks[i];
                        if (!ct || !ct.baseUrl) continue;
                        const code = String(ct.languageCode || "").trim();
                        const kind = String(ct.kind || "").toLowerCase();
                        const disp = String((ct.name && (ct.name.simpleText || (ct.name.runs && ct.name.runs[0] && ct.name.runs[0].text))) || code || ("Track " + (i + 1))).trim();
                        pushSubtitle({
                            url: ct.baseUrl,
                            langCode: code,
                            label: kind === "asr" && !/auto/i.test(disp) ? (disp + " (Auto)") : disp,
                            ext: "vtt",
                            isAuto: kind === "asr"
                        });
                    }
                }
                const sd = pr.streamingData;
                if (sd && typeof sd === "object") {
                    if (sd.hlsManifestUrl) pushStream({ url: sd.hlsManifestUrl, kind: "hls", mime: "application/vnd.apple.mpegurl" });
                    if (sd.dashManifestUrl) pushStream({ url: sd.dashManifestUrl, kind: "dash", mime: "application/dash+xml" });
                    const allFmts = (Array.isArray(sd.formats) ? sd.formats : []).concat(Array.isArray(sd.adaptiveFormats) ? sd.adaptiveFormats : []);
                    for (let i = 0; i < allFmts.length; i++) {
                        const f = allFmts[i];
                        if (!f || !f.url) continue;
                        const mimeType = String(f.mimeType || "");
                        const lowMime = mimeType.toLowerCase();
                        const isAud = lowMime.startsWith("audio/");
                        const hasAud = !isAud && Array.isArray(sd.formats) && sd.formats.indexOf(f) >= 0;
                        const clen = parseInt(String(f.contentLength || "0"), 10) || 0;
                        const at = f.audioTrack || {};
                        pushStream({
                            url: f.url,
                            kind: isAud ? "audio" : "video",
                            mime: mimeType.split(";")[0].trim(),
                            qualityLabel: String(f.qualityLabel || ""),
                            width: f.width || 0,
                            height: f.height || 0,
                            fps: f.fps || 0,
                            bitrateBps: f.bitrate || 0,
                            contentLength: clen,
                            codec: (mimeType.match(/codecs="([^"]+)"/i) || [])[1] || "",
                            langCode: String(at.id || "").split(".")[0] || "",
                            label: String(at.displayName || ""),
                            isAudioOnly: isAud,
                            isVideoOnly: !isAud && !hasAud
                        });
                    }
                }
            }
        } catch (_e) {}

        // 3. JWPlayer / Video.js / Plyr playlists & remote captions
        try {
            if (typeof window.jwplayer === "function") {
                const jw = window.jwplayer();
                if (jw && typeof jw.getPlaylist === "function") {
                    const pl = jw.getPlaylist();
                    const item = Array.isArray(pl) ? pl[0] : null;
                    if (item) {
                        if (Array.isArray(item.sources)) {
                            item.sources.forEach((s) => {
                                if (!s || !s.file) return;
                                const k = /\.m3u8/i.test(s.file) || s.type === "hls" ? "hls" : (/\.mpd/i.test(s.file) || s.type === "dash" ? "dash" : "video");
                                pushStream({ url: s.file, kind: k, label: s.label || "" });
                            });
                        }
                        if (Array.isArray(item.tracks)) {
                            item.tracks.forEach((tr) => {
                                if (tr && tr.file && (!tr.kind || /caption|subtitle/i.test(tr.kind))) {
                                    pushSubtitle({ url: tr.file, label: tr.label || "Subtitles" });
                                }
                            });
                        }
                    }
                }
            }
        } catch (_e) {}
        try {
            const v = document.querySelector("video");
            const vjsContainer = (v && v.closest && v.closest(".video-js")) || document.querySelector(".video-js");
            const vjsPlayer = (v && v.player) || (vjsContainer && vjsContainer.player) || null;
            if (vjsPlayer) {
                if (typeof vjsPlayer.currentSources === "function") {
                    const srcs = vjsPlayer.currentSources() || [];
                    srcs.forEach((s) => {
                        if (!s || !s.src) return;
                        const k = (s.type || "").includes("mpegurl") || /\.m3u8/i.test(s.src) ? "hls" : ((s.type || "").includes("dash+xml") || /\.mpd/i.test(s.src) ? "dash" : "video");
                        pushStream({ url: s.src, kind: k, mime: s.type || "" });
                    });
                }
                if (typeof vjsPlayer.remoteTextTracks === "function") {
                    const rtt = vjsPlayer.remoteTextTracks();
                    for (let i = 0; i < (rtt ? rtt.length : 0); i++) {
                        const t = rtt[i];
                        if (t && t.src && (!t.kind || t.kind === "subtitles" || t.kind === "captions")) {
                            pushSubtitle({ url: t.src, langCode: t.language || "", label: t.label || "" });
                        }
                    }
                }
            }
        } catch (_e) {}

        // 3B. OpenGraph video meta & JSON-LD VideoObject hints
        try {
            const metas = document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]');
            for (let i = 0; i < metas.length; i++) {
                const c = metas[i] && metas[i].getAttribute("content");
                if (c && /\.(mp4|webm|m3u8|mpd)(\?|#|$)/i.test(c)) {
                    const k = /\.m3u8/i.test(c) ? "hls" : (/\.mpd/i.test(c) ? "dash" : "video");
                    pushStream({ url: c, kind: k });
                }
            }
            const lds = document.querySelectorAll('script[type="application/ld+json"]');
            for (let i = 0; i < lds.length && i < 6; i++) {
                const txt = lds[i] && lds[i].textContent;
                if (!txt || !txt.includes("VideoObject")) continue;
                const obj = JSON.parse(txt);
                const cUrl = obj && obj.contentUrl;
                if (typeof cUrl === "string" && cUrl.startsWith("http")) {
                    const k = /\.m3u8/i.test(cUrl) ? "hls" : (/\.mpd/i.test(cUrl) ? "dash" : "video");
                    pushStream({ url: cUrl, kind: k });
                }
            }
        } catch (_e) {}

        // 4. Recent PerformanceResourceTiming entries for XHR/fetch streams & captions
        try {
            if (window.performance && typeof window.performance.getEntriesByType === "function") {
                const res = window.performance.getEntriesByType("resource");
                const start = Math.max(0, res.length - 300);
                for (let i = res.length - 1; i >= start; i--) {
                    const u = String((res[i] && res[i].name) || "");
                    if (!/^https?:\/\//i.test(u)) continue;
                    const low = u.toLowerCase();
                    if (/\.(ts|m4s|cmf[av]|fmp4|key)(\?|#|$)/i.test(low)) continue;
                    if (/\.m3u8(\?|#|$)|\/m3u8(\/|\?|#|$)/i.test(low)) pushStream({ url: u, kind: "hls" });
                    else if (/\.mpd(\?|#|$)|manifest\.mpd/i.test(low)) pushStream({ url: u, kind: "dash" });
                    else if (/\.(mp4|webm|m4v|mov|mkv)(\?|#|$)/i.test(low)) pushStream({ url: u, kind: "video" });
                    else if (/\.(m4a|mp3|ogg|opus|aac|flac)(\?|#|$)/i.test(low)) pushStream({ url: u, kind: "audio" });
                    else if (/\.(vtt|srt|ttml|dfxp|ass|ssa|srv[123]|json3)(\?|#|$)|\/timedtext(\?|#|$)/i.test(low)) pushSubtitle({ url: u });
                }
            }
        } catch (_e) {}

        return {
            pageUrl: window.location.href,
            durationSec: durationSec,
            streams: streams,
            subtitles: subtitles,
            chapters: chapters
        };
    }

    // -------------------------------------------------------------------------
    // 4. Message Router
    // -------------------------------------------------------------------------
    window.addEventListener("message", (event) => {
        if (!event || event.source !== window || !event.data) return;
        const d = event.data;
        if (d.type === "UH_BOOT_DATA" && d.bootPayload) {
            execCodeSafe(d.bootPayload);
        } else if (d.type === "UH_RUN_MENU_COMMAND" && d.commandId) {
            if (typeof window.__uh_runMenuCommand === "function") {
                try { window.__uh_runMenuCommand(d.commandId); } catch (_e) {}
            }
        } else if (d.type === "UH_TOGGLE_DEVTOOLS") {
            installEarlyNetworkCapture();
            if (typeof window.__uhToggleDevTools === "function") {
                try { window.__uhToggleDevTools(d.darkTheme !== false); } catch (_e) {}
            }
        } else if (d.type === "UH_APPLY_GLOBAL_ZOOM") {
            applyGlobalZoom(d.percent);
        } else if (d.type === "UH_SUB_BRIDGE_LIST") {
            const state = readPageSubtitleState();
            window.postMessage({
                type: "UH_SUB_BRIDGE_STATE",
                source: state.source,
                tracks: state.tracks
            }, "*");
        } else if (d.type === "UH_SUB_BRIDGE_SELECT") {
            const handled = selectPageSubtitleTrack(Number(d.trackIndex));
            const state = readPageSubtitleState();
            window.postMessage({
                type: "UH_SUB_BRIDGE_STATE",
                source: state.source,
                tracks: state.tracks,
                handled: handled
            }, "*");
        } else if (d.type === "UH_MEDIA_SNIFF_REQUEST") {
            window.postMessage({
                type: "UH_MEDIA_SNIFF_BUNDLE",
                bundle: collectPageSniffBundle()
            }, "*");
        }
    });

    window.postMessage({ type: "UH_INJECT_READY" }, "*");
})();
