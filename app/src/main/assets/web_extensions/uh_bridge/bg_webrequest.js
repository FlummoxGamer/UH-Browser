// -----------------------------------------------------------------------------
// UH Bridge Background Module 3B: Network Blocker, $csp Injection & ClearURLs
// -----------------------------------------------------------------------------
(function (B) {
    if (!B) return;

    const api = B.api;
    const shieldState = B.shieldState;

    // Bounded LRU cache for verified-allowed static subresources (stylesheets, fonts, images, media)
    // to eliminate per-request webRequest stalls and prevent FOUC on heavy multi-asset sites.
    const MAX_DECISION_CACHE = 2048;
    const allowDecisionCache = new Map();

    function clearWebRequestCache() {
        allowDecisionCache.clear();
    }
    B.clearWebRequestCache = clearWebRequestCache;

    const PURE_SEGMENT_CHUNK_RE = /(\.(ts|m4s|cmf[av]|fmp4|key)(\?|#|$)|(?:\/|^)(?:seg|chunk|frag)[-_]?\d+\b)/i;
    const MEDIA_CHUNK_URL_RE = /(\.(ts|m4s|cmf[av]|fmp4|key)(\?|#|$)|\/videoplayback\b|(?:\/|^)(?:seg|chunk|frag)[-_]?\d+\b)/i;
    const SIGNED_MEDIA_URL_RE = /(\.(m3u8|mpd|mp4|webm|m4v|mkv|ts|m4s|cmf[av]|key)(\?|#|$)|\/videoplayback\b|[?&](?:token|sig|signature|expires|hdnts|wmsauthsign|policy|key-pair-id)=)/i;

    function isStaticCacheableType(type) {
        return type === "stylesheet" || type === "font" || type === "image" || type === "media";
    }

    function isFastPathMediaSegment(details) {
        if (!details || !details.url) return false;
        const t = details.type;
        if (t !== "media" && t !== "xmlhttprequest" && t !== "fetch") return false;
        return MEDIA_CHUNK_URL_RE.test(details.url);
    }

    function putAllowCache(key) {
        if (allowDecisionCache.size >= MAX_DECISION_CACHE) {
            const firstKey = allowDecisionCache.keys().next().value;
            if (firstKey !== undefined) allowDecisionCache.delete(firstKey);
        }
        allowDecisionCache.set(key, 1);
    }

    if (api.webRequest && api.webRequest.onBeforeRequest) {
        api.webRequest.onBeforeRequest.addListener(
            (details) => {
                try {
                    if (details.type === "main_frame") {
                        const hasTab = typeof details.tabId === "number" && details.tabId >= 0;
                        const prevTabUrl = hasTab ? (B.tabUrlMap.get(details.tabId) || "") : "";
                        const prevHost = B.normalizeHost(prevTabUrl);
                        const nextHost = B.normalizeHost(details.url);
                        const prevPaused = B.isHostPaused(prevHost);
                        const nextPaused = B.isHostPaused(nextHost);

                        // A) Cancel newly opened popunder / betting hijack tab before it renders
                        if (hasTab && !prevPaused && shieldState.blockPopups && shieldState.shieldLevel !== 0) {
                            const cand = B.recentPopupCandidates.get(details.tabId);
                            if (cand && (Date.now() - cand.createdAt) <= 6000) {
                                if (B.checkAndClosePopupTab(details.tabId, details.url, cand.openerHost, cand.openerTabId)) {
                                    return { cancel: true };
                                }
                            }
                        }

                        // B) Cancel same-tab betting/popunder hijack so user stays smoothly on the parent page
                        if (
                            hasTab &&
                            shieldState.blockPopups &&
                            shieldState.shieldLevel !== 0 &&
                            prevHost &&
                            !prevPaused &&
                            !nextPaused &&
                            B.isMainFrameAdRedirect(details.url, prevHost)
                        ) {
                            B.queueBlockedStat(prevHost, false, nextHost, "main_frame_redirect");
                            B.queueRequestLog(prevHost, nextHost, details.url, "main_frame", "BLOCKED_AD", "Ad Redirect Trap");
                            B.notifyBlockedRedirect(prevHost, details.url, false);
                            return { cancel: true };
                        }

                        const shieldDisabledForNav = shieldState.shieldLevel === 0 || nextPaused || prevPaused;

                        let finalNavUrl = details.url;
                        let finalHost = nextHost;
                        let redirectTarget = null;
                        if (!shieldDisabledForNav && details.method === "GET") {
                            const cleaned = B.cleanTrackingUrl(finalNavUrl, true);
                            if (cleaned) finalNavUrl = cleaned;
                            const rp = B.applyRemoveParamRules(finalNavUrl, B.normalizeHost(finalNavUrl) || nextHost);
                            if (rp) finalNavUrl = rp;
                            if (finalNavUrl !== details.url) {
                                redirectTarget = finalNavUrl;
                                finalHost = B.normalizeHost(finalNavUrl) || nextHost;
                            }
                        }

                        const effectiveDisabled = shieldState.shieldLevel === 0 || B.isHostPaused(finalHost);

                        if (finalHost) B.activeMainHost = finalHost;
                        if (hasTab) {
                            if (!effectiveDisabled) {
                                B.trackMainFrameHop(details.tabId, finalNavUrl);
                            }
                            B.tabUrlMap.set(details.tabId, finalNavUrl);
                            B.tabJsBlockedMap.delete(details.tabId);
                            if (finalNavUrl) {
                                api.runtime.sendNativeMessage("uhApp", {
                                    type: "PAGE_NAVIGATED",
                                    url: finalNavUrl,
                                    host: finalHost || ""
                                }).catch(() => {});
                            }
                        }
                        if (redirectTarget) {
                            return { redirectUrl: redirectTarget };
                        }
                        return {};
                    }

                    const hasTab = typeof details.tabId === "number" && details.tabId >= 0;
                    const tabUrl = hasTab ? (B.tabUrlMap.get(details.tabId) || "") : "";
                    const pageUrl = tabUrl || details.documentUrl || details.originUrl || "";
                    const pageHost = B.normalizeHost(pageUrl) || B.activeMainHost;
                    const userPaused = B.isHostPaused(pageHost);
                    const isPaused = shieldState.shieldLevel === 0 || userPaused;

                    const reqHost = B.normalizeHost(details.url);
                    if (!reqHost) return {};
                    const isThirdParty = !pageHost || B.getRegistrableBase(reqHost) !== B.getRegistrableBase(pageHost);

                    if (isPaused) {
                        detectStandaloneMediaUrl(details, pageUrl, "", 0);
                        return {};
                    }

                    const typeBit = B.mapDetailsTypeToBit(details.type);
                    const isMediaSegment = isFastPathMediaSegment(details);
                    const cacheableStatic = isStaticCacheableType(details.type) || isMediaSegment;
                    let staticCacheKey = "";
                    if (cacheableStatic) {
                        if (isMediaSegment) {
                            staticCacheKey = shieldState.shieldLevel + "|" + pageHost + "|" + reqHost + "|media_seg";
                        } else {
                            const qIdx = details.url.indexOf("?");
                            const baseKeyUrl = qIdx > 0 ? details.url.slice(0, qIdx) : details.url;
                            staticCacheKey = shieldState.shieldLevel + "|" + pageHost + "|" + details.type + "|" + baseKeyUrl;
                        }
                        if (allowDecisionCache.has(staticCacheKey)) {
                            if (!isMediaSegment) {
                                detectStandaloneMediaUrl(details, pageUrl, "", 0);
                            }
                            return {};
                        }
                    }

                    // Never block verification challenge assets
                    if (B.isCaptchaOrChallengeUrl(details.url, reqHost)) {
                        return {};
                    }

                    const isSearchAi1P = !isThirdParty && typeof B.isSearchAiFirstPartyRequest === "function" &&
                        B.isSearchAiFirstPartyRequest(details, reqHost, pageHost);

                    // 0) Local Network / Private-IP Port-Scan Guard
                    if (
                        (shieldState.lanGuard || shieldState.antiFingerprint) &&
                        pageHost &&
                        !B.isPrivateOrLanHost(pageHost) &&
                        B.isPrivateOrLanHost(reqHost)
                    ) {
                        B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_LAN", "Local Network Guard");
                        return { cancel: true };
                    }

                    // 0B) Third-party One-Tap Sign-In iframe/script killer
                    if (
                        shieldState.annoyances &&
                        isThirdParty &&
                        reqHost === "accounts.google.com" &&
                        details.url.includes("/gsi/")
                    ) {
                        B.queueBlockedStat(pageHost, false, reqHost, details.type);
                        B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_AD", "One-Tap Sign-In");
                        B.notifyElementCollapse(details);
                        return { cancel: true };
                    }

                    // 1) UH Shield Network Filtering
                    const rules = B.activeRules;
                    const lowerUrl = details.url.toLowerCase();
                    let urlTokens = null;
                    const getTokens = () => {
                        if (!urlTokens) urlTokens = B.tokenizeUrl(lowerUrl);
                        return urlTokens;
                    };

                    // 1A) $important rules
                    if (rules.importantRules.length > 0) {
                        for (let i = 0; i < rules.importantRules.length; i++) {
                            const r = rules.importantRules[i];
                            if (B.matchesStructuredRule(r, reqHost, lowerUrl, pageHost, isThirdParty, typeBit)) {
                                B.queueBlockedStat(pageHost, r.isTracker, reqHost, details.type);
                                B.queueRequestLog(pageHost, reqHost, details.url, details.type, r.isTracker ? "BLOCKED_TRACKER" : "BLOCKED_AD", "Important Rule");
                                const shim = B.resolveSmartRedirect(r, details, lowerUrl);
                                if (shim) return { redirectUrl: shim };
                                B.notifyElementCollapse(details);
                                return { cancel: true };
                            }
                        }
                    }

                    // 1B) @@ Exception rules
                    let isExempt = B.matchesDomainSet(reqHost, rules.exceptionDomains);
                    if (!isExempt && isThirdParty) {
                        isExempt = B.matchesDomainSet(reqHost, rules.thirdPartyExceptionDomains);
                    }
                    if (!isExempt && (rules.excByDomain.size > 0 || rules.excByToken.size > 0 || rules.excGeneric.length > 0)) {
                        const excMatch = B.findMatchingRuleInIndex(
                            rules.excByDomain,
                            rules.excByToken,
                            rules.excGeneric,
                            reqHost,
                            lowerUrl,
                            getTokens(),
                            pageHost,
                            isThirdParty,
                            typeBit
                        );
                        if (excMatch) isExempt = true;
                    }

                    if (!isExempt) {
                        const allowDomainFirstParty = shieldState.shieldLevel >= 2;

                        // 1C) CNAME-Cloaked First-Party Tracker Blocking + Async Unmasking
                        if (shieldState.cnameUnmask) {
                            const cnameHit = B.cnameBlockedHosts.get(reqHost);
                            if (cnameHit) {
                                B.queueBlockedStat(pageHost, cnameHit.isTracker !== false, reqHost, details.type);
                                B.queueRequestLog(
                                    pageHost,
                                    reqHost,
                                    details.url,
                                    details.type,
                                    "BLOCKED_CNAME",
                                    "CNAME -> " + (cnameHit.target || "tracker")
                                );
                                const cnameShim = B.resolveSmartRedirect(null, details, lowerUrl);
                                if (cnameShim) return { redirectUrl: cnameShim };
                                B.notifyElementCollapse(details);
                                return { cancel: true };
                            }
                            if (!isThirdParty && reqHost !== pageHost && reqHost.split(".").length >= 3) {
                                B.requestCnameResolve(reqHost);
                            }
                            if (allowDomainFirstParty && !isThirdParty && B.FIRST_PARTY_TRACKER_PATH_RE.test(details.url)) {
                                B.queueBlockedStat(pageHost, true, reqHost, details.type);
                                B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_TRACKER", "1st-Party Tracker Path");
                                const shim = B.resolveSmartRedirect(null, details, lowerUrl);
                                if (shim) return { redirectUrl: shim };
                                B.notifyElementCollapse(details);
                                return { cancel: true };
                            }
                        }

                        // 1D) Block subresources & iframes pointing to confirmed popunder/betting networks
                        if (isThirdParty && B.matchesDomainSet(reqHost, rules.popupDomains)) {
                            B.queueBlockedStat(pageHost, false, reqHost, details.type);
                            B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_AD", "Popunder Network");
                            B.notifyElementCollapse(details);
                            return { cancel: true };
                        }

                        // Ads BEFORE Trackers; always check redirect shims for SDK/media/VAST players
                        if ((allowDomainFirstParty || isThirdParty) && B.matchesDomainSet(reqHost, rules.adDomains)) {
                            B.queueBlockedStat(pageHost, false, reqHost, details.type);
                            B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_AD", "Ad Domain");
                            const shim = B.resolveSmartRedirect(null, details, lowerUrl);
                            if (shim) return { redirectUrl: shim };
                            B.notifyElementCollapse(details);
                            return { cancel: true };
                        }
                        if ((allowDomainFirstParty || isThirdParty) && B.matchesDomainSet(reqHost, rules.trackerDomains)) {
                            B.queueBlockedStat(pageHost, true, reqHost, details.type);
                            B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_TRACKER", "Tracker Domain");
                            const shim = B.resolveSmartRedirect(null, details, lowerUrl);
                            if (shim) return { redirectUrl: shim };
                            B.notifyElementCollapse(details);
                            return { cancel: true };
                        }
                        if (isThirdParty) {
                            if (B.matchesDomainSet(reqHost, rules.thirdPartyAdDomains)) {
                                B.queueBlockedStat(pageHost, false, reqHost, details.type);
                                B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_AD", "3P Ad Domain");
                                const shim = B.resolveSmartRedirect(null, details, lowerUrl);
                                if (shim) return { redirectUrl: shim };
                                B.notifyElementCollapse(details);
                                return { cancel: true };
                            }
                            if (B.matchesDomainSet(reqHost, rules.thirdPartyTrackerDomains)) {
                                B.queueBlockedStat(pageHost, true, reqHost, details.type);
                                B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_TRACKER", "3P Tracker Domain");
                                const shim = B.resolveSmartRedirect(null, details, lowerUrl);
                                if (shim) return { redirectUrl: shim };
                                B.notifyElementCollapse(details);
                                return { cancel: true };
                            }
                        }

                        if (rules.blockByDomain.size > 0 || rules.blockByToken.size > 0 || rules.blockGeneric.length > 0) {
                            const matched = B.findMatchingRuleInIndex(
                                rules.blockByDomain,
                                rules.blockByToken,
                                rules.blockGeneric,
                                reqHost,
                                lowerUrl,
                                getTokens(),
                                pageHost,
                                isThirdParty,
                                typeBit
                            );
                            if (matched) {
                                const allowInStandard = isThirdParty || matched.firstPartyOnly || (typeBit === B.TYPE_IMAGE) || (typeBit === B.TYPE_SUBDOCUMENT);
                                const allowFirstPartySearchAi = isSearchAi1P && !matched.firstPartyOnly && !B.FIRST_PARTY_TRACKER_PATH_RE.test(details.url);
                                if (!allowFirstPartySearchAi && (shieldState.shieldLevel >= 2 || allowInStandard)) {
                                    B.queueBlockedStat(pageHost, matched.isTracker, reqHost, details.type);
                                    B.queueRequestLog(
                                        pageHost,
                                        reqHost,
                                        details.url,
                                        details.type,
                                        matched.isTracker ? "BLOCKED_TRACKER" : "BLOCKED_AD",
                                        "Filter Rule"
                                    );
                                    const shim = B.resolveSmartRedirect(matched, details, lowerUrl);
                                    if (shim) return { redirectUrl: shim };
                                    B.notifyElementCollapse(details);
                                    return { cancel: true };
                                }
                            }
                        }
                    }

                    // 2) 3-Tier Smart JavaScript Blocking (Opt-In)
                    if (shieldState.smartBlockJs && typeBit === B.TYPE_SCRIPT && isThirdParty) {
                        const jsSiteAllowed = pageHost && (
                            shieldState.jsAllowOnceHosts.has(pageHost) ||
                            shieldState.jsAllowAlwaysHosts.has(pageHost)
                        );
                        if (!jsSiteAllowed && !B.isEssentialSmartJsHost(reqHost, pageHost, details.url)) {
                            B.recordBlockedScript(details.tabId, pageHost, reqHost);
                            B.queueRequestLog(pageHost, reqHost, details.url, details.type, "BLOCKED_TRACKER", "Smart JS Filter");
                            return { cancel: true };
                        }
                    }

                    // 3) ClearURLs + $removeparam on sub_frame & xmlhttprequest GET (never mutate signed media or 1P search AI requests)
                    if (
                        details.method === "GET" &&
                        (details.type === "sub_frame" || details.type === "xmlhttprequest" || details.type === "fetch") &&
                        details.url.includes("?") &&
                        !isMediaSegment &&
                        !isSearchAi1P &&
                        !SIGNED_MEDIA_URL_RE.test(details.url)
                    ) {
                        let nextSub = details.url;
                        if (shieldState.clearUrls) {
                            const cleanedSub = B.cleanTrackingUrl(nextSub, false);
                            if (cleanedSub) nextSub = cleanedSub;
                        }
                        const rpSub = B.applyRemoveParamRules(nextSub, pageHost);
                        if (rpSub) nextSub = rpSub;
                        if (nextSub !== details.url) {
                            return { redirectUrl: nextSub };
                        }
                    }

                    const unresolvedFirstPartySub = shieldState.cnameUnmask &&
                        !isThirdParty &&
                        reqHost !== pageHost &&
                        reqHost.split(".").length >= 3 &&
                        !B.cnameBlockedHosts.has(reqHost);
                    if (cacheableStatic && staticCacheKey && !unresolvedFirstPartySub) {
                        putAllowCache(staticCacheKey);
                    }
                    if (!isMediaSegment) {
                        detectStandaloneMediaUrl(details, pageUrl, "", 0);
                        if (isThirdParty || details.type === "script" || details.type === "xmlhttprequest" || details.type === "fetch" || details.type === "sub_frame") {
                            B.queueRequestLog(pageHost, reqHost, details.url, details.type, "ALLOWED", isThirdParty ? "3P" : "1P");
                        }
                    }
                } catch (_e) {}
                return {};
            },
            { urls: ["http://*/*", "https://*/*"] },
            ["blocking"]
        );
    }

    const recentMediaEmitCache = new Map();

    let compiledSniffer = buildCompiledSniffer(shieldState.snifferRules || null);

    function safeRegexList(list) {
        const out = [];
        if (!Array.isArray(list)) return out;
        for (let i = 0; i < list.length; i++) {
            try { out.push(new RegExp(String(list[i]), "i")); } catch (_e) {}
        }
        return out;
    }

    function buildCompiledSniffer(raw) {
        const cfg = raw && typeof raw === "object" ? raw : {};
        return {
            excludeExtensions: new Set(Array.isArray(cfg.excludeExtensions) ? cfg.excludeExtensions : ["ts", "m4s", "cmfa", "cmfv", "fmp4", "key", "jpg", "jpeg", "png", "gif", "webp", "svg", "ico", "css", "js", "woff", "woff2", "ttf", "otf", "wasm", "map"]),
            streamExtensions: new Set(Array.isArray(cfg.streamOnlyExtensions) ? cfg.streamOnlyExtensions : ["m3u8", "m3u", "mpd", "mp4", "m4v", "webm", "mkv", "mov", "flv", "avi", "m4a", "mp3", "aac", "ogg", "opus", "flac", "wav"]),
            subtitleExtensions: new Set(Array.isArray(cfg.subtitleExtensions) ? cfg.subtitleExtensions : ["vtt", "srt", "ttml", "dfxp", "ass", "ssa", "sbv", "srv1", "srv2", "srv3", "json3", "lrc"]),
            excludeUrlRegexes: safeRegexList(cfg.excludeUrlPatterns),
            hlsMimeHints: Array.isArray(cfg.hlsMimeHints) ? cfg.hlsMimeHints : ["application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl"],
            dashMimeHints: Array.isArray(cfg.dashMimeHints) ? cfg.dashMimeHints : ["application/dash+xml"],
            subtitleMimeHints: Array.isArray(cfg.subtitleMimeHints) ? cfg.subtitleMimeHints : ["text/vtt", "application/ttml", "application/x-subrip", "text/srt", "text/x-ssa", "text/x-ass"],
            hlsUrlRegexes: safeRegexList(cfg.hlsUrlPatterns),
            dashUrlRegexes: safeRegexList(cfg.dashUrlPatterns),
            subtitleUrlRegexes: safeRegexList(cfg.subtitleUrlPatterns),
            minVideoBytes: Number(cfg.minVideoBytes) > 0 ? Number(cfg.minVideoBytes) : 32768
        };
    }

    B.applySnifferRules = function (rawRules) {
        compiledSniffer = buildCompiledSniffer(rawRules);
    };

    // Also load bundled rules file once at startup so sniffing uses full rules even before native config commit
    try {
        if (api.runtime && api.runtime.getURL && typeof fetch === "function") {
            fetch(api.runtime.getURL("uh_sniffer_rules.json"))
                .then((r) => (r && r.ok ? r.json() : null))
                .then((j) => { if (j && !shieldState.snifferRules) compiledSniffer = buildCompiledSniffer(j); })
                .catch(() => {});
        }
    } catch (_e) {}

    function extractExtFromPath(text) {
        if (!text) return "";
        const clean = String(text).split("?")[0].split("#")[0].toLowerCase();
        const slash = clean.lastIndexOf("/");
        const leaf = slash >= 0 ? clean.slice(slash + 1) : clean;
        const dot = leaf.lastIndexOf(".");
        if (dot <= 0 || dot >= leaf.length - 1) return "";
        const ext = leaf.slice(dot + 1);
        return ext.length <= 8 ? ext : "";
    }

    function matchesAnyRegex(list, text) {
        for (let i = 0; i < list.length; i++) {
            if (list[i].test(text)) return true;
        }
        return false;
    }

    function classifyMediaHint(url, type, mime, dispFilename) {
        const lower = String(url || "").toLowerCase();
        const m = String(mime || "").split(";")[0].trim().toLowerCase();
        const urlExt = extractExtFromPath(lower);
        const dispExt = extractExtFromPath(dispFilename || "");
        const ext = dispExt || urlExt;

        if (ext && compiledSniffer.excludeExtensions.has(ext) && !m.includes("mpegurl") && !m.includes("dash")) {
            return "";
        }
        if (type !== "media" && matchesAnyRegex(compiledSniffer.excludeUrlRegexes, lower) && !m.includes("mpegurl") && !m.includes("dash")) {
            return "";
        }

        if (
            compiledSniffer.hlsMimeHints.some((h) => m.includes(h)) ||
            ext === "m3u8" ||
            matchesAnyRegex(compiledSniffer.hlsUrlRegexes, lower) ||
            (/(?:^|\/)(?:master|playlist|index)\.txt(\?|#|$)/i.test(lower) && m.includes("text/"))
        ) {
            return "hls";
        }
        if (
            compiledSniffer.dashMimeHints.some((h) => m.includes(h)) ||
            ext === "mpd" ||
            matchesAnyRegex(compiledSniffer.dashUrlRegexes, lower)
        ) {
            return "dash";
        }
        if (
            compiledSniffer.subtitleMimeHints.some((h) => m.includes(h)) ||
            (ext && compiledSniffer.subtitleExtensions.has(ext)) ||
            matchesAnyRegex(compiledSniffer.subtitleUrlRegexes, lower) ||
            (/[?&]fmt=(vtt|srt|ttml|srv[123]|json3)\b/i.test(lower) && (lower.includes("timedtext") || lower.includes("caption") || lower.includes("sub")))
        ) {
            return "subtitle";
        }
        if (PURE_SEGMENT_CHUNK_RE.test(lower)) return "";
        if (type !== "media" && /(?:\/|^)(?:seg|chunk|frag)[-_]?\d+\b/i.test(lower)) return "";
        if (m.startsWith("audio/") || ext === "m4a" || ext === "mp3" || ext === "ogg" || ext === "opus" || ext === "aac" || ext === "flac" || ext === "wav") {
            return "audio";
        }
        if (type === "media" || m.startsWith("video/") || ext === "mp4" || ext === "webm" || ext === "m4v" || ext === "mov" || ext === "mkv" || ext === "flv") {
            return "video";
        }
        if (lower.includes("/videoplayback") && (m.startsWith("application/octet-stream") || m.includes("video") || m.includes("audio") || !m)) {
            return (m.includes("audio") || lower.includes("mime=audio")) ? "audio" : "video";
        }
        if (ext && compiledSniffer.streamExtensions.has(ext)) {
            return "video";
        }
        return "";
    }

    function parseContentDispositionFilename(val) {
        const s = String(val || "").trim();
        if (!s) return "";
        const star = s.match(/filename\*\s*=\s*(?:UTF-8''|[^']*'')([^;\r\n]+)/i);
        if (star && star[1]) {
            try { return decodeURIComponent(star[1].trim().replace(/^["']|["']$/g, "")); } catch (_e) {}
        }
        const plain = s.match(/filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;\r\n]+)/i);
        if (plain) return String(plain[1] || plain[2] || "").trim();
        return "";
    }

    function parseResponseMediaMeta(respHeaders) {
        let len = 0;
        let rangeTotal = 0;
        let contentType = "";
        let acceptRanges = "";
        let filename = "";
        for (let i = 0; i < respHeaders.length; i++) {
            const h = respHeaders[i];
            if (!h || !h.name || !h.value) continue;
            const ln = h.name.toLowerCase();
            if (ln === "content-type") {
                contentType = String(h.value || "");
            } else if (ln === "accept-ranges") {
                acceptRanges = String(h.value || "").trim().toLowerCase();
            } else if (ln === "content-disposition") {
                filename = parseContentDispositionFilename(h.value);
            } else if (ln === "content-range") {
                const slash = String(h.value).lastIndexOf("/");
                if (slash >= 0) {
                    const parsed = parseInt(String(h.value).slice(slash + 1).trim(), 10);
                    if (Number.isFinite(parsed) && parsed > 0) rangeTotal = parsed;
                }
            } else if (ln === "content-length") {
                const parsed = parseInt(String(h.value).trim(), 10);
                if (Number.isFinite(parsed) && parsed > 0) len = parsed;
            }
        }
        return {
            contentType,
            contentLength: rangeTotal > 0 ? rangeTotal : len,
            acceptRanges: acceptRanges || (rangeTotal > 0 ? "bytes" : ""),
            filename
        };
    }

    function collectHeadersForUrl(url) {
        const host = B.normalizeHost(url);
        const hostHdrs = (host && B.recentHostMediaHeaders && B.recentHostMediaHeaders.get(host)) || null;
        const exactHdrs = (B.recentMediaHeaders && B.recentMediaHeaders.get(url)) || null;
        if (!hostHdrs && !exactHdrs) return {};
        return Object.assign({}, hostHdrs || {}, exactHdrs || {});
    }

    function extractUrlMediaMeta(rawUrl, kind) {
        const out = { itag: "", vpMime: "", clen: 0, langCode: "", label: "", isAuto: false };
        try {
            const u = new URL(rawUrl);
            const lower = rawUrl.toLowerCase();
            if (lower.includes("/videoplayback")) {
                out.itag = u.searchParams.get("itag") || "";
                out.vpMime = u.searchParams.get("mime") || "";
                const cl = parseInt(u.searchParams.get("clen") || "0", 10);
                if (Number.isFinite(cl) && cl > 0) out.clen = cl;
            }
            if (kind === "subtitle") {
                out.langCode = (u.searchParams.get("tlang") || u.searchParams.get("lang") || u.searchParams.get("hl") || "").trim();
                out.label = (u.searchParams.get("name") || "").trim();
                out.isAuto = (u.searchParams.get("kind") || "").toLowerCase() === "asr";
            }
        } catch (_e) {}
        return out;
    }

    function detectStandaloneMediaUrl(details, pageUrl, contentType, contentLength, acceptRanges, dispFilename) {
        if (!details || !details.url) return;
        if (shieldState.deepSniffer === false && details.type !== "media") return;
        const kind = classifyMediaHint(details.url, details.type, contentType, dispFilename);
        if (!kind) return;
        if ((kind === "video" || kind === "audio") && contentLength > 0 && contentLength < compiledSniffer.minVideoBytes && !details.url.includes("/videoplayback")) {
            // Skip tiny probe/tracking/thumbnail binaries flagged only by generic header
            if (details.type !== "media") return;
        }
        const tabId = (typeof details.tabId === "number") ? details.tabId : -1;
        const urlMeta = extractUrlMediaMeta(details.url, kind);
        const resolvedLen = Math.max(contentLength || 0, urlMeta.clen || 0);
        const cacheKey = tabId + "|" + details.url;
        const now = Date.now();
        const prev = recentMediaEmitCache.get(cacheKey);
        const capturedHeaders = collectHeadersForUrl(details.url);
        const hasHeaders = Object.keys(capturedHeaders).length > 0;
        const hasNewMeta = Boolean(contentType) || (resolvedLen > 0) || hasHeaders || Boolean(dispFilename);
        if (prev) {
            const age = now - prev.ts;
            const upgraded = (!prev.hadMeta && hasNewMeta) || (resolvedLen > prev.len);
            if (!upgraded && age < 8000) return;
            if (upgraded && age < 150) return;
        }
        if (recentMediaEmitCache.size > 360) recentMediaEmitCache.clear();
        recentMediaEmitCache.set(cacheKey, {
            ts: now,
            hadMeta: hasNewMeta,
            len: Math.max(prev ? prev.len : 0, resolvedLen)
        });
        const finalPageUrl = pageUrl || details.documentUrl || details.originUrl || "";
        try {
            api.runtime.sendNativeMessage("uhApp", {
                type: "MEDIA_STREAM_DETECTED",
                kind: kind,
                tabId: tabId,
                url: details.url,
                pageUrl: finalPageUrl,
                referer: details.documentUrl || details.originUrl || finalPageUrl || "",
                mime: contentType || urlMeta.vpMime || "",
                itag: urlMeta.itag,
                langCode: urlMeta.langCode,
                label: urlMeta.label || dispFilename || "",
                isAuto: urlMeta.isAuto,
                acceptRanges: acceptRanges || "",
                contentLength: resolvedLen,
                headers: capturedHeaders
            }).catch(() => {});
        } catch (_e) {}
    }

    // 4A) Blocking $csp=... response header injection strictly on document frames only
    if (api.webRequest && api.webRequest.onHeadersReceived) {
        api.webRequest.onHeadersReceived.addListener(
            (details) => {
                try {
                    if (!details || shieldState.shieldLevel === 0) return {};
                    const rules = B.activeRules;
                    if (!rules || !rules.cspRules || rules.cspRules.length === 0) return {};

                    const reqHost = B.normalizeHost(details.url || "");
                    if (!reqHost || B.isCaptchaOrChallengeUrl(details.url, reqHost)) return {};
                    const tabUrl = (typeof details.tabId === "number" && details.tabId >= 0) ? (B.tabUrlMap.get(details.tabId) || "") : "";
                    const pageHost = details.type === "main_frame" ? reqHost : (B.normalizeHost(tabUrl) || reqHost);
                    if (B.isHostPaused(pageHost) || B.isHostPaused(reqHost)) return {};

                    const directives = B.matchCspRules(rules.cspRules, reqHost, String(details.url || "").toLowerCase(), pageHost);
                    if (!directives || directives.length === 0) return {};

                    const respHeaders = Array.isArray(details.responseHeaders) ? details.responseHeaders : [];
                    const headers = respHeaders.slice();
                    for (let i = 0; i < directives.length; i++) {
                        headers.push({ name: "Content-Security-Policy", value: directives[i] });
                    }
                    return { responseHeaders: headers };
                } catch (_e) {
                    return {};
                }
            },
            { urls: ["http://*/*", "https://*/*"], types: ["main_frame", "sub_frame"] },
            ["blocking", "responseHeaders"]
        );

        // 4B) Non-blocking media & subtitle observer without stalling playback chunks
        api.webRequest.onHeadersReceived.addListener(
            (details) => {
                try {
                    if (!details || !details.url) return;
                    if (PURE_SEGMENT_CHUNK_RE.test(details.url)) return;
                    const respHeaders = Array.isArray(details.responseHeaders) ? details.responseHeaders : [];
                    const meta = parseResponseMediaMeta(respHeaders);
                    const hasTab = typeof details.tabId === "number" && details.tabId >= 0;
                    const tabUrl = hasTab ? (B.tabUrlMap.get(details.tabId) || "") : "";
                    detectStandaloneMediaUrl(details, tabUrl, meta.contentType, meta.contentLength, meta.acceptRanges, meta.filename);
                } catch (_e) {}
            },
            { urls: ["http://*/*", "https://*/*"], types: ["media", "xmlhttprequest", "fetch", "object", "other"] },
            ["responseHeaders"]
        );
    }
})(globalThis.__uhBg);
