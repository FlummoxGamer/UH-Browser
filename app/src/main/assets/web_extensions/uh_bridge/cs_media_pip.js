// -----------------------------------------------------------------------------
// UH Bridge Content Module 3: Rich Media Metadata, Non-Destructive PiP &
// Fullscreen Video Controls Bridge (Main Frame + Iframes + Open Shadow DOM)
// -----------------------------------------------------------------------------
(function (C) {
    const api = C.api;

    let activeMediaEl = null;
    let pipIsolatedVideo = null;
    let pipSavedAncestors = [];
    let pipSavedStyle = null;
    let currentAspectMode = "fit"; // canonical: "fit" | "fill" | "stretch"
    let mediaReportTimer = null;
    let mediaProgressInterval = 0;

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
        }, typeof delayMs === "number" ? delayMs : 160);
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
            }, 1200);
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
                syncMediaProgressTimer();
                scheduleMediaReport(120);
            }
        }, true);
    });

    function onViewportLayoutShift() {
        if (activeMediaEl && activeMediaEl.isConnected && activeMediaEl.tagName === "VIDEO" && !activeMediaEl.paused && !activeMediaEl.ended) {
            scheduleMediaReport(110);
        }
    }
    window.addEventListener("scroll", onViewportLayoutShift, { passive: true, capture: true });
    window.addEventListener("resize", onViewportLayoutShift, { passive: true });

    document.addEventListener("fullscreenchange", () => {
        if (!document.fullscreenElement && activeMediaEl && currentAspectMode !== "fit") {
            currentAspectMode = "fit";
            try { activeMediaEl.style.objectFit = ""; } catch (_e) {}
        }
        scheduleMediaReport(80);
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
                    try {
                        if (document.fullscreenElement || document.webkitFullscreenElement) {
                            if (document.exitFullscreen) document.exitFullscreen().catch(() => {});
                        } else if (el.tagName === "VIDEO") {
                            const containerFs = document.querySelector(".ytp-fullscreen-button, button[aria-label*='fullscreen' i], [data-testid*='fullscreen' i]");
                            if (containerFs && typeof containerFs.click === "function") {
                                containerFs.click();
                            } else if (el.requestFullscreen) {
                                el.requestFullscreen().catch(() => {});
                            } else if (el.webkitEnterFullscreen) {
                                el.webkitEnterFullscreen();
                            }
                        }
                    } catch (_e) {}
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
                    reportMediaStateNow();
                    return;
            }
            setTimeout(reportMediaStateNow, 100);
        } catch (_e) {}
    }

    // Safe non-destructive PiP framing: brings <video> cleanly above page chrome without
    // hiding body * (which breaks Shadow DOM & iframe-hosted video elements and causes black PiP).
    function setPipVideoIsolation(enable) {
        const styleId = "__uh_pip_isolation_style";
        if (enable) {
            if (pipIsolatedVideo) return;
            const video = (activeMediaEl && activeMediaEl.isConnected && activeMediaEl.tagName === "VIDEO")
                ? activeMediaEl
                : findPrimaryMediaElement();
            if (!video || video.tagName !== "VIDEO") return;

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
                if (currentAspectMode !== "fit") applyAspectMode(video, currentAspectMode);
            }
            pipIsolatedVideo = null;
            pipSavedStyle = null;
        }
    }

    C.handleMediaControlAction = handleMediaControlAction;
    C.setPipVideoIsolation = setPipVideoIsolation;
})(globalThis.__uhCs);
