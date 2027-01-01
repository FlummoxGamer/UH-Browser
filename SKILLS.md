# UH Browser Agent Skills Index

## Mandatory Agent Operating Rules
1. **Read `SKILLS.md` and `docs/WORKING_NOTES.md` first** before planning, debugging, or modifying any code in this repository.
2. **Dynamic Phase-Based Skill Switching & Token Efficiency**:
   - Never load all skills at once; load only the **1–3 specific `SKILL.md` files** needed for the **current phase** (`Diagnose` → `Plan` → `Implement` → `Review & QA` → `Compile Gate`).
   - When executing multi-workstream tasks (e.g., GeckoView JS performance → Compose host architecture → Kotlin migration → QA & release), **switch skills dynamically per workstream and per phase**—open the exact skill for the active phase/domain, apply it, then switch to testing/review/release skills before finishing.
   - Read the core instructions at the top of each `SKILL.md` first; read any `## Consolidated Reference Docs` section ONLY when a complex edge case strictly requires it.
   - **Atomic Execution Waves (Zero Context Rot)**: Group multi-domain changes into small, independently verifiable waves (e.g., Wave 1: Dark Mode JS → Wave 2: APZ/Reflow JS & Engine Prefs → Wave 3: Native SurfaceView/Lifecycle → Wave 4: Paint Holding & UI → Wave 5: Settings/Skills → Wave 6: Full Verification & Release Gate). Complete and sanity-check each wave cleanly before advancing.
3. **Never delete or degrade existing working features**: make surgical, verified changes and preserve 100% of existing privacy, anti-fingerprinting, dark mode, UI, and browser functionality.
4. **Project Overrides** (always take precedence over generic upstream skill commands):
   - **Compile Verification via `compile_applet` (NEVER Manual `./gradlew` or Local APK Packaging)**:
     - **DO NOT** run `:app:assemble*`, `:app:bundle*`, or package APKs inside the editor sandbox, and **NEVER** commit or leave extra keystore/config clutter in the workspace.
     - **DO NOT run manual `./gradlew` via `run_command`** in this sandbox: `isAiStudioAndroid = true` omits `dev`/`stable` flavors (`:app:compileDevDebugKotlin` does not exist), and spawning a cold Gradle CLI hits ~15-minute `RPC::DEADLINE_EXCEEDED` hangs.
     - **ALWAYS run `compile_applet`** to verify Kotlin compilation in the AI Studio sandbox (pairs the platform's incremental compiler cleanly with zero hangs), plus `node --check` on modified `.js`, XML parse on modified `.xml`, and fast static CI-parity checks (including raw-string `"""...\$Identifier"""` checks, LUB traps, `CancellationException`, R8 keep rules, and brand neutrality). Hand off full Release APK/AAB packaging and `devFastRelease` builds to GitHub Actions CI.
   - **Compact Modular Architecture & File-Budget Discipline (MANDATORY — see `compact-modular-architecture`)**:
     - Keep the repository cleanly under the 1,000-file AI workspace budget (currently ~626 files).
     - **Default feature budget = 1–3 cohesive Kotlin files** (`FeatureScreen.kt`, `FeatureState.kt` / `FeatureController.kt`, optional `FeatureComponents.kt`). NEVER spam tiny single-class files for one feature, and do **not** split cohesively organized files just because they exceed 550 lines.
     - Cohesive **600–1,200+ line** files organized with explicit `// --- Section: ... ---` headers are future-proof against the 1,000-file cap and easy for sessions to navigate via `grep -n` + surgical line reads. Split a file only when it mixes unrelated domains or grows unwieldy (~1,400–1,500+ lines).
     - Group closely related same-package helpers, sealed states, and UI primitives together rather than splitting 25–80 line micro-files.
     - **100% Kotlin + Jetpack Compose**: ZERO `.java` source files and ZERO XML screen layouts (`res/layout/`). ALL UI, notification, and PiP vector icons MUST live in `UhIconId` + `UhIconSpecsPart1/2.kt` (rendered via `uhIconPainter(...)` for Compose and `UhSystemIconHelper` for Notifications/PiP). Keep XML files strictly limited to Android OS requirements (Manifest, Launcher, Splash, FileProvider, Themes).
   - **Brand Neutrality**: Never mention third-party browser or product brand names in UI copy, code comments, scripts, skills, or release notes.
   - **Release Hygiene & Casual English Changelogs**: On every shipped batch, bump `versionCode` (+1) and `versionName` in `app/build.gradle.kts`, rewrite `RELEASE_NOTES.md`, and cumulatively update `STABLE_RELEASE_NOTES.md` in place. Write BOTH release note files in **simple, casual everyday English** so any everyday user immediately understands what changed—use short, friendly bullet points and NEVER include developer jargon (no CSSOM, APZ, FOUC, WCAG, SHA-256, WeakSet, Shadow DOM, WebRender, PackageInstaller, etc.) or third-party brand names.

## Mandatory Automatic Pre-Finish Testing, Review & Release Gate (DO NOT SKIP)
This gate is **ALWAYS-ON AND AUTOMATIC** for EVERY task and batch—NEVER wait for the user to ask, and NEVER skip it after long multi-wave builds or context compaction:
- **Mandatory `build -> refine -> test -> refine` Cycle**: Every multi-step feature or bug-fix batch MUST follow an iterative `build -> refine -> test -> refine` discipline—never stop at a first-pass implementation or unverified edit. After implementing changes: (1) compile and run static/unit verification, (2) refine layout, edge-case guards, error handling, and UX consistency, (3) execute focused unit/logic tests covering every changed path, and (4) refine again if any test, UI audit, or static check reveals rough edges before final sign-off.
- **Anti-Compaction Rule**: On every multi-step task, ALWAYS include an explicit final checklist step (`Run QA, review, and release skill gate`) in `update_steps` BEFORE starting code edits, and DO NOT mark the task complete until you have executed that step fresh after the final code edit.
- **Domain Skills Before Editing**: Before modifying code in any domain (GeckoView JS, dark mode, Compose UI, navigation/edge-to-edge, Room, permissions/intents, R8, performance), open (`view_file`) the matching 1–3 domain `SKILL.md` files from the table below and apply their rules directly.
- **Pre-Finish Skill Gate (Run Automatically on Every Batch)**: Before claiming ANY code batch complete, explicitly open (`view_file`) and execute ALL of these skills on every modified file:
  - `.agents/skills/bug-hunting-audit/SKILL.md` (5-pass static bug, leak, concurrency, Compose, and JS/XML security audit)
  - `.agents/skills/android-testing-qa/SKILL.md` (8-point edge-case matrix: offline, split-screen/config changes, themes, Private isolation, process death/low RAM, rapid input & cancellation, Android 8–16 API guards, RTL/accessibility)
  - `.agents/skills/kotlin-control-flow/SKILL.md` (branch safety, LUB traps, smart casts, `CancellationException` rethrow in `suspend fun`)
  - `.agents/skills/android-review-checklist/SKILL.md` (end-to-end flow trace, caller self-attack, Compose `remember`/`Lazy*` key/dialog/loading-state audit)
  - `.agents/skills/release-regression-guard/SKILL.md` + `.agents/skills/verification-before-completion/SKILL.md` (fresh evidence-based static + out-of-tree compile verification, zero external branding, version bump, casual English dual release notes)

Check EVERY modified file against these concrete compile-safety rules alongside `compile_applet` verification:
1. **Expression-form `return try` / `return if` / `return when` LUB trap**: NEVER wrap a `while`/`for` loop inside expression-form `return try { ... } catch { ... }` — in Kotlin, loops ALWAYS have type `Unit` (even `while (true)`), causing `LUB(Unit, T) = Any` return-type mismatches. Use statement-form `try { ... } catch { ... }` followed by an explicit `return`.
2. **Triple-quoted raw-string `$` interpolation trap**: Backslash `\` does NOT escape `$` inside `"""..."""`. Never write `"""\$Number"""` or `"""\$Time"""`; use `\${'$'}Number` or a regular escaped string `"\\\$Number"`.
3. **Branch, coroutine & lambda return-type audit**: Confirm every branch of every value-returning `try`, `if/else`, `when`, and inline lambda (`.use {}`, `.run {}`, `.let {}`) produces the exact declared return type (or `Nothing` via explicit `return`/`throw`), and NEVER swallow `CancellationException` inside `suspend` functions.
4. **Caller, override & library signature verification**: Grep existing usages in `app/src/main/java/` to verify exact method signatures, named parameter names, nullability (`String` vs `String?`), visibility (`internal`/`private`), and `override` signatures (e.g., `onNewIntent(intent: Intent)`).
5. **Imports, API-level guards & unused/unreachable code check**: Verify every referenced class, extension function (e.g., `selectedTab`, `toRequestBody`, `toMediaTypeOrNull`), and `R.*` resource is imported and exists in the project; verify every API 27–36 call is guarded for `minSdk = 26`; remove unused imports and unreachable code.
6. **Non-Kotlin syntax check**: Run `node --check` on every modified `.js` file and verify XML well-formedness on every modified `.xml` file.

---

## Installed Open-Source Skills (`.agents/skills/`)

All skills below are sourced directly from maintained open-source GitHub repositories and tailored for this **100% Kotlin + Jetpack Compose + GeckoView + Room** Android browser.

| Skill | Path | Upstream Source | Load When |
| :--- | :--- | :--- | :--- |
| **Systematic Debugging** | `.agents/skills/systematic-debugging/SKILL.md` | `obra/superpowers` | Investigating any bug, crash, regression, or unexpected runtime behavior (root-cause first, no guessing). |
| **Verification Before Completion** | `.agents/skills/verification-before-completion/SKILL.md` | `obra/superpowers` | Before claiming any fix, feature, or refactor is complete (evidence-first verification gate). |
| **Requesting Code Review** | `.agents/skills/requesting-code-review/SKILL.md` | `obra/superpowers` | Running a structured post-batch code review gate before handing off a release batch. |
| **Writing Plans** | `.agents/skills/writing-plans/SKILL.md` | `obra/superpowers` | Designing multi-step features or architectural changes before writing implementation code. |
| **Kotlin Control Flow** | `.agents/skills/kotlin-control-flow/SKILL.md` | `chrisbanes/skills` | Writing or auditing Kotlin branching, `when`, smart casts, early returns, and expression-type safety. |
| **Kotlin API Design** | `.agents/skills/kotlin-api-design/SKILL.md` | `chrisbanes/skills` | Designing modular Kotlin APIs, return-type contracts, value classes, and platform boundaries. |
| **Java to Kotlin Conversion** | `.agents/skills/kotlin-tooling-java-to-kotlin/SKILL.md` | `Kotlin/kotlin-agent-skills` (Official) | Safely converting legacy `.java` files into idiomatic `.kt` files without breaking API or nullability contracts. |
| **Android Branch Review Checklist** | `.agents/skills/android-review-checklist/SKILL.md` | `revanthkumarJ/android-skills` | Final pre-finish review of changed Kotlin/Compose files, tracing every flow and self-attacking changed symbols. |
| **Compose State & Effects** | `.agents/skills/compose-state-and-effects/SKILL.md` | `chrisbanes/skills` | Building/refactoring Compose UI, state hoisting, `LaunchedEffect`/`DisposableEffect`, and preventing memory leaks. |
| **Compose Adaptive Layouts** | `.agents/skills/adaptive/SKILL.md` | `android/skills` (Official) | Handling split-screen, window sizes, configuration-change state preservation, and adaptive Compose UI. |
| **Edge-to-Edge & Viewport** | `.agents/skills/edge-to-edge/SKILL.md` | `android/skills` (Official) | Working on status/navigation bars, `WindowInsets`, IME/soft-keyboard ergonomics, toolbars, or fullscreen layouts. |
| **NavigationEvent & Predictive Back** | `.agents/skills/navigation-event/SKILL.md` | `android/skills` (Official) | Handling predictive back gestures, `BackHandler` migration, dialogs, and SDK 36+ back navigation. |
| **CameraX** | `.agents/skills/camerax/SKILL.md` | `android/skills` (Official) | Working on the built-in QR/barcode camera scanner, `PreviewView`, camera lifecycle, or ML Kit integration. |
| **Android Platform Compliance** | `.agents/skills/android-platform-compliance/SKILL.md` | `revanthkumarJ/android-skills` | Handling back navigation, Android permissions, lifecycle, foreground services, downloads, or OS version compliance. |
| **Android Permissions Security** | `.agents/skills/android-permissions-security/SKILL.md` | `android/skills` (Official) | Auditing `AndroidManifest.xml`, Services, Receivers, Providers, `FileProvider`, PendingIntents, and runtime permissions. |
| **Android Intent Security** | `.agents/skills/android-intent-security/SKILL.md` | `android/skills` (Official) | Handling deep links, external intents, URI parsing, `FileProvider`, or blocking `javascript:`/`file://` injection. |
| **Android Security & Privacy Audit** | `.agents/skills/android-security-audit/SKILL.md` | `liuyi0808/android-review` | Auditing OWASP MASVS security, Private/Incognito isolation, network/TLS safety, storage encryption, or WebView/bridge guards. |
| **Room Offline Cache & Migrations** | `.agents/skills/android-room-offline-cache/SKILL.md` | `revanthkumarJ/android-skills` | Editing Room entities, DAOs, database versions, or offline stores so updates never wipe bookmarks, history, or user data. |
| **Android Accessibility** | `.agents/skills/android-accessibility/SKILL.md` | `new-silvermoon/awesome-android-agent-skills` | Building or polishing UI components: 48dp touch targets, TalkBack `contentDescription`, contrast, semantics, and RTL. |
| **Jetpack Compose Performance** | `.agents/skills/jetpack-compose-performance/SKILL.md` | `android/skills` (Official) | Optimizing Compose recompositions, `LazyColumn`/`LazyGrid` smoothness, stability, and frame jank. |
| **ANR Audit & Fix** | `.agents/skills/anr-audit-and-fix/SKILL.md` | `android/skills` (Official) | Diagnosing main-thread blocks, low-RAM jank, background tab wakeups, or ANR risks. |
| **XML to Compose Migration** | `.agents/skills/migrate-xml-views-to-jetpack-compose/SKILL.md` | `android/skills` (Official) | Safely migrating remaining legacy XML views/fragments to Jetpack Compose without breaking interop. |
| **Mobile Security Coder** | `.agents/skills/mobile-security-coder/SKILL.md` | `sickn33/antigravity-awesome-skills` | Writing secure mobile code: input validation, safe WebView/bridge handling, secrets, and auth hardening. |
| **R8 Analyzer** | `.agents/skills/r8-analyzer/SKILL.md` | `android/skills` (Official) | Reviewing `proguard-rules.pro`, reflection/serialization keep rules, and release-mode R8 minification safety. |
| **Android Profiler** | `.agents/skills/android-profiler/SKILL.md` | `android/skills` (Official) | Investigating CPU hotspots, memory allocations, leaks, startup latency, and jank traces. |
| **Android Working Discipline** | `.agents/skills/android-working-discipline/SKILL.md` | `revanthkumarJ/android-skills` | Enforcing clean, surgical Android refactors without breaking existing screens or architecture boundaries. |
| **Android Coroutines & Flow** | `.agents/skills/android-coroutines-flow/SKILL.md` | `revanthkumarJ/android-skills` | Writing lifecycle-safe `StateFlow`/`SharedFlow` collectors, structured concurrency, and cancellation-safe background work. |
| **Android Gotchas** | `.agents/skills/android-gotchas/SKILL.md` | `revanthkumarJ/android-skills` | Avoiding subtle Android/Compose/Fragment lifecycle, configuration-change, and state-restoration pitfalls. |
| **Compact Modular Architecture** | `.agents/skills/compact-modular-architecture/SKILL.md` | Project Process Skill | Designing ANY new feature or refactor: 1–3 cohesive files per feature, `// --- Section: ---` headers, `UhIconId` icon registry, anti-file-spam & future-proof file-budget rules. |
| **Android Testing & QA** | `.agents/skills/android-testing-qa/SKILL.md` | Project Process Skill | Building static verification checks, feature test matrices, Compose/lifecycle edge-case checklists, and device smoke-test scripts after GitHub Actions builds. |
| **Bug Hunting Audit** | `.agents/skills/bug-hunting-audit/SKILL.md` | Project Process Skill | Running deep 5-pass static bug, leak, concurrency, Compose, and security audits across the full codebase or after major rewrites/merges. |
| **GeckoView Bridge Safety** | `.agents/skills/geckoview-bridge-safety/SKILL.md` | Project Process Skill | Modifying GeckoView sessions, WebExtension ports, content scripts (`assets/`), dark mode/shield/userscript messaging, or tab lifecycle bindings. |
| **Web Rendering & Smoothness** | `.agents/skills/web-rendering-perf/SKILL.md` | Project Process Skill | Optimizing 120fps APZ scrolling, WebRender GPU compositing, zero-reflow content scripts, Paint Holding, `SurfaceView` handoffs, and two-tier GPU dark mode. |
| **Release Regression Guard** | `.agents/skills/release-regression-guard/SKILL.md` | Project Process Skill | Final release gate before version bump: verifying manifest/nav/resource parity, R8 keep rules, brand neutrality, file budget, and zero regressions. |
| **Privacy-Safe Web Compatibility** | `.agents/skills/privacy-webcompat/SKILL.md` | Mozilla `nsRFPService` / `webcompat` | Fixing site breakage or buffering under strict tracking protection, FPP, or adblocking without weakening global privacy defenses. |
| **Web Media, DRM, PiP & AudioFocus** | `.agents/skills/web-media-drm-pip/SKILL.md` | MDN/W3C, GeckoView & `maxrave-dev/kotlin-footguns` | HTML5 media, MSE/EME/DRM, MediaSession sync, fullscreen user activation, Web Audio CORS safety, PiP isolation, and AudioFocus ownership. |
| **Adblock Filter Engine & Scriptlets** | `.agents/skills/adblock-scriptlets-engine/SKILL.md` | `brave/adblock-rust`, `AdguardTeam/Scriptlets` & `uAssets` | Filter parsing, cosmetic CSS, safe scriptlet injection (`set-constant`, `json-prune`), video-ad pruner safety, and `webRequest` caching. |
| **Browser Networking & Downloads** | `.agents/skills/browser-networking-downloads/SKILL.md` | Mozilla Necko/TRR & `krutikJain/android-agent-skills` | HTTP/3, QUIC, 0-RTT privacy trade-offs, DoH/TRR, parallel streaming limits, resilient OkHttp clients, and resumable range downloads. |
| **WebExtension Sandboxing & Isolation** | `.agents/skills/webextension-sandbox-isolation/SKILL.md` | `extensiondev/skill` & MDN | MV2/MV3 lifecycles, `all_frames` scoping, content-script vs page-world safety, COOP/COEP/CORS, and Gecko/Chromium API parity. |
| **Multi-Tab Memory & Battery Lifecycle** | `.agents/skills/tab-memory-battery-lifecycle/SKILL.md` | Android `onTrimMemory` & `maxrave-dev/kotlin-footguns` | Tab sleep/LRU eviction, crash-only resume recovery, `StateFlow` conflation safety, named `Job` cleanup, and foreground service hygiene. |
| **Strict CI Parity & Static Kotlin Guard** | `.agents/skills/ci-static-kotlin-guard/SKILL.md` | `maxrave-dev/kotlin-footguns` & `krutikJain/android-agent-skills` | Zero-local-APK static verification matching GitHub Actions: shadowing, LUB traps, Compose scopes, SQL safety, and API guards. |
| **Custom Compose Vector Icons & Motion** | `.agents/skills/compose-vector-icons-ui/SKILL.md` | `maxrave-dev/kotlin-footguns` | Merged `UhIconId` vector design, 20x20 live-area glyph fitting, button clip discipline, monochrome chips, and slide/crossfade motion. |
| **Touch Arbitration & Overlay Routing** | `.agents/skills/touch-arbitration-overlays/SKILL.md` | Android Input Docs & `maxrave-dev/kotlin-footguns` | Blocking fullscreen gestures behind Compose sheets/menus and webpage DOM overlays, clean `ACTION_CANCEL`, and auto-hide timers. |
| **In-App Updater & Delta Safety** | `.agents/skills/in-app-updater-safety/SKILL.md` | Android `PackageInstaller` & `krutikJain/android-agent-skills` | Global launch detection, fast cached-manifest sheet, async Smart Delta, SHA-256 + signing checks, and atomic session staging. |
| **Browser Benchmarks & Budgets** | `.agents/skills/browser-benchmarks-budgets/SKILL.md` | Android Performance & `krutikJain/android-agent-skills` | Cold/warm startup budgets, Macrobenchmark, Baseline Profiles, JankStats frame pacing, and zero-blocking pre-Frame-1 work. |

---

## Quick Task Routing Examples
- **Any new feature (architecture & file budget)**: `compact-modular-architecture` + `compose-state-and-effects` + `android-testing-qa`
- **Full-project audit / post-refactor bug hunt**: `bug-hunting-audit` + `android-testing-qa` + `release-regression-guard`
- **Pre-finish batch review / Kotlin safety**: `kotlin-control-flow` + `ci-static-kotlin-guard` + `android-review-checklist` + `verification-before-completion`
- **Bug fix / build error**: `systematic-debugging` + `kotlin-control-flow` + `android-gotchas`
- **Web media / YouTube / PiP / gestures / fullscreen**: `web-media-drm-pip` + `touch-arbitration-overlays` + `privacy-webcompat` + `adblock-scriptlets-engine`
- **GeckoView / WebExtension / userscripts / shield bridge**: `geckoview-bridge-safety` + `webextension-sandbox-isolation` + `web-rendering-perf` + `android-security-audit`
- **Network / HTTP3 / DoH / downloads / updater**: `browser-networking-downloads` + `in-app-updater-safety` + `compose-vector-icons-ui`
- **New Compose screen, icons, adaptive layout, or toolbar UI**: `compact-modular-architecture` + `compose-vector-icons-ui` + `compose-state-and-effects` + `adaptive` / `edge-to-edge`
- **Tab sleep / background resume / memory / battery**: `tab-memory-battery-lifecycle` + `browser-benchmarks-budgets` + `anr-audit-and-fix`
- **QR scanner / camera / back navigation**: `camerax` + `navigation-event` + `edge-to-edge`
- **Smoothness / lag / dark mode / flicker / low-RAM / R8 fix**: `web-rendering-perf` + `browser-benchmarks-budgets` + `jetpack-compose-performance` + `anr-audit-and-fix` / `r8-analyzer`
- **Security / privacy / permissions / intents / userscript guard**: `android-permissions-security` + `android-intent-security` + `android-security-audit`
- **Async state / observers / downloads / storage**: `android-coroutines-flow` + `android-room-offline-cache` + `android-working-discipline`
- **Modularization / Java-to-Kotlin migration**: `compact-modular-architecture` + `kotlin-api-design` + `kotlin-tooling-java-to-kotlin`

