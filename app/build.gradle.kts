import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.metro)
    alias(libs.plugins.kotlinter)
    alias(libs.plugins.room)
    alias(libs.plugins.kotlinx.kover)
}

android {
    namespace = "dev.hossain.codematex"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            // multiplatform-markdown-renderer 0.47.0 requires compileSdk 37.2+
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "dev.hossain.codematex"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 65
        versionName = "1.37.1"

        // Read key or other properties from local.properties
        val localProperties =
            project.rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use {
                Properties().apply { load(it) }
            }
        val apiKey = localProperties?.getProperty("SERVICE_API_KEY") ?: "MISSING-KEY"
        buildConfigField("String", "SERVICE_API_KEY", "\"$apiKey\"")

        val devMode = localProperties?.getProperty("DEV_MODE")?.toBoolean() ?: false
        buildConfigField("boolean", "DEV_MODE", devMode.toString())

        val playgroundAuthToken =
            System.getenv("PLAYGROUND_AUTH_TOKEN")
                ?: localProperties?.getProperty("PLAYGROUND_AUTH_TOKEN")
                ?: ""
        buildConfigField("String", "PLAYGROUND_AUTH_TOKEN", "\"$playgroundAuthToken\"")

        // Target modern 64-bit ARM architecture (and x86_64 for modern emulators/development)
        // Reference: https://developer.android.com/ndk/guides/abis
        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Google Play Device Targeting: Restrict App Bundle distribution to high-RAM devices
    // Reference: https://developer.android.com/google/play/device-targeting
    bundle {
        deviceTargetingConfig.set(file("device_targeting_config.xml"))
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            // For CI/CD: Use keystore from environment variables (GitHub Actions)
            // For local builds: Fall back to debug keystore
            val keystoreFile = System.getenv("KEYSTORE_FILE")?.let { rootProject.file(it) }
                ?: file("../keystore/debug.keystore")
            val keystorePassword = System.getenv("KEYSTORE_PASSWORD") ?: "android"
            val keyAliasValue = System.getenv("KEY_ALIAS") ?: "androiddebugkey"
            // Note: Using the same password for both store and key is a common practice and required
            // by the setup documented in RELEASE.md. If you need different passwords, add a KEY_PASSWORD
            // environment variable: System.getenv("KEY_PASSWORD") ?: keystorePassword
            val keyPasswordValue = keystorePassword

            storeFile = keystoreFile
            storePassword = keystorePassword
            keyAlias = keyAliasValue
            keyPassword = keyPasswordValue
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // Disable Instantiatable lint rule because we use a custom AppComponentFactory
        // (ComposeAppComponentFactory) for dependency injection. Activities are injected
        // via constructor parameters and instantiated by our DI framework (Metro) rather
        // than the Android system's default no-arg constructor mechanism.
        disable += "Instantiatable"
    }

    testOptions {
        // Required for circuit-test when running presenter unit tests on the JVM.
        // See https://slackhq.github.io/circuit/testing/#installation
        unitTests.isReturnDefaultValues = true

        managedDevices {
            localDevices {
                create("pixel6Api35") {
                    device = "Pixel 6"
                    apiLevel = 35
                    systemImageSource = "aosp-atd"
                }
            }
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

kotlin {
    // See https://kotlinlang.org/docs/gradle-compiler-options.html
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        // Treat all warnings as errors to catch issues like Compose UI usage in presenters.
        // See https://slackhq.github.io/circuit/presenter/#no-compose-ui
        allWarningsAsErrors.set(true)
        // Trial Kotlin unused return value checker in conservative 'check' mode (requires opt-in annotations)
        freeCompilerArgs.add("-Xreturn-value-checker=check")
    }
}

configurations.all {
    exclude(group = "org.jetbrains.compose.material3")
}

// Kotlin Code Coverage - https://github.com/Kotlin/kotlinx-kover
kover {
    // Configure reports for the debug build variant
    // Key tasks:
    // - koverHtmlReportDebug - Generates HTML coverage report for 'debug' variant
    // - koverXmlReportDebug - Generates XML coverage report for 'debug' variant
    // - koverVerifyDebug - Verifies coverage rules for 'debug' variant
    reports {
        // filters for all report types of all build variants
        filters {
            excludes {
                androidGeneratedClasses()
                // Exclude generated code and UI boilerplate to focus coverage on business logic
                classes(
                    // Metro / DI dependency injection graph and generated factories
                    "*.di.*",
                    "*$$$*",
                    "*_Factory*",
                    "*Factory$*",
                    // Room generated code
                    "*_Impl*",
                    // Moshi / Serialization generated adapters
                    "*JsonAdapter*",
                    "*Serializer*",
                    // Circuit generated code
                    "*Circuit*",
                    // Compose UI Composables, screens, themes, and views
                    "*.ui.theme.*",
                    "*.ui.component.*",
                    "*.ui.overlay.*",
                    "*ScreenKt*",
                    "*ScreenUi*",
                    "*ScreenUiKt*",
                    "*ViewKt*",
                    "*ViewsKt*",
                    "*ContentKt*",
                    "*ComponentsKt*",
                    "*BottomSheet*",
                    "*BottomSheetKt*",
                    "*DockKt*",
                    "*LayoutKt*",
                    "*PanelKt*",
                    "*StartersKt*",
                    "*PreviewKt*",
                    "*ComposableSingletons*",
                    // Android UI and framework entry points
                    "*Activity*",
                    "*Application*",
                    "*CodeWithAIApp*",
                    "*AppComponentFactory*",
                )
                annotatedBy(
                    "androidx.compose.runtime.Composable",
                    "androidx.compose.ui.tooling.preview.Preview",
                    "*Composable",
                    "*Parcelize",
                    "*Preview",
                    "javax.annotation.processing.Generated",
                )
            }
        }

        variant("release") {
            // verification only for 'release' build variant
            verify {
                rule {
                    minBound(80)
                }
            }
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.accompanist.permissions)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material3.adaptive)
    implementation(libs.androidx.material3.adaptive.layout)
    implementation(libs.androidx.material3.adaptive.navigation)
    implementation(libs.androidx.material3.adaptive.navigation.suite)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.text.google.fonts)
    implementation(libs.androidx.ui.tooling.preview)

    implementation(libs.circuit.foundation)
    implementation(libs.circuit.overlay)
    implementation(libs.circuit.sharedelements)
    implementation(libs.circuitx.android)
    implementation(libs.circuitx.effects)
    implementation(libs.circuitx.gestureNav)
    implementation(libs.circuitx.overlays)
    implementation(libs.circuitx.subcircuit)

    implementation(libs.androidx.work)

    // On-device LLM inference
    implementation(libs.litertlm)
    constraints {
        implementation(libs.androidx.fragment) {
            because("Upgrade transitive fragment 1.1.0 pulled by play-services-basement/litertlm to resolve Play Console SDK warning (#568)")
        }
    }

    // Room persistence
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    androidTestImplementation(libs.room.testing)

    // Jetpack Preferences DataStore
    implementation(libs.androidx.datastore.preferences)

    // Markdown rendering
    implementation(libs.markdown.renderer)
    implementation(libs.markdown.renderer.m3)

    // Syntax Highlighting (Highlight.js for Compose)
    implementation(libs.compose.highlight)

    // Logging
    implementation(libs.timber)

    // Networking
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.retrofit)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.retrofit.kotlinx.serialization.converter)

    // Testing
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.ui.test.junit4)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.truth)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.ui.test.manifest)
    debugImplementation(libs.androidx.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    // Circuit test utilities: presenterTestOf(), Presenter.test(), FakeNavigator, TestEventSink
    // See https://slackhq.github.io/circuit/testing/
    testImplementation(libs.circuit.test)
    testImplementation(libs.circuitx.subcircuit.test)
    // Required for runTest in presenter unit tests
    testImplementation(libs.kotlinx.coroutines.test)
}

metro {
    // Enable Metro's built-in Circuit and SubCircuit codegen support.
    // This replaces the circuit-codegen KSP processor and generates Presenter.Factory,
    // Ui.Factory, SubPresenterFactory, and SubUiFactory implementations directly in FIR/IR.
    // Pass -Pmetro.debug=true on the command line when debugging generated IR classes.
    // See https://zacsweers.github.io/metro/latest/circuit/
    @OptIn(dev.zacsweers.metro.gradle.ExperimentalMetroGradleApi::class)
    enableCircuitCodegen.set(true)
}