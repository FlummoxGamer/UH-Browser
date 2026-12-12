// -----------------------------------------------------------------------------
// UH Capture Studio v2 — Isolated Content Bridge (document_start, all_frames)
// Zero page-world mutation while capture is idle. Injects stealth runtime hooks,
// DOM/storage scanners, and the interactive Tap-to-Pick Selector overlay only
// on demand.
// -----------------------------------------------------------------------------
(function () {
    "use strict";
    if (window.__uhCaptureBridgeInstalled) return;
    window.__uhCaptureBridgeInstalled = true;

    const api = typeof browser !== "undefined" ? browser : chrome;
    const isTopFrame = window.top === window;
    let hooksInjected = false;
    let captureConfig = null;

    function injectScriptResource(resourcePath, configPayload) {
        try {
            if (configPayload) {
                try {
                    const cfgScript = document.createElement("script");
                    cfgScript.textContent = "window.__UH_CAP_CFG__=" + JSON.stringify(configPayload) + ";";
                    (document.head || document.documentElement).appendChild(cfgScript);
                    cfgScript.remove();
                } catch (_e) {}
            }
            const script = document.createElement("script");
            script.src = api.runtime.getURL(resourcePath);
            script.async = false;
            script.onload = function () { script.remove(); };
            script.onerror = function () { script.remove(); };
            (document.head || document.documentElement).appendChild(script);
            return true;
        } catch (_e) {
            return false;
        }
    }

    function activateHooks(cfg) {
        captureConfig = cfg || {};
        if (!hooksInjected && captureConfig.active) {
            hooksInjected = true;
            injectScriptResource("page_hooks.js", captureConfig);
        } else if (hooksInjected) {
            try {
                window.postMessage({ type: "UH_CAP_UPDATE_CFG", cfg: captureConfig }, "*");
            } catch (_e) {}
        }
    }

    function runPageSnapshot() {
        try {
            injectScriptResource("page_scanner.js", { isTopFrame });
        } catch (_e) {}
    }

    function startSelectorPicker() {
        if (!isTopFrame) return;
        try {
            injectScriptResource("page_selector_picker.js", null);
        } catch (_e) {}
    }

    // Relay bounded page-world capture telemetry to background -> native Kotlin
    window.addEventListener("message", function (event) {
        if (!event || event.source !== window || !event.data) return;
        const msg = event.data;
        if (msg.type === "UH_CAP_HOOK_EVENT" && msg.category && msg.payload) {
            api.runtime.sendMessage({
                type: "CAPTURE_HOOK_RELAY",
                category: String(msg.category),
                pageUrl: location.href,
                isTopFrame,
                payload: msg.payload
            }).catch(() => {});
        } else if (msg.type === "UH_CAP_DOM_SNAPSHOT" && msg.snapshot) {
            api.runtime.sendMessage({
                type: "CAPTURE_DOM_RELAY",
                pageUrl: location.href,
                isTopFrame,
                snapshot: msg.snapshot
            }).catch(() => {});
        } else if (msg.type === "UH_CAP_JOURNEY_EVENT" && msg.kind) {
            api.runtime.sendMessage({
                type: "CAPTURE_JOURNEY_RELAY",
                kind: String(msg.kind),
                pageUrl: location.href,
                isTopFrame,
                payload: msg.payload || {}
            }).catch(() => {});
        } else if (msg.type === "UH_CAP_SELECTOR_PICKED" && msg.selector) {
            api.runtime.sendMessage({
                type: "CAPTURE_SELECTOR_RELAY",
                pageUrl: location.href,
                selector: msg.selector
            }).catch(() => {});
        }
    });

    // Listen for live start/stop/snapshot/picker commands pushed from background
    api.runtime.onMessage.addListener(function (msg) {
        if (!msg || !msg.type) return undefined;
        if (msg.type === "UH_CAP_PUSH_CONFIG") {
            if (msg.cfg && msg.cfg.active) {
                activateHooks(msg.cfg);
            } else {
                captureConfig = msg.cfg || { active: false };
                if (hooksInjected) {
                    try { window.postMessage({ type: "UH_CAP_UPDATE_CFG", cfg: captureConfig }, "*"); } catch (_e) {}
                }
            }
            return Promise.resolve({ ok: true });
        }
        if (msg.type === "UH_CAP_TRIGGER_SNAPSHOT") {
            runPageSnapshot();
            return Promise.resolve({ ok: true });
        }
        if (msg.type === "UH_CAP_START_PICKER") {
            startSelectorPicker();
            return Promise.resolve({ ok: true });
        }
        return undefined;
    });

    // Fast dormant check at document_start — does zero DOM work if capture is OFF
    api.runtime.sendMessage({ type: "CAPTURE_QUERY_STATE" })
        .then(function (cfg) {
            if (cfg && cfg.active) {
                activateHooks(cfg);
                if (cfg.autoDomSnapshot) {
                    const scheduleScan = function () {
                        setTimeout(function () {
                            if (captureConfig && captureConfig.active) runPageSnapshot();
                        }, isTopFrame ? 1400 : 1800);
                    };
                    if (document.readyState === "complete" || document.readyState === "interactive") {
                        scheduleScan();
                    } else {
                        window.addEventListener("DOMContentLoaded", scheduleScan, { once: true });
                    }
                }
            }
        })
        .catch(() => {});
})();
