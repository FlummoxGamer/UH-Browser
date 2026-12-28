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
        }
    });

    window.postMessage({ type: "UH_INJECT_READY" }, "*");
})();
