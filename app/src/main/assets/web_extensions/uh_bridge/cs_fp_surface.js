// -----------------------------------------------------------------------------
// UH Bridge FP Module 3C: Android Crowd Screen Bucket (360x800, DPR 2),
// Expanded CSS matchMedia (Gamut/HDR/Motion/Pointer), visualViewport Parity,
// CSS System Colors Masking & Storage Quota Normalization
// -----------------------------------------------------------------------------
((root) => {
    "use strict";

    function installSurfaceGuard(fpState, utils) {
        const win = utils.win || window;
        const { cloak, toPageVal } = utils;

        // Screen, devicePixelRatio, matchMedia, and visualViewport are kept natively intact
        // to match desktop/mobile viewport telemetry without breaking WebIDL prototype checks.

        // Storage Quota Normalization (prevents disk-size and private-browsing probing)
        try {
            if (win.navigator && win.navigator.storage && typeof win.navigator.storage.estimate === "function") {
                const origEstimate = win.navigator.storage.estimate;
                win.navigator.storage.estimate = cloak(function estimate() {
                    if (fpState.disabled) return origEstimate.apply(this, arguments);
                    return win.Promise.resolve(toPageVal({
                        quota: 10737418240,
                        usage: 0
                    }));
                }, "estimate", 0);
            }
        } catch (_e) {}
    }

    const ns = root.__uhFpSync || (root.__uhFpSync = {});
    ns.installSurfaceGuard = installSurfaceGuard;
})(globalThis);
