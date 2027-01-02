// -----------------------------------------------------------------------------
// UH Bridge Background Module 3C: HTTP Privacy & Anti-Fingerprinting Headers
// Preserves genuine engine UA (zero verification mismatch), strips WebView/CH leaks,
// auto-suppresses DNT during Anti-Fingerprinting, sets GPC & trims cross-site Referer.
// -----------------------------------------------------------------------------
(function (B) {
    if (!B) return;

    const api = B.api;
    const shieldState = B.shieldState;

    const CLIENT_HINT_HEADERS_TO_STRIP = new Set([
        "sec-ch-ua",
        "sec-ch-ua-mobile",
        "sec-ch-ua-platform",
        "sec-ch-ua-platform-version",
        "sec-ch-ua-model",
        "sec-ch-ua-full-version",
        "sec-ch-ua-full-version-list",
        "sec-ch-ua-arch",
        "sec-ch-ua-bitness",
        "sec-ch-ua-wow64",
        "x-requested-with"
    ]);

    const VIDEO_MEDIA_EXT_RE = /\.(m3u8|mpd|ts|m4s|cmf[av]|fmp4|key|vtt|srt|ttml|dfxp|ass|ssa|sbv|mp4|webm|mkv|m4v|mov|m4a|mp3|ogg|opus|aac|flac)(\?|#|$)/i;
    const VIDEO_EMBED_PATH_RE = /\/(embed|player|hls|dash|stream|videoplayback|timedtext|manifest|playlist|master|chunklist|segment|seg|chunk|frag|vod|live|license|widevine|drm|caption|subtitle)/i;
    const MEDIA_CHUNK_FAST_RE = /\.(ts|m4s|cmf[av]|fmp4)(\?|#|$)/i;

    const recentMediaHeaders = new Map();
    const recentHostMediaHeaders = new Map();
    B.recentMediaHeaders = recentMediaHeaders;
    B.recentHostMediaHeaders = recentHostMediaHeaders;

    function recordMediaRequestHeaders(url, rawHeaders) {
        if (!url || !Array.isArray(rawHeaders)) return;
        const host = B.normalizeHost(url);
        // Fast-path repeating segment chunks when host headers are already cached
        if (host && MEDIA_CHUNK_FAST_RE.test(url) && recentHostMediaHeaders.has(host)) {
            return;
        }
        const captured = {};
        let found = false;
        for (let i = 0; i < rawHeaders.length; i++) {
            const h = rawHeaders[i];
            if (!h || !h.name || !h.value) continue;
            const ln = h.name.toLowerCase();
            if (ln === "cookie" || ln === "referer" || ln === "origin" || ln === "user-agent" || ln === "authorization") {
                captured[h.name] = String(h.value);
                found = true;
            }
        }
        if (!found) return;
        if (recentMediaHeaders.size >= 220) {
            const oldest = recentMediaHeaders.keys().next().value;
            if (oldest !== undefined) recentMediaHeaders.delete(oldest);
        }
        recentMediaHeaders.set(url, captured);
        if (host) {
            if (recentHostMediaHeaders.size >= 80) {
                const oldestHost = recentHostMediaHeaders.keys().next().value;
                if (oldestHost !== undefined) recentHostMediaHeaders.delete(oldestHost);
            }
            const prevHost = recentHostMediaHeaders.get(host) || {};
            recentHostMediaHeaders.set(host, Object.assign({}, prevHost, captured));
        }
    }

    function hasMediaLikeRequestHeader(rawHeaders) {
        for (let i = 0; i < rawHeaders.length; i++) {
            const h = rawHeaders[i];
            if (!h || !h.name) continue;
            const ln = h.name.toLowerCase();
            if (ln === "range") return true;
            if (ln === "accept" && h.value) {
                const v = String(h.value).toLowerCase();
                if (v.includes("video/") || v.includes("audio/") || v.includes("mpegurl") || v.includes("dash+xml") || v.includes("text/vtt")) {
                    return true;
                }
            }
        }
        return false;
    }

    function isVideoOrEmbedRequest(details, reqHost, rawHeaders) {
        const t = details && details.type;
        if (t === "media" || t === "sub_frame" || t === "object" || t === "object_subrequest") {
            return true;
        }
        const u = String((details && details.url) || "");
        if (VIDEO_MEDIA_EXT_RE.test(u) || VIDEO_EMBED_PATH_RE.test(u)) {
            return true;
        }
        if (t === "xmlhttprequest" || t === "fetch") {
            if (reqHost && recentHostMediaHeaders.has(reqHost)) return true;
            if (typeof details.frameId === "number" && details.frameId > 0) return true;
            if (Array.isArray(rawHeaders) && hasMediaLikeRequestHeader(rawHeaders)) return true;
        }
        return false;
    }

    const SEARCH_ENGINE_FLOW_HOSTS = new Set([
        "search.brave.com", "duckduckgo.com", "html.duckduckgo.com",
        "startpage.com", "www.startpage.com", "kagi.com", "ecosia.org",
        "www.ecosia.org", "qwant.com", "www.qwant.com", "r.search.yahoo.com",
        "search.yahoo.com", "bing.com", "www.bing.com", "mojeek.com", "www.mojeek.com"
    ]);

    function isSearchEngineHost(host) {
        const h = (host || "").toLowerCase();
        if (!h) return false;
        if (SEARCH_ENGINE_FLOW_HOSTS.has(h) || h.endsWith(".bing.com")) return true;
        return h === "google.com" || h.startsWith("www.google.") || h.startsWith("encrypted.google.") ||
            /(?:^|\.)google\.[a-z.]{2,}$/i.test(h);
    }

    function isSearchRedirectFlow(urlStr, reqHost, tabUrl) {
        if (!urlStr) return false;
        const h = (reqHost || "").toLowerCase();
        if (isSearchEngineHost(h)) return true;
        if (tabUrl && isSearchEngineHost(B.normalizeHost(tabUrl))) return true;
        return false;
    }

    if (api.webRequest && api.webRequest.onBeforeSendHeaders) {
        api.webRequest.onBeforeSendHeaders.addListener(
            (details) => {
                try {
                    const rawHeaders = details.requestHeaders;
                    if (!Array.isArray(rawHeaders)) return {};

                    const reqUrlStr = String(details.url || "");
                    const reqHost = B.normalizeHost(reqUrlStr);
                    const isMediaReq = isVideoOrEmbedRequest(details, reqHost, rawHeaders);
                    if (
                        isMediaReq &&
                        (details.type === "media" ||
                            VIDEO_MEDIA_EXT_RE.test(reqUrlStr) ||
                            VIDEO_EMBED_PATH_RE.test(reqUrlStr) ||
                            hasMediaLikeRequestHeader(rawHeaders) ||
                            ((details.type === "xmlhttprequest" || details.type === "fetch") &&
                                (/(m3u8|mpd|video|audio|stream|hls|dash|media|master|playlist|timedtext|vtt|srt|ttml|caption|subtitle)/i.test(reqUrlStr) ||
                                    (typeof details.frameId === "number" && details.frameId > 0))))
                    ) {
                        recordMediaRequestHeaders(reqUrlStr, rawHeaders);
                    }

                    if (details.type === "main_frame" && typeof details.tabId === "number" && details.tabId >= 0 && details.url) {
                        B.tabUrlMap.set(details.tabId, details.url);
                        if (reqHost) B.activeMainHost = reqHost;
                    }
                    const tabUrl = (typeof details.tabId === "number" && details.tabId >= 0)
                        ? (B.tabUrlMap.get(details.tabId) || details.documentUrl || details.originUrl || "")
                        : (details.documentUrl || details.originUrl || "");
                    const pageHost = details.type === "main_frame" ? reqHost : (B.normalizeHost(tabUrl) || B.activeMainHost || reqHost);
                    const topSiteBase = pageHost ? B.getRegistrableBase(pageHost) : "local";
                    const isPaused = B.isTabPaused(typeof details.tabId === "number" ? details.tabId : -1, pageHost);
                    // Never rewrite Referer, UA, Client Hints, or privacy headers when Privacy Guard is OFF or site is paused
                    if (shieldState.shieldLevel === 0 || isPaused) return {};

                    const fpActive = shieldState.antiFingerprint && !isPaused;
                    // Force DNT off when Anti-Fingerprinting is active so we never leak the DNT entropy bit
                    const effectiveDnt = !fpActive && shieldState.dnt === true;

                    if (!fpActive && !effectiveDnt && !shieldState.gpc && !shieldState.refererTrim) return {};

                    const headers = [];
                    let modified = false;
                    let hasDnt = false;
                    let hasGpc = false;
                    const reqBase = reqHost ? B.getRegistrableBase(reqHost) : "";
                    const isChallengeContext =
                        B.isCaptchaOrChallengeUrl(reqUrlStr, reqHost) ||
                        (details.documentUrl && B.isCaptchaOrChallengeUrl(details.documentUrl, "")) ||
                        (details.originUrl && B.isCaptchaOrChallengeUrl(details.originUrl, ""));
                    const isSearchSubHost = (host) => {
                        const h = (host || "").toLowerCase();
                        return h === "gstatic.com" || h.endsWith(".gstatic.com") || h.endsWith(".googleusercontent.com");
                    };
                    const tabHost = B.normalizeHost(tabUrl);
                    const tabBase = tabHost ? B.getRegistrableBase(tabHost) : "";
                    const isSearchFlow = isSearchRedirectFlow(reqUrlStr, reqHost, tabUrl) &&
                        (isSearchEngineHost(reqHost) ||
                            isSearchSubHost(reqHost) ||
                            (reqBase && tabBase && reqBase === tabBase));

                    for (let i = 0; i < rawHeaders.length; i++) {
                        const h = rawHeaders[i];
                        const lname = h.name.toLowerCase();

                        // Strip client hint and WebView headers unless inside an exempt verification challenge or search flow
                        if (fpActive && !isChallengeContext && !isSearchFlow && CLIENT_HINT_HEADERS_TO_STRIP.has(lname)) {
                            modified = true;
                            continue;
                        }

                        // Preserve genuine engine User-Agent (stripping only WebView tokens so HTTP, JS & Workers match 100%).
                        if (lname === "user-agent" && fpActive && !isChallengeContext && !isSearchFlow && h.value) {
                            const cleanedUa = B.sanitizeUserAgent(h.value, topSiteBase, shieldState.fpSessionSalt);
                            if (cleanedUa && cleanedUa !== h.value) {
                                headers.push({ name: h.name, value: cleanedUa });
                                modified = true;
                                continue;
                            }
                        }

                        if (lname === "dnt") {
                            hasDnt = true;
                            if (!effectiveDnt) {
                                modified = true;
                                continue;
                            }
                        }
                        if (lname === "sec-gpc") hasGpc = true;

                        // Trim cross-site Referer to origin only (matching XOriginTrimmingPolicy = 2) rather than
                        // deleting it outright, preventing anti-bot challenges triggered by missing Referer headers.
                        if (lname === "referer" && (fpActive || shieldState.refererTrim) && !isChallengeContext && !isSearchFlow && reqBase && h.value) {
                            try {
                                const refUrl = new URL(h.value);
                                const refHost = refUrl.hostname.toLowerCase().replace(/^www\./, "");
                                if (refHost && B.getRegistrableBase(refHost) !== reqBase) {
                                    const trimmed = refUrl.origin + "/";
                                    if (h.value !== trimmed) {
                                        headers.push({ name: h.name, value: trimmed });
                                        modified = true;
                                        continue;
                                    }
                                }
                            } catch (_e) {}
                        }

                        headers.push(h);
                    }

                    if (effectiveDnt && !hasDnt) {
                        headers.push({ name: "DNT", value: "1" });
                        modified = true;
                    }
                    if (shieldState.gpc && !hasGpc) {
                        headers.push({ name: "Sec-GPC", value: "1" });
                        modified = true;
                    }

                    return modified ? { requestHeaders: headers } : {};
                } catch (_e) {
                    return {};
                }
            },
            { urls: ["http://*/*", "https://*/*"] },
            ["blocking", "requestHeaders"]
        );
    }
})(globalThis.__uhBg);
