import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.firstagentdev.byezapret"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "io.github.firstagentdev.byezapret"
        minSdk = 29
        targetSdk = 35
        versionCode = 32
        versionName = "0.6.5-rc13"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        animationsDisabled = true
    }

    signingConfigs {
        create("release") {
            val storePath = providers.environmentVariable("ANDROID_RELEASE_STORE_FILE").orNull
            if (!storePath.isNullOrBlank()) {
                storeFile = file(storePath)
                storePassword = providers.environmentVariable("ANDROID_RELEASE_STORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("ANDROID_RELEASE_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("ANDROID_RELEASE_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    lint {
        abortOnError = true
    }

    testFixtures {
        enable = true
    }
}

// Kotlin type-hygiene gate: the compiler already type-checks; this promotes every
// remaining warning (unchecked casts, deprecated/unsafe API usage, suspicious
// overrides) to a build failure so type-unsafe code cannot land silently.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.allWarningsAsErrors.set(true)
}

tasks.withType<Test>().configureEach {
    // 4-core runners: two forked test JVMs overlap the suite; test fixtures bind ephemeral ports.
    maxParallelForks = 2
    filter {
        isFailOnNoMatchingTests = true
    }
}

dependencies {
    implementation("androidx.core:core:1.15.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")

    // Capture-observation policy shared by app/src/test pins and androidTest use
    // (test-support source set — never production main).
    testImplementation(testFixtures(project(":app")))
    androidTestImplementation(testFixtures(project(":app")))
}
