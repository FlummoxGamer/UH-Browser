---
name: privacy-webcompat
description: Privacy-preserving web compatibility and anti-breakage engineering for GeckoView/Firefox-based browsers. Load when a website (video player, login, payment, CAPTCHA, or streaming app) breaks or buffers under strict tracking protection, anti-fingerprinting, or adblocking.
---

# Privacy-Preserving Web Compatibility & Anti-Breakage

> **Sources**: Mozilla `nsRFPService` / `privacy.fingerprintingProtection` docs, `mozilla/webcompat` intervention patterns, `arkenfox` / ETP compatibility baselines, and Brave/uBlock anti-breakage principles.

## 1. Core Principle: Fix Breakage Without Weakening Privacy
- **Never disable trackers, adblocking, HTTPS-Only, or anti-fingerprinting globally** just to make one site work.
- Isolate the exact failing signal first (blocked script vs. network pref vs. FPP target vs. scriptlet conflict vs. CORS/Web Audio hook) before changing a single rule.
- Prefer **narrow, domain-scoped, reversible shims or spec-compliant fixes** (e.g., fixing a broken JS hook or restoring a safe default perf pref) over relaxing global shield categories.

## 2. GeckoView `nsRFPService` & FPP Discipline
- **Use targeted overrides (`privacy.fingerprintingProtection.overrides`)** rather than turning off `privacy.fingerprintingProtection`.
- Keep `+AllTargets` and `+CanvasRandomization` active; evaluate breakage against **specific** known high-breakage targets (`-HttpUserAgent`, `-MediaCapabilities`, `-WindowOuterSize`, `-ScreenRect`, `-CSSPrefersColorScheme`, etc.) before adding any new exception.
- **Avoid double-hooking in JS** what Gecko C++ FPP already protects (e.g., `getBoundingClientRect`, `getComputedStyle`, `canvas` readbacks). JS prototype hooks break `Function.prototype.toString` checks, create timing drift, and trigger bot/integrity screens on modern video apps.
- Keep `privacy.resistFingerprinting.reduceTimerPrecision.microseconds` aligned with 90/120Hz rendering (`200µs`) so frame loops do not quantize into visible stutters.

## 3. Distinguishing Privacy Defenses from Accidental Self-Breakage
- **Check media/streaming capability prefs**: Disabling `dom.netinfo.enabled` or `MediaCapabilities` globally can force adaptive players (DASH/HLS) onto bad bitrate tiers or infinite buffering; test whether Gecko's native FPP handles the vector safely without starving ABR algorithms.
- **Check `TrackingCategory.SCRIPTS_AND_SUB_RESOURCES` vs. site-required CDN scripts**: When a first-party video/auth script loads from a sibling CDN domain, prefer an explicit, narrowly scoped exception rule over downgrading the user's Shield level.
- **Preserve challenge/verification pages**: Never inject aggressive cosmetics, popunder overrides, or dark-mode mutations onto CAPTCHA, Turnstile, or OAuth frames.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm global Shield level, ad/tracker categories, cookie isolation, HTTPS-Only, and FPP toggles remain at full strength.
- [ ] Confirm the root cause was reproduced/traced to a concrete pref, rule, scriptlet, or JS hook (never guessed).
- [ ] Confirm any domain exception is narrowly scoped, user-visible/resettable in Shield controls, and never persisted for Private tabs.
- [ ] Confirm zero JS prototype wrappers duplicate protections already enforced natively by Gecko C++.
- [ ] Confirm login, video seek, adaptive quality switching, and fullscreen still pass on both strict and standard Shield modes.
