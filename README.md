[![Android CI](https://github.com/hossain-khan/android-code-with-ai/actions/workflows/android.yml/badge.svg)](https://github.com/hossain-khan/android-code-with-ai/actions/workflows/android.yml) [![Android Release Build](https://github.com/hossain-khan/android-code-with-ai/actions/workflows/android-release.yml/badge.svg)](https://github.com/hossain-khan/android-code-with-ai/actions/workflows/android-release.yml) [![codecov](https://codecov.io/gh/hossain-khan/android-code-with-ai/graph/badge.svg?token=F4QSYSTLTX)](https://codecov.io/gh/hossain-khan/android-code-with-ai) [![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE) [![](https://playbadges.pavi2410.com/badge/downloads?id=dev.hossain.codematex&pretty)](https://play.google.com/store/apps/details?id=dev.hossain.codematex&pcampaignid=web_share)

# <img src="project-resources/app-icon/v2/neon_code_spark_icon_transparent-trimmed.png" height="22" alt="CodeMateX logo"/> CodeMateX - Code with AI

An **on-device AI coding tutor** for Android. Chat privately with locally-executed Large Language Models (LLMs) about programming languages, algorithms, architecture, and system design, or learn via guided interactive courses - **100% private on-device AI, offline-first courses, and zero subscription fees**.

<a href="https://play.google.com/store/apps/details?id=dev.hossain.codematex&pcampaignid=web_share" target="_blank"><img src="https://liquidlabs.ca/img/google-play.svg" height="45"></a>

---

## ✨ Features

- 🧠 **100% On-Device AI** - Run Large Language Models locally on your device with complete privacy, zero cloud LLM dependency, and no subscription fees.
- 🤖 **Curated Model Catalog** - Download and run optimized coding models (Gemma, Qwen Coder, Phi-4 Mini) with automatic hardware acceleration.
- 🎓 **Interactive Guided Courses** - 10+ bundled curricula across **Kotlin** (Beginner & Intermediate Tours, Foundations), **Go** (Go by Example, Foundations), **Rust** (Rust by Example, Foundations), **Python**, **TypeScript**, and **Swift** with 600+ bite-sized lessons, interactive quizzes, and progress tracking.
- ▶️ **In-App Code Execution & Terminal Runner** - Run interactive code snippets in Kotlin, Go, Rust, Python, and TypeScript with real-time terminal output and smart offline detection.
- 🏷️ **Language Filter Chips** - Seamlessly filter guided courses by language with sticky chips, dynamic topic themes, and smooth fade transitions.
- 🧭 **Topic Discovery & Starters** - Explore programming topics with prompt starters and course recommendations to kickstart learning.
- 🎭 **Tutor Personas** - Tailor AI explanations with switchable teaching styles (**Senior Engineer**, **Beginner Tutor**, **Interview Coach**).
- 💬 **Rich Markdown & Code Highlighting** - Formatted responses with fast syntax highlighting, line numbers, and copy-to-clipboard actions.
- 💾 **Chat History & Context Compaction** - Multi-turn conversation persistence with automatic AI-generated session summaries and automatic context compaction for long chats.
- 🎨 **Material 3 Expressive & Adaptive** - Modern Material You theming with dynamic topic accents and responsive layouts for phones, foldables, and tablets.
- 📐 **Tier 2 & Tier 3 Adaptive Certified** - Built for phones, foldables, tablets, and desktops with seamless state continuity during rotation, full Tab keyboard navigation with accessible focus outlines, and Escape key dismissal.

---

## 🛠️ Tech Stack

| Layer | Technology | Description |
|---|---|---|
| **UI & Layout** | **Jetpack Compose + Material 3 Expressive** | Modern declarative UI with adaptive multi-pane window sizing |
| **Architecture** | **Slack Circuit** | MVI-based Presenter/UI pattern with unidirectional data flow |
| **Dependency Injection** | **Metro** | KSP-based compile-time dependency injection |
| **Inference Runtime** | **Google LiteRT-LM (0.21.0)** | High-performance edge AI model runtime |
| **Code Runner** | **Cloudflare Workers + Kotlin Playground** | Edge proxy microservice executing sandboxed interactive code |
| **Syntax Highlighting** | **compose-highlight (0.42.0)** | Native Compose Highlight.js engine for streaming & static code blocks |
| **Markdown Rendering** | **multiplatform-markdown-renderer (0.47.0)** | Material 3 Markdown parsing with custom component interception |
| **Persistence** | **Room Database** | Type-safe SQLite persistence for sessions, messages, and course progress |
| **Background Processing** | **AndroidX WorkManager** | Foreground downloads with progress, pause/retry, and failure notifications |
| **Permissions** | **Accompanist Permissions** | Contextual runtime permissions for notification alerts |
| **Code Coverage** | **Kover + Codecov** | Automated test verification and coverage reporting |
| **Logging** | **Timber** | Lightweight, build-type aware structured logging |

---

## 🚀 Getting Started

### Prerequisites
- Android Studio Ladybug / Meerkat or later
- JDK 25 (required by Gradle daemon toolchain and LiteRT-LM `0.20.0+` bytecode)
- Android SDK 37.2 (Compile), 37 (Target), min SDK 28

### Build & Run

```bash
# Clone the repository
git clone https://github.com/hossain-khan/android-code-with-ai.git
cd android-code-with-ai

# Format code and run all checks
./gradlew formatKotlin && ./gradlew check

# Build debug APK
./gradlew assembleDebug

# Install on connected device or emulator
./gradlew installDebug
```

### Dev Mode
By default, `DEV_MODE=true` in `local.properties` provides instant mock AI responses without downloading weights. Set to `false` when running actual on-device models:

```properties
# local.properties
DEV_MODE=false
```

---

## 🏛️ Architecture & Project Structure

CodeMateX uses Slack's **Circuit** framework for predictable MVI state management, backed by **Metro** dependency injection and **Google LiteRT-LM** for on-device inference.

```
app/src/main/java/dev/hossain/codematex/
├── data/
│   ├── local/                      # Room Database, DAOs, and Entities (Sessions, Messages, Lesson Progress)
│   ├── model/                      # Domain models (AiModel, ChatMessage, CodingTopic, LearningCourse)
│   ├── network/                    # OkHttpClient and Retrofit network configuration
│   ├── repository/                 # Model and Session repository implementations
│   │   └── course/                 # Bundled course content (Kotlin, Python, TS, Go, Rust, Swift) & LearningRepository
│   ├── ChatInferenceOrchestrator.kt # Inference lifecycle & token streaming orchestration
│   └── TopicPromptProvider.kt      # System prompts & tutor persona definitions
├── domain/
│   ├── compaction/                 # ContextCompactor & SummarizationContextCompactor for long sessions
│   ├── runner/                     # Cloudflare edge playground code runner for interactive snippets
│   └── summary/                    # Session summary generators and LLM prompt formatters
├── runtime/                        # LiteRT-LM engine wrapper, history budgeting, and fallback strategy
├── system/                         # Device memory analysis, hardware eligibility, & compatibility policies
├── ui/
│   ├── component/                  # Reusable UI widgets, MarkdownMessage, telemetry bars, gradient scrims
│   ├── overlay/                    # Bottom sheet dialogs and overlays (ModelConfig, ModelInfo, PersonaPicker)
│   ├── screens/                    # Circuit MVI Screens, Presenters, and UI Composables
│   └── theme/                      # Material 3 Expressive theme, typography, and topic visual info
├── util/                           # Formatting utilities, device memory helpers, and token estimator
├── work/                           # ModelDownloadWorker & HttpModelDownloader (WorkManager)
└── di/                             # Metro DI scopes and contributors
```

---

## 📚 Documentation & Guides

- 🎨 **[Design Guidelines](docs/DESIGN_GUIDELINES.md)** - Material 3 Expressive specifications, adaptive layouts, and topic color systems.
- 📖 **[Adding Courses Guide](docs/ADDING_COURSES.md)** - Step-by-step guide for authoring, structuring, and verifying new language courses.
- 🚢 **[Release Process Guide](RELEASE.md)** - Step-by-step release lifecycle, versioning rules, and CI/CD cryptographic validation.
- 🤖 **[AI Agent Guide](AGENTS.md)** - Project overview, JNI memory safety constraints, and core workflows for autonomous developers.
- 🔍 **[Robin AI Code Review Guide](docs/ROBIN_CODE_REVIEW.md)** - GitHub App identity configuration, required permissions, and automated review workflow.
- 💡 **[JetBrains Junie GitHub Automation](docs/JUNIE_AUTOMATION.md)** - Automated PR code reviews and interactive issue/PR coding assistant powered by OpenRouter BYOK.

---

## 📄 License

CodeMateX is open source software licensed under the [MIT License](LICENSE).
