# UH Browser Working Notes & Sandbox Lessons

Read alongside `SKILLS.md` before starting any batch so future sessions avoid past mistakes, compile cleanly every time, and keep the codebase easy to work with long-term.

---

## 1. Compiling Here Works — Always Use `compile_applet` (Never Manual `./gradlew`)
- **Why the previous batch got stuck and shipped errors**:
  - **Mistake 1 (Wrong compile path)**: Running manual `./gradlew` via `run_command` instead of the built-in **`compile_applet`** tool. First `:app:compileDevDebugKotlin` failed because `app/build.gradle.kts` sets `isAiStudioAndroid = true` outside GitHub Actions (omitting `dev`/`stable` flavors). Then `:app:compileDebugKotlin` spawned a heavy cold Gradle build inside `run_command`, hit the 15-minute `RPC::DEADLINE_EXCEEDED` timeout, and wedged the container filesystem.
  - **Mistake 2 (Skipping compile after getting stuck)**: Falling back exclusively to Python regex checks instead of running **`compile_applet`**, which let a real Kotlin compile error (`"""\$Number"""` / `"""\$Time"""` in `UhStreamManifestParser.kt`) slip into GitHub Actions CI.
- **What NOT to do**:
  - Do **NOT** run `./gradlew` manually via `run_command` in the AI Studio sandbox.
  - Do **NOT** run `:app:assemble*` / `:app:bundle*` locally, and never leave extra build/keystore clutter in the repo.
  - Do **NOT** skip compilation or guess that Kotlin compiles without running `compile_applet`.
- **What TO do instead**:
  - Always run the built-in **`compile_applet`** tool after finishing code changes — it uses the platform's incremental build pipeline and verifies Kotlin/Compose/manifest compilation cleanly (~3 minutes).
  - Pair `compile_applet` with fast local checks (`node --check` on modified `.js`, `xml.etree.ElementTree` on modified `.xml`, R8/coroutine/nullability audits), and let **GitHub Actions CI** handle Release APK/AAB packaging and `devFastRelease` builds.

---

## 2. Future-Proof File Organization (No Arbitrary 550-Line Cap)
- **Why the 550-line cap was removed**: Enforcing a low 550-line ceiling forces frequent premature splits, multiplying file count quickly and pushing the repo toward the **1,000-file AI workspace limit** (~626 files currently).
- **What TO do instead (Cohesion-First Modularity)**:
  - Keep each feature in **1–3 cohesive files** (`FeatureModelsAndStore.kt`, `FeatureController.kt`, `FeatureUi.kt`).
  - Bigger cohesive files (**~600–1,200+ lines**) are completely fine and preferred over splitting into many small files, as long as responsibilities stay focused and organized with clear single-line section headers:
    ```kotlin
    // --- Section: FeatureState ---
    ```
  - Use `grep -n "// --- Section:"` + targeted `view_file` ranges for fast, token-efficient edits.
  - Split a file **only** when it starts mixing unrelated domains or becomes genuinely unwieldy (~1,400–1,500+ lines).

---

## 3. Recurring Kotlin, R8 & Runtime Pitfalls to Catch Early

### A. Triple-Quoted Raw Strings (`"""..."""`) + `$` Interpolation Trap
- In Kotlin raw strings (`"""..."""`), backslash `\` does **not** escape `$`.
- Writing `Regex("""\$Number(%0(\d+)d)?\$""")` makes Kotlin parse `$Number` as string interpolation (`kotlin.Number` classifier error!) instead of a literal regex `\$Number`.
- **Fix**: Write `\${'$'}Number` inside raw strings or use a regular escaped string `"\\\$Number..."`. Always grep modified files for `"""[^"]*\\\$[A-Za-z_]` before compiling.

### B. Coroutines & Cancellation Safety
- Never let `runCatching { ... }` or `catch (e: Exception)` / `catch (t: Throwable)` inside a `suspend fun` swallow `CancellationException`. Always add `if (t is CancellationException) throw t` (or `.onFailure { if (it is CancellationException) throw it }`) so cancelled tasks never turn into false retries or leaked work.

### C. Release R8 / ProGuard Reflection & `rememberSaveable`
- **Python / JS / Reflection bridges**: Whenever Python (`jclass("...")`), JS (`@JavascriptInterface`), or reflection calls Kotlin, add `-keep class ... { *; }` in `app/proguard-rules.pro` in the same edit so Release R8 builds never strip/rename the target class.
- **`rememberSaveable` keys**: Store primitive `String` or `Int` IDs (e.g., `mode.id`) rather than `Enum` objects inside `rememberSaveable` so state restoration survives R8 shrinking/obfuscation.

### D. Private Mode & Redirect / Subtitle Parity
- **Image loaders in UI cards**: Gate every `AsyncImage` or Coil image request inside downloader/preview UI on `!isPrivate` so Private-tab thumbnails are never written to disk cache.
- **URL redirects across sniffer/prober handoffs**: Check captured media streams and subtitle tracks under *both* the initial URL and the final redirected URL, and forward `detectedSubtitleTracks` into synthetic `UhMediaSnapshot` instances so subtitles are not dropped on redirect.

---

## 4. Pre-Finish Gate
1. Run **`compile_applet`** on every code batch and confirm `"Build succeeded"` cleanly.
2. Verify `node --check` on modified `.js` and XML well-formedness on modified `.xml`.
3. Audit modified code for: `"""...\$Identifier"""` raw strings, swallowed `CancellationException`, `!isPrivate` guards on Coil/caches, `app/proguard-rules.pro` keep rules for any reflection/`jclass` bridge, cohesive `// --- Section: ... ---` structure, and repo file count headroom under `1,000`.
4. When shipping a feature/fix batch, bump `versionCode` + `versionName` in `app/build.gradle.kts` and update both `RELEASE_NOTES.md` and `STABLE_RELEASE_NOTES.md` in plain casual English.
