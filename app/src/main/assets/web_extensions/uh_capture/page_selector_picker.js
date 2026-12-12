// -----------------------------------------------------------------------------
// UH Capture Studio v2 — On-Page Tap-to-Pick CSS Selector Inspector
// Renders a Shadow-DOM isolated overlay so host CSS never collides.
// Tap any element -> computes resilient CSS selector + match count + role chips
// -> Save relays UH_CAP_SELECTOR_PICKED to Capture Studio.
// -----------------------------------------------------------------------------
(function () {
    "use strict";
    const HOST_ID = "__uh_capture_selector_picker_host__";
    const existing = document.getElementById(HOST_ID);
    if (existing) {
        existing.remove();
        return;
    }

    const ROLES = ["Title", "Poster", "Episode", "Server", "Download", "Next Page", "Custom"];
    let selectedEl = null;
    let selectedRole = "Episode";
    let currentSelector = "";
    let currentMatchCount = 0;
    let currentSampleText = "";
    let currentSampleAttr = "";

    function cssEscapeSafe(val) {
        if (window.CSS && typeof CSS.escape === "function") return CSS.escape(val);
        return String(val).replace(/([^\w-])/g, "\\$1");
    }

    function isStableId(id) {
        if (!id || id.length > 48) return false;
        if (/^\d+$/.test(id) || /[a-f0-9]{12,}/i.test(id) || /^ember\d+|^react-|^:r\d+:/i.test(id)) return false;
        return true;
    }

    function filterUsefulClasses(classList) {
        const out = [];
        for (let i = 0; i < classList.length && out.length < 3; i++) {
            const c = classList[i];
            if (!c || c.length < 2 || c.length > 36) continue;
            if (/^(?:active|selected|hover|focus|open|show|hidden|flex|grid|block|inline|relative|absolute|fixed|w-|h-|p-|px-|py-|m-|mx-|my-|text-|bg-|border-|rounded|shadow|col-|row-)/i.test(c)) continue;
            if (/[0-9]{5,}/.test(c)) continue;
            out.push(c);
        }
        return out;
    }

    function computeResilientSelector(el) {
        if (!el || el.nodeType !== 1) return "";
        const tag = el.tagName.toLowerCase();
        if (isStableId(el.id)) {
            return "#" + cssEscapeSafe(el.id);
        }
        // Prefer semantic data-* attributes when present
        const prefAttrs = ["data-server", "data-episode", "data-ep", "data-url", "data-src", "data-id", "itemprop"];
        for (let i = 0; i < prefAttrs.length; i++) {
            if (el.hasAttribute(prefAttrs[i])) {
                const classes = filterUsefulClasses(el.classList || []);
                return classes.length > 0
                    ? tag + "." + classes.map(cssEscapeSafe).join(".") + "[" + prefAttrs[i] + "]"
                    : tag + "[" + prefAttrs[i] + "]";
            }
        }
        const parts = [];
        let cur = el;
        let depth = 0;
        while (cur && cur.nodeType === 1 && depth < 4) {
            const t = cur.tagName.toLowerCase();
            if (t === "html" || t === "body") break;
            if (isStableId(cur.id)) {
                parts.unshift("#" + cssEscapeSafe(cur.id));
                break;
            }
            const classes = filterUsefulClasses(cur.classList || []);
            if (classes.length > 0) {
                parts.unshift(t + "." + classes.map(cssEscapeSafe).join("."));
                if (parts.length >= 2) break;
            } else {
                parts.unshift(t);
            }
            cur = cur.parentElement;
            depth++;
        }
        return parts.join(" > ") || tag;
    }

    function extractSampleAttr(el) {
        if (!el) return "";
        const attrs = ["href", "src", "data-src", "data-url", "data-embed", "data-server", "data-episode", "data-id"];
        for (let i = 0; i < attrs.length; i++) {
            const v = el.getAttribute(attrs[i]);
            if (v) return attrs[i] + "=" + v.slice(0, 140);
        }
        return "";
    }

    const host = document.createElement("div");
    host.id = HOST_ID;
    host.style.cssText = "position:fixed;inset:0;z-index:2147483647;pointer-events:none;";
    const shadow = host.attachShadow({ mode: "open" });

    shadow.innerHTML =
        "<style>" +
        ":host{all:initial;font-family:system-ui,-apple-system,sans-serif;}" +
        ".box{position:fixed;border:2px solid #38bdf8;background:rgba(56,189,248,0.16);border-radius:6px;pointer-events:none;transition:all 80ms ease;display:none;}" +
        ".bar{position:fixed;left:12px;right:12px;bottom:14px;background:#0f172a;color:#f8fafc;border:1px solid rgba(148,163,184,0.35);border-radius:16px;padding:12px 14px;box-shadow:0 12px 32px rgba(0,0,0,0.45);pointer-events:auto;display:flex;flex-direction:column;gap:8px;max-width:520px;margin:0 auto;}" +
        ".row{display:flex;align-items:center;justify-content:space-between;gap:8px;}" +
        ".title{font-size:13px;font-weight:700;color:#38bdf8;}" +
        ".badge{font-size:11px;font-weight:600;background:#1e293b;color:#cbd5e1;padding:2px 8px;border-radius:999px;}" +
        ".sel{font-family:ui-monospace,SFMono-Regular,monospace;font-size:12px;background:#020617;color:#e2e8f0;padding:8px 10px;border-radius:10px;word-break:break-all;border:1px solid rgba(148,163,184,0.2);}" +
        ".sample{font-size:11px;color:#94a3b8;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}" +
        ".chips{display:flex;flex-wrap:wrap;gap:6px;}" +
        ".chip{font-size:11px;font-weight:600;padding:5px 10px;border-radius:999px;border:1px solid rgba(148,163,184,0.3);background:#1e293b;color:#cbd5e1;cursor:pointer;}" +
        ".chip.active{background:#0284c7;border-color:#38bdf8;color:#ffffff;}" +
        ".actions{display:flex;justify-content:flex-end;gap:8px;margin-top:2px;}" +
        ".btn{font-size:12px;font-weight:700;padding:7px 14px;border-radius:10px;border:none;cursor:pointer;}" +
        ".btn-cancel{background:#334155;color:#f1f5f9;}" +
        ".btn-save{background:#0ea5e9;color:#082f49;}" +
        ".btn-save:disabled{opacity:0.45;}" +
        "</style>" +
        "<div class='box' id='box'></div>" +
        "<div class='bar' id='bar'>" +
        "  <div class='row'><span class='title'>Capture Studio · Tap any page element</span><span class='badge' id='count'>Tap to inspect</span></div>" +
        "  <div class='sel' id='sel'>Tap a title, poster, episode, server, or download button on the page...</div>" +
        "  <div class='sample' id='sample'></div>" +
        "  <div class='chips' id='chips'></div>" +
        "  <div class='actions'><button class='btn btn-cancel' id='cancel'>Cancel</button><button class='btn btn-save' id='save' disabled>Save Selector</button></div>" +
        "</div>";

    const boxEl = shadow.getElementById("box");
    const selEl = shadow.getElementById("sel");
    const countEl = shadow.getElementById("count");
    const sampleEl = shadow.getElementById("sample");
    const chipsEl = shadow.getElementById("chips");
    const cancelBtn = shadow.getElementById("cancel");
    const saveBtn = shadow.getElementById("save");

    function renderChips() {
        chipsEl.innerHTML = "";
        ROLES.forEach(function (role) {
            const btn = document.createElement("button");
            btn.className = "chip" + (role === selectedRole ? " active" : "");
            btn.textContent = role;
            btn.addEventListener("click", function (ev) {
                ev.stopPropagation();
                selectedRole = role;
                renderChips();
            });
            chipsEl.appendChild(btn);
        });
    }
    renderChips();

    function cleanup() {
        document.removeEventListener("click", onPageTap, true);
        document.removeEventListener("touchstart", onTouchStart, true);
        host.remove();
    }

    function inspectTarget(target) {
        if (!target || target === host || host.contains(target)) return;
        selectedEl = target;
        const rect = target.getBoundingClientRect();
        boxEl.style.display = "block";
        boxEl.style.left = Math.max(0, rect.left) + "px";
        boxEl.style.top = Math.max(0, rect.top) + "px";
        boxEl.style.width = Math.max(12, rect.width) + "px";
        boxEl.style.height = Math.max(12, rect.height) + "px";

        currentSelector = computeResilientSelector(target);
        try {
            currentMatchCount = document.querySelectorAll(currentSelector).length;
        } catch (_e) {
            currentMatchCount = 1;
        }
        currentSampleText = String(target.textContent || "").replace(/\s+/g, " ").trim().slice(0, 140);
        currentSampleAttr = extractSampleAttr(target);

        selEl.textContent = currentSelector;
        countEl.textContent = currentMatchCount + (currentMatchCount === 1 ? " match" : " matches");
        sampleEl.textContent = [currentSampleText, currentSampleAttr].filter(Boolean).join(" · ") || target.tagName.toLowerCase();
        saveBtn.disabled = !currentSelector;
    }

    function onPageTap(ev) {
        if (ev.target === host || (ev.composedPath && ev.composedPath().includes(host))) return;
        ev.preventDefault();
        ev.stopPropagation();
        ev.stopImmediatePropagation();
        inspectTarget(ev.target);
    }

    function onTouchStart(ev) {
        if (ev.target === host || (ev.composedPath && ev.composedPath().includes(host))) return;
        if (ev.touches && ev.touches.length === 1) {
            inspectTarget(ev.target);
        }
    }

    cancelBtn.addEventListener("click", function (ev) {
        ev.stopPropagation();
        cleanup();
    });

    saveBtn.addEventListener("click", function (ev) {
        ev.stopPropagation();
        if (!currentSelector) return;
        try {
            window.postMessage({
                type: "UH_CAP_SELECTOR_PICKED",
                selector: {
                    cssSelector: currentSelector,
                    role: selectedRole,
                    matchCount: currentMatchCount,
                    sampleText: currentSampleText,
                    sampleAttr: currentSampleAttr,
                    pageUrl: location.href
                }
            }, "*");
        } catch (_e) {}
        cleanup();
    });

    document.addEventListener("click", onPageTap, true);
    document.addEventListener("touchstart", onTouchStart, true);
    (document.documentElement || document.body).appendChild(host);
})();
