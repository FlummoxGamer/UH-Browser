// -----------------------------------------------------------------------------
// UH Bridge FP Module 3B: Per-Domain Crowd Navigator Identity, Hardware API
// Lockdown, ScreenOrientation & Motion Masking, Pointer & Range Guard
// -----------------------------------------------------------------------------
((root) => {
    "use strict";

    function installSensorsGuard(fpState, utils) {
        const win = utils.win || window;
        const { defineProtoGetter, resolveDomainIdentity } = utils;

        // Preserve native Navigator/ScreenOrientation/PointerEvent descriptors so
        // anti-bot scripts see authentic engine properties while Gecko C++ prefs
        // natively enforce dom.netinfo/battery/gamepad/device.sensors lockdowns.
        let rawInitialUa = "";
        try {
            const navProto = (typeof win.Navigator !== "undefined" && win.Navigator.prototype) ||
                (win.navigator && Object.getPrototypeOf(win.navigator));
            if (navProto) {
                const origUaDesc = Object.getOwnPropertyDescriptor(navProto, "userAgent");
                const origUaGetter = origUaDesc && typeof origUaDesc.get === "function" ? origUaDesc.get : null;
                if (origUaGetter) {
                    try { rawInitialUa = String(origUaGetter.call(win.navigator) || ""); } catch (_e) {}
                }

                const realLang = (() => {
                    try { return String((win.navigator && win.navigator.language) || "en-US"); } catch (_e) { return "en-US"; }
                })();
                const realLangs = (() => {
                    try {
                        const arr = win.navigator && win.navigator.languages;
                        return (arr && arr.length > 0) ? Array.from(arr) : [realLang];
                    } catch (_e) { return [realLang]; }
                })();
                fpState.baseDeviceLang = realLang;
                fpState.baseDeviceLangs = realLangs;
                fpState.rawInitialUa = rawInitialUa;

                const hasWebViewToken = /;\s*wv\b/i.test(rawInitialUa);
                if (origUaGetter && hasWebViewToken) {
                    defineProtoGetter(navProto, "userAgent", function () {
                        if (fpState.disabled) return origUaGetter.call(this);
                        return resolveDomainIdentity(fpState.sessionKey, fpState.originBase, rawInitialUa).ua;
                    });
                    const origAppVerDesc = Object.getOwnPropertyDescriptor(navProto, "appVersion");
                    if (origAppVerDesc && origAppVerDesc.get) {
                        defineProtoGetter(navProto, "appVersion", function () {
                            if (fpState.disabled) return origAppVerDesc.get.call(this);
                            return resolveDomainIdentity(fpState.sessionKey, fpState.originBase, rawInitialUa).appVersion;
                        }, true);
                    }
                }
                if (win.navigator && win.navigator.webdriver === true) {
                    defineProtoGetter(navProto, "webdriver", () => false, true);
                }
            }
        } catch (_e) {}
    }

    const ns = root.__uhFpSync || (root.__uhFpSync = {});
    ns.installSensorsGuard = installSensorsGuard;
})(globalThis);
