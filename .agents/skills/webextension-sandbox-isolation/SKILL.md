---
name: webextension-sandbox-isolation
description: Cross-browser WebExtension sandboxing, MV2/MV3 lifecycle discipline, content-script isolation, Gecko vs Chromium API parity, COOP/COEP/CORS rules, and safe messaging boundaries. Load when authoring or debugging browser extensions, content scripts, or native bridges.
---

# WebExtension Sandboxing & Cross-Origin Rules

> **Sources**: `extensiondev/skill` (`browser-extension`, `cross-browser.md`, `api-gotchas.md`, `surface-content.md`) and MDN WebExtension / COOP / COEP specifications.

## 1. Execution Worlds, Context Isolation & Security
- **Separate privileged background, isolated content scripts, and page (`MAIN`) world**: Content scripts share the DOM but have isolated JS globals; never expose privileged native-bridge actions directly to untrusted `window.postMessage` listeners without strict origin/source/type validation and schema whitelisting.
- **Minimize permissions & `all_frames` scope**: Keep top-frame-only UI/telemetry logic in `all_frames: false`. Avoid unnecessary broad listeners or eager `inject.js` page-world fetches on every iframe.
- **Respect CSP, COOP, COEP & CORS**: Pages with `Cross-Origin-Opener-Policy` + `Cross-Origin-Embedder-Policy` enforce strict cross-origin isolation. Never assume subframes are scriptable across origins; catch `SecurityError` cleanly and fail gracefully (e.g., refuse cross-origin PiP with a clear toast).

## 2. Background & Content-Script Lifecycle Gotchas
- **Persist state across worker wakes**: In non-persistent/MV3 contexts, module-level JS variables reset whenever the background script suspends. Register listeners synchronously at top level and keep durable settings synced from native storage or `storage.local`.
- **Expect missing/undefined tab metadata**: `tab.url`, `tab.title`, and `tab.favIconUrl` can be silently `undefined` without permissions or during load transitions—always guard string operations and handle empty `tabs.query()` arrays.
- **Batch DOM writes with `requestAnimationFrame`** and avoid layout thrashing; content scripts share the renderer main thread with the page.
- **Explicit user-gesture boundaries**: `requestFullscreen()`, `permissions.request()`, and `activeTab` grants expire quickly or are lost across `await` / async message hops. Never assume an async `runtime.onMessage` handler retains transient user activation.

## 3. Cross-Browser & GeckoView API Parity
- **Use `browser.*` / Promise-safe wrappers cleanly** on GeckoView with `.catch(() => {})` on fire-and-forget messages so closed tabs never emit unhandled rejections.
- **Check exact API asymmetries**: `windows.query()` does not exist (`getAll`/`getCurrent`/`getLastFocused`); MV2 uses `browserAction` while MV3 uses `action`; `tabs.sendMessage` fails on internal `about:`/`moz-extension:` pages—filter to `http:`/`https:` targets and handle ACKs strictly where delivery matters.
- **Verify tab targeting**: Always track `activeTabId` properly and never accidentally broadcast state-mutating commands (play/pause/seek/fullscreen) to background tabs.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm untrusted `window.postMessage` events cannot invoke privileged native bridge calls.
- [ ] Confirm cross-origin iframes and COOP/COEP pages fail cleanly without console storms or UI hangs.
- [ ] Confirm async message handlers do not silently rely on expired transient user activation.
- [ ] Confirm background-to-tab routing targets only the intended active HTTP(S) tab for media/page actions.
- [ ] Confirm zero unhandled promise rejections and `node --check` passes on every `.js` file.
