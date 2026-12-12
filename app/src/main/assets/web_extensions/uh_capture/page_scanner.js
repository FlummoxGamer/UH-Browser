// -----------------------------------------------------------------------------
// UH Capture Studio v2 — DOM, Forms, data-* Attributes, File-Hoster/Magnet,
// Media, Storage, IndexedDB, CacheStorage & Player Config Scanner
// Runs in main world on demand or on page settle when Capture Studio is active.
// -----------------------------------------------------------------------------
(function () {
    "use strict";

    function safeStr(v, max) {
        try {
            return String(v || "").slice(0, max || 500);
        } catch (_e) {
            return "";
        }
    }

    function collectStorage(storage) {
        const out = {};
        try {
            const lim = Math.min(storage.length, 60);
            for (let i = 0; i < lim; i++) {
                const k = storage.key(i);
                if (!k) continue;
                out[safeStr(k, 120)] = safeStr(storage.getItem(k), 600);
            }
        } catch (_e) {}
        return out;
    }

    function collectIframes() {
        const out = [];
        try {
            const frames = document.querySelectorAll("iframe");
            for (let i = 0; i < frames.length && out.length < 30; i++) {
                const f = frames[i];
                const src = f.getAttribute("src") || f.getAttribute("data-src") || "";
                if (!src && !f.id && !f.name) continue;
                out.push({
                    src: safeStr(src, 800),
                    id: safeStr(f.id, 80),
                    name: safeStr(f.name, 80),
                    sandbox: safeStr(f.getAttribute("sandbox"), 200),
                    allow: safeStr(f.getAttribute("allow"), 200)
                });
            }
        } catch (_e) {}
        return out;
    }

    function collectMediaElements() {
        const media = [];
        try {
            const els = document.querySelectorAll("video, audio");
            for (let i = 0; i < els.length && media.length < 20; i++) {
                const el = els[i];
                const sources = [];
                el.querySelectorAll("source").forEach(function (s) {
                    sources.push({ src: safeStr(s.src || s.getAttribute("src"), 800), type: safeStr(s.type, 100) });
                });
                const tracks = [];
                el.querySelectorAll("track").forEach(function (t) {
                    tracks.push({
                        src: safeStr(t.src || t.getAttribute("src"), 800),
                        kind: safeStr(t.kind, 40),
                        srclang: safeStr(t.srclang, 20),
                        label: safeStr(t.label, 80)
                    });
                });
                media.push({
                    tag: el.tagName.toLowerCase(),
                    src: safeStr(el.currentSrc || el.src || el.getAttribute("src"), 800),
                    poster: safeStr(el.getAttribute("poster"), 500),
                    sources: sources,
                    tracks: tracks
                });
            }
        } catch (_e) {}
        return media;
    }

    const FILE_HOSTERS = [
        ["pixeldrain", /pixeldrain\.com/i],
        ["gofile", /gofile\.io/i],
        ["mega", /mega\.nz|mega\.co\.nz/i],
        ["mediafire", /mediafire\.com/i],
        ["gdrive", /drive\.google\.com|drive\.usercontent\.google\.com/i],
        ["1fichier", /1fichier\.com/i],
        ["qiwi", /qiwi\.gg/i],
        ["buzzheavier", /buzzheavier\.com|bzzhr\.co/i],
        ["sendcm", /send\.cm|send\.now/i],
        ["rapidgator", /rapidgator\.net/i],
        ["katfile", /katfile\.com/i],
        ["dropbox", /dropbox\.com/i],
        ["terabox", /terabox\.com|1024tera\.com/i],
        ["krakfiles", /krakenfiles\.com/i],
        ["mixdrop", /mixdrop\./i],
        ["streamtape", /streamtape\./i],
        ["doodstream", /dood\.|d000d\.|ds2play\./i],
        ["voe", /voe\.sx/i],
        ["filemoon", /filemoon\./i],
        ["vidhide", /vidhide|dhtpre|peytonepre/i],
        ["streamwish", /streamwish|wishembed|strwish/i],
        ["mp4upload", /mp4upload\.com/i],
        ["uqload", /uqload\./i],
        ["lulustream", /lulustream|luluvdo/i]
    ];

    function classifyDownloadLink(href) {
        if (/^magnet:\?/i.test(href)) return "magnet";
        if (/\.torrent(?:[?#]|$)/i.test(href)) return "torrent";
        for (let i = 0; i < FILE_HOSTERS.length; i++) {
            if (FILE_HOSTERS[i][1].test(href)) return "hoster:" + FILE_HOSTERS[i][0];
        }
        return "direct";
    }

    function collectDownloadLinks() {
        const links = [];
        const seen = new Set();
        const dlRe = /\.(?:mp4|mkv|webm|m3u8|mpd|avi|mov|flv|srt|vtt|ass|zip|rar|7z|apk|torrent)(?:[?#]|$)|^magnet:\?/i;
        try {
            const anchors = document.querySelectorAll("a[href]");
            for (let i = 0; i < anchors.length && links.length < 80; i++) {
                const a = anchors[i];
                const href = a.href || a.getAttribute("href") || "";
                if (!href || seen.has(href)) continue;
                const cat = classifyDownloadLink(href);
                if (a.hasAttribute("download") || dlRe.test(href) || cat !== "direct") {
                    seen.add(href);
                    links.push({
                        href: safeStr(href, 800),
                        text: safeStr((a.textContent || "").replace(/\s+/g, " ").trim(), 120),
                        download: safeStr(a.getAttribute("download"), 120),
                        category: cat
                    });
                }
            }
        } catch (_e) {}
        return links;
    }

    function collectFormsAndCountdowns() {
        const forms = [];
        try {
            const formEls = document.querySelectorAll("form");
            for (let i = 0; i < formEls.length && forms.length < 20; i++) {
                const f = formEls[i];
                const hiddenInputs = {};
                const inputNames = [];
                f.querySelectorAll("input, select, textarea").forEach(function (inp) {
                    const name = inp.name || inp.id || "";
                    if (!name) return;
                    if (inputNames.length < 25) inputNames.push(safeStr(name, 80));
                    if (inp.type === "hidden" || /csrf|token|nonce|hash|key|id|link|file|captcha/i.test(name)) {
                        hiddenInputs[safeStr(name, 80)] = safeStr(inp.value, 400);
                    }
                });
                forms.push({
                    action: safeStr(f.action || f.getAttribute("action") || location.href, 600),
                    method: safeStr((f.method || "GET").toUpperCase(), 16),
                    id: safeStr(f.id, 60),
                    hiddenInputs: hiddenInputs,
                    inputNames: inputNames
                });
            }
        } catch (_e) {}

        const countdownHints = [];
        try {
            const bodyTxt = (document.body && document.body.innerText) ? document.body.innerText.slice(0, 6000) : "";
            const re = /(?:please\s+wait|waiting|countdown|unlock(?:ing)?\s+in|link\s+ready\s+in|redirect(?:ing)?\s+in)[^\n]{0,60}/gi;
            let m;
            while ((m = re.exec(bodyTxt)) !== null && countdownHints.length < 6) {
                countdownHints.push(safeStr(m[0].trim(), 100));
            }
        } catch (_e) {}
        return { forms, countdownHints };
    }

    function collectDataAttributes() {
        const attrs = [];
        const INTERESTING_ATTR_RE = /^data-(?:id|url|src|embed|server|ep|episode|video|file|link|stream|source|quality|hash|token|play|player|movie|show|season|download|mirror|host)/i;
        try {
            const els = document.querySelectorAll("*");
            const maxScan = Math.min(els.length, 2500);
            for (let i = 0; i < maxScan && attrs.length < 80; i++) {
                const el = els[i];
                if (!el.attributes || el.attributes.length === 0) continue;
                const matched = {};
                let hasMatch = false;
                for (let j = 0; j < el.attributes.length; j++) {
                    const a = el.attributes[j];
                    if (INTERESTING_ATTR_RE.test(a.name) && a.value) {
                        matched[a.name] = safeStr(a.value, 320);
                        hasMatch = true;
                    }
                }
                if (hasMatch) {
                    attrs.push({
                        tag: el.tagName.toLowerCase(),
                        text: safeStr((el.textContent || "").replace(/\s+/g, " ").trim(), 80),
                        attrs: matched
                    });
                }
            }
        } catch (_e) {}
        return attrs;
    }

    function collectHydrationAndPlayers() {
        const found = {};
        try {
            const nextEl = document.getElementById("__NEXT_DATA__");
            if (nextEl && nextEl.textContent) found.__NEXT_DATA__ = nextEl.textContent.slice(0, 12000);
            if (window.__NUXT__) {
                try { found.__NUXT__ = JSON.stringify(window.__NUXT__).slice(0, 10000); } catch (_e) {}
            }
            if (window.__INITIAL_STATE__) {
                try { found.__INITIAL_STATE__ = JSON.stringify(window.__INITIAL_STATE__).slice(0, 10000); } catch (_e) {}
            }
            const jsonLd = [];
            document.querySelectorAll('script[type="application/ld+json"]').forEach(function (s) {
                if (jsonLd.length < 5 && s.textContent) jsonLd.push(s.textContent.trim().slice(0, 3000));
            });
            if (jsonLd.length > 0) found.jsonLd = jsonLd;

            const players = [];
            if (typeof window.jwplayer === "function") {
                try {
                    const inst = window.jwplayer();
                    const cfg = inst && typeof inst.getConfig === "function" ? inst.getConfig() : null;
                    players.push({
                        name: "jwplayer",
                        playlist: cfg && cfg.playlist ? JSON.stringify(cfg.playlist).slice(0, 6000) : ""
                    });
                } catch (_e) { players.push({ name: "jwplayer" }); }
            }
            if (typeof window.videojs === "function") players.push({ name: "videojs" });
            if (typeof window.Hls === "function") players.push({ name: "hls.js" });
            if (window.dashjs) players.push({ name: "dash.js" });
            if (typeof window.Plyr === "function") players.push({ name: "plyr" });
            if (typeof window.Artplayer === "function") players.push({ name: "artplayer" });
            if (typeof window.DPlayer === "function") players.push({ name: "dplayer" });
            if (window.shaka) players.push({ name: "shaka-player" });
            if (players.length > 0) found.players = players;

            const inlineHints = [];
            const hintRe = /https?:\/\/[^\s"'`<>\\]{8,260}\.(?:m3u8|mpd|mp4|vtt|srt|ass)(?:[^\s"'`<>\\]{0,200})?/gi;
            document.querySelectorAll("script:not([src])").forEach(function (s) {
                if (inlineHints.length >= 30 || !s.textContent) return;
                const txt = s.textContent;
                if (txt.length > 200000) return;
                let m;
                while ((m = hintRe.exec(txt)) !== null && inlineHints.length < 30) {
                    if (!inlineHints.includes(m[0])) inlineHints.push(m[0]);
                }
            });
            if (inlineHints.length > 0) found.inlineMediaUrls = inlineHints;
        } catch (_e) {}
        return found;
    }

    function collectIndexedDbSummary() {
        return new Promise(function (resolve) {
            const result = {};
            if (!window.indexedDB || typeof indexedDB.databases !== "function") {
                resolve(result);
                return;
            }
            const timer = setTimeout(function () { resolve(result); }, 850);
            indexedDB.databases().then(function (dbs) {
                if (!Array.isArray(dbs) || dbs.length === 0) {
                    clearTimeout(timer);
                    resolve(result);
                    return;
                }
                const limited = dbs.slice(0, 6);
                let pending = limited.length;
                const finishOne = function () {
                    pending--;
                    if (pending <= 0) {
                        clearTimeout(timer);
                        resolve(result);
                    }
                };
                limited.forEach(function (info) {
                    if (!info || !info.name) { finishOne(); return; }
                    try {
                        const req = indexedDB.open(info.name);
                        req.onerror = finishOne;
                        req.onsuccess = function () {
                            try {
                                const db = req.result;
                                const storeNames = Array.from(db.objectStoreNames || []).slice(0, 8);
                                const dbSummary = {};
                                if (storeNames.length === 0) {
                                    result[safeStr(info.name, 80)] = dbSummary;
                                    db.close();
                                    finishOne();
                                    return;
                                }
                                let sPending = storeNames.length;
                                const doneStore = function () {
                                    sPending--;
                                    if (sPending <= 0) {
                                        result[safeStr(info.name, 80)] = dbSummary;
                                        try { db.close(); } catch (_e) {}
                                        finishOne();
                                    }
                                };
                                storeNames.forEach(function (sn) {
                                    try {
                                        const tx = db.transaction(sn, "readonly");
                                        const store = tx.objectStore(sn);
                                        const getAllReq = store.getAll(undefined, 8);
                                        getAllReq.onerror = doneStore;
                                        getAllReq.onsuccess = function () {
                                            const rows = Array.isArray(getAllReq.result) ? getAllReq.result : [];
                                            dbSummary[safeStr(sn, 80)] = rows.map(function (r) {
                                                try { return JSON.stringify(r).slice(0, 260); } catch (_e) { return safeStr(r, 120); }
                                            });
                                            doneStore();
                                        };
                                    } catch (_e) { doneStore(); }
                                });
                            } catch (_e) { finishOne(); }
                        };
                    } catch (_e) { finishOne(); }
                });
            }).catch(function () {
                clearTimeout(timer);
                resolve(result);
            });
        });
    }

    function collectCacheStorageSummary() {
        return new Promise(function (resolve) {
            const result = {};
            if (!window.caches || typeof caches.keys !== "function") {
                resolve(result);
                return;
            }
            const timer = setTimeout(function () { resolve(result); }, 700);
            caches.keys().then(function (names) {
                if (!Array.isArray(names) || names.length === 0) {
                    clearTimeout(timer);
                    resolve(result);
                    return;
                }
                const limited = names.slice(0, 6);
                let pending = limited.length;
                const doneOne = function () {
                    pending--;
                    if (pending <= 0) {
                        clearTimeout(timer);
                        resolve(result);
                    }
                };
                limited.forEach(function (name) {
                    caches.open(name).then(function (cache) {
                        return cache.keys();
                    }).then(function (reqs) {
                        result[safeStr(name, 80)] = (reqs || []).slice(0, 20).map(function (r) {
                            return safeStr(r && r.url, 320);
                        });
                        doneOne();
                    }).catch(doneOne);
                });
            }).catch(function () {
                clearTimeout(timer);
                resolve(result);
            });
        });
    }

    const formBundle = collectFormsAndCountdowns();
    const baseSnapshot = {
        url: safeStr(location.href, 1000),
        title: safeStr(document.title, 240),
        origin: safeStr(location.origin, 240),
        referrer: safeStr(document.referrer, 600),
        documentCookie: safeStr(document.cookie, 4000),
        iframes: collectIframes(),
        mediaElements: collectMediaElements(),
        downloadLinks: collectDownloadLinks(),
        forms: formBundle.forms,
        countdownHints: formBundle.countdownHints,
        dataAttributes: collectDataAttributes(),
        localStorage: collectStorage(window.localStorage),
        sessionStorage: collectStorage(window.sessionStorage),
        configs: collectHydrationAndPlayers(),
        indexedDb: {},
        cacheStorage: {},
        capturedAt: Date.now()
    };

    Promise.all([collectIndexedDbSummary(), collectCacheStorageSummary()])
        .then(function (res) {
            baseSnapshot.indexedDb = res[0] || {};
            baseSnapshot.cacheStorage = res[1] || {};
            window.postMessage({ type: "UH_CAP_DOM_SNAPSHOT", snapshot: baseSnapshot }, "*");
        })
        .catch(function () {
            try { window.postMessage({ type: "UH_CAP_DOM_SNAPSHOT", snapshot: baseSnapshot }, "*"); } catch (_e) {}
        });
})();
