// Times one keystroke in the e-ink editor screen of the Android sample, on a device.
//
//   ./gradlew :benchmark:connectedBenchmarkAndroidTest
//   ./gradlew :benchmark:connectedBenchmarkAndroidTest \
//       -Pandroid.testInstrumentationRunnerArguments.hyphen.kinds=styled \
//       -Pandroid.testInstrumentationRunnerArguments.hyphen.sizes=150
//
// The results are written under benchmark/build/outputs/connected_android_test_additional_output.
// See docs/app-integration-guide.md for how to read them.
plugins {
    alias(libs.plugins.android.test)
}

android {
    namespace = "com.denser.hyphen.benchmark"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        // Of the same name as the build type of the sample that is timed.
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    targetProjectPath = ":sample:android"
    // The tests run in their own process and drive the sample from outside, as a user does.
    experimentalProperties["android.experimental.self-instrumenting"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    implementation(libs.androidx.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}

androidComponents {
    // Only the benchmark build type is of any use here: a debug build times the wrong thing.
    beforeVariants(selector().all()) { variant ->
        variant.enable = variant.buildType == "benchmark"
    }
}
