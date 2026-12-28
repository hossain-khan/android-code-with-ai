# Release Process Guide: CodeMateX

This document outlines the standard release lifecycle and CI/CD automation workflow for **CodeMateX**. All AI agents and maintainers must follow these steps to ensure consistent versioning, signed binary verification, and smooth Play Store deployment.

---

## 1. Overview & Release Architecture

```mermaid
graph TD
    A[Checkout chore/bump-version-X.Y.Z] --> B[Bump versionCode & versionName in app/build.gradle.kts]
    B --> C[Draft Google Play Release Notes & Update RELEASE.md CHANGELOG]
    C --> D[Run ./gradlew formatKotlin && ./gradlew check]
    D --> E[Open & Merge Pull Request to main]
    E --> F[Tag Release vX.Y.Z on main]
    F --> G[Publish GitHub Release]
    G --> H[GitHub Actions: android-release.yml triggers]
    H --> I[Build Signed APK & AAB with Production Keystore]
    I --> J[apksigner verifies Signature & SHA-256 Certificate Fingerprint]
    J --> K[Attach Verified APK & AAB to GitHub Release]
```

---

## 2. Step-by-Step Release Procedure

### Step 1: Create a Release Branch
Ensure `main` is up to date and create a dedicated version bump branch:
```bash
git checkout main
git pull --rebase
git checkout -b chore/bump-version-X.Y.Z
```

---

### Step 2: Bump Version in `app/build.gradle.kts`
Open [`app/build.gradle.kts`](app/build.gradle.kts) and update `defaultConfig`:
- Increment `versionCode` by `1` (must always be monotonically increasing for Google Play).
- Set `versionName` to the semantic version string (e.g., `"1.8.0"`).

```kotlin
defaultConfig {
    applicationId = "dev.hossain.codematex"
    minSdk = libs.versions.minSdk.get().toInt()
    targetSdk = libs.versions.targetSdk.get().toInt()
    versionCode = 9          // <-- Increment
    versionName = "1.8.0"    // <-- Set new semantic version
    // ...
}
```

---

### Step 3: Create Google Play Release Notes & Update CHANGELOG
1. Create a new release notes file under [`project-resources/google-play/release-notes/release-notes-vX.Y.Z.txt`](project-resources/google-play/release-notes/).
2. Prepend a new row for version `X.Y.Z` to the [Release History & Cadence Reference (CHANGELOG)](#4-release-history--cadence-reference-changelog) table in [`RELEASE.md`](RELEASE.md).

> [!IMPORTANT]
> **Google Play Console Character Limit**: Release notes must be **strictly under 500 characters** per language.

**Template**:
```text
=== GOOGLE PLAY RELEASE NOTES (Max 500 characters) ===

What's New in vX.Y.Z:
• Feature 1: Description of key user-facing feature.
• Feature 2: Performance or UX improvement.
• Feature 3: Bug fix or architectural optimization.
```

---

### Step 4: Run Code Quality & Verification Checks
Execute formatting and complete test verification locally:
```bash
./gradlew formatKotlin && ./gradlew check
```

Ensure that:
- Spotless Kotlin formatting passes without modifications.
- Android Lint passes with 0 errors.
- All JVM unit tests pass (100% success).
- Kover coverage verification passes.

---

### Step 5: Commit, Push, and Open Pull Request
Commit the version bump, release notes, and changelog update:
```bash
git add app/build.gradle.kts project-resources/google-play/release-notes/release-notes-vX.Y.Z.txt RELEASE.md
git commit -m "Bump version to X.Y.Z (versionCode N) with release notes"
git push -u origin chore/bump-version-X.Y.Z
```

Create a Pull Request with `gh pr create`:
```bash
gh pr create \
  --title "Bump version to X.Y.Z (versionCode N) and add release notes" \
  --body "## Summary
Prepares CodeMateX vX.Y.Z (versionCode = N).

### What's Changed:
- Bullet point 1
- Bullet point 2

### Verification:
- Passed ./gradlew formatKotlin && ./gradlew check."
```

---

### Step 6: Merge PR & Sync `main`
Once reviewed and approved:
1. Merge the Pull Request on GitHub.
2. Pull latest `main` locally:
```bash
git checkout main
git pull --rebase
git branch -d chore/bump-version-X.Y.Z
```

---

### Step 7: Tag & Publish Release
Create and push the git tag:
```bash
git tag X.Y.Z
git push origin X.Y.Z
```

Publish the official GitHub Release:
```bash
gh release create X.Y.Z \
  --title "CodeMateX vX.Y.Z" \
  --notes "## What's Changed in vX.Y.Z:
- Summary of improvements
- Bug fixes and optimizations"
```

---

## 3. Automated CI/CD Pipeline (`android-release.yml`)

When a GitHub Release is published, [`.github/workflows/android-release.yml`](.github/workflows/android-release.yml) automatically executes:

1. **Validates Secrets**:
   - Asserts `PLAYGROUND_AUTH_TOKEN` secret is configured (fails build immediately if missing, ensuring production binaries authenticate with the Cloudflare Workers playground proxy).
   - Decodes base64-encoded release keystore from repository secrets (`KEYSTORE_BASE64`).
2. **Builds Release Binaries**:
   - Compiles `assembleRelease` (producing `codematex-vX.Y.Z.apk`).
   - Compiles `bundleRelease` (producing `codematex-vX.Y.Z.aab`).
3. **Signs with Production Keystore**:
   - Signs release artifacts with the production key and credentials from repository secrets (`KEYSTORE_PASSWORD`, `KEY_ALIAS`).
4. **Cryptographic Validation**:
   - Runs `apksigner verify --verbose --print-certs` on the generated release APK.
   - Extracts the SHA-256 certificate fingerprint and asserts it strictly matches the production key:
     ```text
     c0547bb27a85df762bf6a96e2f1837c76891eb294efb70f05f778fef1db441e8
     ```
   - Automatically fails the build if signed with a debug certificate or mismatched key.
5. **Artifact Publishing**:
   - Uploads `codematex-vX.Y.Z.apk` and `codematex-vX.Y.Z.aab` directly to the GitHub Release.

---

## 4. Release History & Cadence Reference (CHANGELOG)

| Version | `versionCode` | Release Date | Key Highlights |
| :---: | :---: | :---: | :--- |
| `1.38.0` | `66` | 2026-12-27 | Upgraded minor and patch dependencies (#570): LiteRT-LM 0.21.0 (scoped deprecation suppression on `sendMessageAsync` to retain JNI callback safety), `multiplatform-markdown-renderer` 0.47.0 (with `compileSdk 37.2`), `compose-highlight` 0.42.0 (`CodeBlockStyle.lineNumbers` migration across chat, settings, and guided lessons), AndroidX Core KTX 1.20.0, Activity Compose 1.13.1, KSP 2.3.16, and Fragment 1.9.2 (resolving Play Console SDK warning, #569). |
| `1.37.1` | `65` | 2026-12-13 | Derived default `ModelConfig.maxTokens` from `AiModel.contextWindow` (up to 8,192 tokens) so 8K models like Gemma 4 E2B are no longer capped at 2,048 tokens by default (#562, #563); added `isCompacting` UI state so chat input shows `"Summarizing earlier conversation..."` during compaction instead of `"Initializing model..."`; clarified `Max tokens` slider guidance in `ModelConfigBottomSheet`; added clickable Official & Community source attribution badges to Guided Lessons courses and course details (#565, #566); added Gradle Managed Device (`pixel6Api35`) instrumentation test suite and post-merge CI workflow (#560, #561). |
| `1.37.0` | `64` | 2026-12-13 | Completed Epic #531 improvements: automatic context compaction with Room v5 persistence and Settings toggle (#536); native token-count Context Window Gauge (#534, #537) and budget-aware history restore (#535); clearer paused, failed, and cancelled model download notifications and reduced list stutter (#539); Pixel 6/7 OpenCL GPU support (#532), Pixel 10/11 internal model storage (#533), engine lifecycle race hardening (#540), and LiteRT-LM 0.20.1 (#544). |
| `1.36.0` | `63` | 2026-11-22 | Fixed Kotlin Tour course generator blockquote-nested code fence parsing across Beginner and Intermediate lessons with Python and Kotlin regression tests (#525); added manual scroll-to-end lesson auto-completion with a bouncy spring `AnimatedContent` transition (#526); scaled down Markdown heading typography (`h1`-`h6`) relative to body text in `MarkdownMessage` (#527); updated CI release workflow to publish `codematex-vX.Y.Z.apk` and `codematex-vX.Y.Z.aab` artifacts (#524). |
| `1.35.0` | `62` | 2026-11-22 | Adopted Jetpack Compose 1.13.0 (BOM `2026.11.01`, `compileSdk 37.1`) with `ContentListCacheWindow` preloading for chat/session/lesson lists and `AppDialogProperties` blur-behind (#519); updated AGP to 9.5.2 (#522); added live available RAM readout and full-width "Unload Model from Memory" action to `DeviceMemoryBanner` (#522); added confirmation snackbar with freed storage on model deletion (#521); removed non-working model variants (`Qwen3-1.7B`, `Qwen3-4B`, `Qwen2.5-Coder-3B`, `DeepSeek-R1-7B`) from the allowlist (#520). |
| `1.34.0` | `61` | 2026-11-20 | Expanded the on-device LiteRT-LM 0.19.1 model catalog with 6 new non-gated models from `litert-community` on Hugging Face (#515, #516): Qwen 3 1.7B (INT4), DeepSeek-R1 Distill Qwen 1.5B (INT8), SmolLM3 3B (INT4), Qwen 3 4B (INT4), Qwen 2.5 Coder 3B (INT8), and DeepSeek-R1 Distill Qwen 7B (INT4), all pinned to immutable commit SHAs with verified SHA-256 checksums. |
| `1.33.2` | `60` | 2026-11-20 | Upgraded core dependencies to latest stable versions (#513): LiteRT-LM 0.19.1, Material 3 1.5.0, Metro DI 1.6.0, AGP 9.5.1, KSP 2.3.14, WorkManager 2.12.0 (`getNullableStringArray` migration), DataStore 1.3.0, OkHttp 5.5.1, kotlinx-serialization 1.13.0, compose-highlight 0.41.1, and multiplatform-markdown-renderer 0.46.0; replaced non-colliding fully qualified class names with explicit imports and formatted Kotlin sources (#512). |
| `1.33.1` | `59` | 2026-11-09 | Refined Jetpack Compose animations with draw-phase `radialGradientScrim(colorProducer)` reads, coordinated `updateTransition` in chat benchmark, onboarding, and lesson quizzes, `graphicsLayer` icon rotation, and `AnimatedContent` in interactive snippet execution (#508); hoisted Home and Session History scroll states across adaptive breakpoints and keyed `rememberRetained` state in lesson presenters (#509); refined keyboard & D-pad focus navigation with single-stop `toggleable`/`selectable` rows, lazy filter chip composition readiness, Escape key focus clearing on debug text fields, and `accessibleFocusOutline` coverage (#510). |
| `1.33.0` | `58` | 2026-11-09 | Upgraded Metro DI to 1.5.2 with `@SubCircuitInject` codegen (eliminating 28 manual SubCircuit factories) and native `@Inject`/`@Qualifier` annotations fixing persisted RAM warning preferences in `SystemMemoryManager` and guarding Android Auto-Backup initialization (#505); upgraded Slack Circuit to 0.39.0 with first-party Compose `RetainObserver` lifecycle support and `NavStack.currentRecord` (#505); upgraded Kotlin 2.4.21, KSP 2.3.13, Material 3 1.5.0-rc01, and Core KTX 1.19.1 (#505). |
| `1.32.0` | `57` | 2026-10-31 | Unified scrolling left pane on tablets and foldables expanding "Chat with AI Tutor" to full height (#501); resolved Metro DI initialization crash on launch; eliminated main-thread blocking in download tracking (#416); added configurable background RAM eviction settings (#417); filtered unknown topic tiles from topics grid (#418). |
| `1.31.0` | `56` | 2026-10-25 | Hardened on-device AI chat lifecycle: multi-turn conversation history preservation & replay after Stop or cancellation (#408); transparent model reloading on return to chat after background RAM eviction (#411); refined app icon variants and updated JetBrains Junie CI review automation (#496). |
| `1.30.0` | `55` | 2026-10-24 | Redesigned app launcher icon & branding (#488): modern Neon Code Spark adaptive launcher icon with foreground, background, and Material You monochrome layers across all density buckets, plus updated 512x512 Play Store graphic. |
| `1.29.1` | `54` | 2026-10-23 | Fixed chat benchmark SubCircuit streaming regressions (#486): stabilized `SubCircuitContent` key so phone users can expand/collapse the technical panel while tokens stream and tablet sidebar CPU/RAM telemetry bars remain stable without flickering; added JetBrains Junie CI agent workflow (#485). |
| `1.29.0` | `53` | 2026-10-17 | Full Tier 2 & Tier 3 Adaptive Quality Certification (Epic #470): active AI chat inference & dialog state retention across recreation; scroll position and anchor preservation across window breakpoint transitions; Escape key dismissal for text inputs & menus; accessible high-contrast keyboard focus indicators; 48dp minimum touch targets; and automated adaptive continuity test matrix. |
| `1.28.0` | `52` | 2026-10-16 | Chat session deletion confirmation dialog in session history preventing accidental data loss; hardened native LiteRT-LM conversation lifecycle preventing stale handles or stalls on interrupted response; sanitized typography and expanded test coverage. |
| `1.27.0` | `51` | 2026-10-15 | Full Tier 2 Adaptive Optimized Quality compliance (Epic #451) for large screens, tablets, and desktops: global keyboard shortcuts (Esc, Ctrl/Cmd+N, Ctrl/Cmd+,, Ctrl/Cmd+F); dynamic visual scrollbars on mouse/trackpad scrolling; pointer hover states and tooltips; secondary-click context menus; and large screen width constraints on secondary flows. |
| `1.26.0` | `50` | 2026-09-27 | Upgraded compose-highlight to 0.39.0 with optimized token recomposition, faster code rendering, and modern slot architecture across guided courses, interactive snippets, and AI tutor chat. |
| `1.25.0` | `49` | 2026-09-26 | Upgraded compose-highlight to 0.38.0; adopted HighlightThemeDescriptor with singleton caching and live syntax theme palette color swatches in Code Block Display settings; synchronous language alias normalization via HighlightLanguage across Markdown and course lessons. |
| `1.24.0` | `48` | 2026-09-24 | On-device AI engine lifecycle & memory leak fixes (clean GPU close before CPU fallback, conversation handle reset on cancel, in-memory context restoration indicator); CircuitX SubCircuits modularization; Room DB & course progress inspector debug tools. |
| `1.23.1` | `47` | 2026-09-12 | Sticky language filter chips in Guided Lessons course catalog screen with dynamic topic accent tinting, atmospheric radial background glow interpolation across languages, and smooth fade transitions without motion bounce. |
| `1.23.0` | `46` | 2026-09-12 | Bundled official 'Kotlin Tour: Beginner' and 'Kotlin Tour: Intermediate' interactive courses (16 chapters, 250+ snippets) with Kotlin Playground execution; bundled official 'Go by Example' comprehensive course (85 runnable lessons); upgraded Circuit 0.38.0, Metro 1.4.3 (@BindingContainer), LiteRT-LM 0.17.0, Compose BOM 2026.09, and Room 2.8.5. |
| `1.22.4` | `45` | 2026-09-08 | Reactive network connectivity monitoring with Android ConnectivityManager; smart offline mode automatically hiding "Run Code" playground buttons when disconnected; pre-flight network validation check for code runner. |
| `1.22.3` | `44` | 2026-09-08 | Polished playground terminal output eliminating trailing blank lines and stdout flushes; updated modern Compose Compiler Stability starter prompt for Android AI Tutor; expanded test coverage for playground snippet execution and topic styling. |
| `1.22.2` | `43` | 2026-09-07 | Comprehensive Circuit Shared Element Transitions across the application: fluid topic card morphing into Chat TopAppBar, seamless course/chapter/lesson card transitions, active model status bar shared bounds with Model Picker, and session history transitions to restored chat sessions. |
| `1.22.1` | `42` | 2026-09-07 | TypeScript code execution support in Guided Lessons via Cloudflare Workers edge proxy; Node.js runtime execution with terminal output console for 22 TypeScript foundation course snippets; automated edge playground snippet test suite. |
| `1.22.0` | `41` | 2026-09-07 | Multi-language code execution via Cloudflare Workers edge proxy (`EdgePlaygroundCodeRunner`) supporting Kotlin, Go, Python, and Rust; 90 interactive foundation course snippets (94% coverage) verified and runnable with terminal output; server-side automatic script-to-main wrapping for Kotlin; dynamic per-language playground branding; safe offline-first verification test suite. |
| `1.21.0` | `40` | 2026-09-07 | Bundled official 'Rust by Example' guided course (24 chapters, 196 interactive lessons); integrated on-demand in-app code execution with terminal output console; migrated playground execution to Cloudflare Workers edge proxy microservice (`https://code-playground.gohk.xyz/`) with edge caching (<50ms) and Bearer auth; maintained 100% offline-first reading core. |
| `1.20.0` | `39` | 2026-09-03 | Sticky live syntax highlighting code preview in portrait mode on Code Block Display screen; adaptive 2-pane master-detail layout for tablets and expanded screens with expanded code snippet; interactive hero banner model and memory status bar with one-tap model switching; immediate reactive model readiness updates on download completion; refined UI spacing and solid progress indicators. |
| `1.19.0` | `38` | 2026-09-03 | Dedicated Guided Courses carousel on Home Screen with one-tap course access; renamed topic section to 'Chat with AI Tutor'; prioritized System Design and Web Development topics; decluttered TopAppBar; upgraded AGP 9.4.0, Gradle 9.6.0, and compose-highlight 0.36.0. |
| `1.18.0` | `37` | 2026-09-02 | Bundled Swift Foundations guided course with 9 chapters, 25 lessons, and interactive Quick Check quizzes; compact code blocks with line numbers off by default; native engine cleanup mutex synchronization preventing cross-thread use-after-free; and automated CI Swift snippet validation. |
| `1.17.5` | `36` | 2026-09-01 | Fixed on-device conversation cancellation latching so interrupting an AI response cleanly resets the conversation handle, enabling follow-up questions without 0-token stalls; hardened native C++ LiteRT-LM conversation lifecycle. |
| `1.17.4` | `35` | 2026-08-31 | Instant zero-resource heuristic chat summarization (< 20ms) eliminating engine mutex contention and background stalls during active chat; proactive native model unloading before memory headroom checks; sequential course lesson backstack navigation. |
| `1.17.3` | `34` | 2026-08-31 | In-memory model reuse when returning to chat from course lessons with 0 MB extra memory allocation; in-context notification permission request for model downloads per Google Play FGS perception policies; Play Console FGS guide. |
| `1.17.2` | `33` | 2026-08-31 | Applied user Code Block Display settings (syntax themes, font size, density preset, line numbers, and language/copy toggles) across all course lesson code blocks. |
| `1.17.1` | `32` | 2026-08-31 | Fixed code block language badge and copy button visibility toggle logic; scrollable empty chat starter prompt cards on compact screens; locked tutor persona picker during active inference; updated LiteRT-LM runtime (0.16.1) and compose-highlight (0.35.0). |
| `1.17.0` | `31` | 2026-08-30 | Centralized Settings screen for AI personas, RAM eviction, Wi-Fi downloads, haptics, and storage; Code Block Customization with live preview (Tomorrow, Atom One, GitHub, Dracula); custom developer profile context injection. |
| `1.16.3` | `30` | 2026-08-29 | First-time user onboarding walkthrough introducing on-device privacy, interactive guided courses & quizzes, and hardware acceleration; community feedback & GitHub issue reporting integration; full edge-to-edge support with safe navigation bar insets; and home title long-press easter egg. |
| `1.16.2` | `29` | 2026-08-29 | System low memory handling & 3-minute background eviction grace timer, pre-flight RAM headroom checks preventing device OOM/LMK kills, on-device LLM runtime debug telemetry screen, and course starter card tap auto-dismissal. |
| `1.16.1` | `28` | 2026-08-28 | Course progress badges (Completed, Current, Upcoming), touch-aware chat auto-scroll pause on drag, and course banner preference persistence. |
| `1.16.0` | `27` | 2026-08-28 | Bundled Interactive Guided Learning Courses (Kotlin, Python, TypeScript, Go, Rust), syntax highlighting with `compose-highlight`, interactive Quick Check quizzes with instant feedback, ephemeral Ask AI Tutor chat, and topic-accented atmospheric radial glow across Home and Course cards. |
| `1.15.1` | `26` | 2026-08-28 | Direct AI answers with silent thought constraints in system prompts, Markdown & streaming code block stability. |
| `1.15.0` | `25` | 2026-08-28 | Syntax-highlighted Markdown code blocks with Highlight.js and line numbers, adaptive top app bar actions, full crash error traces. |
| `1.14.0` | `24` | 2026-08-27 | Fluid 1% model download progress with Compose animation, user chat message long-press copy with haptics, active model TopAppBar subtitle, technical telemetry panel spring animations, and first-time onboarding empty state card. |
| `1.13.1` | `23` | 2026-08-27 | Per-model hyperparameter tuning with animated setting explanations, smooth exit animations across all modal bottom sheets, conditional tune button visibility, and full sheet expansion. |
| `1.13.0` | `22` | 2026-08-27 | Model catalog expansion (Qwen 2.5 Coder 1.5B, Qwen 3 0.6B, Phi-4 Mini), live context usage gauge, silent background downloads, and complete Google Truth 1.4.5 test suite modernization. |
| `1.12.2` | `21` | 2026-08-26 | Binary gigabyte (1024^3) memory precision for device RAM detection and compatibility checks, work package alignment, M3 Markdown heading typography hierarchy, and comprehensive KDoc interface documentation. |
| `1.12.1` | `20` | 2026-08-26 | Multi-tier runtime fallback (NPU -> GPU -> CPU), JNI callback exception isolation, animated responsible AI code disclaimer, idiomatic Kotlin Duration refactoring, and @Immutable Compose stability. |
| `1.12.0` | `19` | 2026-08-26 | LiteRT JNI safety & native lifecycle hardening, atomic model downloads, transactional Room persistence, monotonic TTFT metrics, and Kotlin 2.4 architecture updates. |
| `1.11.0` | `18` | 2026-08-25 | Persistent AI Tutor personas, Jetpack Preferences DataStore, multiplatform-markdown-renderer v0.44.0 with Monospace code blocks, session history animations. |
| `1.10.0` | `17` | 2026-08-25 | Live CPU/RAM telemetry bars during init, UI & test package reorganization, Codecov Test Analytics. |
| `1.9.3` | `16` | 2026-08-25 | Smart auto-scroll with Jump-to-Bottom pill, download complete notifications, R8 size optimization. |
| `1.9.2` | `15` | 2026-08-24 | Room database v2 schema migration (messageId) for stable chat scrolling, Mutex synchronization in LlmEngineImpl preventing native thread races, compose @ThemePreviews/@DevicePreviews across all screens, and asymmetric chat bubbles. |
| `1.9.1` | `14` | 2026-08-23 | Streamlined AI Tutor Personas (Senior Architect, Beginner Tutor, Interview Coach), friendly model display names, real-time throughput metrics (TTFT, decode speed) in technical benchmarking panel, and tuned default prompting. |
| `1.9.0` | `10` | 2026-08-24 | Hardware benchmark scorecard, model config sheet, download cancel/delete management. |
| `1.8.3` | `12` | 2026-08-23 | Initialization safety preventing sending messages while models are preparing, clean single-line ModelCard headers, and model deletion confirmation dialog polish. |
| `1.8.2` | `11` | 2026-08-23 | Model deletion and device storage recovery with confirmation dialogs, active model highlight badges, model-named download notifications with deep linking (codematex://models), and reactive repository flows. |
| `1.8.1` | `10` | 2026-08-23 | Chat initialization coroutine lifecycle fix, zero memory buffering for multi-gigabyte downloads, manual stop preserving hardware acceleration without CPU fallback, and M3 retry error container. |
| `1.8.0` | `9` | 2026-08-23 | Background download service with WorkManager, sticky notifications, foreground download progress. |
| `1.7.0` | `8` | 2026-08-22 | SOLID architecture refactor (P1-P6), HTTP range downloader, JNI safety, M3 input dock. |
| `1.6.0` | `7` | 2026-08-21 | Production release keystore enforcement, initial Google Play release notes, Markdown chat typography. |
| `1.5.0` | `6` | 2026-08-20 | Atmospheric M3 Jetcaster redesign, multi-pane adaptive layouts, wavy progress indicators. |
| `1.4.0` | `5` | 2026-08-19 | On-device LiteRT-LM runtime integration, Gemma 2B/4B model allowlist. |
