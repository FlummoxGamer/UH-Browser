---
name: web-media-drm-pip
description: Standards and production traps for HTML5 video/audio, MSE/EME/Widevine DRM, MediaSession API, Fullscreen transient activation, Web Audio CORS safety, Picture-in-Picture, and Android AudioFocus/ForegroundService sync. Load whenever building or fixing web or native media playback.
---

# Web Media, DRM, PiP & AudioFocus Standards

> **Sources**: MDN/W3C MediaSession, Fullscreen & Web Audio specs, GeckoView `MediaSession` / `suspendMediaWhenInactive` docs, Android PiP & `AudioFocusRequest` docs, and `maxrave-dev/kotlin-footguns` (`media-playback-footguns`).

## 1. Media Notification Eligibility & Instant State Authority
- **Never publish a media notification for idle/decorative media**: Only activate `MediaSessionService` after actual user-initiated playback starts (`playing` with non-muted real duration or explicit play event)—ignore paused `<video>` posters, tiny animated loops, and `<audio>` icons on pages like Wikipedia that never played.
- **Single source of truth on pause/play transitions**: When the engine (`tab.mediaSessionState.playbackState`) reports `PAUSED` or `STOPPED` (e.g., Activity backgrounded, Settings opened, call/audio focus loss), **trust engine pause immediately**—never let a multi-second cached JS `playing=true` timestamp override an authoritative engine pause.
- **Eliminate `StateFlow` conflation & ended-state traps** (`fgs-state-ended-trap`): Reset transient pending flags (`optimisticPlayState`, `isTransitioning`) on *every* exit path: playing, ready, load error, user pause, and stop.
- **Exact icon parity**: Keep notification small-icon, action buttons, and lock-screen transport state updated atomically from the same playback snapshot (`STATE_PLAYING` / `STATE_PAUSED`), and respect `ACTION_AUDIO_BECOMING_NOISY` and hardware/Bluetooth media keys.

## 2. AudioFocus & Multi-Player Ownership
- **One focus owner at a time** (`audio-focus-multiplayer`): When switching between Web (`GeckoView`) and Native (`Media3`) players, never release the outgoing player's focus *after* the incoming player starts without re-acquiring focus. Use a single `AudioFocusRequest` object on API 26+, handle `AUDIOFOCUS_LOSS`, `AUDIOFOCUS_LOSS_TRANSIENT`, and `CAN_DUCK`, and verify focus grant result on every transition.
- **Recreate session-bound audio effects**: Audio DSP effects (`LoudnessEnhancer`, `Equalizer`, `DynamicsCompressor`) bind to one `audioSessionId` and die when the player swaps or recreates its session—always rebind per session cleanly.

## 3. Web Fullscreen, Transient Activation & Aspect Zoom
- **Fullscreen requires transient user activation**: Calling `el.requestFullscreen()` or clicking a hidden mobile player button from an async WebExtension message fails silently if the page has no recent user gesture. Prefer GeckoView/native fullscreen entry or ensure user-gesture propagation / immediate fallback without forcing the user to tap the video twice.
- **Never override inline video box geometry on adaptive players**: Forcing `width: 100% !important; height: 100% !important; object-fit: cover !important;` breaks MSE players (like YouTube) that compute absolute pixel bounds internally, causing black video with live audio. Use **centered CSS `transform: scale(...)` cropping** (bounded by container `overflow: hidden`) so the player's internal surface geometry and hardware compositor never break.
- **Keep site native fullscreen controls untouched first** and only hide/show custom overlays synchronized with real player chrome visibility.

## 4. Web Audio CORS & DRM Safety
- **CORS silence trap**: Calling `AudioContext.createMediaElementSource(video)` on a cross-origin `<video>` without CORS headers (and `crossOrigin` attribute) permanently silences the element's output. Never attach Web Audio gain graphs to unauthenticated cross-origin streams or EME/Widevine DRM elements; verify same-origin/MSE `blob:` safety before routing audio.
- **Always resume suspended `AudioContext`** on the next user gesture so boosted audio never drops silently.

## 5. Picture-in-Picture (PiP) Smoothness & Isolation
- **Await DOM video isolation ACK before entering PiP** so toolbars/webpage chrome never flash inside the small window, and always keep the fallback timeout short (<150ms) and non-blocking.
- **Non-destructive exit**: Restore only classes/attributes UH Browser added; trigger two staggered `resize` ticks after exiting PiP so responsive players recompute layout cleanly without vertical white bars or left-shifted video.
- **Auto-rebind & tab-awake survival**: While in PiP, maintain foreground service priority and re-bind via `MutationObserver` if a SPA replaces or reloads the `<video>` element after a long pause.
- **Clean refusal**: If no isolatable `<video>` exists or it lives in an unreachable cross-origin iframe, refuse PiP cleanly with a brief toast instead of capturing browser chrome.

## 6. Anti-Downgrade & Parity Checklist
- [ ] Confirm Wikipedia/static pages with paused `<video>`/`<audio>` trigger **zero** media notification.
- [ ] Confirm opening in-app Settings or losing audio focus updates the notification to Paused instantaneously (<100ms).
- [ ] Confirm Aspect `Fill`/`Stretch` zooms cleanly without black-screening hardware-decoded YouTube/MSE video.
- [ ] Confirm cross-origin/DRM streams never get silenced by `createMediaElementSource`.
- [ ] Confirm PiP entry/exit preserves aspect ratio, hides all browser UI, and cleanly restores responsive page layout.
