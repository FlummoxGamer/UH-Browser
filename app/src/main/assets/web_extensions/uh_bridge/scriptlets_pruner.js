(function () {
    "use strict";
    const API_KEY = Symbol.for("uh.page.internal.api");
    const S = window[API_KEY] || (window[API_KEY] = {});
    if (S.prunersReady) return;
    S.prunersReady = true;

    if (typeof S.getRegistrableBase !== "function") {
        S.getRegistrableBase = function (host) {
            const parts = String(host || "").toLowerCase().replace(/^www\./, "").split(".");
            return parts.length <= 2 ? parts.join(".") : parts.slice(-2).join(".");
        };
    }
    if (typeof S.reportBlockedRedirect !== "function") {
        S.reportBlockedRedirect = function (targetUrl, isPopupTab) {
            try {
                if (!targetUrl) return;
                document.dispatchEvent(new CustomEvent("UH_SCRIPTLET_BLOCKED_REDIRECT", {
                    detail: {
                        sourceHost: (window.location.hostname || "").toLowerCase().replace(/^www\./, ""),
                        targetUrl: String(targetUrl),
                        isPopupTab: isPopupTab === true
                    }
                }));
            } catch (_e) {}
        };
    }

    const POPUNDER_REGEX = /(jaya9|babu88|krikya|baji(?:live|999|88)|bj88|crickex|jeebet|jeetbuzz|jeetwin|mcw\d+|casinomcw|nagad88|popads|popcash|propellerads|propellerclick|exoclick|exosrv|realsrv|magsrv|pemsrv|juicyads|trafficjunky|trafficstars|adsterra|hilltopads|clickadu|monetag|pushame|popunder|afu\.php|adclick\.php|admaven|galaksion|richads|evadav|onclickalgo|highperformanceformat|profitablecpmrate|acscdn|effectivegatecpm|topcreativeformat|directlink|smartlink|1xbet|melbet|mostbet|betwinner|parimatch)/i;
    const PUSH_SPAM_SW_REGEX = /(pushame|monetag|propeller|evadav|richads|galaksion|admaven|popads|sw-check-permissions|\/push\/sw|\/sw-push)/i;

    let gestureTracked = false;
    let windowNameCleaned = false;
    let bgPlayInstalled = false;
    let webRtcBlocked = false;
    let notifGuardInstalled = false;
    let popupGuardInstalled = false;
    let videoAdPrunerInstalled = false;

    let lastUserTap = 0;
    let lastTapTarget = null;
    function installUserGestureTracker() {
        if (gestureTracked) return;
        gestureTracked = true;
        const markTap = (ev) => {
            if (ev && ev.isTrusted) {
                lastUserTap = Date.now();
                lastTapTarget = ev.target || null;
            }
        };
        window.addEventListener("pointerdown", markTap, true);
        window.addEventListener("click", markTap, true);
        window.addEventListener("keydown", markTap, true);
    }

    function sanitizeCrossSiteWindowName() {
        if (windowNameCleaned) return;
        windowNameCleaned = true;
        try {
            if (window.self === window.top && window.name && document.referrer) {
                const refHost = new URL(document.referrer).hostname;
                if (refHost && S.getRegistrableBase(refHost) !== S.getRegistrableBase(window.location.hostname)) {
                    window.name = "";
                }
            }
        } catch (_e) {}
    }

    function installBackgroundPlay() {
        if (bgPlayInstalled) return;
        if (S.isVerificationChallengePage && S.isVerificationChallengePage()) return;
        bgPlayInstalled = true;
        try {
            let lastActiveMediaTs = 0;
            const markMediaActive = (ev) => {
                try {
                    const t = ev && ev.target;
                    if (t && (t.tagName === "VIDEO" || t.tagName === "AUDIO") && !t.ended) {
                        lastActiveMediaTs = Date.now();
                    }
                } catch (_e) {}
            };
            document.addEventListener("playing", markMediaActive, true);
            document.addEventListener("play", markMediaActive, true);
            document.addEventListener("waiting", markMediaActive, true);
            document.addEventListener("seeking", markMediaActive, true);

            const hasActivePlayback = () => {
                try {
                    if (document.documentElement && document.documentElement.classList.contains("__uh_pip_active")) return true;
                    const media = document.querySelectorAll("video, audio");
                    const now = Date.now();
                    for (let i = 0; i < media.length; i++) {
                        const m = media[i];
                        if (!m || m.ended) continue;
                        if (!m.paused) {
                            lastActiveMediaTs = now;
                            return true;
                        }
                        if (m.readyState >= 1 && (now - lastActiveMediaTs) <= 4500) {
                            return true;
                        }
                    }
                } catch (_e) {}
                return false;
            };
            const hiddenDesc = Object.getOwnPropertyDescriptor(Document.prototype, "hidden");
            const visDesc = Object.getOwnPropertyDescriptor(Document.prototype, "visibilityState");
            const realHidden = () => {
                try { return hiddenDesc && hiddenDesc.get ? Boolean(hiddenDesc.get.call(document)) : false; } catch (_e) { return false; }
            };
            const realVis = () => {
                try { return visDesc && visDesc.get ? String(visDesc.get.call(document)) : "visible"; } catch (_e) { return "visible"; }
            };
            Object.defineProperty(document, "hidden", {
                get: () => (hasActivePlayback() ? false : realHidden()),
                configurable: true
            });
            Object.defineProperty(document, "visibilityState", {
                get: () => (hasActivePlayback() ? "visible" : realVis()),
                configurable: true
            });
            const guardVisibility = (e) => {
                // Only suppress backgrounding events while media is actively playing; always let foreground "visible" recovery pass through.
                if (realHidden() && hasActivePlayback()) {
                    e.stopImmediatePropagation();
                }
            };
            window.addEventListener("visibilitychange", guardVisibility, true);
            window.addEventListener("webkitvisibilitychange", guardVisibility, true);
        } catch (_e) {}
    }

    function installWebRtcBlock() {
        if (webRtcBlocked) return;
        webRtcBlocked = true;
        try {
            const noop = function () { throw new Error("WebRTC disabled by Privacy Guard"); };
            window.RTCPeerConnection = noop;
            window.webkitRTCPeerConnection = noop;
            window.mozRTCPeerConnection = noop;
        } catch (_e) {}
    }

    function installSpamNotificationGuard() {
        if (notifGuardInstalled) return;
        if (S.isVerificationChallengePage && S.isVerificationChallengePage()) return;
        notifGuardInstalled = true;
        installUserGestureTracker();
        try {
            if (typeof window.Notification !== "undefined" && typeof window.Notification.requestPermission === "function") {
                const origReq = window.Notification.requestPermission.bind(window.Notification);
                window.Notification.requestPermission = function (cb) {
                    const sinceTap = Date.now() - lastUserTap;
                    const curHost = window.location.hostname || "";
                    if (sinceTap > 1500 || POPUNDER_REGEX.test(curHost)) {
                        if (typeof cb === "function") {
                            try { cb("denied"); } catch (_e) {}
                        }
                        return Promise.resolve("denied");
                    }
                    return origReq.apply(this, arguments);
                };
            }
        } catch (_e) {}

        try {
            if (navigator.serviceWorker && typeof navigator.serviceWorker.register === "function") {
                const origReg = navigator.serviceWorker.register.bind(navigator.serviceWorker);
                navigator.serviceWorker.register = function (scriptURL) {
                    const urlStr = String(scriptURL || "");
                    if (PUSH_SPAM_SW_REGEX.test(urlStr) || POPUNDER_REGEX.test(window.location.hostname || "")) {
                        return Promise.reject(new DOMException("Blocked ad push service worker", "SecurityError"));
                    }
                    return origReg.apply(this, arguments);
                };
            }
        } catch (_e) {}
    }

    function installPopunderDefuser() {
        if (popupGuardInstalled) return;
        if (S.isVerificationChallengePage && S.isVerificationChallengePage()) return;
        popupGuardInstalled = true;
        installUserGestureTracker();

        const isSuspiciousPopupUrl = (urlStr) => Boolean(urlStr && POPUNDER_REGEX.test(String(urlStr)));
        const isCrossOriginUrl = (urlStr) => {
            try {
                const u = new URL(String(urlStr), window.location.href);
                if (u.protocol !== "http:" && u.protocol !== "https:") return false;
                return S.getRegistrableBase(u.hostname) !== S.getRegistrableBase(window.location.hostname);
            } catch (_e) {
                return false;
            }
        };

        const PLAYER_GUARD_SELECTOR = "video, .html5-video-player, .jwplayer, .video-js, .plyr, .artplayer-app, .dplayer, .shaka-video-container, [class*='player'], [id*='player'], [class*='video'], [id*='video']";
        const isOverlayTrapElement = (el) => {
            if (!el || el.nodeType !== 1) return false;
            try {
                if (document.fullscreenElement && document.fullscreenElement.contains(el)) return false;
                if (el.closest && el.closest(PLAYER_GUARD_SELECTOR)) return false;
                if (window !== window.top && document.querySelector("video") && el.tagName !== "A") return false;
                const parent = el.parentElement;
                if (parent && parent.querySelector && parent.querySelector("video") && el.tagName !== "A") return false;
                const cs = getComputedStyle(el);
                if (cs.position !== "fixed") return false;
                if (el.parentElement !== document.body && el.parentElement !== document.documentElement) return false;
                const z = parseInt(cs.zIndex, 10) || 0;
                const rect = el.getBoundingClientRect();
                const coversLargeArea = rect.width > window.innerWidth * 0.45 && rect.height > window.innerHeight * 0.35;
                const isTransparent = parseFloat(cs.opacity) < 0.08 || cs.backgroundColor === "rgba(0, 0, 0, 0)" || cs.backgroundColor === "transparent";
                const hasNoRealContent = (el.textContent || "").trim().length === 0 && !el.querySelector("video, input, form, img");
                const isInteractiveTrap = el.tagName === "A" || cs.cursor === "pointer" || el.hasAttribute("onclick");
                return z >= 99 && coversLargeArea && isTransparent && hasNoRealContent && isInteractiveTrap;
            } catch (_e) {
                return false;
            }
        };

        try {
            const origOpen = window.open;
            const createBlankTrapProxy = (target, features) => {
                let realWin = null;
                let closed = false;
                const handleNav = (dest) => {
                    const destStr = String(dest || "");
                    if (!destStr) return;
                    if (isSuspiciousPopupUrl(destStr) || isCrossOriginUrl(destStr)) {
                        closed = true;
                        S.reportBlockedRedirect(destStr, true);
                        return;
                    }
                    try { realWin = origOpen.call(window, destStr, target, features); } catch (_e) {}
                };
                const locProxy = {
                    get href() { return "about:blank"; },
                    set href(v) { handleNav(v); },
                    assign(v) { handleNav(v); },
                    replace(v) { handleNav(v); }
                };
                return {
                    get closed() { return realWin ? realWin.closed : closed; },
                    get location() { return realWin ? realWin.location : locProxy; },
                    set location(v) { handleNav(v); },
                    close() { closed = true; if (realWin) { try { realWin.close(); } catch (_e) {} } },
                    focus() {},
                    blur() {},
                    postMessage() {},
                    document: { write() {}, writeln() {}, open() {}, close() {} }
                };
            };

            window.open = function (url, target, features) {
                const urlStr = url == null ? "" : String(url).trim();
                if (isSuspiciousPopupUrl(urlStr)) {
                    S.reportBlockedRedirect(urlStr, true);
                    return null;
                }
                if (lastTapTarget && isOverlayTrapElement(lastTapTarget)) {
                    if (!urlStr || urlStr === "about:blank") return createBlankTrapProxy(target, features);
                    if (isCrossOriginUrl(urlStr)) {
                        S.reportBlockedRedirect(urlStr, true);
                        return null;
                    }
                }
                return origOpen.apply(this, arguments);
            };
        } catch (_e) {}

        try {
            const origAnchorClick = HTMLAnchorElement.prototype.click;
            HTMLAnchorElement.prototype.click = function () {
                try {
                    const href = this.href || "";
                    if (isSuspiciousPopupUrl(href)) {
                        S.reportBlockedRedirect(href, (this.target || "").toLowerCase() === "_blank");
                        return;
                    }
                } catch (_e) {}
                return origAnchorClick.apply(this, arguments);
            };
        } catch (_e) {}

        try {
            const origFormSubmit = HTMLFormElement.prototype.submit;
            HTMLFormElement.prototype.submit = function () {
                try {
                    const action = this.action || "";
                    if (isSuspiciousPopupUrl(action)) {
                        S.reportBlockedRedirect(action, (this.target || "").toLowerCase() === "_blank");
                        return;
                    }
                } catch (_e) {}
                return origFormSubmit.apply(this, arguments);
            };
        } catch (_e) {}

        try {
            document.addEventListener("click", (ev) => {
                try {
                    const target = ev.target;
                    if (target && isOverlayTrapElement(target)) {
                        ev.preventDefault();
                        ev.stopImmediatePropagation();
                        target.style.setProperty("display", "none", "important");
                        target.style.setProperty("pointer-events", "none", "important");
                        return;
                    }
                    const anchor = target && target.closest ? target.closest("a[href]") : null;
                    if (anchor && isSuspiciousPopupUrl(anchor.href || "")) {
                        ev.preventDefault();
                        ev.stopImmediatePropagation();
                        S.reportBlockedRedirect(anchor.href, anchor.target === "_blank");
                    }
                } catch (_e) {}
            }, true);
        } catch (_e) {}

        try {
            const scrubMetaRefresh = () => {
                const metas = document.querySelectorAll('meta[http-equiv="refresh" i]');
                for (let i = 0; i < metas.length; i++) {
                    const content = metas[i].getAttribute("content") || "";
                    const match = content.match(/url\s*=\s*['"]?([^'"\s;]+)/i);
                    if (match && match[1]) {
                        try {
                            const abs = new URL(match[1], window.location.href).href;
                            if (isSuspiciousPopupUrl(abs)) {
                                metas[i].remove();
                                S.reportBlockedRedirect(abs, false);
                            }
                        } catch (_e) {}
                    }
                }
            };
            scrubMetaRefresh();
            document.addEventListener("DOMContentLoaded", scrubMetaRefresh, { once: true });
        } catch (_e) {}
    }

    function installVideoAdPruner() {
        if (videoAdPrunerInstalled) return;
        const host = (window.location.hostname || "").toLowerCase();
        if (host !== "youtube.com" && !host.endsWith(".youtube.com")) return;
        videoAdPrunerInstalled = true;

        // Keep adBreakHeartbeatParams intact so YouTube's session validator does not trigger playback errors.
        const AD_KEYS = ["adPlacements", "playerAds", "adSlots", "adBreaks"];
        const PLAYER_JSON_RE = /\/youtubei\/v1\/(?:player|next|reel|browse)|\/get_video_info/i;

        const pruneAdJson = (obj) => {
            if (!obj || typeof obj !== "object") return obj;
            for (let i = 0; i < AD_KEYS.length; i++) {
                const key = AD_KEYS[i];
                if (key in obj) {
                    if (Array.isArray(obj[key])) obj[key] = [];
                    else delete obj[key];
                }
            }
            if (obj.playerResponse && typeof obj.playerResponse === "object") {
                pruneAdJson(obj.playerResponse);
            }
            return obj;
        };

        // Only prune player JSON responses — never hijack global JSON.parse across the entire origin.
        try {
            if (typeof Response !== "undefined" && Response.prototype && Response.prototype.json) {
                const origJson = Response.prototype.json;
                Response.prototype.json = function () {
                    const url = String((this && this.url) || "");
                    if (!PLAYER_JSON_RE.test(url)) {
                        return origJson.apply(this, arguments);
                    }
                    return origJson.apply(this, arguments).then((data) => {
                        try { return pruneAdJson(data); } catch (_e) { return data; }
                    });
                };
            }
        } catch (_e) {}

        try {
            let playerResp = window.ytInitialPlayerResponse;
            if (playerResp) pruneAdJson(playerResp);
            Object.defineProperty(window, "ytInitialPlayerResponse", {
                configurable: true,
                get() { return playerResp; },
                set(v) {
                    try { playerResp = pruneAdJson(v); } catch (_e) { playerResp = v; }
                }
            });
        } catch (_e) {}

        // Zero-polling event-driven ad handler: responds immediately to player class mutations & media events,
        // clicks skip buttons, temporarily mutes/speeds confirmed ads, and restores mute/rate as soon as the ad ends.
        try {
            let savedMuteState = null;
            let savedRateState = null;
            let activeAdMuteApplied = false;
            let activeAdTimeout = 0;

            const isConfirmedAdPlaying = (player) => {
                if (!player || !player.classList || !player.classList.contains("ad-showing")) return false;
                return Boolean(
                    player.classList.contains("ad-interrupting") ||
                    player.querySelector(".ytp-ad-player-overlay, .ytp-ad-text, .ytp-ad-preview-container, .ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button")
                );
            };

            const restoreAfterAd = (video) => {
                if (activeAdTimeout) {
                    clearTimeout(activeAdTimeout);
                    activeAdTimeout = 0;
                }
                if (!activeAdMuteApplied) return;
                activeAdMuteApplied = false;
                if (video) {
                    try {
                        if (savedMuteState !== null) video.muted = savedMuteState;
                        if (savedRateState !== null && isFinite(savedRateState) && savedRateState > 0) {
                            video.playbackRate = savedRateState;
                        }
                    } catch (_e) {}
                }
                savedMuteState = null;
                savedRateState = null;
            };

            const evaluatePlayerAdState = () => {
                const player = document.querySelector(".html5-video-player");
                const video = player ? player.querySelector("video") : null;
                if (!isConfirmedAdPlaying(player)) {
                    restoreAfterAd(video);
                    return;
                }
                const skipBtn = player.querySelector(
                    ".ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, .ytm-ad-skip-button, button[class*='skip-ad']"
                );
                if (skipBtn && skipBtn.offsetParent !== null) {
                    try { skipBtn.click(); } catch (_e) {}
                }
                if (video && !video.error && video.readyState >= 2) {
                    if (!activeAdMuteApplied) {
                        savedMuteState = Boolean(video.muted);
                        savedRateState = isFinite(video.playbackRate) && video.playbackRate > 0 ? video.playbackRate : 1;
                        activeAdMuteApplied = true;
                    }
                    try {
                        video.muted = true;
                        if (isFinite(video.duration) && video.duration > 0 && video.duration <= 180 && video.playbackRate < 4) {
                            video.playbackRate = 4;
                        }
                    } catch (_e) {}
                }
                if (!activeAdTimeout) {
                    activeAdTimeout = setTimeout(() => {
                        activeAdTimeout = 0;
                        evaluatePlayerAdState();
                    }, 220);
                }
            };

            let observedPlayer = null;
            const playerObserver = new MutationObserver(() => evaluatePlayerAdState());
            const attachPlayerObserver = () => {
                const player = document.querySelector(".html5-video-player");
                if (player && player !== observedPlayer) {
                    observedPlayer = player;
                    playerObserver.disconnect();
                    playerObserver.observe(player, {
                        attributes: true,
                        attributeFilter: ["class"],
                        childList: true,
                        subtree: true
                    });
                    evaluatePlayerAdState();
                }
                return Boolean(player);
            };

            if (!attachPlayerObserver() && document.documentElement) {
                const bootObserver = new MutationObserver(() => {
                    if (attachPlayerObserver()) {
                        bootObserver.disconnect();
                    }
                });
                bootObserver.observe(document.documentElement, { childList: true, subtree: true });
            }

            const onVideoLifecycle = (ev) => {
                const t = ev && ev.target;
                if (t && t.tagName === "VIDEO") {
                    if (!observedPlayer) attachPlayerObserver();
                    evaluatePlayerAdState();
                }
            };
            document.addEventListener("loadedmetadata", onVideoLifecycle, true);
            document.addEventListener("playing", onVideoLifecycle, true);
            document.addEventListener("play", onVideoLifecycle, true);
            document.addEventListener("durationchange", onVideoLifecycle, true);
            document.addEventListener("emptied", onVideoLifecycle, true);
        } catch (_e) {}
    }

    S.sanitizeCrossSiteWindowName = sanitizeCrossSiteWindowName;
    S.installBackgroundPlay = installBackgroundPlay;
    S.installWebRtcBlock = installWebRtcBlock;
    S.installSpamNotificationGuard = installSpamNotificationGuard;
    S.installPopunderDefuser = installPopunderDefuser;
    S.installVideoAdPruner = installVideoAdPruner;
})();
