// -----------------------------------------------------------------------------
// UH Bridge Content Module 3: Rich Media Metadata, Smooth Scroll/Interaction
// Tracking, Site-Aware Fullscreen, Stream-Only Resource Sniffing & Safe PiP
// -----------------------------------------------------------------------------
(function (C) {
    const api = C.api;

    let activeMediaEl = null;
    let pipIsolatedVideo = null;
    let pipSavedAncestors = [];
    let pipSavedStyle = null;
    let currentAspectMode = "fit"; // canonical: "fit" | "fill" | "stretch"
    let audioOnlyMode = false;
    let isScrollingNow = false;
    let lastInteractedAtMs = 0;
    let mediaReportTimer = null;
    let scrollSettleTimer = null;
    let rafRectPending = false;
    let mediaProgressInterval = 0;
    const reportedPerfStreams = new Set();

    function collectMediaElementsDeep(root, tagName, out) {
        if (!root || out.length >= 24) return;
        try {
            const list = root.querySelectorAll(tagName);
            for (let i = 0; i < list.length && out.length < 24; i++) {
                out.push(list[i]);
            }
            const all = root.querySelectorAll("*");
            const maxScan = Math.min(all.length, 600);
            for (let i = 0; i < maxScan && out.length < 24; i++) {
                const sr = all[i].shadowRoot;
                if (sr) collectMediaElementsDeep(sr, tagName, out);
            }
        } catch (_e) {}
    }

    function findPrimaryMediaElement() {
        const videos = [];
        collectMediaElementsDeep(document, "video", videos);
        let best = null;
        let bestScore = -1;
        for (let i = 0; i < videos.length; i++) {
            const v = videos[i];
            const rect = v.getBoundingClientRect();
            const area = Math.max(0, rect.width) * Math.max(0, rect.height);
            const isFsEl = document.fullscreenElement === v || (document.fullscreenElement && document.fullscreenElement.contains(v));
            const playingBonus = (!v.paused && !v.ended && v.readyState >= 2) ? 10000000 : 0;
            const fsBonus = isFsEl ? 20000000 : 0;
            const score = fsBonus + playingBonus + area + ((v.videoWidth || 0) * (v.videoHeight || 0));
            if (score > bestScore && (v.readyState >= 1 || !v.paused || area > 10000 || isFsEl)) {
                bestScore = score;
                best = v;
            }
        }
        if (best) return best;
        const audios = [];
        collectMediaElementsDeep(document, "audio", audios);
        for (let i = 0; i < audios.length; i++) {
            if (!audios[i].paused && !audios[i].ended) return audios[i];
        }
        return audios[0] || null;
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

    // Bounded resource scan for stream-only / MSE / blob sites whose manifest URLs
    // were fetched via JS before or outside standard <video src> tags.
    function scanPerformanceMediaStreams() {
        try {
            if (!window.performance || typeof window.performance.getEntriesByType !== "function") return;
            const entries = window.performance.getEntriesByType("resource");
            if (!entries || !entries.length) return;
            const start = Math.max(0, entries.length - 120);
            for (let i = entries.length - 1; i >= start; i--) {
                const name = String((entries[i] && entries[i].name) || "").trim();
                if (!name || !/^https?:\/\//i.test(name)) continue;
                if (reportedPerfStreams.has(name)) continue;
                const low = name.toLowerCase();
                let kind = "";
                if (/\.m3u8(\?|#|$)/i.test(low) || low.includes("/hls/") && low.includes("m3u8")) kind = "hls";
                else if (/\.mpd(\?|#|$)/i.test(low) || low.includes("manifest.mpd")) kind = "dash";
                else if (/\.(mp4|webm|m4v)(\?|#|$)/i.test(low) && !/\.(m4s|ts)(\?|#|$)/i.test(low)) kind = "video";
                else if (/\.(m4a|mp3|ogg|opus)(\?|#|$)/i.test(low)) kind = "audio";
                else if (low.includes("/videoplayback") && (low.includes("mime=video") || low.includes("mime=audio"))) {
                    kind = low.includes("mime=audio") ? "audio" : "video";
                }
                if (!kind) continue;
                if (reportedPerfStreams.size > 160) reportedPerfStreams.clear();
                reportedPerfStreams.add(name);
                api.runtime.sendMessage({
                    type: "UH_MEDIA_STREAM_FOUND",
                    url: name,
                    kind: kind,
                    pageUrl: window.location.href,
                    referer: window.location.href
                }).catch(() => {});
            }
        } catch (_e) {}
    }

    function collectTextTracks(el) {
        const tracks = [];
        if (!el || !el.textTracks) return tracks;
        try {
            for (let i = 0; i < el.textTracks.length && tracks.length < 24; i++) {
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
        let title = (ms && ms.title) ? String(ms.title).trim() : "";
        let artist = (ms && ms.artist) ? String(ms.artist).trim() : "";
        let artworkUrl = "";

        if (ms && Array.isArray(ms.artwork) && ms.artwork.length > 0) {
            artworkUrl = ms.artwork[ms.artwork.length - 1].src || ms.artwork[0].src || "";
        }
        if (!title) {
            const ogTitle = document.querySelector('meta[property="og:title"], meta[name="twitter:title"]');
            title = (ogTitle && ogTitle.content) ? ogTitle.content.trim() : "";
        }
        if (!title) {
            const h1 = document.querySelector("h1.ytd-watch-metadata, h1.slim-video-information-title, h1");
            if (h1) title = (h1.textContent || "").trim();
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
        if (!artworkUrl) {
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
            const vw = Math.max(1, window.innerWidth || document.documentElement.clientWidth || 1);
            const vh = Math.max(1, window.innerHeight || document.documentElement.clientHeight || 1);
            const r = el.getBoundingClientRect();
            if (!r || r.width < 80 || r.height < 48) return null;
            return {
                left: Math.max(0, Math.min(1, r.left / vw)),
                top: Math.max(0, Math.min(1, r.top / vh)),
                right: Math.max(0, Math.min(1, r.right / vw)),
                bottom: Math.max(0, Math.min(1, r.bottom / vh))
            };
        } catch (_e) {
            return null;
        }
    }

    function reportMediaStateNow() {
        const el = (activeMediaEl && activeMediaEl.isConnected) ? activeMediaEl : findPrimaryMediaElement();
        activeMediaEl = el;
        if (!el) return;
        const isVideo = el.tagName === "VIDEO";
        const meta = extractCleanMediaMetadata(el);
        const dur = isFinite(el.duration) && el.duration > 0 ? el.duration : 0;
        const pos = isFinite(el.currentTime) && el.currentTime >= 0 ? el.currentTime : 0;
        const rate = isFinite(el.playbackRate) && el.playbackRate > 0 ? el.playbackRate : 1;
        const isFs = Boolean(document.fullscreenElement || document.webkitFullscreenElement);
        api.runtime.sendMessage({
            type: "UH_MEDIA_STATE",
            title: meta.title,
            artist: meta.artist,
            artworkUrl: meta.artworkUrl,
            pageUrl: window.location.href,
            streamUrl: resolvePlayableUrl(el),
            playing: !el.paused && !el.ended,
            muted: Boolean(el.muted),
            audioOnly: audioOnlyMode,
            isScrolling: isScrollingNow,
            interactedAtMs: lastInteractedAtMs,
            playbackRate: rate,
            aspectMode: currentAspectMode,
            hasVideo: isVideo,
            isDocumentFullscreen: isFs,
            videoRect: isVideo ? readNormalizedVideoRect(el) : null,
            durationSec: dur,
            positionSec: pos,
            videoWidth: isVideo ? (el.videoWidth || el.clientWidth || 16) : 0,
            videoHeight: isVideo ? (el.videoHeight || el.clientHeight || 9) : 0,
            subtitles: isVideo ? collectTextTracks(el) : [],
            audioTracks: isVideo ? collectAudioTracks(el) : []
        }).catch(() => {});
    }

    function scheduleMediaReport(delayMs) {
        if (mediaReportTimer) return;
        mediaReportTimer = setTimeout(() => {
            mediaReportTimer = null;
            reportMediaStateNow();
        }, typeof delayMs === "number" ? delayMs : 90);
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

    ["play", "playing", "pause", "ended", "loadedmetadata", "loadeddata", "canplay", "durationchange", "seeked", "ratechange", "volumechange"].forEach((evt) => {
        document.addEventListener(evt, (e) => {
            const t = e && e.target;
            if (t && (t.tagName === "VIDEO" || t.tagName === "AUDIO")) {
                activeMediaEl = t;
                if (evt === "play" || evt === "playing" || evt === "loadedmetadata") {
                    lastInteractedAtMs = Date.now();
                    scanPerformanceMediaStreams();
                }
                syncMediaProgressTimer();
                scheduleMediaReport(80);
            }
        }, true);
    });

    // Detect taps/clicks on video players so toolbar appears on interaction and reappears after scroll.
    function findVideoNearEventTarget(target) {
        if (!target || target.nodeType !== 1) return null;
        if (target.tagName === "VIDEO") return target;
        let cur = target;
        let hops = 0;
        while (cur && cur !== document.body && cur !== document.documentElement && hops < 6) {
            hops++;
            try {
                if (cur.querySelector) {
                    const v = cur.querySelector("video");
                    if (v && v.isConnected) return v;
                }
            } catch (_e) {}
            cur = cur.parentElement;
        }
        return null;
    }

    document.addEventListener("pointerdown", (e) => {
        const v = findVideoNearEventTarget(e && e.target);
        if (v) {
            activeMediaEl = v;
            isScrollingNow = false;
            lastInteractedAtMs = Date.now();
            scanPerformanceMediaStreams();
            scheduleRafRectReport();
        }
    }, { passive: true, capture: true });

    // O(1) passive scroll observer: hides toolbar immediately on scroll and re-reports settled rect.
    function onViewportScroll() {
        if (!activeMediaEl || !activeMediaEl.isConnected || activeMediaEl.tagName !== "VIDEO") return;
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
        if (activeMediaEl && activeMediaEl.isConnected && activeMediaEl.tagName === "VIDEO") {
            scheduleRafRectReport();
        }
    }, { passive: true });

    document.addEventListener("fullscreenchange", () => {
        if (!document.fullscreenElement && activeMediaEl && currentAspectMode !== "fit") {
            currentAspectMode = "fit";
            try { activeMediaEl.style.objectFit = ""; } catch (_e) {}
        }
        scheduleRafRectReport();
    }, true);

    function normalizeCanonicalAspect(mode) {
        const m = String(mode || "").toLowerCase();
        if (m === "fill" || m === "cover") return "fill";
        if (m === "stretch") return "stretch";
        return "fit";
    }

    function applyAspectMode(el, mode) {
        if (!el || el.tagName !== "VIDEO") return;
        const canonical = normalizeCanonicalAspect(mode);
        currentAspectMode = canonical;
        const cssObjectFit = canonical === "fill" ? "cover" : (canonical === "stretch" ? "fill" : "contain");
        try {
            el.style.setProperty("object-fit", cssObjectFit, "important");
            if (canonical === "fill" || canonical === "stretch") {
                el.style.setProperty("width", "100%", "important");
                el.style.setProperty("height", "100%", "important");
            }
        } catch (_e) {}
    }

    function applyAudioOnlyMode(el, enable) {
        audioOnlyMode = Boolean(enable);
        if (!el || el.tagName !== "VIDEO") return;
        try {
            if (audioOnlyMode) {
                el.style.setProperty("opacity", "0.02", "important");
                if (el.paused) el.play().catch(() => {});
            } else {
                el.style.removeProperty("opacity");
            }
        } catch (_e) {}
    }

    // Site-aware fullscreen: finds the website's own fullscreen control inside the active
    // video's player container first, or fullscreens the enclosing player wrapper (preserving
    // site seekbar, captions, and quality controls) rather than isolating bare <video>.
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
                    if (btn && typeof btn.click === "function") {
                        const rect = btn.getBoundingClientRect();
                        if (rect.width > 0 || rect.height > 0 || s === 0) return btn;
                    }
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
        try {
            playerContainer.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, cancelable: true }));
        } catch (_e) {}

        const fsBtn = findSiteFullscreenButton(playerContainer);
        if (fsBtn) {
            try {
                fsBtn.click();
                setTimeout(() => {
                    if (!document.fullscreenElement && !document.webkitFullscreenElement) {
                        const target = playerContainer || el;
                        if (target.requestFullscreen) target.requestFullscreen().catch(() => {});
                        else if (el.requestFullscreen) el.requestFullscreen().catch(() => {});
                    }
                }, 160);
                return;
            } catch (_e) {}
        }

        const target = playerContainer && playerContainer !== document.body ? playerContainer : el;
        if (target.requestFullscreen) {
            target.requestFullscreen().catch(() => {
                if (target !== el && el.requestFullscreen) el.requestFullscreen().catch(() => {});
            });
        } else if (el.webkitEnterFullscreen) {
            el.webkitEnterFullscreen();
        }
    }

    function handleMediaControlAction(msg) {
        const el = (activeMediaEl && activeMediaEl.isConnected) ? activeMediaEl : findPrimaryMediaElement();
        if (!el) return;
        try {
            switch (msg.command) {
                case "PLAY":
                    el.play().catch(() => {});
                    break;
                case "PAUSE":
                    el.pause();
                    break;
                case "TOGGLE_PLAY_PAUSE":
                    if (el.paused) el.play().catch(() => {}); else el.pause();
                    break;
                case "TOGGLE_MUTE":
                    el.muted = !el.muted;
                    break;
                case "TOGGLE_AUDIO_ONLY":
                    applyAudioOnlyMode(el, !audioOnlyMode);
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
                case "SELECT_SUBTITLE": {
                    const idx = Number(msg.trackIndex);
                    if (el.textTracks) {
                        for (let i = 0; i < el.textTracks.length; i++) {
                            const t = el.textTracks[i];
                            if (!t) continue;
                            const k = String(t.kind || "").toLowerCase();
                            if (k === "metadata" || k === "chapters") continue;
                            t.mode = (i === idx) ? "showing" : "disabled";
                        }
                    }
                    break;
                }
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
                    try { el.pause(); } catch (_e) {}
                    try {
                        if (document.fullscreenElement && document.exitFullscreen) {
                            document.exitFullscreen().catch(() => {});
                        }
                    } catch (_e) {}
                    break;
                case "REQUEST_MEDIA_SNAPSHOT":
                    scanPerformanceMediaStreams();
                    reportMediaStateNow();
                    return;
            }
            setTimeout(reportMediaStateNow, 90);
        } catch (_e) {}
    }

    // Single-shot, idempotent PiP framing: prevents redundant CSS reflows and frame stalls.
    function setPipVideoIsolation(enable) {
        const styleId = "__uh_pip_isolation_style";
        if (enable) {
            const video = (activeMediaEl && activeMediaEl.isConnected && activeMediaEl.tagName === "VIDEO")
                ? activeMediaEl
                : findPrimaryMediaElement();
            if (!video || video.tagName !== "VIDEO") return;
            if (pipIsolatedVideo === video && document.documentElement.classList.contains("__uh_pip_active")) {
                return;
            }

            pipIsolatedVideo = video;
            pipSavedStyle = video.getAttribute("style");
            pipSavedAncestors = [];

            let styleEl = document.getElementById(styleId);
            if (!styleEl) {
                styleEl = document.createElement("style");
                styleEl.id = styleId;
                styleEl.textContent = [
                    "html.__uh_pip_active, html.__uh_pip_active body { margin: 0 !important; padding: 0 !important; overflow: hidden !important; background: #000000 !important; }",
                    "html.__uh_pip_active .__uh_pip_ancestor { transform: none !important; filter: none !important; clip-path: none !important; contain: none !important; overflow: visible !important; z-index: 2147483646 !important; }",
                    ".__uh_pip_video_only { position: fixed !important; inset: 0 !important; width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; object-fit: contain !important; background: #000000 !important; margin: 0 !important; padding: 0 !important; transform: none !important; visibility: visible !important; opacity: 1 !important; z-index: 2147483647 !important; }"
                ].join("\n");
                (document.head || document.documentElement).appendChild(styleEl);
            }

            let cur = video.parentElement || (video.getRootNode && video.getRootNode().host) || null;
            let guard = 0;
            while (cur && cur !== document.documentElement && guard < 40) {
                guard++;
                if (cur.classList) {
                    cur.classList.add("__uh_pip_ancestor");
                    pipSavedAncestors.push(cur);
                }
                cur = cur.parentElement || (cur.getRootNode && cur.getRootNode().host) || null;
            }
            document.documentElement.classList.add("__uh_pip_active");
            video.classList.add("__uh_pip_video_only");
        } else {
            if (!pipIsolatedVideo && !document.documentElement.classList.contains("__uh_pip_active")) {
                return;
            }
            document.documentElement.classList.remove("__uh_pip_active");
            const styleEl = document.getElementById(styleId);
            if (styleEl) styleEl.remove();

            for (let i = 0; i < pipSavedAncestors.length; i++) {
                try { pipSavedAncestors[i].classList.remove("__uh_pip_ancestor"); } catch (_e) {}
            }
            pipSavedAncestors = [];

            const video = pipIsolatedVideo;
            if (video) {
                video.classList.remove("__uh_pip_video_only");
                if (pipSavedStyle !== null) video.setAttribute("style", pipSavedStyle);
                else video.removeAttribute("style");
                if (audioOnlyMode) applyAudioOnlyMode(video, true);
                if (currentAspectMode !== "fit") applyAspectMode(video, currentAspectMode);
            }
            pipIsolatedVideo = null;
            pipSavedStyle = null;
        }
    }

    C.handleMediaControlAction = handleMediaControlAction;
    C.setPipVideoIsolation = setPipVideoIsolation;
})(globalThis.__uhCs);
