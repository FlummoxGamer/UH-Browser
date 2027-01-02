// -----------------------------------------------------------------------------
// UH Bridge Background Host: Runtime Message Dispatcher
// Delegates native port routing to bg_port_router.js and translation racing
// to bg_translate.js.
// -----------------------------------------------------------------------------
(function (B) {
    if (!B) return;

    const api = B.api;

    const ALLOWED_NATIVE_CALL_TYPES = new Set([
        "GM_setValue", "GM_deleteValue", "GM_setValues", "GM_deleteValues",
        "GM_xmlhttpRequest", "GM_download", "SAVE_BLOB", "GM_openInTab",
        "GM_setClipboard", "GM_notification", "GM_registerMenuCommand",
        "GM_unregisterMenuCommand", "GM_log", "USERSCRIPT_LOG",
        "USERSCRIPT_INSTALL_PROMPT", "DEVTOOLS_STATE",
        "READER_ELIGIBILITY", "READER_ENTERED", "READER_CONTENT_REFRESHED",
        "READER_EXITED", "READER_UNAVAILABLE", "READER_OPEN_CONTROLS",
        "READER_OPEN_TRANSLATE", "READER_TOGGLE_FULLSCREEN",
        "READER_SET_FULLSCREEN", "READER_TOGGLE_PAGE_MODE",
        "READER_TTS_TOGGLE", "READER_TTS_FROM_INDEX", "READER_PROGRESS_UPDATE",
        "ONLINE_TRANSLATE_BATCH", "ONLINE_TRANSLATE_ACK",
        "ONLINE_TRANSLATE_PROGRESS", "ONLINE_TRANSLATE_DONE",
        "JS_BLOCKED_REPORT", "REPORT", "CAPTURE_EVENT"
    ]);

    B.ensureNativePort();

    try {
        if (api.storage && api.storage.local && api.storage.local.get) {
            api.storage.local.get("__uh_privacy_ext_cfg").then((res) => {
                const cached = res && res.__uh_privacy_ext_cfg;
                if (cached && typeof cached === "object" && cached.fpSessionSalt) {
                    if (!B.shieldState.fpSessionSalt) {
                        B.shieldState.fpSessionSalt = String(cached.fpSessionSalt);
                    }
                }
            }).catch(() => {});
        }
    } catch (_e) {}

    api.runtime.sendNativeMessage("uhApp", { type: "GET_PRIVACY_RUNTIME" })
        .then((cfg) => { if (cfg) B.applySettingsObject(cfg); })
        .catch(() => {});

    if (typeof B.bootstrapUserscriptRegistry === "function") {
        setTimeout(() => B.bootstrapUserscriptRegistry(0), 450);
    }

    api.runtime.onMessage.addListener((message, sender) => {
        if (!message) return undefined;
        B.ensureNativePort();

        const msgHost = B.normalizeHost(message.url || "");
        const userPaused = B.isHostPaused(msgHost);

        if (message.type === "UH_SPA_URL_CHANGED") {
            const tabId = sender && sender.tab && typeof sender.tab.id === "number" ? sender.tab.id : -1;
            const frameId = sender && typeof sender.frameId === "number" ? sender.frameId : 0;
            const isTop = message.isTop !== false && frameId === 0;
            const nextUrl = String(message.url || "");
            if (isTop && nextUrl) {
                if (tabId >= 0) B.tabUrlMap.set(tabId, nextUrl);
                if (msgHost) B.activeMainHost = msgHost;
                api.runtime.sendNativeMessage("uhApp", {
                    type: "PAGE_SPA_NAVIGATED",
                    url: nextUrl,
                    host: msgHost || ""
                }).catch(() => {});
            }
            if (typeof B.manualRunUserscripts === "function" && tabId >= 0 && nextUrl) {
                return B.manualRunUserscripts(tabId, frameId, nextUrl, isTop);
            }
            return Promise.resolve(true);
        }
        if (message.type === "UH_USERSCRIPT_MANUAL_RUN") {
            const tabId = sender && sender.tab && typeof sender.tab.id === "number" ? sender.tab.id : -1;
            const frameId = sender && typeof sender.frameId === "number" ? sender.frameId : 0;
            if (typeof B.manualRunUserscripts === "function" && tabId >= 0) {
                return B.manualRunUserscripts(tabId, frameId, message.url || "", message.isTop !== false);
            }
            return Promise.resolve(false);
        }
        if (message.type === "UH_USERSCRIPT_BOOT_HOOKS") {
            const tabId = sender && sender.tab && typeof sender.tab.id === "number" ? sender.tab.id : -1;
            if (typeof B.injectBootHooksIfActive === "function" && tabId >= 0) {
                return B.injectBootHooksIfActive(tabId, message.url || "");
            }
            return Promise.resolve(false);
        }
        if (message.type === "UH_GET_SCRIPTS") {
            return api.runtime.sendNativeMessage("uhApp", {
                type: "GET_SCRIPTS",
                url: message.url || "",
                isTop: message.isTop !== false
            }).catch(() => null);
        }
        if (message.type === "UH_INSERT_CSS" && message.css && sender && sender.tab && typeof sender.tab.id === "number") {
            const opts = { code: String(message.css), cssOrigin: "user" };
            if (typeof sender.frameId === "number") opts.frameId = sender.frameId;
            return api.tabs.insertCSS(sender.tab.id, opts).then(() => true).catch(() => false);
        }
        if (message.type === "UH_GM_COOKIE") {
            return typeof B.handleGmCookie === "function"
                ? B.handleGmCookie(message.op, message.details || {}, message.pageUrl || "", sender, message.script || "")
                : Promise.resolve({ error: "Cookie handler unavailable" });
        }
        if (message.type === "UH_GM_TAB") {
            const tabId = sender && sender.tab && typeof sender.tab.id === "number" ? sender.tab.id : -1;
            const isPrivate = Boolean(sender && sender.tab && sender.tab.incognito === true);
            return typeof B.handleGmTab === "function"
                ? B.handleGmTab(message.op, tabId, message.script || "", message.tabObj, isPrivate)
                : Promise.resolve({});
        }
        if (message.type === "UH_USERSCRIPT_INSTALL_URL" && message.url) {
            return typeof B.fetchUserscriptForInstall === "function"
                ? B.fetchUserscriptForInstall(String(message.url))
                : Promise.resolve({ ok: false });
        }
        if (message.type === "UH_GET_PAGE_PROTECT") {
            const tabUrl = (sender && sender.tab && sender.tab.url) || message.url || "";
            const topHost = B.normalizeHost(tabUrl);
            const topOriginBase = topHost ? B.getRegistrableBase(topHost) : "";
            return api.runtime.sendNativeMessage("uhApp", {
                type: "GET_PAGE_PROTECT",
                url: message.url || ""
            }).then((cfg) => {
                if (!cfg) return null;
                const withPartition = Object.assign({}, cfg, {
                    topHost,
                    topOriginBase,
                    fpSessionSalt: cfg.fpSessionSalt || B.shieldState.fpSessionSalt || ""
                });
                if (!userPaused) return withPartition;
                return Object.assign({}, withPartition, {
                    shieldLevel: 0,
                    paused: true,
                    cosmetics: [],
                    procedural: [],
                    scriptlets: [],
                    styleRules: [],
                    removeSelectors: [],
                    annoyances: false,
                    cookieBanners: false,
                    blockPopups: false,
                    antiFingerprint: false
                });
            }).catch(() => null);
        }
        if (message.type === "UH_PLAYER_INTERACTION") {
            if (sender && sender.tab && typeof sender.tab.id === "number" && typeof B.recordPlayerInteraction === "function") {
                B.recordPlayerInteraction(sender.tab.id);
            }
            return Promise.resolve(true);
        }
        if (message.type === "UH_CHECK_POPUP_URL") {
            const tabId = sender && sender.tab && typeof sender.tab.id === "number" ? sender.tab.id : -1;
            const blocked = B.isBlockedPopunderUrl(message.url || "", message.openerHost || "", tabId);
            if (blocked) {
                B.queueBlockedStat(message.openerHost || "", false, B.normalizeHost(message.url || ""), "popup_check");
                B.notifyBlockedRedirect(message.openerHost || "", message.url || "", true);
            }
            return Promise.resolve({ blocked });
        }
        if (message.type === "UH_BLOCKED_REDIRECT") {
            const targetUrl = message.targetUrl || "";
            const sourceHost = message.sourceHost || B.activeMainHost || "";
            const targetHost = B.normalizeHost(targetUrl) || "ad-redirect";
            B.queueBlockedStat(sourceHost, false, targetHost, "scriptlet_redirect");
            if (targetUrl) {
                B.notifyBlockedRedirect(sourceHost, targetUrl, message.isPopupTab === true);
            }
            return Promise.resolve(true);
        }
        if (message.type === "UH_CONTENT_BLOCKED_AD") {
            B.queueBlockedStat(message.host || B.activeMainHost, false, message.host || "cosmetic", "cosmetic");
            return Promise.resolve(true);
        }
        if (message.type === "UH_ADD_CUSTOM_RULE" && message.rule) {
            return api.runtime.sendNativeMessage("uhApp", {
                type: "ADD_CUSTOM_RULE",
                rule: String(message.rule)
            }).catch(() => false);
        }
        if (message.type === "UH_MEDIA_STATE") {
            const stateTabId = (sender && sender.tab && typeof sender.tab.id === "number") ? sender.tab.id : -1;
            const stateFrameId = (sender && typeof sender.frameId === "number") ? sender.frameId : 0;
            const stateTabActive = !(sender && sender.tab && sender.tab.active === false);
            const statePrivate = Boolean(sender && sender.tab && sender.tab.incognito === true);
            const stateTopUrl = (sender && sender.tab && sender.tab.url) ||
                (stateTabId >= 0 ? (B.tabUrlMap.get(stateTabId) || "") : "") ||
                "";
            api.runtime.sendNativeMessage("uhApp", {
                type: "MEDIA_STATE_UPDATE",
                tabId: stateTabId,
                frameId: stateFrameId,
                frameToken: String(message.frameToken || ""),
                isTopFrame: message.isTopFrame === true || stateFrameId === 0,
                tabActive: stateTabActive,
                isPrivate: statePrivate,
                active: message.active !== false,
                title: message.title || "",
                artist: message.artist || "",
                artworkUrl: message.artworkUrl || "",
                pageUrl: message.pageUrl || "",
                topPageUrl: stateTopUrl,
                streamUrl: message.streamUrl || "",
                playing: message.playing === true,
                buffering: message.buffering === true,
                hasUserStartedPlayback: message.hasUserStartedPlayback === true,
                muted: message.muted === true,
                audioOnly: message.audioOnly === true,
                isScrolling: message.isScrolling === true,
                interactedAtMs: Number(message.interactedAtMs) || 0,
                playbackRate: Number(message.playbackRate) || 1,
                aspectMode: String(message.aspectMode || "fit"),
                audioBoostPercent: Number(message.audioBoostPercent) || 100,
                audioBoostSupported: message.audioBoostSupported === true,
                hasVideo: message.hasVideo === true,
                videoReady: message.videoReady === true,
                videoInViewport: message.videoInViewport !== false,
                playerControlsVisible: message.playerControlsVisible === true,
                isDocumentFullscreen: message.isDocumentFullscreen === true,
                videoRect: message.videoRect || null,
                durationSec: Number(message.durationSec) || 0,
                positionSec: Number(message.positionSec) || 0,
                videoWidth: Number(message.videoWidth) || 0,
                videoHeight: Number(message.videoHeight) || 0,
                subtitles: Array.isArray(message.subtitles) ? message.subtitles : [],
                audioTracks: Array.isArray(message.audioTracks) ? message.audioTracks : []
            }).catch(() => {});
            return Promise.resolve(true);
        }
        if (message.type === "UH_WEB_OVERLAY_TOUCH") {
            api.runtime.sendNativeMessage("uhApp", {
                type: "WEB_OVERLAY_TOUCH",
                active: message.active === true
            }).catch(() => {});
            return Promise.resolve(true);
        }
        if (message.type === "UH_PIP_ISOLATED") {
            api.runtime.sendNativeMessage("uhApp", {
                type: "PIP_ISOLATION_ACK",
                enabled: message.enabled === true
            }).catch(() => {});
            return Promise.resolve(true);
        }
        if (message.type === "UH_GET_WEB_SUBTITLE_STYLE") {
            if (!B.webSubtitleStyleConfig) return Promise.resolve(null);
            const senderTabUrl = (sender && sender.tab && sender.tab.url) ? String(sender.tab.url) : "";
            const topHost = B.normalizeHost(senderTabUrl) || B.activeMainHost || "";
            return Promise.resolve(Object.assign({}, B.webSubtitleStyleConfig, { topHost: topHost }));
        }
        if (message.type === "UH_MEDIA_STREAM_FOUND" && message.url) {
            const url = String(message.url || "").trim();
            const streamTabId = (sender && sender.tab && typeof sender.tab.id === "number") ? sender.tab.id : -1;
            const topTabUrl = (sender && sender.tab && sender.tab.url) ||
                (streamTabId >= 0 ? (B.tabUrlMap.get(streamTabId) || "") : "") ||
                String(message.pageUrl || "");
            const frameReferer = String(message.referer || message.pageUrl || topTabUrl || "");
            const urlHost = B.normalizeHost(url);
            const hostHdrs = (urlHost && B.recentHostMediaHeaders && B.recentHostMediaHeaders.get(urlHost)) || {};
            const exactHdrs = (B.recentMediaHeaders && B.recentMediaHeaders.get(url)) || {};
            const captured = Object.assign({}, hostHdrs, exactHdrs);
            api.runtime.sendNativeMessage("uhApp", {
                type: "MEDIA_STREAM_DETECTED",
                kind: String(message.kind || "video"),
                tabId: streamTabId,
                url: url,
                pageUrl: topTabUrl,
                referer: frameReferer,
                mime: String(message.mime || ""),
                langCode: String(message.langCode || ""),
                label: String(message.label || ""),
                isAuto: message.isAuto === true,
                headers: captured
            }).catch(() => {});
            return Promise.resolve(true);
        }
        if (message.type === "UH_MEDIA_SNIFF_BUNDLE" && message.bundle) {
            const b = message.bundle;
            const bundleTabId = (sender && sender.tab && typeof sender.tab.id === "number") ? sender.tab.id : -1;
            const topTabUrl = (sender && sender.tab && sender.tab.url) ||
                (bundleTabId >= 0 ? (B.tabUrlMap.get(bundleTabId) || "") : "") ||
                String(b.pageUrl || "");
            const frameReferer = String(b.pageUrl || topTabUrl || "");
            const streams = Array.isArray(b.streams) ? b.streams.slice(0, 60).map((s) => {
                const su = String((s && s.url) || "").trim();
                const hHost = B.normalizeHost(su);
                const hdrs = Object.assign(
                    {},
                    (hHost && B.recentHostMediaHeaders && B.recentHostMediaHeaders.get(hHost)) || {},
                    (B.recentMediaHeaders && B.recentMediaHeaders.get(su)) || {}
                );
                return Object.assign({}, s, { headers: hdrs });
            }) : [];
            const subtitles = Array.isArray(b.subtitles) ? b.subtitles.slice(0, 120).map((sub) => {
                const su = String((sub && sub.url) || "").trim();
                const hHost = B.normalizeHost(su);
                const hdrs = Object.assign(
                    {},
                    (hHost && B.recentHostMediaHeaders && B.recentHostMediaHeaders.get(hHost)) || {},
                    (B.recentMediaHeaders && B.recentMediaHeaders.get(su)) || {}
                );
                return Object.assign({}, sub, { headers: hdrs });
            }) : [];
            api.runtime.sendNativeMessage("uhApp", {
                type: "MEDIA_SNIFF_BUNDLE",
                tabId: bundleTabId,
                pageUrl: topTabUrl,
                referer: frameReferer,
                durationSec: Number(b.durationSec) || 0,
                streams: streams,
                subtitles: subtitles
            }).catch(() => {});
            return Promise.resolve(true);
        }
        if (message.type === "UH_BG_TRANSLATE_BATCH") {
            return B.bgTranslateBatch
                ? B.bgTranslateBatch(message)
                : Promise.resolve({ ok: false, error: "Background translator unavailable" });
        }
        if (message.type === "UH_TRANSLATE_STAGE") {
            api.runtime.sendNativeMessage("uhApp", {
                type: "ONLINE_TRANSLATE_STAGE",
                sessionId: Number(message.sessionId) || 0,
                stage: String(message.stage || ""),
                detail: String(message.detail || "")
            }).catch(() => {});
            return Promise.resolve(true);
        }
        if (message.type === "UH_PAGE_SCROLL_STATE") {
            if (sender && sender.tab && sender.tab.active) {
                api.runtime.sendNativeMessage("uhApp", {
                    type: "PAGE_SCROLL_STATE",
                    scrollable: message.scrollable !== false,
                    atBottom: message.atBottom === true,
                    atTop: message.atTop === true,
                    scrollY: Number(message.scrollY) || 0
                }).catch(() => {});
            }
            return Promise.resolve(true);
        }
        if (message.type === "UH_PAGE_THEME_COLOR") {
            if (sender && sender.tab && sender.tab.active) {
                api.runtime.sendNativeMessage("uhApp", {
                    type: "PAGE_THEME_COLOR",
                    hasColor: message.hasColor === true,
                    color: Number(message.color) || 0,
                    url: String(message.url || (sender.tab && sender.tab.url) || "")
                }).catch(() => {});
            }
            return Promise.resolve(true);
        }
        if (message.type === "UH_NATIVE_CALL") {
            const rawPayload = (message.payload && typeof message.payload === "object") ? message.payload : null;
            const nativeType = rawPayload && typeof rawPayload.type === "string" ? rawPayload.type : "";
            if (!ALLOWED_NATIVE_CALL_TYPES.has(nativeType)) {
                return Promise.resolve(null);
            }
            const verifiedUrl = (sender && typeof sender.url === "string" && sender.url) ||
                (sender && sender.tab && typeof sender.tab.url === "string" && sender.tab.url) ||
                message.pageUrl || "";
            const isPrivate = Boolean(sender && sender.tab && sender.tab.incognito === true);
            const payload = Object.assign({}, rawPayload, {
                pageUrl: verifiedUrl,
                isPrivate: isPrivate
            });
            return api.runtime.sendNativeMessage("uhApp", payload).catch(() => null);
        }
        return undefined;
    });
})(globalThis.__uhBg);
