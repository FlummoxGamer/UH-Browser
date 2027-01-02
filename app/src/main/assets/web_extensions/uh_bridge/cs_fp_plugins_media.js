// -----------------------------------------------------------------------------
// UH Bridge FP Module 3E: Per-Domain Plugins, Canonical MediaDevices &
// SpeechSynthesis Voice Hardening
// Restores per-domain randomized plugin signature (5 shuffled HTML-spec PDF
// plugins + 1 realistic per-domain PDF handler so alphabetical sorting differs
// across domains), canonical pre-grant MediaDevices, and empty TTS voice list.
// -----------------------------------------------------------------------------
((root) => {
    "use strict";

    function installPluginsMediaGuard(fpState, utils) {
        const win = utils.win || window;
        const { cloak, toPageVal } = utils;

        // 1) navigator.plugins is left untouched so native Gecko PluginArray passes WebIDL brand checks

        // 2) Canonical Pre-Grant MediaDevices Tuple (1 mic, 1 speaker, 1 cam; zero real leak pre-grant)
        try {
            if (typeof win.MediaDevices !== "undefined" && win.MediaDevices.prototype &&
                typeof win.MediaDevices.prototype.enumerateDevices === "function") {
                const origEnum = win.MediaDevices.prototype.enumerateDevices;
                win.MediaDevices.prototype.enumerateDevices = cloak(function enumerateDevices() {
                    const p = origEnum.apply(this, arguments);
                    if (!p || typeof p.then !== "function") return p;
                    return p.then(cloak((list) => {
                        if (fpState.disabled || !Array.isArray(list)) return list;
                        const hasGrantedLabel = list.some((d) => d && d.label && String(d.label).length > 0);
                        if (hasGrantedLabel) return list;

                        const kinds = ["audioinput", "audiooutput", "videoinput"];
                        const infoProto = (typeof win.MediaDeviceInfo !== "undefined" && win.MediaDeviceInfo.prototype)
                            ? win.MediaDeviceInfo.prototype
                            : Object.prototype;
                        const tuple = kinds.map((kind) => {
                            const dev = Object.create(infoProto);
                            const plain = { deviceId: "", kind, label: "", groupId: "" };
                            Object.defineProperties(dev, {
                                deviceId: { value: "", enumerable: true, configurable: true },
                                kind: { value: kind, enumerable: true, configurable: true },
                                label: { value: "", enumerable: true, configurable: true },
                                groupId: { value: "", enumerable: true, configurable: true },
                                toJSON: {
                                    value: cloak(() => toPageVal(plain), "toJSON", 0),
                                    enumerable: false,
                                    configurable: true
                                }
                            });
                            return dev;
                        });
                        return toPageVal(tuple);
                    }, ""));
                }, "enumerateDevices", 0);
            }
        } catch (_e) {}

        // 3) SpeechSynthesis Voice List Hardening (blocks OS/OEM TTS language & voice fingerprinting)
        try {
            const synthProto = (typeof win.SpeechSynthesis !== "undefined" && win.SpeechSynthesis.prototype) ||
                (win.speechSynthesis && Object.getPrototypeOf(win.speechSynthesis));
            if (synthProto) {
                if (typeof synthProto.getVoices === "function") {
                    const origGetVoices = synthProto.getVoices;
                    synthProto.getVoices = cloak(function getVoices() {
                        if (fpState.disabled) return origGetVoices.apply(this, arguments);
                        return toPageVal([]);
                    }, "getVoices", 0);
                }
                const origOnVoices = Object.getOwnPropertyDescriptor(synthProto, "onvoiceschanged");
                if (origOnVoices && origOnVoices.configurable !== false) {
                    Object.defineProperty(synthProto, "onvoiceschanged", {
                        get: cloak(function () {
                            return fpState.disabled && origOnVoices.get ? origOnVoices.get.call(this) : null;
                        }, "get onvoiceschanged", 0),
                        set: cloak(function (fn) {
                            if (fpState.disabled && origOnVoices.set) return origOnVoices.set.call(this, fn);
                        }, "set onvoiceschanged", 1),
                        enumerable: origOnVoices.enumerable === true,
                        configurable: true
                    });
                }
                if (typeof synthProto.addEventListener === "function") {
                    const origAdd = synthProto.addEventListener;
                    synthProto.addEventListener = cloak(function addEventListener(type) {
                        if (!fpState.disabled && String(type || "").toLowerCase() === "voiceschanged") {
                            return;
                        }
                        return origAdd.apply(this, arguments);
                    }, "addEventListener", 2);
                }
            }
        } catch (_e) {}
    }

    const ns = root.__uhFpSync || (root.__uhFpSync = {});
    ns.installPluginsMediaGuard = installPluginsMediaGuard;
})(globalThis);
