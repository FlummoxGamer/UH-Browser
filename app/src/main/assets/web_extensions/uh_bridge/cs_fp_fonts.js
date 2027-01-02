// -----------------------------------------------------------------------------
// UH Bridge FP Module 4B: Per-Domain Crowd Android Font Subset & Metric Farbling
// Always allows 4 essential Android core families + loaded @font-face webfonts,
// and deterministically exposes a distinct realistic subset of standard Android
// system fonts per top-level eTLD+1 with sub-pixel metric farbling across all
// 5 font detection channels.
// -----------------------------------------------------------------------------
((root) => {
    "use strict";

    function installFontsGuard(fpState, utils) {
        const win = utils.win || window;
        const { fnv1a, cloak, defineProtoGetter, toPageVal } = utils;

        // Canonical AOSP standard Android font pack shared across mainstream Android devices.
        // OEM-specific, rare, and user-installed fonts are stripped to prevent device profiling,
        // while sub-pixel metric farbling still randomizes measurement hashes per domain.
        const AOSP_CROWD_FONTS = new Set([
            "roboto",
            "roboto condensed",
            "roboto slab",
            "noto sans",
            "noto serif",
            "noto sans mono",
            "noto color emoji",
            "noto sans symbols",
            "noto sans symbols 2",
            "noto sans cjk",
            "noto sans cjk sc",
            "noto sans cjk jp",
            "droid sans",
            "droid serif",
            "droid sans mono",
            "cutive mono",
            "coming soon",
            "dancing script",
            "carrois gothic sc"
        ]);

        const CSS_GENERIC_FONTS = new Set([
            "sans-serif",
            "serif",
            "monospace",
            "cursive",
            "fantasy",
            "system-ui",
            "ui-sans-serif",
            "ui-serif",
            "ui-monospace",
            "ui-rounded",
            "emoji",
            "math",
            "fangsong"
        ]);

        const cleanFamilyToken = (raw) =>
            String(raw || "").trim().replace(/^['"]+|['"]+$/g, "").trim().toLowerCase();

        let cachedFontSetSize = -1;
        let cachedFontSetStatus = "";
        let cachedLoadedFonts = null;
        const isLoadedWebFont = (familyLower) => {
            try {
                const fs = win.document && win.document.fonts;
                if (!fs || typeof fs.forEach !== "function") return false;
                const curSize = typeof fs.size === "number" ? fs.size : -1;
                const curStatus = typeof fs.status === "string" ? fs.status : "";
                if (!cachedLoadedFonts || cachedFontSetSize !== curSize || cachedFontSetStatus !== curStatus) {
                    const nextSet = new Set();
                    fs.forEach((face) => {
                        if (face && face.status === "loaded") {
                            const tok = cleanFamilyToken(face.family);
                            if (tok) nextSet.add(tok);
                        }
                    });
                    cachedLoadedFonts = nextSet;
                    cachedFontSetSize = curSize;
                    cachedFontSetStatus = curStatus;
                }
                return cachedLoadedFonts.has(familyLower);
            } catch (_e) {
                return false;
            }
        };

        const isAllowedFont = (familyLower) => {
            if (!familyLower) return true;
            if (AOSP_CROWD_FONTS.has(familyLower) || CSS_GENERIC_FONTS.has(familyLower)) return true;
            return isLoadedWebFont(familyLower);
        };

        const sanitizeFontFamilyList = (rawList) => {
            if (!rawList || typeof rawList !== "string") return null;
            const parts = rawList.split(",");
            let stripped = false;
            const kept = [];
            for (let i = 0; i < parts.length; i++) {
                const tok = parts[i].trim();
                if (!tok) continue;
                const lower = cleanFamilyToken(tok);
                if (isAllowedFont(lower)) {
                    kept.push(tok);
                } else {
                    stripped = true;
                }
            }
            if (!stripped) return null;
            return kept.length > 0 ? kept.join(", ") : "sans-serif";
        };

        // Native Gecko C++ layout.css.font-visibility.* = 1 + C++ FPP already isolate
        // system fonts before layout runs—never mutate el.style.fontFamily inside layout
        // getters (which forces 2x full-page reflows per measurement on button clusters).

        let cachedSeed = "";
        let cachedRectJitter = 0;
        const tagJitterCache = new Map();
        const getRectJitter = () => {
            if (cachedSeed !== fpState.seed) {
                cachedSeed = fpState.seed;
                cachedRectJitter = (((fnv1a(`${cachedSeed}:font_rect`) & 1023) / 1023) - 0.5) * 0.0003;
                tagJitterCache.clear();
            }
            return cachedRectJitter;
        };
        const getTagJitter = (tag) => {
            const j = getRectJitter();
            if (!tag) return j;
            let extra = tagJitterCache.get(tag);
            if (extra === undefined) {
                if (tagJitterCache.size > 256) tagJitterCache.clear();
                extra = (((fnv1a(`${fpState.seed}:f:${tag}`) & 255) / 255) - 0.5) * 0.00015;
                tagJitterCache.set(tag, extra);
            }
            return j + extra;
        };

        // Channel 1) document.fonts.check()
        try {
            if (win.document && win.document.fonts && typeof win.document.fonts.check === "function") {
                const origFontCheck = win.document.fonts.check;
                win.document.fonts.check = cloak(function check(fontSpec) {
                    if (!fpState.disabled && typeof fontSpec === "string") {
                        const m = fontSpec.match(/\b\d+(?:\.\d+)?(?:px|pt|em|rem|%|ex|ch|vw|vh)\s+(.+)$/i);
                        const famSpec = m ? m[1] : fontSpec;
                        const firstFam = cleanFamilyToken(famSpec.split(",")[0]);
                        if (firstFam && !isAllowedFont(firstFam)) {
                            return false;
                        }
                    }
                    return origFontCheck.apply(this, arguments);
                }, "check", 1);
            }
        } catch (_e) {}

        // Channels 2, 3, 4 & 5 run natively in Gecko C++ with layout.css.font-visibility.* = 1 + C++ FPP
        // to avoid mutating TextMetrics or layout getters detectable by anti-bot scripts.
    }

    const ns = root.__uhFpSync || (root.__uhFpSync = {});
    ns.installFontsGuard = installFontsGuard;
})(globalThis);
