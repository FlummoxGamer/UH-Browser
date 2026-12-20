---
name: adblock-scriptlets-engine
description: Engineering rules for network adblocking, cosmetic filters, safe scriptlet injection (set-constant, json-prune, anti-adblock compat), redirect resources, and webRequest caching. Load when editing shield filters, scriptlets, cosmetic rules, or video-ad pruning.
---

# Adblock Filter Engine & Safe Scriptlet Craft

> **Sources**: `brave/adblock-rust`, `AdguardTeam/Scriptlets`, and `uBlockOrigin/uAssets` filter/scriptlet specifications.

## 1. Scriptlet Design & Anti-Breakage Rules
- **Prefer surgical property/JSON pruning over killing core player scripts**: Follow the `uBlockOrigin/uAssets` and `AdguardTeam/Scriptlets` pattern (`set-constant`, `json-prune`, targeted `fetch`/`Response` filtering) rather than blocking critical playback/UI bundles that cause "Something went wrong" error screens.
- **Never stack conflicting scriptlets on the same target**: Duplicate or stale `set-constant`/`json-prune` hooks targeting the same global (e.g., `ytInitialPlayerResponse`, `adPlacements`, `playerResponse`) conflict with native site scripts and trigger infinite reload loops or gray error containers. Keep one canonical handler per property path.
- **Guard every hook against prototype/frozen errors**: Always wrap `Object.defineProperty`, `Proxy`, and `JSON.parse` traps cleanly so non-configurable properties or strict-mode assignments never throw and abort the host app's boot script.
- **Preserve original return shapes and `this` bindings**: When pruning arrays or keys from player JSON responses, preserve surrounding schema types (`[]`, `{}`, booleans, promise resolution) so downstream destructuring never crashes with `TypeError`.

## 2. Video-Ad Pruner Safety
- **Never mutate playback rate, `currentTime`, or `muted` blindly on non-ad streams**: Require strict, multi-signal ad verification (confirmed ad container class AND active ad-serving state) before fast-forwarding or muting.
- **Never kill live player DOM nodes or overlay containers aggressively**: Use narrow cosmetic hiding only on verified ad overlays, and never match generic error banners, captions, controls, or modal sheets.
- **Respect per-site pause and allowlist**: When a user pauses Shields for a domain, skip *all* scriptlets, redirects, and cosmetic sweeps on that origin immediately.

## 3. Cosmetic Filtering & Zero-Reflow Injection
- **Validate CSS selectors before injection** (mirroring `adblock-rust`'s `css-validation` feature) so one malformed rule never breaks an entire stylesheet block.
- **Use stylesheet rules over polling DOM mutations**: Prefer declarative CSS rules injected once; use procedural selectors and `MutationObserver` only when CSS cannot express the match, debounced via `requestIdleCallback` and paused while scrolling.
- **Keep `webRequest` hot paths O(1)**: Cache domain/origin filter verdicts cleanly, invalidate caches explicitly on rule or CNAME updates, and avoid running heavy regex arrays against every media segment (`.m4s`, `.ts`, `/videoplayback`).

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm ad/tracker blocking coverage is never reduced globally to fix a single-site scriptlet conflict.
- [ ] Confirm no two scriptlets overwrite or fight over the same global property path.
- [ ] Confirm `video` playback, seek, captions, quality picker, and live streams work without "Something went wrong" errors.
- [ ] Confirm all injected `.js` files pass `node --check` and contain zero `eval` / `new Function` / unsafe `innerHTML` sinks.
- [ ] Confirm pausing Shields on a site cleanly stops scriptlets, redirects, and cosmetic filters for that host only.
