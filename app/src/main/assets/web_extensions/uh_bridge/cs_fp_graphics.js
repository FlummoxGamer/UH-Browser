// -----------------------------------------------------------------------------
// UH Bridge FP Module 3A: Per-Domain WebGL Profile, ReadPixels, OffscreenCanvas,
// Canvas toBlob/Hit-Test Farbling & WebGPU Adapter Guard
// -----------------------------------------------------------------------------
((root) => {
    "use strict";

    function installGraphicsGuard(fpState, utils, selectWebGlProfile) {
        const win = utils.win || window;
        const { cloak, toPageVal, fnv1a, createPrng } = utils;

        // 1) WebGL / WebGL2 Subtle Pixel Readback Farbling (API capabilities & vendor strings stay authentic)
        try {
            const farblePixelBuffer = (pixels, width, height, tag) => {
                if (fpState.disabled || fpState.nativeCanvasFpp || !pixels || typeof pixels.length !== "number" || pixels.length < 16) return;
                const isUint8 = (pixels instanceof win.Uint8Array) || (pixels instanceof win.Uint8ClampedArray);
                if (!isUint8) return;
                const pixelCount = Math.floor(pixels.length / 4);
                if (pixelCount <= 0) return;
                const rand = createPrng(fnv1a(`${fpState.seed}:${tag}:${width}x${height}`));
                const flips = Math.min(4, Math.max(1, Math.floor(pixelCount / 64)));
                for (let k = 0; k < flips; k++) {
                    const base = Math.floor(rand() * pixelCount) * 4;
                    const ch = Math.floor(rand() * 3);
                    const idx = base + ch;
                    if (idx < pixels.length && pixels[base + 3] > 0) {
                        const v = pixels[idx];
                        pixels[idx] = v >= 255 ? 254 : (v <= 0 ? 1 : (v ^ 1));
                    }
                }
            };

            const patchWebGlProto = (proto, isWebGl2) => {
                if (!proto) return;
                if (typeof proto.readPixels === "function") {
                    const origReadPixels = proto.readPixels;
                    proto.readPixels = cloak(function readPixels(x, y, width, height, format, type, pixels) {
                        const out = origReadPixels.apply(this, arguments);
                        try {
                            farblePixelBuffer(pixels, width || 0, height || 0, isWebGl2 ? "rp2" : "rp1");
                        } catch (_e) {}
                        return out;
                    }, "readPixels", 7);
                }
            };

            if (typeof win.WebGLRenderingContext !== "undefined" && win.WebGLRenderingContext.prototype) {
                patchWebGlProto(win.WebGLRenderingContext.prototype, false);
            }
            if (typeof win.WebGL2RenderingContext !== "undefined" && win.WebGL2RenderingContext.prototype) {
                patchWebGlProto(win.WebGL2RenderingContext.prototype, true);
            }
        } catch (_e) {}

        // 2) Canvas 2D Hit-Test (isPointInPath / isPointInStroke) & toBlob Per-Domain Farbling
        try {
            if (typeof win.CanvasRenderingContext2D !== "undefined" && win.CanvasRenderingContext2D.prototype) {
                const ctx2d = win.CanvasRenderingContext2D.prototype;
                const getPathEpsilon = (tag) => {
                    const h = fnv1a(`${fpState.seed}:${tag}`);
                    return (((h & 255) / 255) - 0.5) * 0.0002;
                };
                for (const mName of ["isPointInPath", "isPointInStroke"]) {
                    if (typeof ctx2d[mName] === "function") {
                        const orig = ctx2d[mName];
                        ctx2d[mName] = cloak(function () {
                            if (fpState.disabled || arguments.length < 2) {
                                return orig.apply(this, arguments);
                            }
                            try {
                                const args = Array.prototype.slice.call(arguments);
                                const eps = getPathEpsilon(mName);
                                if (typeof args[0] === "number" && typeof args[1] === "number") {
                                    args[0] += eps;
                                    args[1] += eps;
                                } else if (typeof args[1] === "number" && typeof args[2] === "number") {
                                    args[1] += eps;
                                    args[2] += eps;
                                }
                                return orig.apply(this, args);
                            } catch (_e) {
                                return orig.apply(this, arguments);
                            }
                        }, mName, 2);
                    }
                }
            }

            if (typeof win.HTMLCanvasElement !== "undefined" && win.HTMLCanvasElement.prototype &&
                typeof win.HTMLCanvasElement.prototype.toBlob === "function") {
                const origToBlob = win.HTMLCanvasElement.prototype.toBlob;
                win.HTMLCanvasElement.prototype.toBlob = cloak(function toBlob(cb, type, quality) {
                    if (fpState.disabled || fpState.nativeCanvasFpp || typeof cb !== "function") {
                        return origToBlob.apply(this, arguments);
                    }
                    try {
                        const w = this.width | 0;
                        const h = this.height | 0;
                        if (w > 0 && h > 0 && w <= 2048 && h <= 2048 && win.document && win.document.createElement) {
                            const copy = win.document.createElement("canvas");
                            copy.width = w;
                            copy.height = h;
                            const c2 = copy.getContext("2d");
                            if (c2) {
                                c2.drawImage(this, 0, 0);
                                const img = c2.getImageData(0, 0, Math.min(w, 8), Math.min(h, 8));
                                const d = img && img.data;
                                if (d && d.length >= 4) {
                                    const px = (fnv1a(`${fpState.seed}:tb:${w}x${h}`) % Math.max(1, d.length >> 2)) * 4;
                                    d[px] = d[px] >= 255 ? 254 : (d[px] ^ 1);
                                    c2.putImageData(img, 0, 0);
                                }
                                return origToBlob.call(copy, cb, type, quality);
                            }
                        }
                    } catch (_e) {}
                    return origToBlob.apply(this, arguments);
                }, "toBlob", 1);
            }
        } catch (_e) {}

        // 3) OffscreenCanvas convertToBlob Per-Domain Farbling
        try {
            if (typeof win.OffscreenCanvas !== "undefined" && win.OffscreenCanvas.prototype &&
                typeof win.OffscreenCanvas.prototype.convertToBlob === "function") {
                const origConvertToBlob = win.OffscreenCanvas.prototype.convertToBlob;
                win.OffscreenCanvas.prototype.convertToBlob = cloak(function convertToBlob(options) {
                    if (fpState.disabled || fpState.nativeCanvasFpp) return origConvertToBlob.apply(this, arguments);
                    try {
                        const w = this.width | 0;
                        const h = this.height | 0;
                        if (w > 0 && h > 0 && w <= 2048 && h <= 2048) {
                            const clone = new win.OffscreenCanvas(w, h);
                            const c2 = clone.getContext("2d");
                            if (c2) {
                                c2.drawImage(this, 0, 0);
                                const img = c2.getImageData(0, 0, Math.min(w, 8), Math.min(h, 8));
                                const d = img && img.data;
                                if (d && d.length >= 4) {
                                    const px = (fnv1a(`${fpState.seed}:oc:${w}x${h}`) % Math.max(1, d.length >> 2)) * 4;
                                    d[px] = d[px] >= 255 ? 254 : (d[px] ^ 1);
                                    c2.putImageData(img, 0, 0);
                                }
                                return origConvertToBlob.call(clone, options);
                            }
                        }
                    } catch (_e) {}
                    return origConvertToBlob.apply(this, arguments);
                }, "convertToBlob", 0);
            }
        } catch (_e) {}

        // 4) WebGPU Adapter Info Masking
        try {
            if (typeof win.GPU !== "undefined" && win.GPU.prototype && typeof win.GPU.prototype.requestAdapter === "function") {
                const origReqAdapter = win.GPU.prototype.requestAdapter;
                win.GPU.prototype.requestAdapter = cloak(function requestAdapter() {
                    const promise = origReqAdapter.apply(this, arguments);
                    if (!promise || typeof promise.then !== "function") return promise;
                    return promise.then(cloak((adapter) => {
                        if (!adapter || fpState.disabled) return adapter;
                        const maskedInfo = toPageVal({
                            vendor: "",
                            architecture: "",
                            device: "",
                            description: ""
                        });
                        try { Object.freeze(maskedInfo); } catch (_e) {}
                        try {
                            Object.defineProperty(adapter, "info", {
                                get: cloak(() => maskedInfo, "get info", 0),
                                enumerable: true,
                                configurable: true
                            });
                        } catch (_e) {}
                        try {
                            if (typeof adapter.requestAdapterInfo === "function") {
                                Object.defineProperty(adapter, "requestAdapterInfo", {
                                    value: cloak(() => win.Promise.resolve(maskedInfo), "requestAdapterInfo", 0),
                                    writable: true,
                                    enumerable: true,
                                    configurable: true
                                });
                            }
                        } catch (_e) {}
                        return adapter;
                    }, ""));
                }, "requestAdapter", 0);
            }
        } catch (_e) {}
    }

    const ns = root.__uhFpSync || (root.__uhFpSync = {});
    ns.installGraphicsGuard = installGraphicsGuard;
})(globalThis);
