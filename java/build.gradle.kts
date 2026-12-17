// Java / JUnit 5 / Appium layer of the harness.
//
//   ./gradlew test         unit tests (no device; what CI runs)
//   ./gradlew e2eTest      Appium + UiAutomator2 suite against a running emulator
//                          and Appium server (see scripts/run_e2e.sh)
//   ./gradlew traceMatrix  requirements trace matrix from the executed tests
//
// Any JDK 17 or newer runs the build; classes are compiled with --release 17.

plugins {
    java
}

group = "dev.dth"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.14.5"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.junit.platform:junit-platform-launcher")
    testImplementation("io.appium:java-client:11.1.0")
    // WebDriverWait / FluentWait (explicit waits); java-client depends on selenium-api only.
    testImplementation("org.seleniumhq.selenium:selenium-support:4.55.0")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-serial", "-Werror"))
}

val traceDir = layout.buildDirectory.dir("trace").get().asFile
val repoRoot = rootProject.projectDir.parentFile.absolutePath
val passThrough = listOf("dth.appium.url", "dth.serial", "dth.apk", "dth.timeoutScale", "dth.artifacts", "dth.demo")

tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // Repo root (recorded results, the probe APK) for the tests.
    systemProperty("dth.repoRoot", repoRoot)
    for (p in passThrough) {
        System.getProperty(p)?.let { systemProperty(p, it) }
    }
}

tasks.test {
    useJUnitPlatform { excludeTags("e2e") }
    // Where the traceability listener writes this task's executed tests.
    systemProperty("dth.trace.file", File(traceDir, "results-unit.csv").absolutePath)
}

val e2eTest = tasks.register<Test>("e2eTest") {
    description = "Appium + UiAutomator2 end-to-end tests (needs an emulator and an Appium server)."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("e2e") }
    systemProperty("dth.trace.file", File(traceDir, "results-e2e.csv").absolutePath)
    if (System.getProperty("dth.artifacts") == null) {
        systemProperty("dth.artifacts", layout.buildDirectory.dir("e2e-artifacts").get().asFile.absolutePath)
    }
    shouldRunAfter(tasks.test)
    outputs.upToDateWhen { false }
}

tasks.register<JavaExec>("traceMatrix") {
    description = "Writes build/trace/trace-matrix.{md,csv} from requirements.csv and the executed tests."
    group = "verification"
    mainClass.set("dev.dth.harness.trace.TraceReport")
    // Test classes are on the classpath so tests that did not run still count as linked
    // (their requirements are NOT RUN, not NOT COVERED).
    classpath = sourceSets.test.get().runtimeClasspath
    args(file("requirements.csv").absolutePath, traceDir.absolutePath,
        sourceSets.test.get().java.destinationDirectory.get().asFile.absolutePath)
    dependsOn(tasks.named("testClasses"))
    mustRunAfter(tasks.test, e2eTest)
}
