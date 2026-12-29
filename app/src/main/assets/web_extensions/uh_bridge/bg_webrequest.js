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

    function classifyMediaHint(url, type, mime) {
        const lower = String(url || "").toLowerCase();
        const m = String(mime || "").toLowerCase();
        if (m.includes("mpegurl") || m.includes("x-mpegurl") || /\.m3u8(\?|#|$)/i.test(lower) || /\/m3u8(\/|\?|#|$)/i.test(lower) || /[?&](?:type|format|ext)=m3u8\b/i.test(lower)) return "hls";
        if (m.includes("dash+xml") || /\.mpd(\?|#|$)/i.test(lower) || /[?&](?:type|format|ext)=mpd\b/i.test(lower)) return "dash";
        if (/\.vtt(\?|#|$)|\.srt(\?|#|$)|\.ttml(\?|#|$)|\.ass(\?|#|$)/i.test(lower) || m.startsWith("text/vtt")) return "subtitle";
        if (/\.(ts|m4s|cmf[av]|key)(\?|#|$)/i.test(lower)) return "";
        if (type !== "media" && /(?:\/|^)(?:seg|chunk|frag)[-_]?\d+\b/i.test(lower) && !m.includes("mpegurl") && !m.includes("dash")) return "";
        if (m.startsWith("audio/") || /\.(m4a|mp3|ogg|opus|aac|flac)(\?|#|$)/i.test(lower)) return "audio";
        if (type === "media" || m.startsWith("video/") || /\.(mp4|webm|m4v|mov|mkv)(\?|#|$)/i.test(lower)) return "video";
        if (lower.includes("/videoplayback") && (m.startsWith("application/octet-stream") || m.includes("video") || m.includes("audio"))) {
            return m.includes("audio") ? "audio" : "video";
        }
        return "";
    }

    function parseResponseContentLength(respHeaders) {
        let len = 0;
        let rangeTotal = 0;
        for (let i = 0; i < respHeaders.length; i++) {
            const h = respHeaders[i];
            if (!h || !h.name || !h.value) continue;
            const ln = h.name.toLowerCase();
            if (ln === "content-range") {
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
        return rangeTotal > 0 ? rangeTotal : len;
    }

    function collectHeadersForUrl(url) {
        const host = B.normalizeHost(url);
        const hostHdrs = (host && B.recentHostMediaHeaders && B.recentHostMediaHeaders.get(host)) || null;
        const exactHdrs = (B.recentMediaHeaders && B.recentMediaHeaders.get(url)) || null;
        if (!hostHdrs && !exactHdrs) return {};
        return Object.assign({}, hostHdrs || {}, exactHdrs || {});
    }

    function detectStandaloneMediaUrl(details, pageUrl, contentType, contentLength) {
        if (!details || !details.url) return;
        const kind = classifyMediaHint(details.url, details.type, contentType);
        if (!kind) return;
        const tabId = (typeof details.tabId === "number") ? details.tabId : -1;
        const cacheKey = tabId + "|" + details.url;
        const now = Date.now();
        const prev = recentMediaEmitCache.get(cacheKey);
        const capturedHeaders = collectHeadersForUrl(details.url);
        const hasHeaders = Object.keys(capturedHeaders).length > 0;
        const hasNewMeta = Boolean(contentType) || (contentLength > 0) || hasHeaders;
        if (prev) {
            const age = now - prev.ts;
            const upgraded = (!prev.hadMeta && hasNewMeta) || (contentLength > prev.len);
            if (!upgraded && age < 8000) return;
            if (upgraded && age < 150) return;
        }
        if (recentMediaEmitCache.size > 260) recentMediaEmitCache.clear();
        recentMediaEmitCache.set(cacheKey, {
            ts: now,
            hadMeta: hasNewMeta,
            len: Math.max(prev ? prev.len : 0, contentLength || 0)
        });
        const lowerUrlForItag = String(details.url || "");
        let itag = "";
        let vpMime = "";
        if (lowerUrlForItag.toLowerCase().includes("/videoplayback")) {
            try {
                const u = new URL(lowerUrlForItag);
                itag = u.searchParams.get("itag") || "";
                vpMime = u.searchParams.get("mime") || "";
            } catch (_e) {}
        }
        try {
            api.runtime.sendNativeMessage("uhApp", {
                type: "MEDIA_STREAM_DETECTED",
                kind: kind,
                tabId: tabId,
                url: details.url,
                pageUrl: pageUrl || details.documentUrl || details.originUrl || "",
                referer: details.documentUrl || details.originUrl || pageUrl || "",
                mime: contentType || vpMime || "",
                itag: itag,
                contentLength: contentLength || 0,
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

        // 4B) Non-blocking media Content-Type & Content-Length observer so videoplayback variants are inspected without stalling chunks
        api.webRequest.onHeadersReceived.addListener(
            (details) => {
                try {
                    if (!details || !details.url) return;
                    if (PURE_SEGMENT_CHUNK_RE.test(details.url)) return;
                    const respHeaders = Array.isArray(details.responseHeaders) ? details.responseHeaders : [];
                    let ct = "";
                    for (let i = 0; i < respHeaders.length; i++) {
                        const h = respHeaders[i];
                        if (h && h.name && h.name.toLowerCase() === "content-type") {
                            ct = String(h.value || "");
                            break;
                        }
                    }
                    const clen = parseResponseContentLength(respHeaders);
                    const hasTab = typeof details.tabId === "number" && details.tabId >= 0;
                    const tabUrl = hasTab ? (B.tabUrlMap.get(details.tabId) || "") : "";
                    detectStandaloneMediaUrl(details, tabUrl, ct, clen);
                } catch (_e) {}
            },
            { urls: ["http://*/*", "https://*/*"], types: ["media", "xmlhttprequest", "fetch", "object", "other"] },
            ["responseHeaders"]
        );
    }
})(globalThis.__uhBg);
