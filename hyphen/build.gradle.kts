import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.compose.compiler)
    id("maven-publish")
    id("org.jetbrains.dokka") version "2.1.0"
    signing
    id("com.vanniktech.maven.publish") version "0.30.0"
}

group = "io.github.densermeerkat"
val overrideVersion = project.findProperty("version")?.toString()
version = System.getenv("LIBRARY_VERSION")
    ?: if (!overrideVersion.isNullOrEmpty() && overrideVersion != "unspecified") overrideVersion else null
    ?: "0.8.1-alpha01"

compose.resources {
    packageOfResClass = "com.denser.hyphen"
}

kotlin {
    android {
        namespace = "com.denser.hyphen"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26

        // Compose Multiplatform resources are packaged only when this is on.
        androidResources { enable = true }

        // Runs the common tests on the JVM as Android unit tests: testAndroidHostTest.
        withHostTestBuilder {}

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName.set("hyphen")
        browser()
    }

    js(IR) {
        browser()
    }

    sourceSets {
        commonMain {
            dependencies {
                implementation(libs.runtime)
                implementation(libs.foundation)
                implementation(libs.material3)
                implementation(libs.ui)
                implementation(libs.components.resources)
                implementation(libs.jetbrains.markdown)
            }
        }

        androidMain {
            dependencies {
                implementation(libs.androidx.core.ktx)
                implementation(libs.androidx.appcompat)
                implementation(libs.material)
                compileOnly(libs.androidx.compose.ui.tooling.preview)
            }
        }

        commonTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }

        // Desktop-only test tools: the corpus, the same-meaning oracle, property tests,
        // fuzzing. See docs/testing.md.
        named("desktopTest") {
            dependencies {
                implementation(project.dependencies.platform(libs.junit.bom))
                implementation(libs.junit.jupiter)
                runtimeOnly(libs.junit.platform.launcher)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.commonmark)
                implementation(libs.commonmark.ext.gfm.tables)
                implementation(libs.commonmark.ext.gfm.strikethrough)
                implementation(libs.commonmark.ext.gfm.alerts)
                implementation(libs.commonmark.ext.autolink)
                implementation(libs.commonmark.ext.task.list.items)
                implementation(libs.commonmark.ext.footnotes)
                implementation(libs.kotest.property)
                implementation(libs.jazzer.junit)
                // The real text field, drawn off screen: replay, redraw counts, keystroke times.
                implementation(libs.compose.ui.test)
                implementation(compose.desktop.currentOs)
                // The notes the keystroke benchmark times, shared with the one on a device.
                implementation(project(":sample:files"))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

val desktopTestCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")
val desktopTestClasspath = files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)

val corpusLock = rootProject.layout.projectDirectory.file("corpus/corpus.lock.json")
val corpusDir = layout.buildDirectory.dir("corpus")
val corpusTiers = providers.gradleProperty("corpus.tiers").orElse("A,A-extra,B,C,F,seed")
val corpusCache = providers.gradleProperty("corpus.cache")
    .orElse(providers.systemProperty("user.home").map { "$it/.cache/hyphen-corpus" })
val corpusSkipped = providers.gradleProperty("corpus.offline").map { it == "skip" }.orElse(false)
val knownFailuresDir = layout.projectDirectory.dir("src/desktopTest/resources/known-failures")
val ratchetUpdate = providers.gradleProperty("ratchet.update").map { it == "true" }.orElse(false)

// Downloads the pinned outside test inputs and checks them against corpus/corpus.lock.json.
val fetchCorpus = tasks.register<JavaExec>("fetchCorpus") {
    group = "verification"
    description = "Downloads the pinned test corpus and verifies its checksums."
    dependsOn("desktopTestClasses")
    classpath = desktopTestClasspath
    mainClass.set("com.denser.hyphen.corpus.FetchCorpusKt")
    args(
        corpusLock.asFile.absolutePath,
        corpusCache.get(),
        corpusDir.get().asFile.absolutePath,
        corpusTiers.get(),
    )
    inputs.file(corpusLock)
    inputs.property("tiers", corpusTiers)
    outputs.dir(corpusDir)
    // Tier G is the newest copy of the public fuzzing corpora, not a pinned one: asking
    // for it means fetching it again.
    outputs.upToDateWhen { "G" !in corpusTiers.get().split(',').map { it.trim() } }
    onlyIf { !corpusSkipped.get() }
}

tasks.named<Test>("desktopTest") {
    useJUnitPlatform()
    dependsOn(fetchCorpus)
    maxHeapSize = "2g"
    systemProperty("hyphen.corpus.dir", corpusDir.get().asFile.absolutePath)
    systemProperty("hyphen.corpus.skip", corpusSkipped.get())
    // The tests of a tier that was not asked for are left out, not failed.
    systemProperty("hyphen.corpus.tiers", corpusTiers.get())
    systemProperty("hyphen.knownFailures.dir", knownFailuresDir.asFile.absolutePath)
    systemProperty("hyphen.fixtures.dir", layout.projectDirectory.dir("src/desktopTest/resources/fixtures").asFile.absolutePath)
    systemProperty("hyphen.regressions.dir", layout.projectDirectory.dir("src/desktopTest/resources/regressions").asFile.absolutePath)
    systemProperty("hyphen.recorded.dir", layout.projectDirectory.dir("src/desktopTest/resources/recorded").asFile.absolutePath)
    systemProperty("hyphen.screenshots.dir", layout.projectDirectory.dir("src/desktopTest/resources/screenshots").asFile.absolutePath)
    systemProperty("hyphen.ratchet.update", ratchetUpdate.get())
    systemProperty("hyphen.reports.dir", layout.buildDirectory.dir("reports/hyphen").get().asFile.absolutePath)
    // Passed through when given: -Phyphen.seed, -Phyphen.rules, -Phyphen.property.seconds, ...
    providers.gradlePropertiesPrefixedBy("hyphen.").get().forEach { (name, value) -> systemProperty(name, value) }
    inputs.dir(knownFailuresDir)
    inputs.dir(layout.projectDirectory.dir("src/desktopTest/resources/recorded"))
    inputs.dir(layout.projectDirectory.dir("src/desktopTest/resources/screenshots"))
    inputs.property("corpusSkipped", corpusSkipped)
    // The tests read the fetched files by path, so a changed pin must run them again.
    inputs.files(corpusDir).withPropertyName("fetchedCorpus").withPathSensitivity(PathSensitivity.RELATIVE)
    // Rewriting the known-failure lists is a side effect: never skip it as up to date.
    outputs.upToDateWhen { !ratchetUpdate.get() }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

if (!project.hasProperty("mavenCentralUsername")) {
    val localUsername = project.findProperty("sonatypeUsername")?.toString()
        ?: project.findProperty("ossrhUsername")?.toString()
    if (!localUsername.isNullOrEmpty()) {
        extra.set("mavenCentralUsername", localUsername)
    }
}

if (!project.hasProperty("mavenCentralPassword")) {
    val localPassword = project.findProperty("sonatypePassword")?.toString()
        ?: project.findProperty("ossrhPassword")?.toString()
    if (!localPassword.isNullOrEmpty()) {
        extra.set("mavenCentralPassword", localPassword)
    }
}

mavenPublishing {
    publishToMavenCentral(com.vanniktech.maven.publish.SonatypeHost.CENTRAL_PORTAL)
    signAllPublications()

    coordinates(
        groupId = group.toString(),
        artifactId = "hyphen",
        version = version.toString()
    )

    pom {
        name.set("Hyphen")
        description.set("A lightweight WYSIWYG Markdown editor for Compose Multiplatform (KMP).")
        url.set("https://github.com/DenserMeerkat/hyphen")

        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("DenserMeerkat")
                name.set("DenserMeerkat")
            }
        }
        scm {
            connection.set("scm:git:git://github.com/DenserMeerkat/hyphen.git")
            developerConnection.set("scm:git:ssh://github.com/DenserMeerkat/hyphen.git")
            url.set("https://github.com/DenserMeerkat/hyphen")
        }
    }
}
// Hand-started fuzzing. One target per run:
//   ./gradlew :hyphen:fuzz -Pfuzz.target=editAnyFile -Pfuzz.duration=10m -Phyphen.rules=1,5
// Findings land in build/fuzz; the generated corpus is kept there between runs.
val fuzzDir = layout.buildDirectory.dir("fuzz")

val seedFuzzCorpus = tasks.register<JavaExec>("seedFuzzCorpus") {
    group = "verification"
    description = "Copies the fetched corpus into the fuzzer's starting inputs."
    dependsOn(fetchCorpus)
    classpath = desktopTestClasspath
    mainClass.set("com.denser.hyphen.fuzz.SeedFuzzCorpusKt")
    args(corpusDir.get().asFile.absolutePath, fuzzDir.get().asFile.absolutePath)
}

tasks.register<Test>("fuzz") {
    group = "verification"
    description = "Runs one Jazzer fuzz target in fuzzing mode (-Pfuzz.target, -Pfuzz.duration)."
    dependsOn(seedFuzzCorpus)
    testClassesDirs = desktopTestCompilation.output.classesDirs
    classpath = desktopTestClasspath
    useJUnitPlatform()
    val target = providers.gradleProperty("fuzz.target").orElse("editAnyFile")
    filter { includeTestsMatching("com.denser.hyphen.fuzz.EditorFuzzTest.${target.get()}") }
    environment("JAZZER_FUZZ", "1")
    systemProperty("jazzer.max_duration", providers.gradleProperty("fuzz.duration").orElse("60s").get())
    systemProperty("jazzer.keep_going", providers.gradleProperty("fuzz.keepGoing").orElse("1").get())
    // Only Hyphen and the parser steer the fuzzer; instrumenting Compose only slows it down.
    systemProperty("jazzer.instrumentation_includes", "com.denser.hyphen.**:org.intellij.markdown.**")
    systemProperty("hyphen.reports.dir", layout.buildDirectory.dir("reports/hyphen").get().asFile.absolutePath)
    providers.gradlePropertiesPrefixedBy("hyphen.").get().forEach { (name, value) -> systemProperty(name, value) }
    workingDir = fuzzDir.get().asFile
    doFirst { workingDir.mkdirs() }
    maxHeapSize = "2g"
    outputs.upToDateWhen { false }
    testLogging {
        showStandardStreams = true
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Keystroke timing in the real text field, started by hand:
//   ./gradlew :hyphen:keystrokeBench
//   ./gradlew :hyphen:keystrokeBench -Pbench.sizes=10,50 -Pbench.baseline=/path/to/keystroke-bench.tsv
tasks.register<Test>("keystrokeBench") {
    group = "verification"
    description = "Times a keystroke at several note sizes (see docs/testing.md)."
    dependsOn("desktopTestClasses")
    testClassesDirs = desktopTestCompilation.output.classesDirs
    classpath = desktopTestClasspath
    useJUnitPlatform()
    filter { includeTestsMatching("com.denser.hyphen.bench.KeystrokeBench") }
    systemProperty("hyphen.bench", "true")
    providers.gradleProperty("bench.sizes").orNull?.let { systemProperty("hyphen.bench.sizes", it) }
    providers.gradleProperty("bench.baseline").orNull?.let { systemProperty("hyphen.bench.baseline", it) }
    providers.gradleProperty("bench.tolerance").orNull?.let { systemProperty("hyphen.bench.tolerance", it) }
    systemProperty("hyphen.reports.dir", layout.buildDirectory.dir("reports/hyphen").get().asFile.absolutePath)
    maxHeapSize = "2g"
    outputs.upToDateWhen { false }
    testLogging {
        showStandardStreams = true
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Mutation testing with PIT, started by hand:
//   ./gradlew :hyphen:mutationTest
//   ./gradlew :hyphen:mutationTest -Pmutation.tests=unit     (the hand-written unit tests only)
//   ./gradlew :hyphen:mutationTest -Pmutation.tests=checked  (adds fixtures and saved failures)
//   ./gradlew :hyphen:mutationTest -Pmutation.tests=corpus   (adds the GFM specification; over an hour)
//   ./gradlew :hyphen:mutationTest -Pmutation.classes=com.denser.hyphen.state.SpanManager*
// PIT changes the compiled library one small step at a time and reports which changes no
// test notices. The report is build/reports/pitest/index.html.
val pitest: Configuration by configurations.creating

dependencies {
    pitest(libs.pitest.command.line)
    pitest(libs.pitest.junit5.plugin)
    pitest(project.dependencies.platform(libs.junit.bom))
    pitest(libs.junit.platform.launcher)
}

tasks.register<JavaExec>("mutationTest") {
    group = "verification"
    description = "Runs PIT mutation testing over the markdown, state and document packages."
    dependsOn("desktopTestClasses", fetchCorpus)
    classpath = pitest
    mainClass.set("org.pitest.mutationtest.commandline.MutationCoverageReport")
    maxHeapSize = "2g"

    val mainClasses = kotlin.targets.getByName("desktop").compilations.getByName("main").output.classesDirs
    val reportDir = layout.buildDirectory.dir("reports/pitest")
    val targetClasses = providers.gradleProperty("mutation.classes")
        .orElse("com.denser.hyphen.markdown.*,com.denser.hyphen.state.*,com.denser.hyphen.document.*")
    // "unit" is the hand-written tests. "checked" adds fixtures and saved failures, which
    // are quick. "all" adds the recorded behaviour of generated edits, which notices a
    // change but does not judge it. "corpus" also adds the GFM specification; it takes
    // over an hour, because PIT reruns every test that touches a changed line. The larger
    // corpus tiers and the random tests stay out: they are too slow or not repeatable.
    val unitTests = "com.denser.hyphen.markdown.*,com.denser.hyphen.state.*,com.denser.hyphen.ui.*," +
        "com.denser.hyphen.testing.*,com.denser.hyphen.document.*"
    val checkedTests = "$unitTests,com.denser.hyphen.fixtures.*"
    val allTests = "$checkedTests,com.denser.hyphen.recorded.*"
    val corpusTests = "$allTests,com.denser.hyphen.corpus.CorpusTest"
    val tests = providers.gradleProperty("mutation.tests").orElse("all")
    // An exact PIT test filter, for a one-off comparison.
    val testFilter = providers.gradleProperty("mutation.targetTests")
    val threads = providers.gradleProperty("mutation.threads").orElse("4")
    val testJvmArgs = listOf(
        "-Dhyphen.corpus.dir=${corpusDir.get().asFile.absolutePath}",
        "-Dhyphen.knownFailures.dir=${knownFailuresDir.asFile.absolutePath}",
        "-Dhyphen.fixtures.dir=${layout.projectDirectory.dir("src/desktopTest/resources/fixtures").asFile.absolutePath}",
        "-Dhyphen.regressions.dir=${layout.projectDirectory.dir("src/desktopTest/resources/regressions").asFile.absolutePath}",
        "-Dhyphen.recorded.dir=${layout.projectDirectory.dir("src/desktopTest/resources/recorded").asFile.absolutePath}",
        "-Dhyphen.reports.dir=${layout.buildDirectory.dir("reports/hyphen-mutation").get().asFile.absolutePath}",
        "-Xmx1g",
    )
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "--reportDir", reportDir.get().asFile.absolutePath,
            "--targetClasses", targetClasses.get(),
            // Mentions are not used by the e-ink editor and are out of scope.
            "--excludedClasses", "com.denser.hyphen.markdown.TriggerMentionScanner*,com.denser.hyphen.state.TriggerScanner*",
            "--targetTests", testFilter.orNull ?: when (tests.get()) {
                "unit" -> unitTests
                "checked" -> checkedTests
                "corpus" -> corpusTests
                else -> allTests
            },
            // Of the tests for notes in sections only the unit tests: the model test is
            // random and runs for a set time, the corpus test reads every input.
            "--excludedTestClasses",
            "com.denser.hyphen.corpus.CorpusTest\$*,com.denser.hyphen.document.SectionModelTest*," +
                "com.denser.hyphen.document.SectionCorpusTest*,com.denser.hyphen.document.TrySections*",
            // Left out of the library code that is changed: mentions (not used by the
            // e-ink editor) and the Compose function that only remembers a state.
            // The last line names the inline functions: Kotlin copies their code into each
            // caller, where it is changed and checked as part of that caller, and keeps a
            // copy of its own that no Kotlin code ever runs. Changes to that copy cannot
            // be noticed by any test.
            "--excludedMethods",
            "tierB_*,tierC_*,tierF_*,manualTiers,describeWhatIsDrawn," +
                "completeMention*,insertMention*,updateActiveTrigger*,dismissMention*,rememberHyphenTextState*," +
                "forEachPiece,forEachTextCharIn,readMarkdown,besideDollarsOf",
            "--sourceDirs", layout.projectDirectory.dir("src/commonMain/kotlin").asFile.absolutePath,
            "--classPath", desktopTestClasspath.files.joinToString(","),
            "--mutableCodePaths", mainClasses.files.joinToString(","),
            "--jvmArgs", testJvmArgs.joinToString(","),
            "--outputFormats", "HTML,XML,CSV",
            "--timestampedReports=false",
            "--threads", threads.get(),
            "--timeoutConst", "8000",
            "--verbose=false",
        )
    })
    outputs.dir(reportDir)
    outputs.upToDateWhen { false }
}
