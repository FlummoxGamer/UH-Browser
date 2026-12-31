// -----------------------------------------------------------------------------
// UH Bridge FP Module 2: Unified Hashing, PRNG, Per-Domain Crowd Identity,
// Native Cloak & Anti-Tamper Utils (Page World + CSP-Immune Xray)
// -----------------------------------------------------------------------------
((root) => {
    "use strict";

    function createPageUtils(targetWin, isXray) {
        const win = targetWin || window;
        const xray = isXray === true;
        const API_KEY = (win.Symbol && typeof win.Symbol.for === "function")
            ? win.Symbol.for("uh.page.internal.api")
            : "__uh_page_internal_api";
        let S = win[API_KEY];
        if (!S) {
            S = xray && typeof cloneInto === "function" ? cloneInto({}, win) : {};
            try { win[API_KEY] = S; } catch (_e) {}
        }

        const toPageVal = (val) => {
            if (!xray || val == null || typeof val !== "object") return val;
            if (typeof cloneInto === "function") {
                try { return cloneInto(val, win, { cloneFunctions: true }); } catch (_e) {}
                try { return cloneInto(val, win); } catch (_e) {}
            }
            return val;
        };

        const getRegistrableBase = (host) => {
            const clean = String(host || "").toLowerCase().replace(/^www\./, "");
            const parts = clean.split(".");
            if (parts.length <= 2) return clean;
            const last2 = parts.slice(-2).join(".");
            if (
                last2.length <= 6 &&
                (last2.startsWith("co.") ||
                    last2.startsWith("com.") ||
                    last2.startsWith("org.") ||
                    last2.startsWith("net.") ||
                    last2.startsWith("gov."))
            ) {
                return parts.slice(-3).join(".");
            }
            return last2;
        };

        const fnv1a = (str) => {
            let h = 0x811c9dc5;
            const s = String(str || "");
            for (let i = 0; i < s.length; i++) {
                h ^= s.charCodeAt(i);
                h = Math.imul(h, 0x01000193);
            }
            return h >>> 0;
        };

        const createPrng = (seed) => {
            let a = seed >>> 0;
            return () => {
                a = (a + 0x6d2b79f5) >>> 0;
                let t = Math.imul(a ^ (a >>> 15), 1 | a);
                t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
                return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
            };
        };

        const shuffleList = (list, seed, tag) => {
            const out = Array.isArray(list) ? list.slice() : [];
            if (out.length <= 1) return out;
            const rand = createPrng(fnv1a(`${seed}:${tag || "shuf"}`));
            for (let i = out.length - 1; i > 0; i--) {
                const j = Math.floor(rand() * (i + 1));
                const tmp = out[i];
                out[i] = out[j];
                out[j] = tmp;
            }
            return out;
        };

        const FALLBACK_GECKO_VER = "154.0";

        const extractRealGeckoVersion = (rawUa) => {
            const m = String(rawUa || "").match(/(?:rv:|Firefox\/|Gecko\/)(\d{2,3}\.0)\b/i);
            if (m && m[1]) {
                const major = parseInt(m[1], 10);
                if (major >= 100 && major < 300) return `${major}.0`;
            }
            return FALLBACK_GECKO_VER;
        };

        const extractRealAndroidVersion = (rawUa) => {
            const m = String(rawUa || "").match(/\bAndroid\s+(\d+(?:\.\d+)?)/i);
            return m && m[1] ? m[1] : "";
        };

        const resolveDomainIdentity = (_sessionSalt, _topSiteBase, rawUa) => {
            const cleaned = String(rawUa || "").replace(/;\s*wv\b/gi, "").replace(/\s{2,}/g, " ").trim();
            const isDesktop = Boolean(
                cleaned && /X11;\s*Linux|Windows\s+NT|Macintosh/i.test(cleaned) && !/Android|Mobile/i.test(cleaned)
            );
            const geckoVer = extractRealGeckoVersion(cleaned);
            const androidVer = extractRealAndroidVersion(cleaned);
            if (isDesktop) {
                return {
                    isDesktop: true,
                    androidVer,
                    geckoVer,
                    ua: cleaned || `Mozilla/5.0 (X11; Linux x86_64; rv:${geckoVer}) Gecko/20100101 Firefox/${geckoVer}`,
                    appVersion: "5.0 (X11)"
                };
            }
            const effectiveAndroid = androidVer || "10";
            return {
                isDesktop: false,
                androidVer: effectiveAndroid,
                geckoVer,
                ua: cleaned || `Mozilla/5.0 (Android ${effectiveAndroid}; Mobile; rv:${geckoVer}) Gecko/${geckoVer} Firefox/${geckoVer}`,
                appVersion: androidVer ? `5.0 (Android ${androidVer})` : "5.0 (Android)"
            };
        };

        // Export functions safely across Xray without patching global Function.prototype.toString
        // or Error.prototype.stack, which anti-bot telemetry flags immediately.
        const cloak = (fn, name, arity) => {
            if (typeof fn !== "function") return fn;
            const label = name !== undefined ? String(name) : (fn.name || "");
            const wrapped = (xray && typeof exportFunction === "function")
                ? exportFunction(fn, win)
                : fn;
            try {
                const nameDesc = Object.getOwnPropertyDescriptor(wrapped, "name");
                if (!nameDesc || nameDesc.configurable !== false) {
                    Object.defineProperty(wrapped, "name", { value: label, configurable: true });
                }
            } catch (_e) {}
            if (typeof arity === "number" && arity >= 0) {
                try {
                    const lenDesc = Object.getOwnPropertyDescriptor(wrapped, "length");
                    if (!lenDesc || lenDesc.configurable !== false) {
                        Object.defineProperty(wrapped, "length", { value: arity, configurable: true });
                    }
                } catch (_e) {}
            }
            return wrapped;
        };

        const defineProtoGetter = (proto, prop, getter, onlyIfExisting) => {
            if (!proto) return;
            let existing = null;
            try { existing = Object.getOwnPropertyDescriptor(proto, prop); } catch (_e) {}
            if (onlyIfExisting === true && !existing) return;
            if (existing && existing.configurable === false) return;
            const origGet = existing && typeof existing.get === "function" ? existing.get : null;
            // Enforce authentic native WebIDL receiver brand check before returning guarded value
            const brandSafeGetter = origGet
                ? function () {
                    origGet.call(this);
                    return getter.call(this);
                }
                : getter;
            const cloaked = cloak(brandSafeGetter, `get ${prop}`, 0);
            try {
                Object.defineProperty(proto, prop, {
                    get: cloaked,
                    set: existing && typeof existing.set === "function" ? existing.set : undefined,
                    enumerable: existing ? existing.enumerable === true : true,
                    configurable: true
                });
            } catch (_e) {}
        };

        const reportBlockedRedirect = (targetUrl, isPopupTab) => {
            try {
                if (!targetUrl) return;
                const detail = toPageVal({
                    sourceHost: (win.location.hostname || "").toLowerCase().replace(/^www\./, ""),
                    targetUrl: String(targetUrl),
                    isPopupTab: isPopupTab === true
                });
                win.document.dispatchEvent(new win.CustomEvent("UH_SCRIPTLET_BLOCKED_REDIRECT", { detail }));
            } catch (_e) {}
        };

        if (!xray) {
            try {
                S.getRegistrableBase = getRegistrableBase;
                S.reportBlockedRedirect = reportBlockedRedirect;
                S.cloakNative = cloak;
                S.defineCloakedGetter = defineProtoGetter;
            } catch (_e) {}
        }

        return {
            win,
            xray,
            toPageVal,
            getRegistrableBase,
            fnv1a,
            createPrng,
            shuffleList,
            resolveDomainIdentity,
            cloak,
            defineProtoGetter,
            reportBlockedRedirect
        };
    }

    const ns = root.__uhFpSync || (root.__uhFpSync = {});
    ns.createPageUtils = createPageUtils;
})(globalThis);
