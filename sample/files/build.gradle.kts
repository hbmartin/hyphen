// The file steps of a safe save, with no Android and no Compose in them, so that they are
// tested on the plain JVM: ./gradlew :sample:files:test
plugins {
    kotlin("jvm")
}

kotlin {
    compilerOptions {
        // The Android sample, which uses this module, is built for Java 11.
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // File names in other scripts are part of the tests; a machine whose locale is plain
    // ASCII would refuse them.
    environment("LC_ALL", "C.UTF-8")
    jvmArgs("-Dsun.jnu.encoding=UTF-8", "-Dfile.encoding=UTF-8")
}
