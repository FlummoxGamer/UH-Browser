# UH Browser Working Notes & Sandbox Lessons

Read alongside `SKILLS.md` before starting any batch so future sessions avoid known sandbox hangs and recurring engineering pitfalls.

---

## 1. Never Run `./gradlew` in the AI Studio Sandbox (Critical)
- **Why sessions got stuck**: Even though `ANDROID_SDK_ROOT` exists in the container, running `./gradlew` on UH Browser (GeckoView + Compose + Media3 + Chaquopy/Python + KSP) hits the ~15-minute RPC timeout (`RPC::DEADLINE_EXCEEDED`), can wedge the container filesystem (`Timed out waiting for applet file system condition`), and leaves `.gradle/` artifacts in the workspace.
- **Flavor mismatch**: `app/build.gradle.kts` sets `isAiStudioAndroid = true` when not in GitHub Actions, omitting `dev`/`stable` product flavors—so `:app:compileDevDebugKotlin` does not exist here anyway.
- **What to do instead**:
  - **Zero local `./gradlew`** inside the AI Studio sandbox.
  - Run a **< 5-second local static CI-parity audit** on every modified file instead:
    - `node --check` on every modified `.js` file
    - Python `xml.etree.ElementTree.parse` on every modified `.xml` file
    - Python static checks for Kotlin delimiter/brace balance, LUB traps (`return try { ... while/for ... }`), swallowed `CancellationException`, shadowed qualifiers, missing imports/resources/`UhIconId`/`SettingsPrefs`, `<= 550` line caps, R8 keep rules, Private-mode isolation, and external brand neutrality
  - Let **GitHub Actions CI** compile and package the APK cleanly.

---

## 2. Recurring Engineering Mistakes to Catch Early

### A. Coroutines & Cancellation Safety
- Never let `runCatching { ... }` or `catch (e: Exception)` / `catch (t: Throwable)` inside a `suspend fun` swallow `CancellationException`. Always add `if (t is CancellationException) throw t` (or check `onFailure { if (it is CancellationException) throw it }`) so cancelled jobs never turn into fake retries or leaked background work.

### B. File-Size Budget (`<= 550L`) & Repo Cap (`< 1,000` files)
- Target **200–500 lines** per Kotlin file with `// --- Section: ... ---` headers; treat **550 lines** as a hard ceiling.
- Plan cohesive splits *before* adding large feature logic (for example, separating link/playlist probing from engine extraction or splitting large Compose cards into focused section composables) so files do not cross 550L mid-batch and force late refactors.
- Avoid micro-file spam—keep each feature to 1–3 cohesive files to stay comfortably below the 1,000-file workspace cap (~625 files currently).

### C. Release R8 / ProGuard Reflection & `rememberSaveable`
- **Python / JS / Reflection bridges**: Whenever Python scripts call Kotlin via `jclass("...")` (e.g., `UhAndroidJsRuntimeBridge`), or JS/native code calls Kotlin via reflection/`@JavascriptInterface`, add `-keep class ... { *; }` in `app/proguard-rules.pro` in the same edit so R8 Release builds do not strip or rename entry points.
- **`rememberSaveable` keys**: Store primitive `String` or `Int` IDs (e.g., `mode.id`) rather than `Enum` objects inside `rememberSaveable` so process-death restoration survives R8 shrinking/obfuscation.

### D. Private Mode & Redirect / Track Parity
- **Image loaders in UI cards**: Every `AsyncImage` or Coil image request inside downloader/preview/card UI must explicitly gate on `!isPrivate` so thumbnails from Private tabs are never written to disk cache.
- **URL redirects across sniffer/prober handoffs**: Check captured media streams and subtitle tracks under *both* the initial URL and the final redirected URL, and forward `detectedSubtitleTracks` into synthetic `UhMediaSnapshot` instances so subtitles are not dropped on redirect.

### E. Static Scanner Accuracy (`""""` Raw Strings)
- When writing quick Python brace/quote auditors for Kotlin files, handle triple-quoted raw strings ending in `""""` (a literal `"` followed by closing `"""`, common in Kotlin regexes) properly so the scanner does not report false-positive unclosed quotes.

---

## 3. Pre-Finish Sanity Gate (Fast Local Audit)
Before marking any batch done:
1. Verify every edited `.kt` file is `<= 550` lines (target `200–500`) and repo file count remains well under `1,000`.
2. Grep all callers of edited functions/models across `app/src/main/java/` and verify parameter names, nullability, imports, and `UhIconId` / `SettingsPrefs` / `R.*` references.
3. Verify zero `CancellationException` swallowing in modified `suspend` code and `!isPrivate` gating on any Private-capable UI/network/cache path.
4. Verify `app/proguard-rules.pro` covers any newly added reflection/JNI/`jclass` bridge.
5. Run `node --check` on modified `.js` and XML parse checks on modified `.xml`; confirm zero `.gradle/` or `build/` artifacts were created in the repo.
6. When shipping a feature/fix batch, bump `versionCode` + `versionName` in `app/build.gradle.kts` and update both `RELEASE_NOTES.md` and `STABLE_RELEASE_NOTES.md` in plain casual English.
