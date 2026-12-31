// -----------------------------------------------------------------------------
// UH Bridge FP Module 3D: Worker & SharedWorker Native Parity
// Leaves Worker/SharedWorker constructors unpatched so Workers retain authentic
// origin identity, relative module resolution, genuine UA parity, and native
// C++ FPP protections without triggering blob: prelude bot-detection flags.
// -----------------------------------------------------------------------------
((root) => {
    "use strict";

    function installWorkersGuard(_fpState, _utils, _selectWebGlProfile) {
        // Intentional no-op: native Gecko Workers inherit authentic User-Agent,
        // Accept-Language, and C++ FingerprintingProtection without blob: wrappers.
    }

    const ns = root.__uhFpSync || (root.__uhFpSync = {});
    ns.installWorkersGuard = installWorkersGuard;
})(globalThis);
