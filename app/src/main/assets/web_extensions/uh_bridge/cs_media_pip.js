// -----------------------------------------------------------------------------
// UH Bridge Content Module 3: Rich Media Metadata, Smooth Scroll/Interaction
// Tracking, Site-Aware Fullscreen, Web Audio Boost & Non-Destructive Safe PiP
// -----------------------------------------------------------------------------
(function (C) {
    const api = C.api || (typeof browser !== "undefined" ? browser : chrome);
    const initialPageHref = String(window.location.href || "").split("#")[0];
    const frameInstanceId = "f_" + Math.random().toString(36).slice(2, 10) + "_" + Date.now().toString(36);
    const isTopWin = (window === window.top);
    let lastReportedHref = initialPageHref;

    let activeMediaEl = null;
    let pipActive = false;
    let pipIsolatedVideo = null;
    let pipSavedAncestors = [];
    let pipRebindObserver = null;
    let pipRebindTimer = 0;
    let currentAspectMode = "fit"; // canonical: "fit" | "fill"
    let currentBoostPercent = 100; // 100..200
    let audioOnlyMode = false;
    let isScrollingNow = false;
    let lastInteractedAtMs = 0;
    let mediaReportTimer = null;
    let scrollSettleTimer = null;
    let rafRectPending = false;
    let mediaProgressInterval = 0;
    let mediaAliveTimer = 0;
    let lastPerfScanAt = 0;
    let lastOverlayTouchSent = false;
    let lastSentInactiveAt = 0;
    let lastMediaSniffAtMs = 0;
    const subTrackListeners = new WeakSet();
    const reportedPerfStreams = new Set();
    const reportedSniffSubs = new Set();
    const audioBoostNodes = new WeakMap();
    const startedMediaSet = new WeakSet();
    const savedParentOverflow = new WeakMap();
    let savedYtQuality = null;
    let lastCaptionSource = "none"; // "native" | "yt" | "jw" | "vjs" | "plyr" | "none"
    let lastYtTrackList = [];
    let lastVjsTracks = [];
    let lastJwInstance = null;
    let lastBridgeSubState = null; // { source, tracks, url, atMs }
    let lastBridgeSubPollAtMs = 0;
    let pendingSubSelection = null; // { index, atMs }
    let audioOnlyContainerEl = null;
    let userOrBridgePausedAtMs = 0;
    let lastPlayControlTapAtMs = 0;
    let audioOnlyBgResumeAtMs = 0;
    let audioOnlyUserPaused = false;
    let webSubDomObserver = null;
    let webSubDomTimer = 0;
    let cachedTopFrameBox = null; // { left, top, right, bottom, atMs }
    let lastAskedTopBoxAt = 0;
    const knownChildRectWindows = new Set();

    function unwrapObj(obj) {
        try {
            return (obj && obj.wrappedJSObject) ? obj.wrappedJSObject : obj;
        } catch (_e) {
            return obj;
        }
    }

    function normalizeHostLocal(raw) {
        return String(raw || "").trim().toLowerCase().replace(/^www\./, "").replace(/^m\./, "");
    }

    const attachedMediaEvents = new WeakSet();

    function findChildIframeBySource(win) {
        if (!win) return null;
        try {
            const frames = document.querySelectorAll("iframe");
            for (let i = 0; i < frames.length; i++) {
                if (frames[i] && frames[i].contentWindow === win) return frames[i];
            }
            const queue = document.documentElement ? [document.documentElement] : [];
            let visited = 0;
            while (queue.length > 0 && visited < 400) {
                const node = queue.shift();
                visited++;
                if (!node) continue;
                if (node.shadowRoot) {
                    const sFrames = node.shadowRoot.querySelectorAll("iframe");
                    for (let j = 0; j < sFrames.length; j++) {
                        if (sFrames[j] && sFrames[j].contentWindow === win) return sFrames[j];
                    }
                    const sKids = node.shadowRoot.children;
                    if (sKids) {
                        for (let k = 0; k < sKids.length && queue.length < 400; k++) queue.push(sKids[k]);
                    }
                }
                const kids = node.children;
                if (kids) {
                    for (let k = 0; k < kids.length && queue.length < 400; k++) queue.push(kids[k]);
                }
            }
        } catch (_e) {}
        return null;
    }

    function resolveElementBoxInTop(el) {
        if (!el) return null;
        try {
            const r = el.getBoundingClientRect();
            if (!r) return null;
            const vw = Math.max(1, window.innerWidth || document.documentElement.clientWidth || 1);
            const vh = Math.max(1, window.innerHeight || document.documentElement.clientHeight || 1);
            if (window === window.top) {
                return {
                    left: r.left / vw,
                    top: r.top / vh,
                    right: r.right / vw,
                    bottom: r.bottom / vh
                };
            }
            // Same-origin ancestor walk first
            let left = r.left;
            let top = r.top;
            let right = r.right;
            let bottom = r.bottom;
            let curWin = window;
            let canReachTop = true;
            let guard = 0;
            while (curWin && curWin !== curWin.top && guard < 8) {
                guard++;
                let fe = null;
                try { fe = curWin.frameElement; } catch (_e) { fe = null; }
                if (!fe || !curWin.parent) {
                    canReachTop = false;
                    break;
                }
                const fr = fe.getBoundingClientRect();
                const pw = Math.max(1, curWin.parent.innerWidth || 1);
                const ph = Math.max(1, curWin.parent.innerHeight || 1);
                left = Math.max(0, Math.min(pw, fr.left + left));
                top = Math.max(0, Math.min(ph, fr.top + top));
                right = Math.max(left, Math.min(pw, fr.left + right));
                bottom = Math.max(top, Math.min(ph, fr.top + bottom));
                curWin = curWin.parent;
            }
            if (canReachTop && curWin === window.top) {
                const tw = Math.max(1, window.top.innerWidth || vw);
                const th = Math.max(1, window.top.innerHeight || vh);
                return {
                    left: left / tw,
                    top: top / th,
                    right: right / tw,
                    bottom: bottom / th
                };
            }
            // Cross-origin ancestor fallback via cached top-normalized iframe bounds
            const now = Date.now();
            const askCooldown = cachedTopFrameBox ? 1500 : 250;
            if (!cachedTopFrameBox || (now - lastAskedTopBoxAt) > askCooldown) {
                lastAskedTopBoxAt = now;
                try { window.parent.postMessage({ __uhAskTopBox: true }, "*"); } catch (_e) {}
            }
            if (cachedTopFrameBox && (now - cachedTopFrameBox.atMs) < 15000) {
                const tb = cachedTopFrameBox;
                const tw = Math.max(0.01, tb.right - tb.left);
                const th = Math.max(0.01, tb.bottom - tb.top);
                return {
                    left: tb.left + (r.left / vw) * tw,
                    top: tb.top + (r.top / vh) * th,
                    right: tb.left + (r.right / vw) * tw,
                    bottom: tb.top + (r.bottom / vh) * th
                };
            }
            return null;
        } catch (_e) {
            return null;
        }
    }

    function pushTopBoxesToChildren() {
        if (knownChildRectWindows.size === 0) return;
        knownChildRectWindows.forEach((childWin) => {
            try {
                const fe = findChildIframeBySource(childWin);
                if (!fe || !childWin) {
                    knownChildRectWindows.delete(childWin);
                    return;
                }
                const box = resolveElementBoxInTop(fe);
                if (box) {
                    childWin.postMessage({ __uhTopBoxReply: box }, "*");
                }
            } catch (_e) {
                knownChildRectWindows.delete(childWin);
            }
        });
    }

    window.addEventListener("message", (event) => {
        try {
            if (!event || !event.data) return;
            const d = event.data;
            if (d.__uhAskTopBox === true && event.source && event.source !== window) {
                const fe = findChildIframeBySource(event.source);
                if (fe) {
                    knownChildRectWindows.add(event.source);
                    const box = resolveElementBoxInTop(fe);
                    if (box) {
                        event.source.postMessage({ __uhTopBoxReply: box }, "*");
                    } else if (window !== window.top && window.parent) {
                        window.parent.postMessage({ __uhAskTopBox: true }, "*");
                    }
                }
                return;
            }
            if (d.__uhTopBoxReply && event.source === window.parent && typeof d.__uhTopBoxReply.left === "number") {
                cachedTopFrameBox = {
                    left: d.__uhTopBoxReply.left,
                    top: d.__uhTopBoxReply.top,
                    right: d.__uhTopBoxReply.right,
                    bottom: d.__uhTopBoxReply.bottom,
                    atMs: Date.now()
                };
                if (knownChildRectWindows.size > 0) pushTopBoxesToChildren();
                if (activeMediaEl) scheduleRafRectReport();
                return;
            }
            if (event.source !== window) return;
            if (d.type === "UH_SUB_BRIDGE_STATE") {
                lastBridgeSubState = {
                    source: String(d.source || "none"),
                    tracks: Array.isArray(d.tracks) ? d.tracks : [],
                    url: window.location.href,
                    atMs: Date.now()
                };
                scheduleMediaReport(25);
            } else if (d.type === "UH_MEDIA_SNIFF_BUNDLE" && d.bundle) {
                api.runtime.sendMessage({
                    type: "UH_MEDIA_SNIFF_BUNDLE",
                    bundle: d.bundle
                }).catch(() => {});
            }
        } catch (_e) {}
    });

    function requestPageSniffBundle(force) {
        const now = Date.now();
        if (!force && (now - lastMediaSniffAtMs) < 2200) return;
        lastMediaSniffAtMs = now;
        try {
            if (typeof C.ensureInjectScript === "function") {
                C.ensureInjectScript().then(() => {
                    try { window.postMessage({ type: "UH_MEDIA_SNIFF_REQUEST" }, "*"); } catch (_e) {}
                }).catch(() => {});
            } else {
                window.postMessage({ type: "UH_MEDIA_SNIFF_REQUEST" }, "*");
            }
        } catch (_e) {}
    }

    function requestPageSubBridgeList(force) {
        const now = Date.now();
        if (!force && (now - lastBridgeSubPollAtMs) < 1100) return;
        lastBridgeSubPollAtMs = now;
        try {
            if (typeof C.ensureInjectScript === "function") {
                C.ensureInjectScript().then(() => {
                    try { window.postMessage({ type: "UH_SUB_BRIDGE_LIST" }, "*"); } catch (_e) {}
                }).catch(() => {});
            } else {
                window.postMessage({ type: "UH_SUB_BRIDGE_LIST" }, "*");
            }
        } catch (_e) {}
    }

    function collectMediaElementsFast(tagName) {
        const out = [];
        const seen = new Set();
        const pushEl = (el) => {
            if (!el || seen.has(el) || out.length >= 24) return;
            seen.add(el);
            out.push(el);
        };
        try {
            const direct = document.querySelectorAll(tagName);
            for (let i = 0; i < direct.length && out.length < 24; i++) {
                pushEl(direct[i]);
            }
            const queue = document.documentElement ? [document.documentElement] : [];
            let visited = 0;
            while (queue.length > 0 && visited < 350 && out.length < 24) {
                const node = queue.shift();
                visited++;
                if (!node) continue;
                if (node.shadowRoot) {
                    const nested = node.shadowRoot.querySelectorAll(tagName);
                    for (let j = 0; j < nested.length && out.length < 24; j++) {
                        pushEl(nested[j]);
                    }
                    const sKids = node.shadowRoot.children;
                    if (sKids) {
                        for (let k = 0; k < sKids.length && queue.length < 350; k++) queue.push(sKids[k]);
                    }
                }
                const kids = node.children;
                if (kids) {
                    for (let k = 0; k < kids.length && queue.length < 350; k++) queue.push(kids[k]);
                }
            }
        } catch (_e) {}
        return out;
    }

    function isLocallyVisibleVideoInFrame(el) {
        if (!el || el.tagName !== "VIDEO" || !el.isConnected) return false;
        try {
            const r = el.getBoundingClientRect();
            if (!r || r.width < 80 || r.height < 48) return false;
            const vw = Math.max(1, window.innerWidth || document.documentElement.clientWidth || 1);
            const vh = Math.max(1, window.innerHeight || document.documentElement.clientHeight || 1);
            return r.right > 8 && r.left < vw - 8 && r.bottom > 8 && r.top < vh - 8;
        } catch (_e) {
            return false;
        }
    }

    function findPrimaryMediaElement() {
        const videos = collectMediaElementsFast("video");
        let best = null;
        let bestScore = -1;
        for (let i = 0; i < videos.length; i++) {
            const v = videos[i];
            if (!v || !v.isConnected) continue;
            let rect;
            try { rect = v.getBoundingClientRect(); } catch (_e) { rect = { width: 0, height: 0 }; }
            const area = Math.max(0, rect.width) * Math.max(0, rect.height);
            const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
            const isFsEl = fsEl === v || (fsEl && fsEl.contains && fsEl.contains(v));
            const playingBonus = (!v.paused && !v.ended && v.readyState >= 2) ? 10000000 : 0;
            const fsBonus = isFsEl ? 20000000 : 0;
            const errorPenalty = v.error ? -5000000 : 0;
            const score = fsBonus + playingBonus + errorPenalty + area + ((v.videoWidth || 0) * (v.videoHeight || 0));
            if (score > bestScore && (v.readyState >= 1 || !v.paused || area > 10000 || isFsEl)) {
                bestScore = score;
                best = v;
            }
        }
        if (best) return best;
        const audios = collectMediaElementsFast("audio");
        for (let i = 0; i < audios.length; i++) {
            const a = audios[i];
            if (a && a.isConnected && (!a.paused && !a.ended || startedMediaSet.has(a))) return a;
        }
        return null;
    }

    function resolvePlayableUrl(el) {
        if (!el) return "";
        try {
            const candidates = [el.currentSrc, el.src, el.getAttribute("src")];
            if (el.querySelectorAll) {
                el.querySelectorAll("source").forEach((s) => {
                    candidates.push(s.src, s.getAttribute("src"));
                });
            }
            for (let i = 0; i < candidates.length; i++) {
                const u = String(candidates[i] || "").trim();
                if (/^https?:\/\//i.test(u)) return u;
            }
        } catch (_e) {}
        return "";
    }

    function emitPerfOrDomStream(urlStr, kind) {
        if (!urlStr || !/^https?:\/\//i.test(urlStr)) return;
        if (reportedPerfStreams.has(urlStr)) return;
        if (reportedPerfStreams.size > 160) reportedPerfStreams.clear();
        reportedPerfStreams.add(urlStr);
        api.runtime.sendMessage({
            type: "UH_MEDIA_STREAM_FOUND",
            url: urlStr,
            kind: kind,
            pageUrl: window.location.href,
            referer: window.location.href
        }).catch(() => {});
    }

    function emitPerfOrDomSubtitle(urlStr, langCode, label, isAuto) {
        if (!urlStr || !/^https?:\/\//i.test(urlStr)) return;
        if (reportedSniffSubs.has(urlStr)) return;
        if (reportedSniffSubs.size > 240) reportedSniffSubs.clear();
        reportedSniffSubs.add(urlStr);
        api.runtime.sendMessage({
            type: "UH_MEDIA_STREAM_FOUND",
            url: urlStr,
            kind: "subtitle",
            langCode: String(langCode || ""),
            label: String(label || ""),
            isAuto: isAuto === true,
            pageUrl: window.location.href,
            referer: window.location.href
        }).catch(() => {});
    }

    function scanPerformanceMediaStreams(force) {
        try {
            const now = Date.now();
            if (!force && (now - lastPerfScanAt) < 2500) return;
            lastPerfScanAt = now;
            requestPageSniffBundle(Boolean(force));
            try {
                const mediaEls = document.querySelectorAll("video, audio, video source, audio source");
                for (let i = 0; i < mediaEls.length && i < 32; i++) {
                    const node = mediaEls[i];
                    const u = String((node && (node.currentSrc || node.src || (node.getAttribute && node.getAttribute("src")))) || "").trim();
                    if (!u || !/^https?:\/\//i.test(u)) continue;
                    const low = u.toLowerCase();
                    const k = /\.m3u8(\?|#|$)/i.test(low) ? "hls" : (/\.mpd(\?|#|$)/i.test(low) ? "dash" : (node.tagName === "AUDIO" ? "audio" : "video"));
                    emitPerfOrDomStream(u, k);
                }
                const trackEls = document.querySelectorAll("video track[src], audio track[src]");
                for (let i = 0; i < trackEls.length && i < 48; i++) {
                    const tr = trackEls[i];
                    const tu = String((tr && (tr.src || (tr.getAttribute && tr.getAttribute("src")))) || "").trim();
                    if (!tu || !/^https?:\/\//i.test(tu)) continue;
                    const kindAttr = String((tr.kind || (tr.getAttribute && tr.getAttribute("kind")) || "")).toLowerCase();
                    if (kindAttr === "metadata" || kindAttr === "chapters" || kindAttr === "thumbnails") continue;
                    emitPerfOrDomSubtitle(
                        tu,
                        tr.srclang || (tr.getAttribute && tr.getAttribute("srclang")) || "",
                        tr.label || (tr.getAttribute && tr.getAttribute("label")) || "",
                        false
                    );
                }
            } catch (_e) {}
            if (!window.performance || typeof window.performance.getEntriesByType !== "function") return;
            const entries = window.performance.getEntriesByType("resource");
            if (!entries || !entries.length) return;
            const start = Math.max(0, entries.length - 160);
            for (let i = entries.length - 1; i >= start; i--) {
                const name = String((entries[i] && entries[i].name) || "").trim();
                if (!name || !/^https?:\/\//i.test(name)) continue;
                const low = name.toLowerCase();
                if (/\.(vtt|srt|ttml|dfxp|ass|ssa|sbv)(\?|#|$)/i.test(low) || low.includes("/api/timedtext")) {
                    emitPerfOrDomSubtitle(name, "", "", low.includes("kind=asr"));
                    continue;
                }
                let kind = "";
                if (/\.m3u8(\?|#|$)/i.test(low) || /\/m3u8(\/|\?|#|$)/i.test(low) || (low.includes("/hls/") && low.includes("m3u8"))) kind = "hls";
                else if (/\.mpd(\?|#|$)/i.test(low) || low.includes("manifest.mpd")) kind = "dash";
                else if (/\.(mp4|webm|m4v)(\?|#|$)/i.test(low) && !/\.(m4s|ts)(\?|#|$)/i.test(low)) kind = "video";
                else if (/\.(m4a|mp3|ogg|opus)(\?|#|$)/i.test(low)) kind = "audio";
                else if (low.includes("/videoplayback") && (low.includes("mime=video") || low.includes("mime=audio"))) {
                    kind = low.includes("mime=audio") ? "audio" : "video";
                }
                if (kind) emitPerfOrDomStream(name, kind);
            }
        } catch (_e) {}
    }

    function attachTextTrackListeners(el) {
        if (!el || !el.textTracks || subTrackListeners.has(el.textTracks)) return;
        try {
            subTrackListeners.add(el.textTracks);
            if (typeof el.textTracks.addEventListener === "function") {
                el.textTracks.addEventListener("change", () => scheduleMediaReport(40));
                el.textTracks.addEventListener("addtrack", () => scheduleMediaReport(60));
                el.textTracks.addEventListener("removetrack", () => scheduleMediaReport(60));
            }
        } catch (_e) {}
    }

    function getYtPlayer(el) {
        try {
            const p = (el && el.closest && el.closest("#movie_player, .html5-video-player")) ||
                document.getElementById("movie_player") ||
                document.querySelector(".html5-video-player");
            const raw = unwrapObj(p);
            if (raw && (typeof raw.getOption === "function" || typeof raw.getPlaybackQuality === "function" || typeof raw.setPlaybackQualityRange === "function")) {
                return raw;
            }
        } catch (_e) {}
        return null;
    }

    function getJwPlayer(el) {
        try {
            const w = unwrapObj(window);
            if (!w || typeof w.jwplayer !== "function") return null;
            const host = el && el.closest && el.closest(".jwplayer");
            const p = unwrapObj((host && host.id) ? w.jwplayer(host.id) : w.jwplayer());
            if (p && typeof p.getCaptionsList === "function") return p;
        } catch (_e) {}
        return null;
    }

    function getVideoJsTracks(el) {
        try {
            const w = unwrapObj(window);
            const rawEl = unwrapObj(el);
            const vjsContainer = el && el.closest && el.closest(".video-js");
            const rawContainer = unwrapObj(vjsContainer);
            const p = unwrapObj(
                (rawEl && rawEl.player) ||
                (rawContainer && rawContainer.player) ||
                (w && typeof w.videojs === "function" && el && el.id && w.videojs.getPlayer && w.videojs.getPlayer(el.id)) ||
                null
            );
            if (p && typeof p.textTracks === "function") return unwrapObj(p.textTracks());
        } catch (_e) {}
        return null;
    }

    function applyPendingSubtitleOptimism(tracks) {
        if (!Array.isArray(tracks) || tracks.length === 0) return tracks;
        if (!pendingSubSelection) return tracks;
        const age = Date.now() - pendingSubSelection.atMs;
        if (age > 1500) {
            pendingSubSelection = null;
            return tracks;
        }
        const wantedIdx = pendingSubSelection.index;
        const alreadySynced = wantedIdx < 0
            ? tracks.every((t) => !t.active)
            : tracks.some((t) => t.index === wantedIdx && t.active);
        if (alreadySynced) {
            pendingSubSelection = null;
            return tracks;
        }
        return tracks.map((t) => Object.assign({}, t, {
            active: wantedIdx >= 0 && t.index === wantedIdx
        }));
    }

    function collectTextTracks(el) {
        const tracks = [];
        lastCaptionSource = "none";
        lastYtTrackList = [];
        lastVjsTracks = [];
        lastJwInstance = null;
        if (!el) return tracks;

        requestPageSubBridgeList(false);

        // 1. Page-world bridge cache (essential when Gecko Xray hides YouTube/JW/VJS player APIs)
        if (
            lastBridgeSubState &&
            lastBridgeSubState.url === window.location.href &&
            (Date.now() - lastBridgeSubState.atMs) < 15000 &&
            lastBridgeSubState.tracks.length > 0
        ) {
            lastCaptionSource = lastBridgeSubState.source || "yt";
            return applyPendingSubtitleOptimism(lastBridgeSubState.tracks);
        }

        // 2. YouTube player caption API (#movie_player) via Xray unwrap
        const yt = getYtPlayer(el);
        if (yt && typeof yt.getOption === "function") {
            try {
                const list = unwrapObj(yt.getOption("captions", "tracklist"));
                const active = unwrapObj(yt.getOption("captions", "track"));
                const activeCode = (active && active.languageCode) ? String(active.languageCode).trim() : "";
                const activeKind = (active && active.kind) ? String(active.kind).trim() : "";
                const activeVss = (active && active.vssId) ? String(active.vssId).trim() : "";
                if (Array.isArray(list) && list.length > 0) {
                    lastYtTrackList = list;
                    const sameCodeCount = activeCode ? list.filter((x) => x && String(x.languageCode || "").trim() === activeCode).length : 0;
                    for (let i = 0; i < list.length && tracks.length < 64; i++) {
                        const item = unwrapObj(list[i]);
                        if (!item) continue;
                        const code = String(item.languageCode || "").trim();
                        const rawKind = String(item.kind || "").trim();
                        const vss = String(item.vssId || "").trim();
                        const name = String(item.displayName || (item.name && item.name.simpleText) || item.name || code || ("Track " + (i + 1))).trim();
                        const itemKind = (rawKind || "subtitles").toLowerCase();
                        const isActive = Boolean(
                            (activeVss && vss && activeVss === vss) ||
                            (activeCode && activeCode === code && (activeKind === rawKind || (!activeKind && rawKind !== "asr"))) ||
                            (activeCode && activeCode === code && sameCodeCount === 1)
                        );
                        tracks.push({
                            index: i,
                            label: itemKind === "asr" ? (name + " (Auto)") : name,
                            language: code,
                            kind: itemKind === "asr" ? "captions" : itemKind,
                            active: isActive
                        });
                    }
                    if (tracks.length > 0) {
                        lastCaptionSource = "yt";
                        return applyPendingSubtitleOptimism(tracks);
                    }
                }
            } catch (_e) {}
        }

        // 3. Video.js textTracks API
        const vjsList = getVideoJsTracks(el);
        if (vjsList && vjsList.length > 0) {
            try {
                for (let i = 0; i < vjsList.length && tracks.length < 64; i++) {
                    const t = vjsList[i];
                    if (!t) continue;
                    const kind = String(t.kind || "subtitles").toLowerCase();
                    if (kind === "metadata" || kind === "chapters") continue;
                    lastVjsTracks.push(t);
                    tracks.push({
                        index: i,
                        label: String(t.label || t.language || ("Track " + (i + 1))).trim(),
                        language: String(t.language || "").trim(),
                        kind: kind,
                        active: t.mode === "showing"
                    });
                }
                if (tracks.length > 0) {
                    lastCaptionSource = "vjs";
                    return applyPendingSubtitleOptimism(tracks);
                }
            } catch (_e) {}
        }

        // 4. JW Player captions API
        const jw = getJwPlayer(el);
        if (jw) {
            try {
                const list = unwrapObj(jw.getCaptionsList());
                const curIdx = typeof jw.getCurrentCaptions === "function" ? Number(jw.getCurrentCaptions()) : 0;
                if (Array.isArray(list) && list.length > 1) {
                    lastJwInstance = jw;
                    // JW index 0 is "Off", real tracks start at 1
                    for (let i = 1; i < list.length && tracks.length < 64; i++) {
                        const item = unwrapObj(list[i]);
                        if (!item) continue;
                        tracks.push({
                            index: i,
                            label: String(item.label || item.name || ("Track " + i)).trim(),
                            language: String(item.language || "").trim(),
                            kind: "subtitles",
                            active: curIdx === i
                        });
                    }
                    if (tracks.length > 0) {
                        lastCaptionSource = "jw";
                        return applyPendingSubtitleOptimism(tracks);
                    }
                }
            } catch (_e) {}
        }

        // 5. Native HTML5 <video>.textTracks (covers HLS/DASH/Shaka/Plyr native tracks)
        if (el.textTracks && el.textTracks.length > 0) {
            attachTextTrackListeners(el);
            try {
                for (let i = 0; i < el.textTracks.length && tracks.length < 64; i++) {
                    const t = el.textTracks[i];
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
            } catch (_e) {}
            if (tracks.length > 0) {
                lastCaptionSource = "native";
                return applyPendingSubtitleOptimism(tracks);
            }
        }

        return tracks;
    }

    function collectAudioTracks(el) {
        const tracks = [];
        if (!el || !el.audioTracks) return tracks;
        try {
            for (let i = 0; i < el.audioTracks.length && tracks.length < 16; i++) {
                const t = el.audioTracks[i];
                if (!t) continue;
                tracks.push({
                    index: i,
                    label: String(t.label || t.language || ("Audio " + (i + 1))).trim(),
                    language: String(t.language || "").trim(),
                    active: Boolean(t.enabled)
                });
            }
        } catch (_e) {}
        return tracks;
    }

    function extractCleanMediaMetadata(mediaEl) {
        const ms = navigator.mediaSession && navigator.mediaSession.metadata;
        const host = C.currentNormalizedHost();
        const curHref = String(window.location.href || "").split("#")[0];
        const spaNavigated = Boolean(initialPageHref && curHref && curHref !== initialPageHref);
        let title = (ms && ms.title) ? String(ms.title).trim() : "";
        let artist = (ms && ms.artist) ? String(ms.artist).trim() : "";
        let artworkUrl = "";

        if (ms && Array.isArray(ms.artwork) && ms.artwork.length > 0) {
            artworkUrl = ms.artwork[ms.artwork.length - 1].src || ms.artwork[0].src || "";
        }
        if (!title) {
            const h1 = document.querySelector("h1.ytd-watch-metadata, h1.slim-video-information-title, ytm-slim-video-metadata-section-renderer h2, h1");
            if (h1) title = (h1.textContent || "").trim();
        }
        if (!title && !spaNavigated) {
            const ogTitle = document.querySelector('meta[property="og:title"], meta[name="twitter:title"]');
            title = (ogTitle && ogTitle.content) ? ogTitle.content.trim() : "";
        }
        if (!title) title = (document.title || "").trim();
        title = title.replace(/\s*[-–|·]\s*(YouTube|Vimeo|Twitch|Dailymotion|Facebook|Instagram|TikTok|X)$/i, "").trim();
        if (!title || /^https?:\/\//i.test(title)) {
            title = host ? ("Playing on " + host) : "Media Playback";
        }
        if (!artist) {
            const channelEl = document.querySelector("#channel-name a, .slim-owner-channel-name, meta[name='author'], meta[property='og:site_name']");
            if (channelEl) artist = (channelEl.content || channelEl.textContent || "").trim();
        }
        if (!artist) artist = host || "UH Browser";

        if (!artworkUrl && (host === "youtube.com" || host === "m.youtube.com" || host === "youtu.be")) {
            try {
                const u = new URL(window.location.href);
                const vid = u.searchParams.get("v") || (host === "youtu.be" ? u.pathname.slice(1) : "");
                if (vid && /^[a-zA-Z0-9_-]{6,16}$/.test(vid)) {
                    artworkUrl = "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg";
                }
            } catch (_e) {}
        }
        if (!artworkUrl && mediaEl && mediaEl.poster) artworkUrl = mediaEl.poster;
        if (!artworkUrl && !spaNavigated) {
            const ogImg = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
            if (ogImg && ogImg.content) artworkUrl = ogImg.content;
        }
        if (artworkUrl && !artworkUrl.startsWith("http") && !artworkUrl.startsWith("data:")) {
            try { artworkUrl = new URL(artworkUrl, window.location.href).href; } catch (_e) {}
        }
        return { title, artist, artworkUrl };
    }

    function readNormalizedVideoRect(el) {
        if (!el || el.tagName !== "VIDEO") return null;
        try {
            const target = audioOnlyMode ? resolveAudioHideContainer(el) : el;
            const r = (target || el).getBoundingClientRect();
            const vr = el.getBoundingClientRect();
            if (!vr || vr.width < 80 || vr.height < 48) return null;
            const box = resolveElementBoxInTop(target && r && r.width >= 80 && r.height >= 48 ? target : el);
            if (!box) return null;
            const left = Math.max(0, Math.min(1, box.left));
            const top = Math.max(0, Math.min(1, box.top));
            const right = Math.max(left, Math.min(1, box.right));
            const bottom = Math.max(top, Math.min(1, box.bottom));
            if ((right - left) <= 0.04 || (bottom - top) <= 0.04) return null;
            return { left, top, right, bottom };
        } catch (_e) {
            return null;
        }
    }

    // Safe Web Audio GainNode boost check: MSE (blob:), same-origin, or CORS-enabled videos work cleanly;
    // unauthenticated cross-origin direct streams would be silenced by browser CORS rules if routed through Web Audio.
    function isWebAudioBoostSafe(el) {
        if (!el) return false;
        const AudioCtx = window.AudioContext || window.webkitAudioContext;
        if (typeof AudioCtx !== "function") return false;
        if (audioBoostNodes.has(el)) return true;
        try {
            const src = String(el.currentSrc || el.src || "").trim();
            if (!src) return true; // MSE srcObject / MediaSource
            if (src.startsWith("blob:") || src.startsWith("data:")) return true;
            if (el.crossOrigin) return true;
            const u = new URL(src, window.location.href);
            return u.origin === window.location.origin;
        } catch (_e) {
            return false;
        }
    }

    let fsHudObserver = null;
    let fsHudObservedEl = null;
    let lastWebSubConfig = null;

    function resumeAudioBoostContextIfSuspended(el) {
        const entry = el ? audioBoostNodes.get(el) : null;
        if (entry && entry.ctx && entry.ctx.state === "suspended" && typeof entry.ctx.resume === "function") {
            entry.ctx.resume().catch(() => {});
        }
    }

    function applyWebAudioBoost(el, boostPercent) {
        const clamped = Math.max(100, Math.min(200, Math.round(Number(boostPercent) || 100)));
        if (!el) return false;
        const existing = audioBoostNodes.get(el);
        if (clamped <= 100 && !existing) {
            currentBoostPercent = 100;
            return true;
        }
        if (!existing && !isWebAudioBoostSafe(el)) {
            currentBoostPercent = 100;
            return false;
        }
        try {
            let entry = existing;
            if (!entry) {
                const AudioCtx = window.AudioContext || window.webkitAudioContext;
                const ctx = new AudioCtx();
                const source = ctx.createMediaElementSource(el);
                const gain = ctx.createGain();
                // Speaker-safe dynamics compressor acts as a smooth soft-clipping limiter above -6 dB
                const limiter = typeof ctx.createDynamicsCompressor === "function" ? ctx.createDynamicsCompressor() : null;
                if (limiter) {
                    limiter.threshold.setValueAtTime(-6, ctx.currentTime);
                    limiter.knee.setValueAtTime(12, ctx.currentTime);
                    limiter.ratio.setValueAtTime(12, ctx.currentTime);
                    limiter.attack.setValueAtTime(0.003, ctx.currentTime);
                    limiter.release.setValueAtTime(0.15, ctx.currentTime);
                    source.connect(gain);
                    gain.connect(limiter);
                    limiter.connect(ctx.destination);
                } else {
                    source.connect(gain);
                    gain.connect(ctx.destination);
                }
                entry = { ctx, source, gain, limiter };
                audioBoostNodes.set(el, entry);
            }
            resumeAudioBoostContextIfSuspended(el);
            // Perceptual loudness curve: 100% -> 1.0x, 150% -> 1.75x, 200% -> 2.5x protected by limiter
            const t = (clamped - 100) / 100;
            const targetGain = 1 + (t * 1.5);
            if (entry.gain.gain.setTargetAtTime && entry.ctx) {
                entry.gain.gain.setTargetAtTime(targetGain, entry.ctx.currentTime, 0.025);
            } else {
                entry.gain.gain.value = targetGain;
            }
            currentBoostPercent = clamped;
            return true;
        } catch (_e) {
            currentBoostPercent = 100;
            return false;
        }
    }

    function detectPlayerControlsVisible(el) {
        if (!el || el.tagName !== "VIDEO") return true;
        try {
            if (el.paused) return true;
            const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
            const root = (fsEl && fsEl !== document.body && fsEl !== document.documentElement)
                ? fsEl
                : findEnclosingPlayerContainer(el);
            const candidates = [root, el.parentElement, document.querySelector(".html5-video-player, .video-js, .jwplayer, .plyr")];
            for (let i = 0; i < candidates.length; i++) {
                const node = candidates[i];
                if (!node || !node.classList) continue;
                if (
                    node.classList.contains("ytp-autohide") ||
                    node.classList.contains("vjs-user-inactive") ||
                    node.classList.contains("jw-state-idle") ||
                    node.classList.contains("jw-flag-user-inactive") ||
                    node.classList.contains("plyr--hide-controls") ||
                    node.getAttribute("data-controls-visible") === "false"
                ) {
                    return false;
                }
                if (
                    node.classList.contains("vjs-user-active") ||
                    node.classList.contains("jw-state-playing") && !node.classList.contains("jw-flag-user-inactive") && node.classList.contains("jw-user-active")
                ) {
                    return true;
                }
                const ytChrome = node.querySelector && node.querySelector(".ytp-chrome-bottom, .player-controls-content");
                if (ytChrome) {
                    const st = window.getComputedStyle(ytChrome);
                    if (st && (st.display === "none" || st.visibility === "hidden" || parseFloat(st.opacity || "1") < 0.15)) {
                        return false;
                    }
                    if (st && parseFloat(st.opacity || "1") > 0.5) {
                        return true;
                    }
                }
                const shaka = node.querySelector && node.querySelector(".shaka-controls-container");
                if (shaka) {
                    return shaka.getAttribute("shown") === "true";
                }
            }
        } catch (_e) {}
        return (Date.now() - lastInteractedAtMs) < 3500;
    }

    function syncFullscreenHudObserver() {
        const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
        const target = fsEl
            ? (fsEl.querySelector && fsEl.querySelector(".html5-video-player, .video-js, .jwplayer, .plyr") || fsEl)
            : null;
        if (target === fsHudObservedEl) return;
        if (fsHudObserver) {
            try { fsHudObserver.disconnect(); } catch (_e) {}
            fsHudObserver = null;
        }
        fsHudObservedEl = target;
        if (!target || typeof MutationObserver !== "function") return;
        try {
            fsHudObserver = new MutationObserver(() => {
                scheduleMediaReport(30);
            });
            fsHudObserver.observe(target, {
                attributes: true,
                attributeFilter: ["class", "style", "shown", "data-controls-visible"]
            });
        } catch (_e) {}
    }

    const WEB_SUB_CUE_SELECTOR = [
        ".ytp-caption-segment",
        ".ytm-caption-segment",
        ".vjs-text-track-cue > div",
        ".vjs-text-track-cue",
        ".jw-text-track-cue",
        ".jw-text-track-display",
        ".plyr__caption",
        ".plyr__caption span",
        ".shaka-text-container span",
        ".bmpui-ui-subtitle-label",
        ".fp-captions p",
        ".dash-video-player .caption-text",
        ".media-captions span",
        ".art-subtitle",
        ".dplayer-subtitle",
        ".vtt-cue",
        "[data-part='captions']",
        ".captions-text",
        ".subtitles-text",
        "[class*='caption-segment']",
        "[class*='caption-text']",
        "[class*='subtitle-text']",
        "[class*='subtitle-cue']",
        "[class*='caption-cue']"
    ].join(", ");

    const WEB_SUB_CONTAINER_SELECTOR = [
        ".ytp-caption-window-container",
        ".ytp-caption-window-bottom",
        ".ytm-caption-window-container",
        ".ytm-caption-window",
        ".vjs-text-track-display",
        ".jw-captions",
        ".jw-text-track-container",
        ".plyr__captions",
        ".shaka-text-container",
        ".bmpui-ui-subtitle-overlay",
        ".fp-captions",
        ".art-subtitle",
        ".dplayer-subtitle",
        "[class*='captions-display']",
        "[class*='subtitle-overlay']"
    ].join(", ");

    function collectStyleRootTargets() {
        const roots = [];
        const docParent = document.head || document.documentElement;
        if (docParent) roots.push(docParent);
        try {
            const seen = new Set();
            const walk = (node) => {
                if (!node || roots.length >= 48) return;
                const sr = node.shadowRoot;
                if (sr && !seen.has(sr)) {
                    seen.add(sr);
                    roots.push(sr);
                }
                const kids = node.children;
                if (!kids) return;
                for (let i = 0; i < kids.length && roots.length < 48; i++) {
                    walk(kids[i]);
                }
            };
            if (document.documentElement) walk(document.documentElement);
        } catch (_e) {}
        return roots;
    }

    function stopWebSubDomObserver() {
        if (webSubDomTimer) {
            clearTimeout(webSubDomTimer);
            webSubDomTimer = 0;
        }
        if (webSubDomObserver) {
            try { webSubDomObserver.disconnect(); } catch (_e) {}
            webSubDomObserver = null;
        }
    }

    function syncEmptyWebSubCueAttrs(active) {
        const searchRoots = [document];
        try {
            const extra = collectStyleRootTargets();
            for (let i = 0; i < extra.length; i++) {
                if (extra[i] && extra[i] !== document.head && extra[i] !== document.documentElement) {
                    searchRoots.push(extra[i]);
                }
            }
        } catch (_e) {}
        for (let r = 0; r < searchRoots.length; r++) {
            const root = searchRoots[r];
            if (!root || !root.querySelectorAll) continue;
            try {
                const cues = root.querySelectorAll(WEB_SUB_CUE_SELECTOR);
                for (let i = 0; i < cues.length; i++) {
                    const el = cues[i];
                    if (!active) {
                        if (el.hasAttribute("data-uh-empty-cue")) el.removeAttribute("data-uh-empty-cue");
                        continue;
                    }
                    const txt = (el.textContent || "").replace(/[\u200B-\u200D\uFEFF]/g, "").trim();
                    if (!txt && !(el.querySelector && el.querySelector("img, svg"))) {
                        if (el.getAttribute("data-uh-empty-cue") !== "1") el.setAttribute("data-uh-empty-cue", "1");
                    } else if (el.hasAttribute("data-uh-empty-cue")) {
                        el.removeAttribute("data-uh-empty-cue");
                    }
                }
            } catch (_e) {}
        }
    }

    function syncWebSubDomObserver(active) {
        if (!active) {
            stopWebSubDomObserver();
            return;
        }
        if (webSubDomObserver || typeof MutationObserver !== "function") return;
        try {
            const target = document.body || document.documentElement;
            if (!target) return;
            webSubDomObserver = new MutationObserver(() => {
                if (webSubDomTimer || !lastWebSubConfig) return;
                webSubDomTimer = setTimeout(() => {
                    webSubDomTimer = 0;
                    if (lastWebSubConfig) applyWebSubtitleStyle(lastWebSubConfig);
                }, 140);
            });
            webSubDomObserver.observe(target, { childList: true, subtree: true, characterData: true });
        } catch (_e) {}
    }

    function clearAllWebSubtitleOverrides() {
        stopWebSubDomObserver();
        syncEmptyWebSubCueAttrs(false);
        const roots = collectStyleRootTargets();
        for (let i = 0; i < roots.length; i++) {
            try {
                const st = roots[i].querySelector ? roots[i].querySelector("#__uh_web_sub_style") : null;
                if (st) st.remove();
            } catch (_e) {}
        }
        const mainStyle = document.getElementById("__uh_web_sub_style");
        if (mainStyle) mainStyle.remove();
    }

    function hostInCsvList(host, csv) {
        if (!host || !csv) return false;
        const target = normalizeHostLocal(host);
        return String(csv).split(",").some((h) => normalizeHostLocal(h) === target);
    }

    function applyWebSubtitleStyle(cfg) {
        lastWebSubConfig = cfg || null;
        if (!cfg) {
            clearAllWebSubtitleOverrides();
            return;
        }
        const frameHost = normalizeHostLocal(C.currentNormalizedHost());
        const topHost = normalizeHostLocal(cfg.topHost || (C.pageProtectState && C.pageProtectState.topHost) || "");
        const globalOn = cfg.enabled === true;
        const bypassed = hostInCsvList(frameHost, cfg.bypassHosts) || (topHost && hostInCsvList(topHost, cfg.bypassHosts));
        const optedIn = hostInCsvList(frameHost, cfg.optInHosts) || (topHost && hostInCsvList(topHost, cfg.optInHosts));
        const shouldApply = (globalOn && !bypassed) || optedIn;
        if (!shouldApply) {
            clearAllWebSubtitleOverrides();
            return;
        }
        const fontScale = Math.max(70, Math.min(200, Math.round(Number(cfg.fontScale) || 125)));
        const colorKey = String(cfg.textColor || "white").toLowerCase();
        const colorHex = colorKey === "yellow" ? "#FFEA61"
            : colorKey === "cyan" ? "#7DF9FF"
                : colorKey === "green" ? "#98FB98"
                    : "#FFFFFF";
        const bgKey = String(cfg.bgStyle || "shadow").toLowerCase();
        const bottomOffset = Math.max(0, Math.min(35, Math.round(Number(cfg.bottomOffset) || 8)));
        const cueBg = bgKey === "solid"
            ? "rgba(0, 0, 0, 0.92)"
            : bgKey === "pill"
                ? "rgba(0, 0, 0, 0.68)"
                : "transparent";
        const cueShadow = bgKey === "shadow" ? "0 2px 5px rgba(0,0,0,0.95), 1px 1px 2px rgba(0,0,0,0.95)" : "none";
        const bgCss = bgKey === "solid"
            ? "background-color: rgba(0, 0, 0, 0.92) !important; text-shadow: none !important; padding: 2px 6px !important; border-radius: 3px !important;"
            : bgKey === "pill"
                ? "background-color: rgba(0, 0, 0, 0.68) !important; text-shadow: none !important; padding: 2px 8px !important; border-radius: 8px !important;"
                : bgKey === "shadow"
                    ? "background-color: transparent !important; text-shadow: 0 2px 5px rgba(0,0,0,0.95), 1px 1px 2px rgba(0,0,0,0.95) !important;"
                    : "background-color: transparent !important; text-shadow: none !important;";
        const emptyCueCss = [
            "video::cue(:empty),",
            "[data-uh-empty-cue='1'],",
            WEB_SUB_CUE_SELECTOR.split(", ").map((s) => s + ":empty").join(", ") + " {",
            "  background-color: transparent !important;",
            "  padding: 0 !important;",
            "  border: none !important;",
            "  box-shadow: none !important;",
            "  text-shadow: none !important;",
            "}"
        ].join("\n");
        const fontEm = (fontScale / 100).toFixed(2);
        const css = [
            "video::cue {",
            "  color: " + colorHex + " !important;",
            "  font-size: " + fontScale + "% !important;",
            "  background-color: " + cueBg + " !important;",
            "  text-shadow: " + cueShadow + " !important;",
            "}",
            WEB_SUB_CUE_SELECTOR + " {",
            "  color: " + colorHex + " !important;",
            "  font-size: calc(1em * " + fontEm + ") !important;",
            "  " + bgCss,
            "}",
            emptyCueCss,
            WEB_SUB_CONTAINER_SELECTOR + " {",
            "  bottom: " + bottomOffset + "% !important;",
            "}"
        ].join("\n");

        const styleId = "__uh_web_sub_style";
        const roots = collectStyleRootTargets();
        for (let i = 0; i < roots.length; i++) {
            const parent = roots[i];
            try {
                let st = parent.querySelector ? parent.querySelector("#" + styleId) : null;
                if (!st) {
                    st = document.createElement("style");
                    st.id = styleId;
                    parent.appendChild(st);
                }
                if (st.textContent !== css) st.textContent = css;
            } catch (_e) {}
        }
        syncEmptyWebSubCueAttrs(true);
        syncWebSubDomObserver(true);
    }

    try {
        api.runtime.sendMessage({ type: "UH_GET_WEB_SUBTITLE_STYLE" })
            .then((cfg) => { if (cfg) applyWebSubtitleStyle(cfg); })
            .catch(() => {});
    } catch (_e) {}

    function isElementEffectivelyClosed(el) {
        if (!el || !el.isConnected) return true;
        if (el.tagName === "VIDEO") {
            const hasSrc = Boolean(el.currentSrc || el.src || el.srcObject);
            if (!hasSrc && el.readyState === 0 && el.paused) return true;
        }
        return false;
    }

    function stopMediaAliveTimer() {
        if (mediaAliveTimer) {
            clearInterval(mediaAliveTimer);
            mediaAliveTimer = 0;
        }
    }

    function ensureMediaAliveTimer() {
        if (mediaAliveTimer || !activeMediaEl) return;
        mediaAliveTimer = setInterval(() => {
            if (!activeMediaEl) {
                stopMediaAliveTimer();
                return;
            }
            if (isElementEffectivelyClosed(activeMediaEl)) {
                activeMediaEl = null;
                emitInactiveMediaState();
            }
        }, 500);
    }

    function emitInactiveMediaState() {
        const now = Date.now();
        if ((now - lastSentInactiveAt) < 120) return;
        lastSentInactiveAt = now;
        audioOnlyMode = false;
        clearAudioOnlyDomMarkers();
        stopMediaAliveTimer();
        if (mediaProgressInterval) {
            clearInterval(mediaProgressInterval);
            mediaProgressInterval = 0;
        }
        api.runtime.sendMessage({
            type: "UH_MEDIA_STATE",
            active: false,
            frameToken: frameInstanceId,
            isTopFrame: isTopWin,
            pageUrl: window.location.href
        }).catch(() => {});
    }

    // Passive navigation signals only (never monkey-patch history.pushState/replaceState).
    const onPassiveNav = () => {
        setTimeout(() => {
            if (activeMediaEl && isElementEffectivelyClosed(activeMediaEl)) {
                activeMediaEl = null;
                emitInactiveMediaState();
            } else if (activeMediaEl) {
                reportMediaStateNow();
            }
        }, 80);
    };
    window.addEventListener("popstate", onPassiveNav, { passive: true });
    window.addEventListener("hashchange", onPassiveNav, { passive: true });
    window.addEventListener("pagehide", () => {
        activeMediaEl = null;
        emitInactiveMediaState();
    }, { passive: true });

    function reportMediaStateNow() {
        const curHref = String(window.location.href || "").split("#")[0];
        if (curHref && curHref !== lastReportedHref) {
            lastReportedHref = curHref;
            reportedPerfStreams.clear();
            reportedSniffSubs.clear();
            lastMediaSniffAtMs = 0;
            lastBridgeSubState = null;
        }
        const prev = activeMediaEl;
        const el = (activeMediaEl && !isElementEffectivelyClosed(activeMediaEl))
            ? activeMediaEl
            : findPrimaryMediaElement();
        activeMediaEl = el;
        if (!el || isElementEffectivelyClosed(el)) {
            activeMediaEl = null;
            if (prev) emitInactiveMediaState();
            return;
        }
        ensureMediaAliveTimer();
        bindDirectMediaEvents(el);
        const isVideo = el.tagName === "VIDEO";
        if (isVideo && audioOnlyMode) {
            applyAudioOnlyMode(el, true);
        }
        const meta = extractCleanMediaMetadata(el);
        const dur = isFinite(el.duration) && el.duration > 0 ? el.duration : 0;
        const pos = isFinite(el.currentTime) && el.currentTime >= 0 ? el.currentTime : 0;
        const rate = isFinite(el.playbackRate) && el.playbackRate > 0 ? el.playbackRate : 1;
        const isFs = Boolean(document.fullscreenElement || document.webkitFullscreenElement);
        const vRect = isVideo ? readNormalizedVideoRect(el) : null;
        const localVisible = isVideo ? isLocallyVisibleVideoInFrame(el) : false;
        const videoReady = Boolean(
            isVideo &&
            el.isConnected &&
            !el.error &&
            ((el.videoWidth || 0) > 0 || el.readyState >= 1 || !el.paused || localVisible || isFs || pipActive)
        );
        const videoInViewport = Boolean(
            !isVideo || vRect !== null || isFs || pipActive || (!isTopWin && localVisible)
        );
        const isPlaying = !el.paused && !el.ended;
        const isBuffering = Boolean(!el.ended && !el.paused && el.readyState < 3 && !el.error);
        const errMsg = el.error ? ("Playback error (" + (el.error.code || "media") + ")") : "";
        if (isPlaying && !el.error && el.readyState >= 2) {
            startedMediaSet.add(el);
        }
        const hasStarted = startedMediaSet.has(el) || isPlaying;
        api.runtime.sendMessage({
            type: "UH_MEDIA_STATE",
            active: true,
            frameToken: frameInstanceId,
            isTopFrame: isTopWin,
            title: meta.title,
            artist: meta.artist,
            artworkUrl: meta.artworkUrl,
            pageUrl: window.location.href,
            streamUrl: resolvePlayableUrl(el),
            playing: isPlaying,
            buffering: isBuffering,
            error: errMsg,
            hasUserStartedPlayback: hasStarted,
            muted: Boolean(el.muted),
            audioOnly: audioOnlyMode,
            isScrolling: isScrollingNow,
            interactedAtMs: lastInteractedAtMs,
            playbackRate: rate,
            aspectMode: currentAspectMode,
            audioBoostPercent: currentBoostPercent,
            audioBoostSupported: isWebAudioBoostSafe(el),
            hasVideo: isVideo,
            videoReady: videoReady,
            videoInViewport: videoInViewport,
            playerControlsVisible: detectPlayerControlsVisible(el),
            isDocumentFullscreen: isFs,
            videoRect: vRect,
            durationSec: dur,
            positionSec: pos,
            videoWidth: isVideo ? (el.videoWidth || el.clientWidth || 0) : 0,
            videoHeight: isVideo ? (el.videoHeight || el.clientHeight || 0) : 0,
            subtitles: isVideo ? collectTextTracks(el) : [],
            audioTracks: isVideo ? collectAudioTracks(el) : []
        }).catch(() => {});
    }

    function scheduleMediaReport(delayMs) {
        if (mediaReportTimer) return;
        mediaReportTimer = setTimeout(() => {
            mediaReportTimer = null;
            reportMediaStateNow();
        }, typeof delayMs === "number" ? delayMs : 60);
    }

    function scheduleRafRectReport() {
        if (rafRectPending) return;
        rafRectPending = true;
        requestAnimationFrame(() => {
            rafRectPending = false;
            reportMediaStateNow();
        });
    }

    function syncMediaProgressTimer() {
        const playing = Boolean(activeMediaEl && activeMediaEl.isConnected && !activeMediaEl.paused && !activeMediaEl.ended);
        if (playing && !mediaProgressInterval) {
            mediaProgressInterval = setInterval(() => {
                if (!activeMediaEl || !activeMediaEl.isConnected || activeMediaEl.paused || activeMediaEl.ended) {
                    clearInterval(mediaProgressInterval);
                    mediaProgressInterval = 0;
                    return;
                }
                reportMediaStateNow();
            }, 1100);
        } else if (!playing && mediaProgressInterval) {
            clearInterval(mediaProgressInterval);
            mediaProgressInterval = 0;
        }
    }

    const MEDIA_EVENTS_LIST = ["play", "playing", "pause", "ended", "emptied", "abort", "loadedmetadata", "loadeddata", "canplay", "durationchange", "seeked", "ratechange", "volumechange"];

    function onMediaElementEvent(evt, t) {
        if (!t || (t.tagName !== "VIDEO" && t.tagName !== "AUDIO")) return;
        if (evt === "emptied" || evt === "abort") {
            if (t === activeMediaEl && isElementEffectivelyClosed(t)) {
                activeMediaEl = null;
                emitInactiveMediaState();
            }
            return;
        }
        activeMediaEl = t;
        bindDirectMediaEvents(t);
        if (evt === "play" || evt === "playing") {
            if (!t.error) startedMediaSet.add(t);
            audioOnlyUserPaused = false;
            lastInteractedAtMs = Date.now();
            resumeAudioBoostContextIfSuspended(t);
            if (evt === "playing") {
                scanPerformanceMediaStreams(false);
            }
            if (pipActive && t.tagName === "VIDEO" && pipIsolatedVideo !== t) {
                rebindPipVideo(t);
            }
        } else if (evt === "pause" && audioOnlyMode && !t.ended) {
            const now = Date.now();
            const userTriggeredPause = !document.hidden ||
                (now - userOrBridgePausedAtMs) < 1500 ||
                (now - lastPlayControlTapAtMs) < 1500;
            if (userTriggeredPause) {
                audioOnlyUserPaused = true;
            } else if (!audioOnlyUserPaused && (now - audioOnlyBgResumeAtMs) > 450) {
                audioOnlyBgResumeAtMs = now;
                setTimeout(() => {
                    if (audioOnlyMode && !audioOnlyUserPaused && document.hidden && t.isConnected && t.paused && !t.ended) {
                        t.play().catch(() => {});
                    }
                }, 60);
            }
        } else if (evt === "ended") {
            if (audioOnlyMode) {
                audioOnlyUserPaused = false;
            }
        } else if (evt === "loadedmetadata") {
            if (t.tagName === "VIDEO" && currentAspectMode !== "fit") {
                applyAspectMode(t, currentAspectMode);
            }
            scanPerformanceMediaStreams(false);
            if (pipActive && t.tagName === "VIDEO" && pipIsolatedVideo !== t) {
                rebindPipVideo(t);
            }
        }
        syncMediaProgressTimer();
        // Push play/pause state immediately for zero-lag notification sync.
        if (evt === "play" || evt === "playing" || evt === "pause" || evt === "ended") {
            reportMediaStateNow();
        } else if (startedMediaSet.has(t) || t.tagName === "VIDEO") {
            scheduleMediaReport(60);
        }
    }

    function bindDirectMediaEvents(el) {
        if (!el || attachedMediaEvents.has(el)) return;
        attachedMediaEvents.add(el);
        for (let i = 0; i < MEDIA_EVENTS_LIST.length; i++) {
            const evtName = MEDIA_EVENTS_LIST[i];
            try {
                el.addEventListener(evtName, () => onMediaElementEvent(evtName, el), { passive: true });
            } catch (_e) {}
        }
    }

    MEDIA_EVENTS_LIST.forEach((evt) => {
        document.addEventListener(evt, (e) => {
            const t = e && e.target;
            if (t && (t.tagName === "VIDEO" || t.tagName === "AUDIO")) {
                onMediaElementEvent(evt, t);
            }
        }, true);
    });

    document.addEventListener("visibilitychange", () => {
        if (!activeMediaEl || !activeMediaEl.isConnected) return;
        if (document.hidden && audioOnlyMode && !audioOnlyUserPaused && !activeMediaEl.ended) {
            const ensureBgPlaying = () => {
                if (!document.hidden || !audioOnlyMode || audioOnlyUserPaused || !activeMediaEl || !activeMediaEl.isConnected) return;
                if (activeMediaEl.paused && !activeMediaEl.ended) {
                    const now = Date.now();
                    if ((now - audioOnlyBgResumeAtMs) > 400) {
                        audioOnlyBgResumeAtMs = now;
                        activeMediaEl.play().catch(() => {});
                    }
                }
            };
            ensureBgPlaying();
            setTimeout(ensureBgPlaying, 240);
        } else if (!document.hidden) {
            if (audioOnlyMode) applyAudioOnlyMode(activeMediaEl, true);
            scheduleRafRectReport();
        }
    }, true);

    function findVideoNearEventTarget(target) {
        if (!target || target.nodeType !== 1) return null;
        if (target.tagName === "VIDEO") return target;
        let cur = target;
        let hops = 0;
        while (cur && cur !== document.body && cur !== document.documentElement && hops < 8) {
            hops++;
            try {
                if (cur.querySelector) {
                    const v = cur.querySelector("video");
                    if (v && v.isConnected) return v;
                }
                if (cur.shadowRoot && cur.shadowRoot.querySelector) {
                    const sv = cur.shadowRoot.querySelector("video");
                    if (sv && sv.isConnected) return sv;
                }
            } catch (_e) {}
            const parent = cur.parentElement;
            if (parent) {
                cur = parent;
            } else {
                const root = cur.getRootNode ? cur.getRootNode() : null;
                cur = (root && root.host) ? root.host : null;
            }
        }
        return null;
    }

    function isInteractiveWebOverlayAt(target) {
        if (!target || target.nodeType !== 1) return false;
        try {
            if (target.closest(
                "[role='dialog'], [role='menu'], [role='listbox'], [aria-modal='true'], dialog, " +
                ".ytp-popup, .ytp-settings-menu, .ytm-bottom-sheet-container, .ytm-bottom-sheet-layout, " +
                "ytd-engagement-panel-section-list-renderer, .vjs-menu, .jw-settings-menu, " +
                ".plyr__menu__container, .shaka-overflow-menu, .shaka-settings-menu, " +
                "[class*='bottom-sheet'], [class*='settings-menu'], [class*='modal-content']"
            )) {
                return true;
            }
            let cur = target;
            for (let step = 0; cur && cur !== document.body && cur !== document.documentElement && step < 7; step++) {
                const st = window.getComputedStyle(cur);
                if (st) {
                    const oy = st.overflowY;
                    if ((oy === "auto" || oy === "scroll") && (cur.scrollHeight - cur.clientHeight) > 8) {
                        return true;
                    }
                    if (st.position === "fixed" && cur.tagName !== "VIDEO") {
                        const rect = cur.getBoundingClientRect();
                        const vh = window.innerHeight || 0;
                        if (vh > 0 && rect.height > 40 && rect.height < vh * 0.94) {
                            return true;
                        }
                    }
                }
                cur = cur.parentElement;
            }
        } catch (_e) {}
        return false;
    }

    function reportWebOverlayTouch(active) {
        if (lastOverlayTouchSent === active) return;
        lastOverlayTouchSent = active;
        try {
            api.runtime.sendMessage({
                type: "UH_WEB_OVERLAY_TOUCH",
                active: Boolean(active)
            }).catch(() => {});
        } catch (_e) {}
    }

    document.addEventListener("pointerdown", (e) => {
        const fsActive = Boolean(document.fullscreenElement || document.webkitFullscreenElement);
        if (fsActive) {
            reportWebOverlayTouch(isInteractiveWebOverlayAt(e && e.target));
        } else if (lastOverlayTouchSent) {
            reportWebOverlayTouch(false);
        }
        const v = findVideoNearEventTarget(e && e.target);
        if (v) {
            if (e && e.target && e.target !== v) {
                lastPlayControlTapAtMs = Date.now();
            }
            activeMediaEl = v;
            isScrollingNow = false;
            lastInteractedAtMs = Date.now();
            resumeAudioBoostContextIfSuspended(v);
            scheduleRafRectReport();
        }
    }, { passive: true, capture: true });

    ["pointerup", "pointercancel"].forEach((evt) => {
        document.addEventListener(evt, () => {
            if (lastOverlayTouchSent) reportWebOverlayTouch(false);
        }, { passive: true, capture: true });
    });

    function onViewportScroll() {
        if (knownChildRectWindows.size > 0) {
            pushTopBoxesToChildren();
        }
        if (!activeMediaEl || !activeMediaEl.isConnected || activeMediaEl.tagName !== "VIDEO") return;
        if (audioOnlyMode) {
            isScrollingNow = false;
            scheduleRafRectReport();
            return;
        }
        if (!isScrollingNow) {
            isScrollingNow = true;
            reportMediaStateNow();
        }
        if (scrollSettleTimer) clearTimeout(scrollSettleTimer);
        scrollSettleTimer = setTimeout(() => {
            scrollSettleTimer = null;
            isScrollingNow = false;
            scheduleRafRectReport();
        }, 220);
    }

    window.addEventListener("scroll", onViewportScroll, { passive: true, capture: true });
    window.addEventListener("resize", () => {
        if (knownChildRectWindows.size > 0) {
            pushTopBoxesToChildren();
        }
        if (activeMediaEl && activeMediaEl.isConnected && activeMediaEl.tagName === "VIDEO") {
            if (currentAspectMode !== "fit" && !pipActive) {
                applyAspectMode(activeMediaEl, currentAspectMode);
            }
            scheduleRafRectReport();
        }
    }, { passive: true });

    document.addEventListener("fullscreenchange", () => {
        const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
        if (!fsEl && activeMediaEl && activeMediaEl.tagName === "VIDEO") {
            // Re-apply aspect cleanly for inline layout (avoid stale fullscreen sizing).
            applyAspectMode(activeMediaEl, currentAspectMode);
        }
        syncFullscreenHudObserver();
        if (lastWebSubConfig) applyWebSubtitleStyle(lastWebSubConfig);
        scheduleRafRectReport();
    }, true);

    function normalizeCanonicalAspect(mode) {
        const m = String(mode || "").toLowerCase();
        if (m === "fill" || m === "cover") return "fill";
        return "fit";
    }

    const origCueTimes = typeof WeakMap === "function" ? new WeakMap() : null;
    let currentSubtitleDelayMs = 0;

    function applySubtitleDelayToVideo(el, delayMs) {
        const clamped = Math.max(-5000, Math.min(5000, Math.round(Number(delayMs) || 0)));
        currentSubtitleDelayMs = clamped;
        if (!el || !el.textTracks || !origCueTimes) return;
        const shiftSec = clamped / 1000.0;
        for (let i = 0; i < el.textTracks.length; i++) {
            const track = el.textTracks[i];
            if (!track || !track.cues) continue;
            for (let j = 0; j < track.cues.length; j++) {
                const cue = track.cues[j];
                if (!cue) continue;
                try {
                    let orig = origCueTimes.get(cue);
                    if (!orig) {
                        orig = { start: cue.startTime, end: cue.endTime };
                        origCueTimes.set(cue, orig);
                    }
                    const nextStart = Math.max(0, orig.start + shiftSec);
                    const dur = Math.max(0.1, orig.end - orig.start);
                    cue.startTime = nextStart;
                    cue.endTime = nextStart + dur;
                } catch (_e) {}
            }
        }
    }

    function restoreParentOverflow(el) {
        if (!el) return;
        let cur = el.parentElement;
        for (let i = 0; i < 3 && cur && cur !== document.body && cur !== document.documentElement; i++) {
            const saved = savedParentOverflow.get(cur);
            if (saved) {
                try {
                    if (saved.overflow) cur.style.overflow = saved.overflow;
                    else cur.style.removeProperty("overflow");
                } catch (_e) {}
                savedParentOverflow.delete(cur);
            }
            cur = cur.parentElement;
        }
    }

    function clearAspectTransform(el) {
        if (!el) return;
        try {
            el.removeAttribute("data-uh-aspect");
            el.style.removeProperty("object-fit");
            el.style.removeProperty("object-position");
            el.style.removeProperty("transform");
            el.style.removeProperty("transform-origin");
            restoreParentOverflow(el);
        } catch (_e) {}
    }

    // Hybrid Fit/Fill: uses object-fit on full-size <video> elements, plus centered transform scale
    // (bounded by parent overflow:hidden) on fixed-pixel-box players like YouTube so Fill actually fills.
    function applyAspectMode(el, mode) {
        const canonical = normalizeCanonicalAspect(mode);
        currentAspectMode = canonical;
        if (!el || el.tagName !== "VIDEO") return;
        try {
            if (canonical === "fit" || pipActive) {
                clearAspectTransform(el);
                return;
            }
            el.setAttribute("data-uh-aspect", "fill");
            el.style.setProperty("object-fit", "cover", "important");
            el.style.setProperty("object-position", "center center", "important");

            const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
            const container = (fsEl && fsEl !== document.body && fsEl !== document.documentElement && fsEl.contains && fsEl.contains(el))
                ? fsEl
                : findEnclosingPlayerContainer(el);
            const clipTarget = (container && container !== el) ? container : el.parentElement;
            const vr = el.getBoundingClientRect();
            const cr = clipTarget ? clipTarget.getBoundingClientRect() : null;
            const isFixedPixelBox = cr && vr && vr.width > 40 && vr.height > 40 && (
                vr.width < cr.width * 0.96 || vr.height < cr.height * 0.96
            );

            if (isFixedPixelBox && clipTarget) {
                const scaleX = cr.width / vr.width;
                const scaleY = cr.height / vr.height;
                const neededScale = Math.max(scaleX, scaleY);
                if (isFinite(neededScale) && neededScale > 1.015) {
                    const safeScale = Math.min(2.6, neededScale);
                    if (!savedParentOverflow.has(clipTarget)) {
                        savedParentOverflow.set(clipTarget, { overflow: clipTarget.style.overflow || "" });
                    }
                    clipTarget.style.setProperty("overflow", "hidden", "important");
                    el.style.setProperty("transform-origin", "center center", "important");
                    el.style.setProperty("transform", "scale(" + safeScale.toFixed(4) + ")", "important");
                    return;
                }
            }
            el.style.removeProperty("transform");
            el.style.removeProperty("transform-origin");
            restoreParentOverflow(el);
        } catch (_e) {}
    }

    function resolveAudioHideContainer(videoEl) {
        if (!videoEl || !videoEl.parentElement) return videoEl;
        try {
            const known = videoEl.closest && videoEl.closest("#player-container-id, ytm-player, #movie_player, .html5-video-player, .video-js, .jwplayer, .plyr");
            if (known && known !== document.body && known !== document.documentElement) {
                const kr = known.getBoundingClientRect();
                const vr = videoEl.getBoundingClientRect();
                if (kr && vr && kr.height <= vr.height * 1.45 + 110 && kr.width <= vr.width * 1.35 + 60) {
                    return known;
                }
            }
        } catch (_e) {}
        return findEnclosingPlayerContainer(videoEl);
    }

    function clearAudioOnlyDomMarkers() {
        try {
            const marked = document.querySelectorAll("[data-uh-audio-container]");
            for (let i = 0; i < marked.length; i++) {
                marked[i].removeAttribute("data-uh-audio-container");
            }
            const hiddenVideos = document.querySelectorAll("[data-uh-audio-only='1']");
            for (let i = 0; i < hiddenVideos.length; i++) {
                const hv = hiddenVideos[i];
                hv.removeAttribute("data-uh-audio-only");
                hv.style.removeProperty("visibility");
                hv.style.removeProperty("opacity");
            }
            const cssEl = document.getElementById("__uh_audio_only_css");
            if (cssEl) cssEl.remove();
        } catch (_e) {}
        audioOnlyContainerEl = null;
        audioOnlyUserPaused = false;
    }

    function applyAudioOnlyMode(el, enable) {
        audioOnlyMode = Boolean(enable);
        if (!el || el.tagName !== "VIDEO") {
            if (!audioOnlyMode) clearAudioOnlyDomMarkers();
            return;
        }
        if (audioOnlyMode && !el.paused) {
            audioOnlyUserPaused = false;
        }
        const yt = getYtPlayer(el);
        try {
            if (audioOnlyMode) {
                // Hide the entire player container UI/controls cleanly while keeping bounds measurable & audio live.
                el.setAttribute("data-uh-audio-only", "1");
                el.style.setProperty("visibility", "hidden", "important");
                el.style.setProperty("opacity", "0", "important");
                const container = resolveAudioHideContainer(el);
                if (audioOnlyContainerEl && audioOnlyContainerEl !== container) {
                    try { audioOnlyContainerEl.removeAttribute("data-uh-audio-container"); } catch (_e) {}
                }
                if (container && container !== document.body && container !== document.documentElement) {
                    audioOnlyContainerEl = container;
                    if (container.getAttribute("data-uh-audio-container") !== "1") {
                        container.setAttribute("data-uh-audio-container", "1");
                    }
                    let cssEl = document.getElementById("__uh_audio_only_css");
                    if (!cssEl) {
                        cssEl = document.createElement("style");
                        cssEl.id = "__uh_audio_only_css";
                        cssEl.textContent = [
                            "[data-uh-audio-container='1'] { background: #0A0B0E !important; background-color: #0A0B0E !important; overflow: hidden !important; pointer-events: none !important; }",
                            "[data-uh-audio-container='1'] *, [data-uh-audio-container='1']::before, [data-uh-audio-container='1']::after { opacity: 0 !important; visibility: hidden !important; pointer-events: none !important; }"
                        ].join("\n");
                        (document.head || document.documentElement).appendChild(cssEl);
                    }
                }
                if (yt && typeof yt.setPlaybackQualityRange === "function") {
                    try {
                        if (savedYtQuality === null && typeof yt.getPlaybackQuality === "function") {
                            savedYtQuality = yt.getPlaybackQuality() || "auto";
                        }
                        const levels = typeof yt.getAvailableQualityLevels === "function" ? yt.getAvailableQualityLevels() : null;
                        const lowest = (Array.isArray(levels) && levels.length > 0)
                            ? (levels.find((q) => q === "tiny") || levels[levels.length - 1] || "tiny")
                            : "tiny";
                        yt.setPlaybackQualityRange(lowest, lowest);
                    } catch (_e) {}
                }
                if (el.paused) {
                    el.play().catch(() => {});
                }
            } else {
                el.removeAttribute("data-uh-audio-only");
                el.style.removeProperty("visibility");
                el.style.removeProperty("opacity");
                clearAudioOnlyDomMarkers();
                if (yt && typeof yt.setPlaybackQualityRange === "function" && savedYtQuality !== null) {
                    try {
                        const restoreQ = savedYtQuality || "auto";
                        yt.setPlaybackQualityRange(restoreQ, restoreQ);
                    } catch (_e) {}
                    savedYtQuality = null;
                }
            }
        } catch (_e) {}
    }

    function findEnclosingPlayerContainer(videoEl) {
        if (!videoEl || !videoEl.parentElement) return videoEl;
        let vr;
        try { vr = videoEl.getBoundingClientRect(); } catch (_e) { return videoEl; }
        const vW = Math.max(1, vr.width);
        const vH = Math.max(1, vr.height);
        let best = videoEl;
        let cur = videoEl.parentElement;
        let depth = 0;
        while (cur && cur !== document.body && cur !== document.documentElement && depth < 7) {
            depth++;
            try {
                const r = cur.getBoundingClientRect();
                const fitsPlayerSize = r.width <= vW * 1.35 + 40 && r.height <= vH * 1.45 + 90;
                if (!fitsPlayerSize) break;
                const hasControls = Boolean(cur.querySelector("button, [role='button'], input[type='range']"));
                if (hasControls) best = cur;
            } catch (_e) {
                break;
            }
            cur = cur.parentElement;
        }
        return best;
    }

    function isElementVisibleClickable(el) {
        if (!el || typeof el.click !== "function") return false;
        try {
            const rect = el.getBoundingClientRect();
            if (!rect || rect.width < 4 || rect.height < 4) return false;
            const st = window.getComputedStyle(el);
            if (!st) return false;
            if (st.display === "none" || st.visibility === "hidden" || parseFloat(st.opacity || "1") < 0.05) {
                return false;
            }
            return true;
        } catch (_e) {
            return false;
        }
    }

    function findSiteFullscreenButton(container) {
        const selectors = [
            "button.fullscreen-icon",
            ".fullscreen-icon",
            ".ytp-fullscreen-button",
            ".vjs-fullscreen-control",
            ".plyr__control[data-plyr='fullscreen']",
            ".jw-icon-fullscreen",
            "button[aria-label*='full screen' i]",
            "button[aria-label*='fullscreen' i]",
            "button[title*='full screen' i]",
            "button[title*='fullscreen' i]",
            "[data-testid*='fullscreen' i]",
            "[role='button'][aria-label*='full' i]"
        ];
        const scopes = container && container !== document ? [container, document] : [document];
        for (let s = 0; s < scopes.length; s++) {
            const root = scopes[s];
            for (let i = 0; i < selectors.length; i++) {
                try {
                    const btn = root.querySelector(selectors[i]);
                    if (isElementVisibleClickable(btn)) return btn;
                } catch (_e) {}
            }
        }
        return null;
    }

    function triggerSiteAwareFullscreen(el) {
        if (document.fullscreenElement || document.webkitFullscreenElement) {
            if (document.exitFullscreen) document.exitFullscreen().catch(() => {});
            else if (document.webkitExitFullscreen) document.webkitExitFullscreen();
            return;
        }
        if (!el || el.tagName !== "VIDEO") return;
        const playerContainer = findEnclosingPlayerContainer(el);

        // First try an already-visible site native fullscreen button synchronously so site controls stay intact.
        const fsBtn = findSiteFullscreenButton(playerContainer);
        if (fsBtn) {
            try {
                fsBtn.click();
                if (document.fullscreenElement || document.webkitFullscreenElement) return;
            } catch (_e) {}
        }

        // Otherwise invoke native fullscreen synchronously inside the same dispatch (no timeout dropping activation).
        const target = playerContainer && playerContainer !== document.body ? playerContainer : el;
        const fallbackVideo = () => {
            if (el.requestFullscreen) el.requestFullscreen().catch(() => {});
            else if (el.webkitEnterFullscreen) {
                try { el.webkitEnterFullscreen(); } catch (_e) {}
            }
        };
        if (target.requestFullscreen) {
            target.requestFullscreen().catch(() => {
                if (target !== el) fallbackVideo();
            });
        } else {
            fallbackVideo();
        }
    }

    function handleMediaControlAction(msg) {
        const el = (activeMediaEl && activeMediaEl.isConnected) ? activeMediaEl : findPrimaryMediaElement();
        if (!el) return;
        try {
            switch (msg.command) {
                case "PLAY":
                    audioOnlyUserPaused = false;
                    el.play().catch(() => {});
                    break;
                case "PAUSE":
                    userOrBridgePausedAtMs = Date.now();
                    audioOnlyUserPaused = true;
                    el.pause();
                    break;
                case "TOGGLE_PLAY_PAUSE":
                    if (el.paused) {
                        audioOnlyUserPaused = false;
                        el.play().catch(() => {});
                    } else {
                        userOrBridgePausedAtMs = Date.now();
                        audioOnlyUserPaused = true;
                        el.pause();
                    }
                    break;
                case "TOGGLE_MUTE":
                    el.muted = !el.muted;
                    break;
                case "TOGGLE_AUDIO_ONLY":
                    audioOnlyUserPaused = false;
                    applyAudioOnlyMode(el, !audioOnlyMode);
                    break;
                case "EXIT_AUDIO_ONLY":
                    audioOnlyUserPaused = false;
                    applyAudioOnlyMode(el, false);
                    break;
                case "SET_RATE": {
                    const r = Number(msg.rate);
                    if (isFinite(r) && r >= 0.25 && r <= 4.0) {
                        el.playbackRate = r;
                    }
                    break;
                }
                case "SET_ASPECT":
                    applyAspectMode(el, String(msg.aspectMode || "fit"));
                    break;
                case "SET_AUDIO_BOOST":
                    applyWebAudioBoost(el, Number(msg.boostPercent));
                    break;
                case "SELECT_SUBTITLE": {
                    const idx = Number(msg.trackIndex);
                    const targetIdx = (isFinite(idx) && idx >= 0) ? idx : -1;
                    pendingSubSelection = { index: targetIdx, atMs: Date.now() };
                    let handled = false;
                    // Ask page-world subtitle bridge first when page player API is active.
                    if (lastBridgeSubState && lastBridgeSubState.source && lastBridgeSubState.source !== "none") {
                        try {
                            window.postMessage({ type: "UH_SUB_BRIDGE_SELECT", trackIndex: targetIdx }, "*");
                            handled = true;
                        } catch (_e) {}
                    }
                    if (!handled && lastCaptionSource === "yt" && lastYtTrackList.length > 0) {
                        const yt = getYtPlayer(el);
                        if (yt && typeof yt.setOption === "function") {
                            try {
                                if (typeof yt.loadModule === "function") yt.loadModule("captions");
                                if (targetIdx < 0) {
                                    yt.setOption("captions", "track", {});
                                } else {
                                    const chosen = lastYtTrackList[targetIdx];
                                    if (chosen) yt.setOption("captions", "track", chosen);
                                }
                                handled = true;
                            } catch (_e) {}
                        }
                    } else if (!handled && lastCaptionSource === "vjs" && lastVjsTracks.length > 0) {
                        try {
                            for (let i = 0; i < lastVjsTracks.length; i++) {
                                lastVjsTracks[i].mode = (targetIdx >= 0 && i === targetIdx) ? "showing" : "disabled";
                            }
                            handled = true;
                        } catch (_e) {}
                    } else if (!handled && lastCaptionSource === "jw" && lastJwInstance) {
                        try {
                            lastJwInstance.setCurrentCaptions(targetIdx < 0 ? 0 : targetIdx);
                            handled = true;
                        } catch (_e) {}
                    }
                    if (!handled && el.textTracks && el.textTracks.length > 0) {
                        for (let i = 0; i < el.textTracks.length; i++) {
                            const t = el.textTracks[i];
                            if (!t) continue;
                            const k = String(t.kind || "").toLowerCase();
                            if (k === "metadata" || k === "chapters") continue;
                            t.mode = (targetIdx >= 0 && i === targetIdx) ? "showing" : "disabled";
                            handled = true;
                        }
                        if (currentSubtitleDelayMs !== 0) {
                            applySubtitleDelayToVideo(el, currentSubtitleDelayMs);
                        }
                    }
                    if (!handled) {
                        try {
                            if (typeof C.ensureInjectScript === "function") {
                                C.ensureInjectScript().then(() => {
                                    try { window.postMessage({ type: "UH_SUB_BRIDGE_SELECT", trackIndex: targetIdx }, "*"); } catch (_e) {}
                                }).catch(() => {});
                            }
                        } catch (_e) {}
                        const ccBtn = document.querySelector(
                            ".ytp-subtitles-button, .ytm-caption-button, .vjs-subs-caps-button, .jw-icon-cc, .plyr__control[data-plyr='captions'], button[aria-label*='Captions' i], button[aria-label*='Subtitles' i], button[data-title-no-tooltip*='Captions' i]"
                        );
                        if (ccBtn && typeof ccBtn.click === "function") {
                            try {
                                const pressed = ccBtn.getAttribute("aria-pressed");
                                const wantOn = targetIdx >= 0;
                                if ((wantOn && pressed === "false") || (!wantOn && pressed === "true") || pressed === null) {
                                    ccBtn.click();
                                }
                            } catch (_e) {}
                        }
                    }
                    setTimeout(() => { requestPageSubBridgeList(true); reportMediaStateNow(); }, 180);
                    setTimeout(() => { requestPageSubBridgeList(true); reportMediaStateNow(); }, 550);
                    break;
                }
                case "SET_SUBTITLE_DELAY":
                    applySubtitleDelayToVideo(el, Number(msg.delayMs));
                    break;
                case "SELECT_AUDIO": {
                    const idx = Number(msg.trackIndex);
                    if (el.audioTracks) {
                        for (let i = 0; i < el.audioTracks.length; i++) {
                            if (el.audioTracks[i]) {
                                el.audioTracks[i].enabled = (i === idx);
                            }
                        }
                    }
                    break;
                }
                case "SEEK_RELATIVE": {
                    const delta = Number(msg.deltaSec) || 0;
                    const dur = isFinite(el.duration) ? el.duration : (el.currentTime + Math.abs(delta));
                    el.currentTime = Math.max(0, Math.min(dur, (el.currentTime || 0) + delta));
                    break;
                }
                case "SEEK_TO": {
                    const target = Number(msg.positionSec);
                    if (isFinite(target) && target >= 0) {
                        el.currentTime = target;
                    }
                    break;
                }
                case "NEXT": {
                    const nextBtn = document.querySelector(".ytp-next-button, button[aria-label*='Next' i], a[aria-label*='Next' i]");
                    if (nextBtn) nextBtn.click();
                    else if (isFinite(el.duration)) el.currentTime = Math.min(el.duration, el.currentTime + 30);
                    break;
                }
                case "PREV": {
                    if (el.currentTime > 4) {
                        el.currentTime = 0;
                    } else {
                        const prevBtn = document.querySelector(".ytp-prev-button, button[aria-label*='Previous' i]");
                        if (prevBtn) prevBtn.click();
                        else el.currentTime = 0;
                    }
                    break;
                }
                case "TOGGLE_FULLSCREEN":
                    triggerSiteAwareFullscreen(el);
                    break;
                case "EXIT_FULLSCREEN_AND_PAUSE":
                    userOrBridgePausedAtMs = Date.now();
                    try { el.pause(); } catch (_e) {}
                    try {
                        if (document.fullscreenElement && document.exitFullscreen) {
                            document.exitFullscreen().catch(() => {});
                        }
                    } catch (_e) {}
                    break;
                case "REQUEST_MEDIA_SNAPSHOT":
                    scanPerformanceMediaStreams(true);
                    reportMediaStateNow();
                    return;
            }
            reportMediaStateNow();
        } catch (_e) {}
    }

    let pipHiddenSiblings = [];

    function clearPipAncestorClasses() {
        for (let i = 0; i < pipSavedAncestors.length; i++) {
            try { pipSavedAncestors[i].classList.remove("__uh_pip_ancestor"); } catch (_e) {}
        }
        pipSavedAncestors = [];
        for (let i = 0; i < pipHiddenSiblings.length; i++) {
            try { pipHiddenSiblings[i].classList.remove("__uh_pip_hidden"); } catch (_e) {}
        }
        pipHiddenSiblings = [];
    }

    function attachPipClassesToVideo(video) {
        if (!video || video.tagName !== "VIDEO" || !video.isConnected) return;
        if (pipIsolatedVideo && pipIsolatedVideo !== video) {
            try { pipIsolatedVideo.classList.remove("__uh_pip_video_only"); } catch (_e) {}
        }
        clearPipAncestorClasses();
        pipIsolatedVideo = video;
        activeMediaEl = video;

        let pathChild = video;
        let cur = video.parentElement || (video.getRootNode && video.getRootNode().host) || null;
        let guard = 0;
        while (cur && cur !== document.documentElement && guard < 40) {
            guard++;
            if (cur.classList) {
                cur.classList.add("__uh_pip_ancestor");
                pipSavedAncestors.push(cur);
            }
            // Hide non-video DOM siblings cleanly so page headers/buttons never bleed into PiP.
            const kids = cur.children;
            if (kids && kids.length > 1) {
                for (let i = 0; i < kids.length; i++) {
                    const sib = kids[i];
                    if (sib && sib !== pathChild && sib.classList && sib.tagName !== "STYLE" && sib.tagName !== "SCRIPT") {
                        sib.classList.add("__uh_pip_hidden");
                        pipHiddenSiblings.push(sib);
                    }
                }
            }
            pathChild = cur;
            cur = cur.parentElement || (cur.getRootNode && cur.getRootNode().host) || null;
        }
        video.classList.add("__uh_pip_video_only");
    }

    function rebindPipVideo(candidate) {
        if (!pipActive) return;
        const nextVideo = (candidate && candidate.isConnected && candidate.tagName === "VIDEO")
            ? candidate
            : findPrimaryMediaElement();
        if (nextVideo && nextVideo.tagName === "VIDEO" && nextVideo.isConnected) {
            attachPipClassesToVideo(nextVideo);
            reportMediaStateNow();
        }
    }

    function startPipRebindWatcher() {
        stopPipRebindWatcher();
        try {
            if (typeof MutationObserver === "function" && document.body) {
                pipRebindObserver = new MutationObserver(() => {
                    if (!pipActive) return;
                    if (!pipIsolatedVideo || !pipIsolatedVideo.isConnected || pipIsolatedVideo.error) {
                        if (!pipRebindTimer) {
                            pipRebindTimer = setTimeout(() => {
                                pipRebindTimer = 0;
                                rebindPipVideo(null);
                            }, 180);
                        }
                    }
                });
                pipRebindObserver.observe(document.body, { childList: true, subtree: true });
            }
        } catch (_e) {}
    }

    function stopPipRebindWatcher() {
        if (pipRebindTimer) {
            clearTimeout(pipRebindTimer);
            pipRebindTimer = 0;
        }
        if (pipRebindObserver) {
            try { pipRebindObserver.disconnect(); } catch (_e) {}
            pipRebindObserver = null;
        }
    }

    // Non-destructive, video-only PiP isolation: never overwrites inline player styles on exit
    // (preventing YouTube responsive layout shifts / white vertical bars) and auto-rebinds if
    // the page reloads or replaces <video> during a long pause.
    function setPipVideoIsolation(enable) {
        const styleId = "__uh_pip_isolation_style";
        if (enable) {
            const video = (activeMediaEl && activeMediaEl.isConnected && activeMediaEl.tagName === "VIDEO")
                ? activeMediaEl
                : findPrimaryMediaElement();
            if (!video || video.tagName !== "VIDEO" || !video.isConnected) return;
            if (pipActive && pipIsolatedVideo === video && document.documentElement.classList.contains("__uh_pip_active")) {
                return;
            }
            pipActive = true;

            let styleEl = document.getElementById(styleId);
            if (!styleEl) {
                styleEl = document.createElement("style");
                styleEl.id = styleId;
                styleEl.textContent = [
                    "html.__uh_pip_active, html.__uh_pip_active body { margin: 0 !important; padding: 0 !important; overflow: hidden !important; width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; background: #000000 !important; }",
                    "html.__uh_pip_active .__uh_pip_hidden { display: none !important; visibility: hidden !important; opacity: 0 !important; pointer-events: none !important; }",
                    "html.__uh_pip_active .__uh_pip_ancestor { transform: none !important; filter: none !important; backdrop-filter: none !important; perspective: none !important; clip-path: none !important; contain: none !important; will-change: auto !important; background: #000000 !important; z-index: 2147483646 !important; }",
                    ".__uh_pip_video_only { position: fixed !important; inset: 0 !important; top: 0 !important; left: 0 !important; right: 0 !important; bottom: 0 !important; width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; object-fit: contain !important; background: #000000 !important; margin: 0 !important; padding: 0 !important; transform: none !important; visibility: visible !important; opacity: 1 !important; z-index: 2147483647 !important; }"
                ].join("\n");
                (document.head || document.documentElement).appendChild(styleEl);
            }

            document.documentElement.classList.add("__uh_pip_active");
            clearAspectTransform(video);
            attachPipClassesToVideo(video);
            startPipRebindWatcher();
            requestAnimationFrame(() => {
                try { window.dispatchEvent(new Event("resize")); } catch (_e) {}
                api.runtime.sendMessage({ type: "UH_PIP_ISOLATED", enabled: true }).catch(() => {});
            });
        } else {
            pipActive = false;
            stopPipRebindWatcher();
            if (!pipIsolatedVideo && !document.documentElement.classList.contains("__uh_pip_active")) {
                return;
            }
            document.documentElement.classList.remove("__uh_pip_active");
            const styleEl = document.getElementById(styleId);
            if (styleEl) styleEl.remove();

            clearPipAncestorClasses();

            const video = pipIsolatedVideo;
            if (video) {
                try { video.classList.remove("__uh_pip_video_only"); } catch (_e) {}
                if (audioOnlyMode) applyAudioOnlyMode(video, true);
                applyAspectMode(video, currentAspectMode);
            }
            pipIsolatedVideo = null;
            // Prompt responsive video players (e.g. YouTube) to recalculate exact inline geometry cleanly.
            requestAnimationFrame(() => {
                try { window.dispatchEvent(new Event("resize")); } catch (_e) {}
                setTimeout(() => {
                    try { window.dispatchEvent(new Event("resize")); } catch (_e) {}
                    scheduleRafRectReport();
                }, 140);
            });
        }
    }

    function scanAndBindInitialMedia() {
        const vids = collectMediaElementsFast("video");
        for (let i = 0; i < vids.length; i++) bindDirectMediaEvents(vids[i]);
        const auds = collectMediaElementsFast("audio");
        for (let i = 0; i < auds.length; i++) bindDirectMediaEvents(auds[i]);
        if (vids.length > 0 || auds.length > 0) {
            scheduleMediaReport(50);
        }
    }

    try {
        scanAndBindInitialMedia();
        setTimeout(() => {
            scanAndBindInitialMedia();
        }, 700);
        if (typeof MutationObserver === "function" && (document.body || document.documentElement)) {
            let domScanTimer = 0;
            const hasPotentialMediaInNodes = (nodeList) => {
                if (!nodeList || nodeList.length === 0) return false;
                for (let i = 0; i < nodeList.length; i++) {
                    const n = nodeList[i];
                    if (!n || n.nodeType !== 1) continue;
                    const t = n.tagName;
                    if (t === "VIDEO" || t === "AUDIO" || t === "SOURCE" || t === "TRACK") return true;
                    if (n.querySelector && (n.querySelector("video, audio") || n.shadowRoot)) return true;
                }
                return false;
            };
            const mediaDiscoveryObserver = new MutationObserver((mutations) => {
                let needsScan = !activeMediaEl || !activeMediaEl.isConnected;
                if (!needsScan && mutations) {
                    for (let i = 0; i < mutations.length; i++) {
                        if (hasPotentialMediaInNodes(mutations[i].addedNodes)) {
                            needsScan = true;
                            break;
                        }
                    }
                }
                if (!needsScan || domScanTimer) return;
                domScanTimer = setTimeout(() => {
                    domScanTimer = 0;
                    scanAndBindInitialMedia();
                }, 160);
            });
            mediaDiscoveryObserver.observe(document.body || document.documentElement, {
                childList: true,
                subtree: true
            });
        }
    } catch (_e) {}

    C.handleMediaControlAction = handleMediaControlAction;
    C.setPipVideoIsolation = setPipVideoIsolation;
    C.applyWebSubtitleStyle = applyWebSubtitleStyle;
})(globalThis.__uhCs = globalThis.__uhCs || {});
